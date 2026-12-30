package lol.pbu.kaiju.region

import io.micronaut.data.jdbc.runtime.JdbcOperations
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.serde.ObjectMapper
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Specification
import spock.lang.Unroll

import java.nio.charset.StandardCharsets
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.util.Arrays
import java.util.UUID

@MicronautTest(transactional = false)
class BoundaryAndSyncEdgeCasesSpec extends Specification {

    private static final String HIGH_COUNTY_TARGET = "highCounty"
    private static final String VALID_QUERY_URL =
            "https://tigerweb.geo.census.gov/arcgis/rest/services/TIGERweb/query"

    @Inject
    JdbcOperations jdbcOperations

    @Inject
    ObjectMapper objectMapper

    private BoundaryIngestionService buildIngestionService(StubHttpClient stubClient, JdbcOperations jdbc = jdbcOperations) {
        return new BoundaryIngestionService(
                jdbc,
                objectMapper,
                stubClient,
                "tigerweb.geo.census.gov",
                "/arcgis/rest/services/TIGERweb/"
        )
    }

    private UsBoundarySyncService buildSyncService(StubHttpClient stubClient, JdbcOperations jdbc = jdbcOperations) {
        return new UsBoundarySyncService(buildIngestionService(stubClient, jdbc), jdbc, objectMapper)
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

    private Long queryLong(String sql, Object... params) {
        return jdbcOperations.execute { status ->
            Connection conn = status instanceof Connection ? (Connection) status : (Connection) status.getConnection()
            conn.prepareStatement(sql).withCloseable { stmt ->
                params.eachWithIndex { param, idx ->
                    stmt.setObject(idx + 1, param)
                }
                stmt.executeQuery().withCloseable { rs ->
                    return rs.next() ? rs.getLong(1) : null
                }
            }
        }
    }

    @Unroll
    def "rejects unsafe source URL before making any HTTP call: #reason"() {
        given: "an ingestion service wired to a stub HTTP client and mock database"
        StubHttpClient stubClient = new StubHttpClient()
        JdbcOperations mockJdbc = Mock(JdbcOperations)
        BoundaryIngestionService service = buildIngestionService(stubClient, mockJdbc)

        when: "ingestBoundary is called with a disallowed URL"
        service.ingestBoundary(UUID.randomUUID(), new IngestBoundaryRequest(badUrl, 0.001d))

        then: "it throws 400 Bad Request without calling HTTP or the database"
        def ex = thrown(HttpStatusException)
        verifyAll(ex) {
            status == HttpStatus.BAD_REQUEST
            message.contains(expectedFragment)
        }
        0 * mockJdbc._
        stubClient.recordedRequests.isEmpty()

        where:
        reason                | badUrl                                                                                               | expectedFragment
        "http scheme"         | "http://tigerweb.geo.census.gov/arcgis/rest/services/TIGERweb/query"                                 | "https scheme"
        "ftp scheme"          | "ftp://tigerweb.geo.census.gov/arcgis/rest/services/TIGERweb/query"                                  | "https scheme"
        "metadata IP SSRF"    | "https://169.254.169.254/arcgis/rest/services/TIGERweb/query"                                        | "Host must strictly be"
        "loopback IPv4 SSRF"  | "https://127.0.0.1/arcgis/rest/services/TIGERweb/query"                                              | "Host must strictly be"
        "loopback IPv6 SSRF"  | "https://[::1]/arcgis/rest/services/TIGERweb/query"                                                  | "Host must strictly be"
        "localhost SSRF"      | "https://localhost/arcgis/rest/services/TIGERweb/query"                                              | "Host must strictly be"
        "lookalike host SSRF" | "https://tigerweb.geo.census.gov.evil.example/arcgis/rest/services/TIGERweb/query"                   | "Host must strictly be"
        "userinfo user"       | "https://admin@tigerweb.geo.census.gov/arcgis/rest/services/TIGERweb/query"                          | "userinfo"
        "userinfo password"   | "https://user:secret@tigerweb.geo.census.gov/arcgis/rest/services/TIGERweb/query"                    | "userinfo"
        "userinfo host spoof" | "https://tigerweb.geo.census.gov@evil.example/arcgis/rest/services/TIGERweb/query"                   | "userinfo"
        "path traversal"      | "https://tigerweb.geo.census.gov/arcgis/rest/services/TIGERweb/../admin/query"                       | "traversal"
        "query traversal"     | "https://tigerweb.geo.census.gov/arcgis/rest/services/TIGERweb/query?where=../../etc/passwd"         | "traversal"
    }

    @Unroll
    def "rejects HTTP #statusCode from upstream without changing saved region"() {
        given: "a saved region in the database and a stub HTTP client returning an upstream error"
        UUID regionId = UUID.randomUUID()
        String initialWkt = "POLYGON((-105.1 39.7, -104.9 39.7, -104.9 39.8, -105.1 39.8, -105.1 39.7))"
        executeSql(
                "INSERT INTO administrative_regions (id, name, geom, area_sq_m) VALUES (?, 'Protected Region', ST_GeographyFromText(?), 12345.0)",
                regionId,
                initialWkt
        )
        String originalGeomText = queryString("SELECT ST_AsText(geom::geometry) FROM administrative_regions WHERE id = ?", regionId)

        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            new StubHttpResponse<InputStream>(statusCode, new ByteArrayInputStream("Upstream Error".getBytes(StandardCharsets.UTF_8)))
        })
        BoundaryIngestionService service = buildIngestionService(stubClient)

        when: "boundary ingestion hits the upstream 5xx error"
        service.ingestBoundary(regionId, new IngestBoundaryRequest(VALID_QUERY_URL, 0.001d))

        then: "it throws 502 Bad Gateway and leaves the stored region untouched"
        def ex = thrown(HttpStatusException)
        verifyAll(ex) {
            status == HttpStatus.BAD_GATEWAY
            message.contains("HTTP status ${statusCode}")
        }
        verifyAll {
            queryString("SELECT name FROM administrative_regions WHERE id = ?", regionId) == "Protected Region"
            queryString("SELECT ST_AsText(geom::geometry) FROM administrative_regions WHERE id = ?", regionId) == originalGeomText
            queryString("SELECT area_sq_m::text FROM administrative_regions WHERE id = ?", regionId).startsWith("12345")
        }

        cleanup:
        executeSql("DELETE FROM administrative_regions WHERE id = ?", regionId)

        where:
        statusCode << [500, 502, 503, 504]
    }

    def "rejects boundary payloads larger than 15 MB"() {
        given: "a stream that emits one byte more than MAX_PAYLOAD_BYTES"
        long remaining = BoundaryIngestionService.MAX_PAYLOAD_BYTES + 1L
        InputStream oversizedStream = new InputStream() {
            @Override
            int read() {
                if (remaining <= 0) {
                    return -1
                }
                remaining--
                return (byte) ' '
            }

            @Override
            int read(byte[] b, int off, int len) {
                if (remaining <= 0) {
                    return -1
                }
                int toCopy = (int) Math.min(len, remaining)
                Arrays.fill(b, off, off + toCopy, (byte) ' ')
                remaining -= toCopy
                return toCopy
            }
        }
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            new StubHttpResponse<InputStream>(200, oversizedStream)
        })
        JdbcOperations mockJdbc = Mock(JdbcOperations)
        BoundaryIngestionService service = buildIngestionService(stubClient, mockJdbc)

        when: "ingestBoundary downloads the oversized response"
        service.ingestBoundary(UUID.randomUUID(), new IngestBoundaryRequest(VALID_QUERY_URL, 0.001d))

        then: "it stops with 413 Payload Too Large and never writes to the database"
        def ex = thrown(HttpStatusException)
        verifyAll(ex) {
            status == HttpStatus.REQUEST_ENTITY_TOO_LARGE
            message.contains("15MB")
        }
        0 * mockJdbc._
    }

    @Unroll
    def "rejects #caseName without updating regions"() {
        given: "an upstream GeoJSON payload with invalid feature or polygon ring structure"
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(payload.getBytes(StandardCharsets.UTF_8)))
        })
        JdbcOperations mockJdbc = Mock(JdbcOperations)
        BoundaryIngestionService service = buildIngestionService(stubClient, mockJdbc)

        when: "ingestBoundary validates the downloaded payload"
        service.ingestBoundary(UUID.randomUUID(), new IngestBoundaryRequest(VALID_QUERY_URL, 0.001d))

        then: "it fails with the expected HTTP error and skips database updates"
        def ex = thrown(HttpStatusException)
        verifyAll(ex) {
            status == expectedStatus
            message.contains(expectedFragment)
        }
        0 * mockJdbc._

        where:
        caseName                      | payload                                                                                                                                    | expectedStatus                   | expectedFragment
        "empty feature collection"    | '{"type": "FeatureCollection", "features": []}'                                                                                            | HttpStatus.BAD_REQUEST           | "contains no features"
        "null features array"         | '{"type": "FeatureCollection", "features": null}'                                                                                          | HttpStatus.BAD_REQUEST           | "contains no features"
        "ring with fewer than 4 pts"  | '{"type": "Polygon", "coordinates": [[[-105.0, 39.0], [-104.0, 39.0], [-105.0, 39.0]]]}'                                                   | HttpStatus.BAD_REQUEST           | "at least 4 coordinate positions"
        "unclosed polygon ring"       | '{"type": "Polygon", "coordinates": [[[-105.0, 39.0], [-104.0, 39.0], [-104.0, 40.0], [-105.0, 40.0]]]}'                                   | HttpStatus.BAD_REQUEST           | "must be closed"
        "unclosed multipolygon ring"  | '{"type": "MultiPolygon", "coordinates": [[[[-105.0, 39.0], [-104.0, 39.0], [-104.0, 40.0], [-105.0, 40.0]]]]}'                            | HttpStatus.BAD_REQUEST           | "must be closed"
        "self-intersecting bowtie"    | '{"type": "Polygon", "coordinates": [[[-105.0, 39.0], [-104.0, 40.0], [-105.0, 40.0], [-104.0, 39.0], [-105.0, 39.0]]]}'                   | HttpStatus.UNPROCESSABLE_ENTITY  | "topologically invalid"
        "out-of-bounds coordinates"   | '{"type": "Polygon", "coordinates": [[[-190.0, 39.0], [-104.0, 39.0], [-104.0, 40.0], [-190.0, 40.0], [-190.0, 39.0]]]}'                   | HttpStatus.BAD_REQUEST           | "WGS84 bounds"
    }

    def "syncs two pages when exceededTransferLimit is true and counts created and updated regions"() {
        given: "Wyoming state and one pre-existing county, plus two pages of TIGERweb county responses"
        String statePayload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "56", "NAME": "Wyoming", "STATE": "56" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-111.0, 41.0], [-104.0, 41.0], [-104.0, 45.0], [-111.0, 45.0], [-111.0, 41.0]]]
                }
            }]
        }'''
        String existingCountyPayload = '''{
            "type": "FeatureCollection",
            "exceededTransferLimit": false,
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "56001", "NAME": "Albany County", "STATE": "56" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-106.0, 41.0], [-105.2, 41.0], [-105.2, 42.0], [-106.0, 42.0], [-106.0, 41.0]]]
                }
            }]
        }'''
        String page1 = '''{
            "type": "FeatureCollection",
            "exceededTransferLimit": true,
            "features": [
                {
                    "type": "Feature",
                    "properties": { "GEOID": "56001", "NAME": "Albany County", "STATE": "56" },
                    "geometry": {
                        "type": "Polygon",
                        "coordinates": [[[-106.0, 41.0], [-105.2, 41.0], [-105.2, 42.1], [-106.0, 42.1], [-106.0, 41.0]]]
                    }
                },
                {
                    "type": "Feature",
                    "properties": { "GEOID": "56021", "NAME": "Laramie County", "STATE": "56" },
                    "geometry": {
                        "type": "Polygon",
                        "coordinates": [[[-105.2, 41.0], [-104.1, 41.0], [-104.1, 41.6], [-105.2, 41.6], [-105.2, 41.0]]]
                    }
                }
            ]
        }'''
        String page2 = '''{
            "type": "FeatureCollection",
            "exceededTransferLimit": false,
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "56025", "NAME": "Natrona County", "STATE": "56" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-107.5, 42.4], [-106.0, 42.4], [-106.0, 43.5], [-107.5, 43.5], [-107.5, 42.4]]]
                }
            }]
        }'''

        boolean seedMode = true
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            String uri = req.uri().toString()
            String body
            if (uri.contains("/80/query")) {
                body = statePayload
            } else if (seedMode) {
                body = existingCountyPayload
            } else if (uri.contains("resultOffset=0")) {
                body = page1
            } else {
                body = page2
            }
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)
        syncService.syncStates(null)
        syncService.syncStateCounties("WY", null)
        stubClient.recordedRequests.clear()
        seedMode = false

        when: "syncStateCounties runs across both pages"
        UsSyncResult result = syncService.syncStateCounties("WY", null)

        then: "it requests offset 0 then offset 2 and reports 2 created and 1 updated"
        verifyAll(result) {
            stateCode() == "WY"
            level() == 2
            created() == 2
            updated() == 1
            skipped() == 0
            failed() == 0
            errors().isEmpty()
        }
        verifyAll {
            stubClient.recordedRequests.size() == 2
            stubClient.recordedRequests[0].uri().toString().contains("resultOffset=0")
            stubClient.recordedRequests[1].uri().toString().contains("resultOffset=2")
            queryUuid("SELECT id FROM administrative_regions WHERE geoid = '56001'") != null
            queryUuid("SELECT id FROM administrative_regions WHERE geoid = '56021'") != null
            queryUuid("SELECT id FROM administrative_regions WHERE geoid = '56025'") != null
        }

        cleanup:
        UUID wyId = queryUuid("SELECT id FROM administrative_regions WHERE geoid = '56'")
        executeSql("DELETE FROM administrative_regions WHERE geoid IN ('56001', '56021', '56025')")
        if (wyId != null) {
            executeSql("DELETE FROM administrative_region_audit_logs WHERE region_id = ?", wyId)
        }
        executeSql("DELETE FROM administrative_regions WHERE geoid = '56'")
    }

    def "fails cleanly on mid-sync 5xx error without corrupting state or wedging later syncs"() {
        given: "Wyoming state plus a 2-page county sync where page 2 returns HTTP 503 on the first run"
        String statePayload = '''{
            "type": "FeatureCollection",
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "56", "NAME": "Wyoming", "STATE": "56" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-111.0, 41.0], [-104.0, 41.0], [-104.0, 45.0], [-111.0, 45.0], [-111.0, 41.0]]]
                }
            }]
        }'''
        String page1 = '''{
            "type": "FeatureCollection",
            "exceededTransferLimit": true,
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "56001", "NAME": "Albany County", "STATE": "56" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-106.0, 41.0], [-105.2, 41.0], [-105.2, 42.0], [-106.0, 42.0], [-106.0, 41.0]]]
                }
            }]
        }'''
        String page2 = '''{
            "type": "FeatureCollection",
            "exceededTransferLimit": false,
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "56021", "NAME": "Laramie County", "STATE": "56" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-105.2, 41.0], [-104.1, 41.0], [-104.1, 41.6], [-105.2, 41.6], [-105.2, 41.0]]]
                }
            }]
        }'''

        boolean failPage2 = true
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            String uri = req.uri().toString()
            if (uri.contains("/80/query")) {
                return new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(statePayload.getBytes(StandardCharsets.UTF_8)))
            }
            if (uri.contains("resultOffset=0")) {
                return new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(page1.getBytes(StandardCharsets.UTF_8)))
            }
            if (failPage2) {
                return new StubHttpResponse<InputStream>(503, new ByteArrayInputStream("Service Unavailable".getBytes(StandardCharsets.UTF_8)))
            }
            return new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(page2.getBytes(StandardCharsets.UTF_8)))
        })
        UsBoundarySyncService syncService = buildSyncService(stubClient)
        syncService.syncStates(null)
        UUID wyId = queryUuid("SELECT id FROM administrative_regions WHERE geoid = '56'")
        long auditCountBefore = queryLong("SELECT COUNT(*) FROM administrative_region_audit_logs WHERE region_id = ?", wyId)

        when: "the first sync fails on page 2 with HTTP 503"
        syncService.syncStateCounties("WY", null)

        then: "it throws 502 Bad Gateway, leaves page 2 uncreated, and writes no audit log"
        def ex = thrown(HttpStatusException)
        verifyAll(ex) {
            status == HttpStatus.BAD_GATEWAY
            message.contains("HTTP status 503")
        }
        verifyAll {
            queryUuid("SELECT id FROM administrative_regions WHERE geoid = '56001'") != null
            queryUuid("SELECT id FROM administrative_regions WHERE geoid = '56021'") == null
            queryLong("SELECT COUNT(*) FROM administrative_region_audit_logs WHERE region_id = ?", wyId) == auditCountBefore
        }

        when: "the upstream recovers and the sync is retried"
        failPage2 = false
        UsSyncResult retryResult = syncService.syncStateCounties("WY", null)

        then: "the concurrency lock was released, the retry finishes cleanly, and the audit log is recorded"
        verifyAll(retryResult) {
            stateCode() == "WY"
            level() == 2
            created() == 1
            updated() == 1
            failed() == 0
            errors().isEmpty()
        }
        verifyAll {
            queryUuid("SELECT id FROM administrative_regions WHERE geoid = '56021'") != null
            queryLong("SELECT COUNT(*) FROM administrative_region_audit_logs WHERE region_id = ?", wyId) == auditCountBefore + 1
        }

        cleanup:
        executeSql("DELETE FROM administrative_regions WHERE geoid IN ('56001', '56021')")
        if (wyId != null) {
            executeSql("DELETE FROM administrative_region_audit_logs WHERE region_id = ?", wyId)
        }
        executeSql("DELETE FROM administrative_regions WHERE geoid = '56'")
    }

    @Unroll
    def "propagates 500 error when recording the sync audit log hits a SQLException (actor=#actorLabel)"() {
        given: "a valid state sync response and a database connection whose audit insert throws SQLException"
        String statePayload = '''{
            "type": "FeatureCollection",
            "exceededTransferLimit": false,
            "features": [{
                "type": "Feature",
                "properties": { "GEOID": "56", "NAME": "Wyoming", "STATE": "56" },
                "geometry": {
                    "type": "Polygon",
                    "coordinates": [[[-111.0, 41.0], [-104.0, 41.0], [-104.0, 45.0], [-111.0, 45.0], [-111.0, 41.0]]]
                }
            }]
        }'''
        StubHttpClient stubClient = new StubHttpClient(sendHandler: { req, handler ->
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(statePayload.getBytes(StandardCharsets.UTF_8)))
        })

        ResultSet upsertRs = Mock(ResultSet) {
            next() >> true
            getObject("id", UUID.class) >> UUID.randomUUID()
            getBoolean("inserted") >> true
        }
        PreparedStatement upsertStmt = Mock(PreparedStatement) {
            executeQuery() >> upsertRs
        }
        PreparedStatement auditStmt = Mock(PreparedStatement) {
            executeUpdate() >> { throw new SQLException("Audit insert failed") }
        }
        Connection mockConn = Mock(Connection) {
            prepareStatement({ String sql -> sql.contains("administrative_regions") }) >> upsertStmt
            prepareStatement({ String sql -> sql.contains("administrative_region_audit_logs") }) >> auditStmt
        }
        JdbcOperations mockJdbc = Mock(JdbcOperations) {
            execute(_) >> { args -> args[0].call(mockConn) }
        }
        UsBoundarySyncService syncService = buildSyncService(stubClient, mockJdbc)

        when: "syncStates runs with #actorLabel"
        syncService.syncStates(actorUserId)

        then: "the SQLException is translated to 500 Internal Server Error and never swallowed"
        def ex = thrown(HttpStatusException)
        verifyAll(ex) {
            status == HttpStatus.INTERNAL_SERVER_ERROR
            message.contains("Failed recording boundary sync audit log")
        }

        where:
        actorLabel | actorUserId
        "system"   | null
        "admin"    | UUID.randomUUID()
    }

    @Unroll
    def "place picks the right parent for #scenario"() {
        given: "a state and two counties in state ZZ with known UUID order"
        UUID stateId = UUID.randomUUID()
        UUID lowCountyId = UUID.fromString("00000000-0000-4000-8000-000000000001")
        UUID highCountyId = UUID.fromString("00000000-0000-4000-8000-000000000002")
        seedStateAndTwoCounties(stateId, lowCountyId, highCountyId)
        BoundaryIngestionService service = buildIngestionService(new StubHttpClient())
        UUID expectedParentId = switch (expectedTarget) {
            case "lowCounty" -> lowCountyId
            case HIGH_COUNTY_TARGET -> highCountyId
            default -> stateId
        }

        when: "upserting a place for #scenario"
        boolean inserted = service.upsertPlaceByGeoid(geoid, "Test Place", stateId, "ZZ", geoJson, 0.0001d)
        UUID actualParentId = queryUuid("SELECT parent_region_id FROM administrative_regions WHERE geoid = ?", geoid)

        then: "it inserts the place under the expected parent region"
        verifyAll {
            inserted
            actualParentId == expectedParentId
        }

        cleanup:
        executeSql("DELETE FROM administrative_regions WHERE geoid = ?", geoid)
        cleanupStateAndCounties()

        where:
        scenario                     | geoid     | expectedTarget     | geoJson
        "containment inside county"  | "9900001" | HIGH_COUNTY_TARGET | '{"type":"Polygon","coordinates":[[[-104.8,39.2],[-104.2,39.2],[-104.2,39.8],[-104.8,39.8],[-104.8,39.2]]]}'
        "majority area overlap"      | "9900002" | HIGH_COUNTY_TARGET | '{"type":"Polygon","coordinates":[[[-105.2,39.2],[-104.2,39.2],[-104.2,39.8],[-105.2,39.8],[-105.2,39.2]]]}'
        "equal-area id tie-breaker"  | "9900003" | "lowCounty"        | '{"type":"Polygon","coordinates":[[[-105.5,39.2],[-104.5,39.2],[-104.5,39.8],[-105.5,39.8],[-105.5,39.2]]]}'
        "edge touch only excluded"   | "9900004" | "state"            | '{"type":"Polygon","coordinates":[[[-105.8,40.0],[-105.2,40.0],[-105.2,40.5],[-105.8,40.5],[-105.8,40.0]]]}'
        "outside county fallback"    | "9900005" | "state"            | '{"type":"Polygon","coordinates":[[[-103.5,39.2],[-103.1,39.2],[-103.1,39.8],[-103.5,39.8],[-103.5,39.2]]]}'
    }

    def "saving an existing place again returns false and updates its parent and shape"() {
        given: "a state, two counties, and an existing place inside highCounty"
        UUID stateId = UUID.randomUUID()
        UUID lowCountyId = UUID.fromString("00000000-0000-4000-8000-000000000001")
        UUID highCountyId = UUID.fromString("00000000-0000-4000-8000-000000000002")
        seedStateAndTwoCounties(stateId, lowCountyId, highCountyId)
        BoundaryIngestionService service = buildIngestionService(new StubHttpClient())
        String initialGeoJson = '{"type":"Polygon","coordinates":[[[-104.8,39.2],[-104.2,39.2],[-104.2,39.8],[-104.8,39.8],[-104.8,39.2]]]}'
        String shiftedGeoJson = '{"type":"Polygon","coordinates":[[[-105.8,39.2],[-105.2,39.2],[-105.2,39.8],[-105.8,39.8],[-105.8,39.2]]]}'
        service.upsertPlaceByGeoid("9900010", "Moved Place", stateId, "ZZ", initialGeoJson, 0.0001d)
        String originalGeom = queryString("SELECT ST_AsText(geom::geometry) FROM administrative_regions WHERE geoid = '9900010'")

        when: "re-upserting the same geoid under lowCounty"
        boolean inserted = service.upsertPlaceByGeoid("9900010", "Moved Place", stateId, "ZZ", shiftedGeoJson, 0.0001d)
        UUID updatedParentId = queryUuid("SELECT parent_region_id FROM administrative_regions WHERE geoid = '9900010'")
        String updatedGeom = queryString("SELECT ST_AsText(geom::geometry) FROM administrative_regions WHERE geoid = '9900010'")

        then: "inserted is false and both parent_region_id and geometry update"
        verifyAll {
            !inserted
            updatedParentId == lowCountyId
            updatedGeom != originalGeom
        }

        cleanup:
        executeSql("DELETE FROM administrative_regions WHERE geoid = '9900010'")
        cleanupStateAndCounties()
    }

    def "rejects a flat-line shape that collapses to empty with 422 without saving"() {
        given: "a state fallback id and a flat line polygon that simplifies to MULTIPOLYGON EMPTY"
        UUID stateId = UUID.randomUUID()
        executeSql(
                "INSERT INTO administrative_regions (id, name, geom, level, country_code, state_code, geoid) VALUES (?, 'Flat Line State', ST_GeographyFromText(?), 1, 'US', 'ZY', '98')",
                stateId,
                "POLYGON((-106.0 39.0, -104.0 39.0, -104.0 41.0, -106.0 41.0, -106.0 39.0))"
        )
        BoundaryIngestionService service = buildIngestionService(new StubHttpClient())
        String flatLineGeoJson = '{"type":"Polygon","coordinates":[[[-105.0,39.0],[-104.0,39.0],[-103.0,39.0],[-105.0,39.0]]]}'

        when: "calling upsertPlaceByGeoid directly"
        service.upsertPlaceByGeoid("9800001", "Flat Place", stateId, "ZY", flatLineGeoJson, 0.001d)

        then: "it throws 422 Unprocessable Entity and stores no row"
        def ex = thrown(HttpStatusException)
        verifyAll {
            ex.status == HttpStatus.UNPROCESSABLE_ENTITY
            queryUuid("SELECT id FROM administrative_regions WHERE geoid = '9800001'") == null
        }

        cleanup:
        executeSql("DELETE FROM administrative_regions WHERE geoid = '9800001'")
        executeSql("DELETE FROM administrative_regions WHERE geoid = '98'")
    }

    def "place save plan uses the map and timezone indexes"() {
        given: "multiple counties in state ZX with updated table statistics"
        UUID stateId = UUID.randomUUID()
        String placeGeoJson = '{"type":"Polygon","coordinates":[[[-105.4,39.4],[-105.2,39.4],[-105.2,39.6],[-105.4,39.6],[-105.4,39.4]]]}'
        List<String> planLines = []

        when: "running EXPLAIN on UPSERT_PLACE_BY_GEOID_SQL with seqscan off inside a rolled-back transaction"
        jdbcOperations.execute { status ->
            Connection conn = status instanceof Connection ? (Connection) status : (Connection) status.getConnection()
            boolean prevAutoCommit = conn.autoCommit
            conn.autoCommit = false
            try {
                seedCountiesForPlan(conn, stateId)
                planLines = explainUpsertPlacePlan(conn, stateId, placeGeoJson)
            } finally {
                conn.rollback()
                conn.autoCommit = prevAutoCommit
            }
        }
        String planText = planLines.join("\n")

        then: "both spatial GIST indexes appear in the execution plan"
        verifyAll {
            planText.contains("idx_admin_regions_geom")
            planText.contains("idx_timezone_boundaries_geom")
        }
    }

    private void seedStateAndTwoCounties(UUID stateId, UUID lowCountyId, UUID highCountyId) {
        executeSql(
                "INSERT INTO administrative_regions (id, name, geom, level, country_code, state_code, geoid) VALUES (?, 'Test State ZZ', ST_GeographyFromText(?), 1, 'US', 'ZZ', '99')",
                stateId,
                "POLYGON((-106.0 39.0, -104.0 39.0, -104.0 41.0, -106.0 41.0, -106.0 39.0))"
        )
        executeSql(
                "INSERT INTO administrative_regions (id, name, parent_region_id, geom, level, country_code, state_code, geoid) VALUES (?, 'Low County', ?, ST_GeographyFromText(?), 2, 'US', 'ZZ', '99001')",
                lowCountyId,
                stateId,
                "POLYGON((-106.0 39.0, -105.0 39.0, -105.0 40.0, -106.0 40.0, -106.0 39.0))"
        )
        executeSql(
                "INSERT INTO administrative_regions (id, name, parent_region_id, geom, level, country_code, state_code, geoid) VALUES (?, 'High County', ?, ST_GeographyFromText(?), 2, 'US', 'ZZ', '99002')",
                highCountyId,
                stateId,
                "POLYGON((-105.0 39.0, -104.0 39.0, -104.0 40.0, -105.0 40.0, -105.0 39.0))"
        )
    }

    private void cleanupStateAndCounties() {
        executeSql("DELETE FROM administrative_regions WHERE geoid IN ('99001', '99002')")
        executeSql("DELETE FROM administrative_regions WHERE geoid = '99'")
    }

    private static void seedCountiesForPlan(Connection conn, UUID stateId) {
        conn.prepareStatement(
                "INSERT INTO administrative_regions (id, name, geom, level, country_code, state_code, geoid) VALUES (?, 'Plan State ZX', ST_GeographyFromText(?), 1, 'US', 'ZX', '97')"
        ).withCloseable { stmt ->
            stmt.setObject(1, stateId)
            stmt.setString(2, "POLYGON((-110.0 38.0, -100.0 38.0, -100.0 42.0, -110.0 42.0, -110.0 38.0))")
            stmt.executeUpdate()
        }
        conn.prepareStatement(
                "INSERT INTO administrative_regions (id, name, parent_region_id, geom, level, country_code, state_code, geoid) VALUES (?, ?, ?, ST_GeographyFromText(?), 2, 'US', 'ZX', ?)"
        ).withCloseable { stmt ->
            (1..20).each { i ->
                double minLon = -110.0d + (i - 1) * 0.5d
                double maxLon = minLon + 0.5d
                stmt.setObject(1, UUID.randomUUID())
                stmt.setString(2, "County ZX-${i}")
                stmt.setObject(3, stateId)
                stmt.setString(4, "POLYGON((${minLon} 38.0, ${maxLon} 38.0, ${maxLon} 42.0, ${minLon} 42.0, ${minLon} 38.0))")
                stmt.setString(5, String.format("97%03d", i))
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
    }

    private static List<String> explainUpsertPlacePlan(Connection conn, UUID stateId, String placeGeoJson) {
        conn.createStatement().withCloseable { stmt ->
            stmt.execute("ANALYZE administrative_regions")
            stmt.execute("ANALYZE timezone_boundaries")
            stmt.execute("SET LOCAL enable_seqscan = off")
        }
        conn.prepareStatement("EXPLAIN " + BoundaryIngestionService.UPSERT_PLACE_BY_GEOID_SQL).withCloseable { stmt ->
            stmt.setString(1, placeGeoJson)
            stmt.setDouble(2, 0.0001d)
            stmt.setString(3, "ZX")
            stmt.setObject(4, stateId)
            stmt.setString(5, "Plan Place")
            stmt.setString(6, "ZX")
            stmt.setString(7, "9700001")
            return readPlanLines(stmt)
        }
    }

    private static List<String> readPlanLines(PreparedStatement stmt) {
        List<String> lines = []
        stmt.executeQuery().withCloseable { rs ->
            while (rs.next()) {
                lines.add(rs.getString(1))
            }
        }
        return lines
    }
}
