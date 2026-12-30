package lol.pbu.kaiju.region

import io.micronaut.data.jdbc.runtime.JdbcOperations
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.serde.ObjectMapper
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.audit.AdministrativeRegionAuditLog
import lol.pbu.kaiju.audit.AdministrativeRegionAuditLogRepository
import lol.pbu.kaiju.audit.RegionAuditAction
import lol.pbu.kaiju.location.LocationRepository
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.PrecisionModel
import spock.lang.Specification
import spock.lang.Unroll

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

@MicronautTest(transactional = false)
class UsBoundarySyncServiceSpec extends Specification {

    @Inject
    JdbcOperations jdbcOperations

    @Inject
    ObjectMapper objectMapper

    @Inject
    LocationRepository locationRepository

    @Inject
    AdministrativeRegionService administrativeRegionService

    @Inject
    AdministrativeRegionAuditLogRepository auditLogRepository

    private static final String DELAWARE_STATE_FEATURE = '''{
        "type": "Feature",
        "properties": { "GEOID": "10", "NAME": "Delaware", "STATE": "10" },
        "geometry": {
            "type": "Polygon",
            "coordinates": [[[-75.7, 38.5], [-75.1, 38.55], [-75.05, 39.2], [-75.4, 39.82], [-75.75, 39.65], [-75.7, 38.5]]]
        }
    }'''

    private static final String HAWAII_STATE_FEATURE = '''{
        "type": "Feature",
        "properties": { "GEOID": "15", "NAME": "Hawaii", "STATE": "15" },
        "geometry": {
            "type": "Polygon",
            "coordinates": [[[-158.3, 21.2], [-157.6, 21.22], [-157.65, 21.7], [-158.1, 21.74], [-158.32, 21.5], [-158.3, 21.2]]]
        }
    }'''

    private static final String HAWAII_STATE_PAYLOAD = featureCollection(HAWAII_STATE_FEATURE)

    private static String featureCollection(String... features) {
        return """{"type": "FeatureCollection", "features": [${features.join(", ")}]}"""
    }

    private final GeometryFactory geometryFactory = new GeometryFactory(new PrecisionModel(), 4326)

    private final Set<String> trackedGeoids = new LinkedHashSet<>()
    private final Set<UUID> trackedActorIds = new LinkedHashSet<>()

    def setup() {
        trackedGeoids.clear()
        trackedActorIds.clear()
    }

    def cleanup() {
        try {
            cleanupTrackedActorData()
            cleanupTrackedRegions()
        } finally {
            trackedGeoids.clear()
            trackedActorIds.clear()
        }
    }

    private void trackGeoids(String... geoids) {
        trackedGeoids.addAll(geoids.toList())
    }

    private void trackActorId(UUID actorId) {
        trackedActorIds.add(actorId)
    }

    private void cleanupTrackedActorData() {
        if (trackedActorIds.isEmpty()) {
            return
        }
        executeBatchById("DELETE FROM administrative_region_audit_logs WHERE actor_id = ?", trackedActorIds)
        executeBatchById("DELETE FROM users WHERE id = ?", trackedActorIds)
    }

    private void cleanupTrackedRegions() {
        if (trackedGeoids.isEmpty()) {
            return
        }
        List<UUID> regionIds = queryUuidListByGeoids(trackedGeoids)
        if (regionIds.isEmpty()) {
            return
        }
        executeBatchById("DELETE FROM administrative_region_audit_logs WHERE region_id = ?", regionIds)
        executeBatchById("UPDATE administrative_regions SET parent_region_id = NULL WHERE id = ?", regionIds)
        executeBatchById("DELETE FROM administrative_regions WHERE id = ?", regionIds)
    }

    private void seedStateRegion(String geoid, String stateCode, String name, String wktPolygon) {
        trackGeoids(geoid)
        executeSql(
                """
                INSERT INTO administrative_regions (name, parent_region_id, geom, level, country_code, state_code, geoid, area_sq_m)
                VALUES (?, NULL, ST_Multi(ST_GeomFromText(?, 4326))::geography, 1, 'US', ?, ?, ST_Area(ST_GeomFromText(?, 4326)::geography))
                """,
                name,
                wktPolygon,
                stateCode,
                geoid,
                wktPolygon
        )
    }

    private List<UUID> queryUuidListByGeoids(Collection<String> geoids) {
        String placeholders = geoids.collect { "?" }.join(", ")
        String sql = "SELECT id FROM administrative_regions WHERE geoid IN (${placeholders})"
        return jdbcOperations.execute { status ->
            Connection conn = status instanceof Connection ? (Connection) status : (Connection) status.getConnection()
            conn.prepareStatement(sql).withCloseable { stmt ->
                geoids.eachWithIndex { String geoid, int idx ->
                    stmt.setString(idx + 1, geoid)
                }
                stmt.executeQuery().withCloseable { rs ->
                    collectUuids(rs)
                }
            }
        }
    }

    private List<UUID> collectUuids(ResultSet rs) {
        List<UUID> ids = []
        while (rs.next()) {
            ids.add(rs.getObject(1, UUID.class))
        }
        return ids
    }

    private void executeBatchById(String sql, Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return
        }
        jdbcOperations.execute { status ->
            Connection conn = status instanceof Connection ? (Connection) status : (Connection) status.getConnection()
            conn.prepareStatement(sql).withCloseable { stmt ->
                for (UUID id : ids) {
                    stmt.setObject(1, id)
                    stmt.addBatch()
                }
                stmt.executeBatch()
            }
        }
    }

    private UsBoundarySyncService buildSyncService(
            StubHttpClient stubClient,
            long syncLockTimeoutMs = 5_000L,
            String baseUrl = "https://tigerweb.geo.census.gov/arcgis/rest/services/TIGERweb/tigerWMS_Current/MapServer"
    ) {
        BoundaryIngestionService ingestionService = new BoundaryIngestionService(
                jdbcOperations,
                objectMapper,
                stubClient,
                "tigerweb.geo.census.gov",
                "/arcgis/rest/services/TIGERweb/"
        )
        return new UsBoundarySyncService(
                ingestionService,
                jdbcOperations,
                objectMapper,
                baseUrl,
                80,
                82,
                28,
                30,
                syncLockTimeoutMs
        )
    }

    private void executeSql(String sql, Object... params) {
        jdbcOperations.execute { status ->
            Connection conn = status instanceof Connection ? (Connection) status : (Connection) status.getConnection()
            conn.prepareStatement(sql).withCloseable { stmt ->
                params.eachWithIndex { param, idx ->
                    stmt.setObject(idx + 1, param)
                }
                stmt.executeUpdate()
            }
        }
    }

    private String queryString(String sql, Object... params) {
        return jdbcOperations.execute { status ->
            Connection conn = status instanceof Connection ? (Connection) status : (Connection) status.getConnection()
            conn.prepareStatement(sql).withCloseable { stmt ->
                params.eachWithIndex { param, idx ->
                    stmt.setObject(idx + 1, param)
                }
                stmt.executeQuery().withCloseable { rs ->
                    return rs.next() ? rs.getString(1) : null
                }
            }
        }
    }

    private UUID queryUuid(String sql, Object... params) {
        return jdbcOperations.execute { status ->
            Connection conn = status instanceof Connection ? (Connection) status : (Connection) status.getConnection()
            conn.prepareStatement(sql).withCloseable { stmt ->
                params.eachWithIndex { param, idx ->
                    stmt.setObject(idx + 1, param)
                }
                stmt.executeQuery().withCloseable { rs ->
                    return rs.next() ? rs.getObject(1, UUID.class) : null
                }
            }
        }
    }

    private Double queryDouble(String sql, Object... params) {
        return jdbcOperations.execute { status ->
            Connection conn = status instanceof Connection ? (Connection) status : (Connection) status.getConnection()
            conn.prepareStatement(sql).withCloseable { stmt ->
                params.eachWithIndex { param, idx ->
                    stmt.setObject(idx + 1, param)
                }
                stmt.executeQuery().withCloseable { rs ->
                    return rs.next() ? rs.getDouble(1) : null
                }
            }
        }
    }

    def "should sync states and preserve existing state seed name on geoid conflict"() {
        given: "an existing unseeded state row and a TIGERweb state payload for Delaware and Hawaii"
        seedStateRegion(
                "10",
                "DE",
                "Delaware Seed Name",
                "POLYGON((-75.7 38.5, -75.1 38.55, -75.05 39.2, -75.4 39.82, -75.75 39.65, -75.7 38.5))"
        )
        trackGeoids("10", "15")
        String payload = """{
            "type": "FeatureCollection",
            "exceededTransferLimit": false,
            "features": [${DELAWARE_STATE_FEATURE}, ${HAWAII_STATE_FEATURE}]
        }"""
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(payload.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)

        when: "syncStates runs without an actor user"
        UsSyncResult result = syncService.syncStates(null)

        then: "Delaware is updated while preserving its seed name, and Hawaii is created"
        UUID delawareId = queryUuid("SELECT id FROM administrative_regions WHERE geoid = '10'")
        List<AdministrativeRegionAuditLog> delawareLogs = auditLogRepository.findByRegionId(
                delawareId,
                CursoredPageable.from(10, Sort.of(Sort.Order.desc("createdAt")))
        ).content
        Map delawareMeta = delawareLogs.isEmpty() ? [:] : objectMapper.readValue(delawareLogs[0].metadata(), Map)
        verifyAll(result) {
            stateCode() == "US"
            level() == 1
            created() == 1
            updated() == 1
            failed() == 0
            errors().isEmpty()
        }
        verifyAll {
            queryString("SELECT name FROM administrative_regions WHERE geoid = '10'") == "Delaware Seed Name"
            queryString("SELECT time_zone FROM administrative_regions WHERE geoid = '15'") == "Pacific/Honolulu"
            delawareLogs.size() == 1
            delawareLogs[0].actor() == null
            delawareLogs[0].action() == RegionAuditAction.BOUNDARY_INGEST
            delawareMeta.outcome == "UPDATED"
        }
    }

    def "should paginate counties when exceededTransferLimit is true"() {
        given: "a state region for Montana and two pages of county results"
        trackGeoids("30", "30001", "30021")
        String statePayload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "30", "NAME": "Montana", "STATE": "30" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-116.0, 44.5], [-104.0, 44.55], [-104.05, 48.95], [-110.0, 49.0], [-115.95, 48.8], [-116.0, 44.5]]]
                }
            }]
        }'''
        String page1 = '''{
            "type": "FeatureCollection",
            "exceededTransferLimit": true,
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "30001", "NAME": "Beaverhead County", "STATE": "30" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-113.0, 45.0], [-112.0, 45.0], [-112.0, 46.0], [-113.0, 46.0], [-113.0, 45.0]]]
                }
            }]
        }'''
        String page2 = '''{
            "type": "FeatureCollection",
            "exceededTransferLimit": false,
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "30021", "NAME": "Dawson County", "STATE": "30" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-112.0, 45.0], [-111.0, 45.0], [-111.0, 45.8], [-112.0, 45.8], [-112.0, 45.0]]]
                }
            }]
        }'''
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            String uri = req.uri().toString()
            String body
            if (uri.contains("/80/query")) {
                body = statePayload
            } else if (uri.contains("resultOffset=0")) {
                body = page1
            } else {
                body = page2
            }
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)
        syncService.syncStates(null)

        when: "syncStateCounties runs for MT"
        UsSyncResult result = syncService.syncStateCounties("MT", null)

        then: "both pages are ingested under Montana"
        verifyAll(result) {
            stateCode() == "MT"
            level() == 2
            created() == 2
            updated() == 0
            failed() == 0
        }
        UUID mtId = queryUuid("SELECT id FROM administrative_regions WHERE geoid = '30'")
        verifyAll {
            queryUuid("SELECT parent_region_id FROM administrative_regions WHERE geoid = '30001'") == mtId
            queryUuid("SELECT parent_region_id FROM administrative_regions WHERE geoid = '30021'") == mtId
        }
    }

    private UsBoundarySyncService setupMontanaWithCounties(String placesPayload) {
        trackGeoids("30", "30011", "30012")
        String statePayload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "30", "NAME": "Montana", "STATE": "30" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-116.0, 44.5], [-104.0, 44.55], [-104.05, 48.95], [-110.0, 49.0], [-115.95, 48.8], [-116.0, 44.5]]]
                }
            }]
        }'''
        String countiesPayload = '''{
            "type": "FeatureCollection",
            "features": [
                {
                    "type": "Feature",
                    "properties": { "GEOID": "30011", "NAME": "West County", "STATE": "30" },
                    "geometry": {
                        "type": "Polygon",
                        "coordinates": [[[-112.0, 45.0], [-111.0, 45.0], [-111.0, 46.0], [-112.0, 46.0], [-112.0, 45.0]]]
                    }
                },
                {
                    "type": "Feature",
                    "properties": { "GEOID": "30012", "NAME": "East County", "STATE": "30" },
                    "geometry": {
                        "type": "Polygon",
                        "coordinates": [[[-111.0, 45.0], [-110.0, 45.0], [-110.0, 46.0], [-111.0, 46.0], [-111.0, 45.0]]]
                    }
                }
            ]
        }'''
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            String uri = req.uri().toString()
            String body
            if (uri.contains("/80/query")) {
                body = statePayload
            } else if (uri.contains("/82/query")) {
                body = countiesPayload
            } else {
                body = placesPayload
            }
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)
        syncService.syncStates(null)
        syncService.syncStateCounties("MT", null)
        return syncService
    }

    def "assigns a city spanning two counties to the county with the larger overlap"() {
        given: "a state, two counties, and a city overlapping mostly East County"
        trackGeoids("3090001")
        String placesPayload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "3090001", "NAME": "Split City", "STATE": "30" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-111.1, 45.2], [-110.2, 45.2], [-110.2, 45.8], [-111.1, 45.8], [-111.1, 45.2]]]
                }
            }]
        }'''
        UsBoundarySyncService syncService = setupMontanaWithCounties(placesPayload)

        when: "syncStatePlaces runs for MT"
        UsSyncResult result = syncService.syncStatePlaces("MT", false, null)

        then: "Split City picks East County and records area sizes"
        verifyAll(result) {
            stateCode() == "MT"
            level() == 3
            created() == 1
            failed() == 0
        }
        UUID eastCountyId = queryUuid("SELECT id FROM administrative_regions WHERE geoid = '30012'")
        verifyAll {
            queryUuid("SELECT parent_region_id FROM administrative_regions WHERE geoid = '3090001'") == eastCountyId
            queryDouble("SELECT area_sq_m FROM administrative_regions WHERE geoid = '30012'") > 1_000_000.0d
            queryDouble("SELECT area_sq_m FROM administrative_regions WHERE geoid = '3090001'") > 1_000_000.0d
        }
    }

    def "assigns an independent city with no county overlap directly to the state"() {
        given: "a state, two counties, and a city outside both counties"
        trackGeoids("3090002")
        String placesPayload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "3090002", "NAME": "Independent City", "STATE": "30" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-114.5, 47.2], [-114.2, 47.2], [-114.2, 47.5], [-114.5, 47.5], [-114.5, 47.2]]]
                }
            }]
        }'''
        UsBoundarySyncService syncService = setupMontanaWithCounties(placesPayload)

        when: "syncStatePlaces runs for MT"
        UsSyncResult result = syncService.syncStatePlaces("MT", false, null)

        then: "Independent City falls back to Montana as parent"
        verifyAll(result) {
            stateCode() == "MT"
            level() == 3
            created() == 1
            failed() == 0
        }
        UUID mtId = queryUuid("SELECT id FROM administrative_regions WHERE geoid = '30'")
        verifyAll {
            queryUuid("SELECT parent_region_id FROM administrative_regions WHERE geoid = '3090002'") == mtId
            queryDouble("SELECT area_sq_m FROM administrative_regions WHERE geoid = '3090002'") > 1_000_000.0d
        }
    }

    def "should automatically query layer 30 CDPs for Hawaii"() {
        given: "Hawaii state and CDP payload on layer 30"
        trackGeoids("15", "1571550")
        String statePayload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "15", "NAME": "Hawaii", "STATE": "15" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-158.3, 21.2], [-157.6, 21.2], [-157.6, 21.7], [-158.3, 21.7], [-158.3, 21.2]]]
                }
            }]
        }'''
        String emptyPlaces = '{"type": "FeatureCollection", "features": []}'
        String cdpPayload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "1571550", "NAME": "Urban Honolulu", "STATE": "15" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-157.9, 21.28], [-157.8, 21.28], [-157.8, 21.35], [-157.9, 21.35], [-157.9, 21.28]]]
                }
            }]
        }'''
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            String uri = req.uri().toString()
            String body
            if (uri.contains("/80/query")) {
                body = statePayload
            } else if (uri.contains("/30/query")) {
                body = cdpPayload
            } else {
                body = emptyPlaces
            }
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)
        syncService.syncStates(null)

        when: "syncStatePlaces is called for HI with includeCdps = false"
        UsSyncResult result = syncService.syncStatePlaces("HI", false, null)

        then: "layer 30 CDP is still synced for Hawaii"
        verifyAll(result) {
            stateCode() == "HI"
            level() == 3
            created() == 1
            failed() == 0
        }
        queryString("SELECT time_zone FROM administrative_regions WHERE geoid = '1571550'") == "Pacific/Honolulu"
    }

    def "should reject unknown state code"() {
        given:
        UsBoundarySyncService syncService = buildSyncService(new StubHttpClient())

        when:
        syncService.syncStateCounties("ZZ", null)

        then:
        def ex = thrown(HttpStatusException)
        ex.status == HttpStatus.BAD_REQUEST
    }

    @Unroll
    def "should resolve timezone #expectedTz for (#lon, #lat)"() {
        given:
        def point = geometryFactory.createPoint(new Coordinate(lon, lat))

        when:
        Optional<String> tz = locationRepository.findTimezoneByPoint(point)

        then:
        verifyAll(tz) {
            isPresent()
            get() == expectedTz
        }

        where:
        lon      | lat    | expectedTz
        -112.074 | 33.448 | "America/Phoenix"
        -179.0   | 52.0   | "America/Adak"
        179.0    | 52.0   | "America/Adak"
        -157.858 | 21.307 | "Pacific/Honolulu"
        -104.990 | 39.739 | "America/Denver"
    }

    def "should exclude city that only touches neighboring county border in getCities"() {
        given: "Montana, two adjacent counties, and a city inside East County sharing the border edge with West County"
        trackGeoids("30", "30011", "30012", "3090003")
        String statePayload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "30", "NAME": "Montana", "STATE": "30" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-116.0, 44.5], [-104.0, 44.55], [-104.05, 48.95], [-110.0, 49.0], [-115.95, 48.8], [-116.0, 44.5]]]
                }
            }]
        }'''
        String countiesPayload = '''{
            "type": "FeatureCollection",
            "features": [
                {
                    "type": "Feature",
                    "properties": { "GEOID": "30011", "NAME": "West County", "STATE": "30" },
                    "geometry": {
                        "type": "Polygon",
                        "coordinates": [[[-112.0, 45.0], [-111.0, 45.0], [-111.0, 46.0], [-112.0, 46.0], [-112.0, 45.0]]]
                    }
                },
                {
                    "type": "Feature",
                    "properties": { "GEOID": "30012", "NAME": "East County", "STATE": "30" },
                    "geometry": {
                        "type": "Polygon",
                        "coordinates": [[[-111.0, 45.0], [-110.0, 45.0], [-110.0, 46.0], [-111.0, 46.0], [-111.0, 45.0]]]
                    }
                }
            ]
        }'''
        String placesPayload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "3090003", "NAME": "Border City", "STATE": "30" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-111.0, 45.2], [-110.5, 45.2], [-110.5, 45.8], [-111.0, 45.8], [-111.0, 45.2]]]
                }
            }]
        }'''
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            String uri = req.uri().toString()
            String body
            if (uri.contains("/80/query")) {
                body = statePayload
            } else if (uri.contains("/82/query")) {
                body = countiesPayload
            } else {
                body = placesPayload
            }
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)
        syncService.syncStates(null)
        syncService.syncStateCounties("MT", null)
        syncService.syncStatePlaces("MT", false, null)

        when: "querying cities for each county"
        Page<RegionSummary> eastCities = administrativeRegionService.getCities("MT", "East County", Pageable.from(0, 20))
        Page<RegionSummary> westCities = administrativeRegionService.getCities("MT", "West County", Pageable.from(0, 20))

        then: "Border City is returned for East County but excluded from neighboring West County"
        verifyAll {
            eastCities.content*.name() == ["Border City"]
            westCities.content.isEmpty()
        }
    }

    def "should fall back to state when independent city touches county border without interior overlap"() {
        given: "Montana, West County, and an independent city sharing only West County's eastern border"
        trackGeoids("30", "30011", "3090004")
        String statePayload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "30", "NAME": "Montana", "STATE": "30" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-116.0, 44.5], [-104.0, 44.55], [-104.05, 48.95], [-110.0, 49.0], [-115.95, 48.8], [-116.0, 44.5]]]
                }
            }]
        }'''
        String countiesPayload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "30011", "NAME": "West County", "STATE": "30" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-112.0, 45.0], [-111.0, 45.0], [-111.0, 46.0], [-112.0, 46.0], [-112.0, 45.0]]]
                }
            }]
        }'''
        String placesPayload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "3090004", "NAME": "Touching Independent City", "STATE": "30" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-111.0, 45.2], [-110.7, 45.2], [-110.7, 45.8], [-111.0, 45.8], [-111.0, 45.2]]]
                }
            }]
        }'''
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            String uri = req.uri().toString()
            String body
            if (uri.contains("/80/query")) {
                body = statePayload
            } else if (uri.contains("/82/query")) {
                body = countiesPayload
            } else {
                body = placesPayload
            }
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)
        syncService.syncStates(null)
        syncService.syncStateCounties("MT", null)

        when: "syncStatePlaces runs for MT"
        UsSyncResult result = syncService.syncStatePlaces("MT", false, null)

        then: "Touching Independent City falls back to Montana and stores area in square meters"
        UUID mtId = queryUuid("SELECT id FROM administrative_regions WHERE geoid = '30'")
        verifyAll {
            result.created() == 1
            result.failed() == 0
            queryUuid("SELECT parent_region_id FROM administrative_regions WHERE geoid = '3090004'") == mtId
            queryDouble("SELECT area_sq_m FROM administrative_regions WHERE geoid = '3090004'") > 1_000_000.0d
        }
    }

    def "updates a state using its state code when GEOID is missing and more-pages flag is false"() {
        given: "a seeded unseeded state and a payload with STATE code fallback and nested transfer limit set to false"
        seedStateRegion(
                "44",
                "RI",
                "Rhode Island",
                "POLYGON((-71.8 41.3, -71.2 41.35, -71.15 41.7, -71.45 42.02, -71.82 41.95, -71.8 41.3))"
        )
        String payload = '''{
            "type": "FeatureCollection",
            "properties": { "exceededTransferLimit": false },
            "features": [{
                "type": "Feature",
                "properties": { "STATE": "44", "NAME": "Rhode Island" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[
                        [-71.8, 41.3], [-71.2, 41.35], [-71.15, 41.7], [-71.45, 42.02], [-71.82, 41.95], [-71.8, 41.3]
                    ]]
                }
            }]
        }'''
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(payload.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)

        when: "syncStates runs"
        UsSyncResult result = syncService.syncStates(null)

        then: "Rhode Island updates via STATE fallback"
        verifyAll(result) {
            stateCode() == "US"
            level() == 1
            updated() == 1
            skipped() == 0
            failed() == 0
        }
    }

    def "skips an unknown state code during national state sync"() {
        given: "a state payload with an unknown state code"
        String payload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "99", "NAME": "Unknown Territory" },
                "geometry": null
            }]
        }'''
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(payload.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)

        when: "syncStates runs"
        UsSyncResult result = syncService.syncStates(null)

        then: "the unknown code is skipped"
        verifyAll(result) {
            stateCode() == "US"
            level() == 1
            updated() == 0
            skipped() == 1
            failed() == 0
        }
    }

    def "records a failure when a known state has no boundary shape during national state sync"() {
        given: "a state payload for Hawaii with null geometry"
        String payload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "15", "NAME": "Hawaii" },
                "geometry": null
            }]
        }'''
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(payload.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)

        when: "syncStates runs"
        UsSyncResult result = syncService.syncStates(null)

        then: "the Hawaii failure is recorded"
        verifyAll(result) {
            stateCode() == "US"
            level() == 1
            updated() == 0
            skipped() == 0
            failed() == 1
            errors().size() == 1
            errors()[0].startsWith("HI:")
        }
    }

    private static final String MONTANA_STATE_PAYLOAD = '''{
        "type": "FeatureCollection",
        "features": [{
            "type": "Feature",
            "properties": { "GEOID": "30", "NAME": "Montana", "STATE": "30" },
            "geometry": {
                "type": "Polygon",
                "coordinates": [[[-116.0, 44.5], [-104.0, 44.55], [-104.05, 48.95], [-110.0, 49.0], [-115.95, 48.8], [-116.0, 44.5]]]
            }
        }]
    }'''

    private UsBoundarySyncService buildTrailingSlashSyncService(StubHttpClient stubClient) {
        return buildSyncService(
                stubClient,
                5_000L,
                "https://tigerweb.geo.census.gov/arcgis/rest/services/TIGERweb/tigerWMS_Current/MapServer/"
        )
    }

    def "should skip malformed county features and record geometry errors in syncStateCounties"() {
        given: "Montana state and county payloads with missing fields and null geometry"
        trackGeoids("30")
        String countiesPayload = '''{
            "type": "FeatureCollection",
            "features": [
                {
                    "type": "Feature",
                    "properties": { "GEOID": "30099" },
                    "geometry": null
                },
                {
                    "type": "Feature",
                    "properties": { "NAME": "Missing Geoid County" },
                    "geometry": null
                },
                {
                    "type": "Feature",
                    "properties": { "GEOID": "30098", "NAME": "Broken County" },
                    "geometry": null
                }
            ]
        }'''
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            String uri = req.uri().toString()
            String body = uri.contains("/80/query") ? MONTANA_STATE_PAYLOAD : countiesPayload
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)
        syncService.syncStates(null)

        when: "syncStateCounties runs for MT"
        UsSyncResult countyResult = syncService.syncStateCounties("MT", null)

        then: "incomplete county features are skipped and geometry errors are recorded"
        verifyAll(countyResult) {
            created() == 0
            skipped() == 2
            failed() == 1
            errors().size() == 1
            errors()[0].startsWith("30098:")
        }
    }

    def "should skip malformed place features and record geometry errors in syncStatePlaces"() {
        given: "Montana state and place payloads with malformed properties and null geometry"
        trackGeoids("30")
        String placesPayload = '''{
            "type": "FeatureCollection",
            "features": [
                {
                    "type": "Feature",
                    "geometry": null
                },
                {
                    "type": "Feature",
                    "properties": { "GEOID": 12345, "NAME": "Numeric Geoid" },
                    "geometry": null
                },
                {
                    "type": "Feature",
                    "properties": { "GEOID": "3099998" },
                    "geometry": null
                },
                {
                    "type": "Feature",
                    "properties": { "GEOID": "3099999", "NAME": "Broken Place" },
                    "geometry": null
                }
            ]
        }'''
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            String uri = req.uri().toString()
            String body = uri.contains("/80/query") ? MONTANA_STATE_PAYLOAD : placesPayload
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)
        syncService.syncStates(null)

        when: "syncStatePlaces runs with includeCdps set to false"
        UsSyncResult placeResult = syncService.syncStatePlaces("MT", false, null)

        then: "malformed places are skipped and geometry errors are recorded"
        verifyAll(placeResult) {
            created() == 0
            skipped() == 3
            failed() == 1
            errors().size() == 1
            errors()[0].startsWith("3099999:")
        }
    }

    def "should sync layer 30 CDPs when includeCdps is true"() {
        given: "Montana state, empty place, and layer 30 CDP payloads"
        trackGeoids("30", "3090010")
        String emptyPlacesPayload = '{"type": "FeatureCollection", "features": []}'
        String cdpPayload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "3090010", "NAME": "Test Montana CDP", "STATE": "30" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-112.5, 46.2], [-112.3, 46.2], [-112.3, 46.4], [-112.5, 46.4], [-112.5, 46.2]]]
                }
            }]
        }'''
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            String uri = req.uri().toString()
            String body
            if (uri.contains("/80/query")) {
                body = MONTANA_STATE_PAYLOAD
            } else if (uri.contains("/30/query")) {
                body = cdpPayload
            } else {
                body = emptyPlacesPayload
            }
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)
        syncService.syncStates(null)

        when: "syncStatePlaces runs with includeCdps set to true"
        UsSyncResult placeResult = syncService.syncStatePlaces("MT", true, null)

        then: "the layer 30 CDP is created without errors and records a system audit log"
        UUID mtId = queryUuid("SELECT id FROM administrative_regions WHERE geoid = '30'")
        List<AdministrativeRegionAuditLog> auditLogs = auditLogRepository.findByRegionId(
                mtId,
                CursoredPageable.from(10, Sort.of(Sort.Order.desc("createdAt")))
        ).content
        AdministrativeRegionAuditLog placeAudit = auditLogs.find {
            Map meta = objectMapper.readValue(it.metadata(), Map)
            meta.level == 3
        }
        verifyAll(placeResult) {
            created() == 1
            skipped() == 0
            failed() == 0
            errors().isEmpty()
        }
        verifyAll {
            placeAudit != null
            placeAudit.actor() == null
            placeAudit.action() == RegionAuditAction.BOUNDARY_INGEST
        }
    }

    def "should throw 404 when state region is not synced before county sync"() {
        given:
        UsBoundarySyncService syncService = buildSyncService(new StubHttpClient())

        when:
        syncService.syncStateCounties("AK", null)

        then:
        def ex = thrown(HttpStatusException)
        ex.status == HttpStatus.NOT_FOUND
    }

    def "removes duplicate slashes when the boundary server URL ends with a slash"() {
        given: "a seeded unseeded state and a sync service configured with a trailing slash baseUrl"
        seedStateRegion(
                "50",
                "VT",
                "Vermont",
                "POLYGON((-73.3 42.7, -72.5 42.75, -72.05 44.3, -72.3 45.0, -73.25 44.95, -73.3 42.7))"
        )
        String page1 = '''{
            "type": "FeatureCollection",
            "exceededTransferLimit": false,
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "50", "STATE": "50", "NAME": "Vermont" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-73.3, 42.7], [-72.5, 42.75], [-72.05, 44.3], [-72.3, 45.0], [-73.25, 44.95], [-73.3, 42.7]]]
                }
            }]
        }'''
        List<String> requestedUris = []
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            requestedUris << req.uri().toString()
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(page1.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildTrailingSlashSyncService(stubClient)

        when: "syncStates runs"
        UsSyncResult result = syncService.syncStates(null)

        then: "URL paths have no double slash and Vermont is updated"
        verifyAll {
            result.stateCode() == "US"
            result.level() == 1
            result.updated() == 1
            result.skipped() == 0
            result.failed() == 0
            requestedUris.every { !it.contains("MapServer//80") }
        }
    }

    def "stops paging when a boundary response has no features even if more pages are flagged"() {
        given: "a seeded unseeded state and two pages where the second page has no features despite exceededTransferLimit being true"
        seedStateRegion(
                "23",
                "ME",
                "Maine",
                "POLYGON((-70.9 43.1, -69.5 43.8, -67.1 45.1, -68.2 47.3, -70.3 46.2, -70.9 43.1))"
        )
        String page1 = '''{
            "type": "FeatureCollection",
            "exceededTransferLimit": true,
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "23", "STATE": "23", "NAME": "Maine" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-70.9, 43.1], [-69.5, 43.8], [-67.1, 45.1], [-68.2, 47.3], [-70.3, 46.2], [-70.9, 43.1]]]
                }
            }]
        }'''
        String page2 = '''{
            "type": "FeatureCollection",
            "exceededTransferLimit": true,
            "features": []
        }'''
        List<String> requestedUris = []
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            String uri = req.uri().toString()
            requestedUris << uri
            String body = uri.contains("resultOffset=0") ? page1 : page2
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)

        when: "syncStates runs across both pages"
        UsSyncResult result = syncService.syncStates(null)

        then: "pagination stops after the empty second page"
        verifyAll {
            result.stateCode() == "US"
            result.level() == 1
            result.updated() == 1
            result.skipped() == 0
            result.failed() == 0
            requestedUris.size() == 2
        }
    }

    def "paginates using nested exceededTransferLimit when top-level flag is not boolean"() {
        given: "a seeded unseeded state and two pages with a non-boolean top-level exceededTransferLimit and a nested properties flag"
        seedStateRegion(
                "33",
                "NH",
                "New Hampshire",
                "POLYGON((-72.5 42.7, -71.1 42.75, -70.8 43.4, -71.2 45.2, -72.1 44.8, -72.5 42.7))"
        )
        String page1 = '''{
            "type": "FeatureCollection",
            "exceededTransferLimit": "not-a-boolean",
            "properties": { "exceededTransferLimit": true },
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "33", "STATE": "33", "NAME": "New Hampshire" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-72.5, 42.7], [-71.1, 42.75], [-70.8, 43.4], [-71.2, 45.2], [-72.1, 44.8], [-72.5, 42.7]]]
                }
            }]
        }'''
        String page2 = '''{
            "type": "FeatureCollection",
            "properties": { "exceededTransferLimit": "not-a-boolean" },
            "features": []
        }'''
        List<String> requestedUris = []
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            String uri = req.uri().toString()
            requestedUris << uri
            String body = uri.contains("resultOffset=0") ? page1 : page2
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)

        when: "syncStates runs"
        UsSyncResult result = syncService.syncStates(null)

        then: "sync fetches the second page and stops when the nested flag is not boolean"
        verifyAll {
            result.stateCode() == "US"
            result.level() == 1
            result.updated() == 1
            result.skipped() == 0
            result.failed() == 0
            requestedUris.size() == 2
        }
    }

    def "skips features when properties is not an object"() {
        given: "a payload containing a feature with non-object properties"
        String payload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": "not-an-object",
                "geometry": null
            }]
        }'''
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(payload.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)

        when: "syncStates runs"
        UsSyncResult result = syncService.syncStates(null)

        then: "the invalid feature is skipped"
        verifyAll(result) {
            stateCode() == "US"
            level() == 1
            updated() == 0
            skipped() == 1
            failed() == 0
        }
    }

    def "falls back to state code when GEOID and NAME are blank"() {
        given: "a seeded unseeded state and a feature with blank GEOID and NAME but a valid STATE code"
        seedStateRegion(
                "09",
                "CT",
                "Connecticut",
                "POLYGON((-73.7 41.0, -72.3 41.15, -71.8 41.5, -72.0 42.02, -73.45 42.0, -73.7 41.0))"
        )
        String payload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "   ", "STATE": "09", "NAME": "   " },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-73.7, 41.0], [-72.3, 41.15], [-71.8, 41.5], [-72.0, 42.02], [-73.45, 42.0], [-73.7, 41.0]]]
                }
            }]
        }'''
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(payload.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)

        when: "syncStates runs"
        UsSyncResult result = syncService.syncStates(null)

        then: "Connecticut updates using the STATE fallback"
        verifyAll(result) {
            stateCode() == "US"
            level() == 1
            updated() == 1
            skipped() == 0
            failed() == 0
        }
    }

    def "should insert an audit log entry when syncStates runs with an actor user"() {
        given: "a state feature response for Hawaii and an actor user in the database"
        trackGeoids("15")
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(HAWAII_STATE_PAYLOAD.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)
        UUID actorId = UUID.randomUUID()
        trackActorId(actorId)
        executeSql("INSERT INTO users (id, email, role) VALUES (?, ?, 'GLOBAL_ADMIN')", actorId, "sync-actor-${actorId}@example.com".toString())

        when: "syncStates runs with the actor user ID"
        UsSyncResult result = syncService.syncStates(actorId)

        then: "the sync completes and records an audit log under Hawaii's real region ID"
        UUID hawaiiId = queryUuid("SELECT id FROM administrative_regions WHERE geoid = '15'")
        List<AdministrativeRegionAuditLog> logs = auditLogRepository.findByRegionId(
                hawaiiId,
                CursoredPageable.from(10, Sort.of(Sort.Order.desc("createdAt")))
        ).content
        Map meta = logs.isEmpty() ? [:] : objectMapper.readValue(logs[0].metadata(), Map)
        verifyAll {
            result.stateCode() == "US"
            result.created() == 1
            logs.size() == 1
            logs[0].regionId() == hawaiiId
            logs[0].actor()?.id() == actorId
            logs[0].action() == RegionAuditAction.BOUNDARY_INGEST
            meta.scope == "US_STATES"
            meta.syncRunId != null
            meta.stateCode == "HI"
            meta.geoid == "15"
            meta.level == 1
            meta.outcome == "CREATED"
        }
    }

    @Unroll
    def "records queryable #actorMode audit log for #syncType sync"() {
        given: "a #syncType payload and an optional actor user"
        UUID actorId = null
        if (actorMode == "admin") {
            actorId = UUID.randomUUID()
            trackActorId(actorId)
            executeSql("INSERT INTO users (id, email, role) VALUES (?, ?, 'GLOBAL_ADMIN')", actorId, "matrix-actor-${actorId}@example.com".toString())
        }
        String countyPayload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "30001", "NAME": "Beaverhead County", "STATE": "30" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-113.0, 45.0], [-112.0, 45.0], [-112.0, 46.0], [-113.0, 46.0], [-113.0, 45.0]]]
                }
            }]
        }'''
        String placePayload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "3090011", "NAME": "Helena Test City", "STATE": "30" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-112.1, 46.5], [-111.9, 46.5], [-111.9, 46.7], [-112.1, 46.7], [-112.1, 46.5]]]
                }
            }]
        }'''
        if (syncType == "states") {
            trackGeoids("15")
        } else {
            seedStateRegion("30", "MT", "Montana", "POLYGON((-116.0 44.5, -104.0 44.55, -104.05 48.95, -110.0 49.0, -115.95 48.8, -116.0 44.5))")
            trackGeoids(syncType == "counties" ? "30001" : "3090011")
        }
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            String body = switch (syncType) {
                case "states" -> HAWAII_STATE_PAYLOAD
                case "counties" -> countyPayload
                default -> placePayload
            }
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)

        when: "running #syncType sync as #actorMode"
        UsSyncResult result = switch (syncType) {
            case "states" -> syncService.syncStates(actorId)
            case "counties" -> syncService.syncStateCounties("MT", actorId)
            default -> syncService.syncStatePlaces("MT", false, actorId)
        }

        then: "an audit log is persisted under the real state region ID and queryable via repository"
        UUID regionId = queryUuid(
                "SELECT id FROM administrative_regions WHERE geoid = ?",
                syncType == "states" ? "15" : "30"
        )
        List<AdministrativeRegionAuditLog> byRegion = auditLogRepository.findByRegionId(
                regionId,
                CursoredPageable.from(10, Sort.of(Sort.Order.desc("createdAt")))
        ).content
        List<AdministrativeRegionAuditLog> allLogs = auditLogRepository.findAll(
                CursoredPageable.from(50, Sort.of(Sort.Order.desc("createdAt")))
        ).content
        AdministrativeRegionAuditLog row = byRegion.first()
        Map meta = objectMapper.readValue(row.metadata(), Map)
        int expectedLevel = switch (syncType) {
            case "states" -> 1
            case "counties" -> 2
            default -> 3
        }
        verifyAll {
            result.created() == 1
            byRegion.size() == 1
            allLogs.any { it.id() == row.id() }
            row.action() == RegionAuditAction.BOUNDARY_INGEST
            actorMode == "system" ? row.actor() == null : row.actor()?.id() == actorId
            meta.stateCode == (syncType == "states" ? "HI" : "MT")
            meta.level == expectedLevel
        }

        where:
        [actorMode, syncType] << [["system", "admin"], ["states", "counties", "places"]].combinations()
    }

    def "gives all states in one state sync the same sync run ID and uses a new ID on the next run"() {
        given: "a state sync payload with Delaware and Hawaii"
        trackGeoids("10", "15")
        String twoStatesPayload = featureCollection(DELAWARE_STATE_FEATURE, HAWAII_STATE_FEATURE)
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(twoStatesPayload.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)

        when: "running syncStates twice without an actor"
        syncService.syncStates(null)
        syncService.syncStates(null)

        then: "run 1 states share one syncRunId and run 2 records UPDATED with a new syncRunId"
        UUID deId = queryUuid("SELECT id FROM administrative_regions WHERE geoid = '10'")
        UUID hiId = queryUuid("SELECT id FROM administrative_regions WHERE geoid = '15'")
        List<Map> deMetas = auditLogRepository.findByRegionId(deId, CursoredPageable.from(10, Sort.of(Sort.Order.asc("createdAt")))).content
                .collect { objectMapper.readValue(it.metadata(), Map) }
        List<Map> hiMetas = auditLogRepository.findByRegionId(hiId, CursoredPageable.from(10, Sort.of(Sort.Order.asc("createdAt")))).content
                .collect { objectMapper.readValue(it.metadata(), Map) }
        verifyAll {
            deMetas.size() == 2
            hiMetas.size() == 2
            deMetas[0].syncRunId == hiMetas[0].syncRunId
            deMetas[1].syncRunId == hiMetas[1].syncRunId
            deMetas[0].syncRunId != deMetas[1].syncRunId
            deMetas[0].outcome == "CREATED"
            deMetas[1].outcome == "UPDATED"
            hiMetas[0].outcome == "CREATED"
            hiMetas[1].outcome == "UPDATED"
        }
    }

    def "writes no audit logs when state sync receives zero features even with an unknown actor ID"() {
        given: "an empty FeatureCollection response and a non-existent actor UUID"
        String emptyFeaturesPayload = '{"type": "FeatureCollection", "features": []}'
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(emptyFeaturesPayload.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)
        UUID unknownActorId = UUID.randomUUID()
        long totalBefore = queryDouble("SELECT COUNT(*) FROM administrative_region_audit_logs").longValue()

        when: "syncStates runs with zero features"
        UsSyncResult result = syncService.syncStates(unknownActorId)

        then: "no audit logs are written and the sync succeeds"
        verifyAll {
            result.created() == 0
            result.updated() == 0
            queryDouble("SELECT COUNT(*) FROM administrative_region_audit_logs").longValue() == totalBefore
        }
    }

    def "writes an audit log only for valid states when another state in the same run is skipped"() {
        given: "one valid state feature and one unknown state feature"
        trackGeoids("15")
        String mixedPayload = featureCollection(
                HAWAII_STATE_FEATURE,
                '''{
                    "type": "Feature",
                    "properties": { "GEOID": "99", "NAME": "Unknown Territory" },
                    "geometry": null
                }'''
        )
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(mixedPayload.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)
        long totalBefore = queryDouble("SELECT COUNT(*) FROM administrative_region_audit_logs").longValue()

        when: "syncStates runs"
        UsSyncResult result = syncService.syncStates(null)

        then: "only the valid state gets an audit log row"
        UUID hiId = queryUuid("SELECT id FROM administrative_regions WHERE geoid = '15'")
        List<AdministrativeRegionAuditLog> hiLogs = auditLogRepository.findByRegionId(
                hiId,
                CursoredPageable.from(10, Sort.of(Sort.Order.asc("createdAt")))
        ).content
        verifyAll {
            result.created() == 1
            result.skipped() == 1
            hiLogs.size() == 1
            queryDouble("SELECT COUNT(*) FROM administrative_region_audit_logs").longValue() == totalBefore + 1L
        }
    }

    @Unroll
    def "writes one audit log per state even when the same state appears twice (#scenario)"() {
        given: "a payload containing Hawaii twice"
        if (seedFirst) {
            seedStateRegion("15", "HI", "Hawaii Seed", "POLYGON((-158.3 21.2, -157.6 21.22, -157.65 21.7, -158.1 21.74, -158.32 21.5, -158.3 21.2))")
        } else {
            trackGeoids("15")
        }
        String duplicatePayload = featureCollection(HAWAII_STATE_FEATURE, HAWAII_STATE_FEATURE)
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(duplicatePayload.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)

        when: "syncStates runs"
        syncService.syncStates(null)

        then: "only one audit log is written with outcome #expectedOutcome"
        UUID hiId = queryUuid("SELECT id FROM administrative_regions WHERE geoid = '15'")
        List<AdministrativeRegionAuditLog> hiLogs = auditLogRepository.findByRegionId(
                hiId,
                CursoredPageable.from(10, Sort.of(Sort.Order.asc("createdAt")))
        ).content
        Map meta = objectMapper.readValue(hiLogs[0].metadata(), Map)
        verifyAll {
            hiLogs.size() == 1
            meta.outcome == expectedOutcome
            queryString("SELECT name FROM administrative_regions WHERE geoid = '15'") == expectedName
        }

        where:
        scenario                     | seedFirst | expectedOutcome | expectedName
        "inserted then updated"      | false     | "CREATED"       | "Hawaii"
        "updated then updated"       | true      | "UPDATED"       | "Hawaii Seed"
    }

    @Unroll
    def "returns 500 when #syncType runs with an unknown actor user ID"() {
        given: "a non-empty sync target and an unknown actor UUID"
        String emptyCollection = '{"type": "FeatureCollection", "features": []}'
        if (syncType == "states") {
            trackGeoids("15")
        } else {
            seedStateRegion("30", "MT", "Montana", "POLYGON((-116.0 44.5, -104.0 44.55, -104.05 48.95, -110.0 49.0, -115.95 48.8, -116.0 44.5))")
        }
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            String body = syncType == "states" ? HAWAII_STATE_PAYLOAD : emptyCollection
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)

        when: "running #syncType sync with an unknown actor user ID"
        switch (syncType) {
            case "states" -> syncService.syncStates(UUID.randomUUID())
            case "counties" -> syncService.syncStateCounties("MT", UUID.randomUUID())
            default -> syncService.syncStatePlaces("MT", false, UUID.randomUUID())
        }

        then: "foreign key failure on users(id) returns 500 Internal Server Error"
        def ex = thrown(HttpStatusException)
        ex.status == HttpStatus.INTERNAL_SERVER_ERROR

        where:
        syncType << ["states", "counties", "places"]
    }

    def "should return 500 when syncStateCounties encounters a SQLException during state lookup"() {
        given: "a JDBC connection that throws SQLException on prepareStatement"
        StubHttpClient fastClient = new StubHttpClient(sendHandler: { req, handler ->
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream('{"type": "FeatureCollection", "features": []}'.getBytes(StandardCharsets.UTF_8)))
        })
        Connection errConn = Mock(Connection) {
            prepareStatement(_) >> { throw new SQLException("State lookup failed") }
        }
        JdbcOperations errJdbc = Mock(JdbcOperations) {
            execute(_) >> { args -> args[0].call(errConn) }
        }
        UsBoundarySyncService errSyncService = new UsBoundarySyncService(
                new BoundaryIngestionService(errJdbc, objectMapper, fastClient, "tigerweb.geo.census.gov", "/arcgis/rest/services/TIGERweb/"),
                errJdbc,
                objectMapper
        )

        when: "syncStateCounties runs"
        errSyncService.syncStateCounties("CO", null)

        then: "500 Internal Server Error is thrown"
        HttpStatusException sqlEx = thrown()
        verifyAll(sqlEx) {
            status == HttpStatus.INTERNAL_SERVER_ERROR
            message.contains("Failed looking up state region")
        }
    }

    def "should fall back to empty JSON metadata when ObjectMapper throws IOException during audit logging"() {
        given: "a real state feature and an ObjectMapper that fails to serialize the audit metadata map"
        StubHttpClient fastClient = new StubHttpClient(sendHandler: { req, handler ->
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(HAWAII_STATE_PAYLOAD.getBytes(StandardCharsets.UTF_8)))
        })
        ResultSet upsertRs = Mock(ResultSet) {
            next() >> true
            getObject("id", UUID.class) >> UUID.randomUUID()
            getBoolean("inserted") >> true
        }
        PreparedStatement upsertStmt = Mock(PreparedStatement) {
            executeQuery() >> upsertRs
        }
        PreparedStatement auditStmt = Mock(PreparedStatement)
        ObjectMapper failingMapper = Mock(ObjectMapper) {
            readValue(_ as byte[], _ as Class) >> { byte[] bytes, Class<?> type -> objectMapper.readValue(bytes, type) }
            writeValueAsString(_ as Map) >> { throw new IOException("Audit JSON failed") }
            writeValueAsString(_) >> { args -> objectMapper.writeValueAsString(args[0]) }
        }
        Connection okConn = Mock(Connection) {
            prepareStatement({ String sql -> sql.contains("administrative_regions") }) >> upsertStmt
            prepareStatement({ String sql -> sql.contains("administrative_region_audit_logs") }) >> auditStmt
        }
        JdbcOperations okJdbc = Mock(JdbcOperations) {
            execute(_) >> { args -> args[0].call(okConn) }
        }
        UsBoundarySyncService fallbackSyncService = new UsBoundarySyncService(
                new BoundaryIngestionService(okJdbc, failingMapper, fastClient, "tigerweb.geo.census.gov", "/arcgis/rest/services/TIGERweb/"),
                okJdbc,
                failingMapper
        )

        when: "syncStates runs with an actor user ID"
        UsSyncResult fallbackResult = fallbackSyncService.syncStates(UUID.randomUUID())

        then: "audit log falls back to {} and sync succeeds"
        1 * auditStmt.setString(3, "{}")
        1 * auditStmt.executeUpdate() >> 1
        fallbackResult.stateCode() == "US"
    }

    def "returns service unavailable when a waiting sync call is interrupted"() {
        given: "an active syncStates call holding the sync lock"
        String emptyFeaturesPayload = '{"type": "FeatureCollection", "features": []}'
        CountDownLatch startedLatch = new CountDownLatch(1)
        CountDownLatch releaseLatch = new CountDownLatch(1)
        StubHttpClient blockingClient = new StubHttpClient(sendHandler: { req, handler ->
            startedLatch.countDown()
            releaseLatch.await(30, TimeUnit.SECONDS)
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(emptyFeaturesPayload.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService contendedService = buildSyncService(blockingClient)
        def executor = Executors.newVirtualThreadPerTaskExecutor()
        Future<UsSyncResult> holderFuture = null
        HttpStatusException interruptedEx = null

        when: "a second caller is interrupted while waiting for the lock"
        try {
            holderFuture = executor.submit({ -> contendedService.syncStates(null) })
            assert startedLatch.await(5, TimeUnit.SECONDS)

            Future<HttpStatusException> interruptedFuture = executor.submit({ ->
                Thread.currentThread().interrupt()
                try {
                    contendedService.syncStates(null)
                    return null
                } catch (HttpStatusException ex) {
                    return ex
                }
            })
            interruptedEx = interruptedFuture.get(5, TimeUnit.SECONDS)
        } finally {
            releaseLatch.countDown()
            try {
                holderFuture?.get(5, TimeUnit.SECONDS)
            } finally {
                executor.close()
            }
        }

        then: "interrupted caller receives 503 Service Unavailable"
        verifyAll {
            interruptedEx != null
            interruptedEx.status == HttpStatus.SERVICE_UNAVAILABLE
        }
    }

    def "returns too many requests when a sync call times out waiting for an active sync"() {
        given: "an active syncStates call holding the sync lock"
        String emptyFeaturesPayload = '{"type": "FeatureCollection", "features": []}'
        CountDownLatch startedLatch = new CountDownLatch(1)
        CountDownLatch releaseLatch = new CountDownLatch(1)
        StubHttpClient blockingClient = new StubHttpClient(sendHandler: { req, handler ->
            startedLatch.countDown()
            releaseLatch.await(30, TimeUnit.SECONDS)
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(emptyFeaturesPayload.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService contendedService = buildSyncService(blockingClient, 100L)
        def executor = Executors.newVirtualThreadPerTaskExecutor()
        Future<UsSyncResult> holderFuture = null
        HttpStatusException busyEx = null

        when: "another caller times out waiting for the lock"
        try {
            holderFuture = executor.submit({ -> contendedService.syncStates(null) })
            assert startedLatch.await(5, TimeUnit.SECONDS)

            try {
                contendedService.syncStates(null)
            } catch (HttpStatusException ex) {
                busyEx = ex
            }
        } finally {
            releaseLatch.countDown()
            try {
                holderFuture?.get(5, TimeUnit.SECONDS)
            } finally {
                executor.close()
            }
        }

        then: "timed-out caller receives 429 Too Many Requests"
        verifyAll {
            busyEx != null
            busyEx.status == HttpStatus.TOO_MANY_REQUESTS
        }
    }
}
