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
import lol.pbu.kaiju.audit.AdministrativeRegionAuditLogRepository
import lol.pbu.kaiju.audit.AuditService
import lol.pbu.kaiju.audit.RegionAuditAction
import lol.pbu.kaiju.boundary.BoundaryRepository
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.location.LocationRepository
import lol.pbu.kaiju.security.AuthorizationService
import lol.pbu.kaiju.security.PermissionQueryRepository
import lol.pbu.kaiju.shared.Coordinates
import lol.pbu.kaiju.shared.SpatialMappingService
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRepository
import lol.pbu.kaiju.user.UserRole
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.Polygon
import spock.lang.Unroll

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

@MicronautTest(transactional = false)
class AdministrativeRegionServiceSpec extends BaseControllerSpec {

    @Inject
    AdministrativeRegionService regionService

    @Inject
    AdministrativeRegionRepository regionRepository

    @Inject
    RegionUserRepository regionUserRepository

    @Inject
    AdministrativeRegionAuditLogRepository auditLogRepository

    @Inject
    SpatialMappingService spatialMappingService

    private User testAdminUser

    def setup() {
        testAdminUser = dataBuilder.user().asAdmin().persist()
    }

    private AdministrativeRegion createRegionWithMetadata(
            String name,
            Integer level,
            String stateCode,
            String timeZone,
            double minLon,
            double minLat,
            double maxLon,
            double maxLat
    ) {
        List<Coordinates> coords = [
                new Coordinates(minLon, minLat),
                new Coordinates(maxLon, minLat),
                new Coordinates(maxLon, maxLat),
                new Coordinates(minLon, maxLat),
                new Coordinates(minLon, minLat)
        ]
        Polygon polygon = spatialMappingService.toPolygon(coords)
        AdministrativeRegion region = new AdministrativeRegion(
                null,
                name,
                null,
                polygon,
                level,
                "US",
                stateCode,
                timeZone,
                null
        )
        AdministrativeRegion saved = regionRepository.save(region)
        track(saved)
        return saved
    }

    private List<Coordinates> validCoordinates() {
        [
                new Coordinates(-105.0, 39.0),
                new Coordinates(-104.0, 39.0),
                new Coordinates(-104.0, 40.0),
                new Coordinates(-105.0, 40.0),
                new Coordinates(-105.0, 39.0)
        ]
    }

    private static List<Coordinates> bowtieCoordinates() {
        // Self-intersecting figure-8 bowtie polygon (topologically invalid)
        [
                new Coordinates(0.0, 0.0),
                new Coordinates(2.0, 2.0),
                new Coordinates(2.0, 0.0),
                new Coordinates(0.0, 2.0),
                new Coordinates(0.0, 0.0)
        ]
    }

    private long countAuditLogsForActor(UUID actorId) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM administrative_region_audit_logs WHERE actor_id = ?")) {
            ps.setObject(1, actorId)
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L
            }
        }
    }

    def "CONSTRUCTOR | should create administrative region via 4-argument constructor with null metadata"() {
        given: "a new administrative region instantiated with minimal arguments"
        UUID expectedId = UUID.randomUUID()
        AdministrativeRegion region = new AdministrativeRegion(expectedId, "Test Minimal", null, null)

        expect: "metadata fields default to null"
        verifyAll(region) {
            id() == expectedId
            name() == "Test Minimal"
            parentRegionId() == null
            geom() == null
            level() == null
            countryCode() == null
            stateCode() == null
            timeZone() == null
            geoid() == null
        }
    }

    def "QUERY | lists administrative regions in pages"() {
        given: "an existing administrative region"
        def createRequest = new CreateAdministrativeRegionRequest("Query Region", null, validCoordinates())
        AdministrativeRegion region = regionService.createAdministrativeRegion(createRequest, testAdminUser.id())
        track(region)

        when: "querying regions with a pageable"
        def page = regionService.getAdministrativeRegions(CursoredPageable.from(10, Sort.UNSORTED))

        then: "regions page is returned with content"
        verifyAll(page) {
            page != null
            !content.isEmpty()
            content.size() <= 10
        }
    }

    def "QUERY | finds an administrative region by ID"() {
        given: "an existing administrative region"
        def createRequest = new CreateAdministrativeRegionRequest("Query Region", null, validCoordinates())
        AdministrativeRegion region = regionService.createAdministrativeRegion(createRequest, testAdminUser.id())
        track(region)

        when: "querying region by id"
        Optional<AdministrativeRegion> found = regionService.getAdministrativeRegionById(region.id())

        then: "the region is returned"
        verifyAll {
            found.isPresent()
            found.get().id() == region.id()
            found.get().name() == "Query Region"
        }
    }

    def "CREATE | should create an administrative region and record an immutable audit log"() {
        given: "a valid create request"
        def request = new CreateAdministrativeRegionRequest("Metro North", null, validCoordinates())

        when: "the region is created via the service"
        AdministrativeRegion region = regionService.createAdministrativeRegion(request, testAdminUser.id())
        track(region)

        then: "the region is saved"
        verifyAll {
            region.id() != null
            region.name() == "Metro North"
        }

        and: "an audit log is recorded with CREATE action"
        def logs = auditLogRepository.findByRegionId(region.id(), CursoredPageable.from(10, Sort.UNSORTED))
        verifyAll {
            logs.content.size() == 1
            logs.content[0].action() == RegionAuditAction.CREATE
            logs.content[0].actor().id() == testAdminUser.id()
            logs.content[0].metadata().contains("Metro North")
        }
    }

    def "CREATE | should fail when parent administrative region does not exist"() {
        given: "a request referencing a non-existent parent ID"
        UUID missingParentId = UUID.randomUUID()
        def request = new CreateAdministrativeRegionRequest("Child Region", missingParentId, validCoordinates())

        when: "attempting to create the region"
        regionService.createAdministrativeRegion(request, testAdminUser.id())

        then: "HTTP 400 Bad Request is thrown"
        def e = thrown(HttpStatusException)
        verifyAll {
            e.status == HttpStatus.BAD_REQUEST
        }
    }

    @Unroll
    def "#operation | rejects invalid coordinates (#scenario) with 400 BAD_REQUEST without recording audit log"(
            String operation,
            String scenario,
            List<Coordinates> coords,
            String expectedMessageFragment
    ) {
        given: "a seeded target region when updating"
        UUID targetId = operation == "updateAdministrativeRegion"
                ? dataBuilder.region().withName("Target Region").persist().id()
                : null

        when: "calling the region write operation"
        if (operation == "createAdministrativeRegion") {
            regionService.createAdministrativeRegion(new CreateAdministrativeRegionRequest("Bad Coord Region", null, coords), testAdminUser.id())
        } else {
            regionService.updateAdministrativeRegion(targetId, new UpdateAdministrativeRegionRequest("Bad Coord Region", null, coords), testAdminUser.id())
        }

        then: "HTTP 400 Bad Request is thrown with expected message and no audit log is recorded"
        HttpStatusException e = thrown(HttpStatusException)
        verifyAll {
            e.status == HttpStatus.BAD_REQUEST
            e.message?.trim()
            e.message.contains(expectedMessageFragment)
            countAuditLogsForActor(testAdminUser.id()) == 0L
        }

        where:
        [operation, coordCase] << [
                ["createAdministrativeRegion", "updateAdministrativeRegion"],
                [
                        [scenario: "null list", coords: null, msg: "A polygon requires at least 3 coordinates."],
                        [scenario: "fewer than 3 points", coords: [new Coordinates(0.0, 0.0), new Coordinates(1.0, 1.0)], msg: "A polygon requires at least 3 coordinates."],
                        [scenario: "closed 3-point ring", coords: [new Coordinates(0.0, 0.0), new Coordinates(1.0, 1.0), new Coordinates(0.0, 0.0)], msg: "A polygon requires at least 3 vertices forming a closed ring."],
                        [scenario: "null coordinate entry", coords: [new Coordinates(0.0, 0.0), null, new Coordinates(1.0, 1.0)], msg: "Polygon coordinates must not contain null elements."],
                        [scenario: "fractional longitude out of bounds (180.5)", coords: [new Coordinates(180.5, 39.0), new Coordinates(-104.0, 39.0), new Coordinates(-104.0, 40.0)], msg: "Coordinate out of WGS84 bounds"],
                        [scenario: "fractional latitude out of bounds (-90.5)", coords: [new Coordinates(-105.0, -90.5), new Coordinates(-104.0, 39.0), new Coordinates(-104.0, 40.0)], msg: "Coordinate out of WGS84 bounds"],
                        [scenario: "NaN coordinate", coords: [new Coordinates(Double.NaN, 39.0), new Coordinates(-104.0, 39.0), new Coordinates(-104.0, 40.0)], msg: "Coordinate values must be finite numbers."],
                        [scenario: "Infinity coordinate", coords: [new Coordinates(Double.POSITIVE_INFINITY, 39.0), new Coordinates(-104.0, 39.0), new Coordinates(-104.0, 40.0)], msg: "Coordinate values must be finite numbers."]
                ]
        ].combinations()
        scenario = coordCase.scenario
        coords = coordCase.coords
        expectedMessageFragment = coordCase.msg
    }

    @Unroll
    def "#operation | rejects topologically invalid #scenario with 422 UNPROCESSABLE_ENTITY without recording audit log"(
            String operation,
            String scenario,
            List<Coordinates> coords
    ) {
        given: "a seeded target region when updating"
        UUID targetId = operation == "updateAdministrativeRegion"
                ? dataBuilder.region().withName("Valid Region Before Update").persist().id()
                : null

        when: "calling the region write operation with topologically invalid geometry"
        if (operation == "createAdministrativeRegion") {
            regionService.createAdministrativeRegion(new CreateAdministrativeRegionRequest("Invalid Region", null, coords), testAdminUser.id())
        } else {
            regionService.updateAdministrativeRegion(targetId, new UpdateAdministrativeRegionRequest("Updated Region", null, coords), testAdminUser.id())
        }

        then: "HTTP 422 Unprocessable Entity is thrown without recording an audit log"
        HttpStatusException e = thrown(HttpStatusException)
        verifyAll {
            e.status == HttpStatus.UNPROCESSABLE_ENTITY
            e.message == "Region geometry is topologically invalid"
            countAuditLogsForActor(testAdminUser.id()) == 0L
        }

        where:
        [operation, geomCase] << [
                ["createAdministrativeRegion", "updateAdministrativeRegion"],
                [
                        [scenario: "self-intersecting bowtie", coords: bowtieCoordinates()],
                        [scenario: "collinear triangle", coords: [new Coordinates(0.0, 0.0), new Coordinates(1.0, 1.0), new Coordinates(2.0, 2.0)]],
                        [scenario: "4-point collapsed repeated-vertex ring", coords: [new Coordinates(0.0, 0.0), new Coordinates(1.0, 0.0), new Coordinates(1.0, 0.0), new Coordinates(0.0, 0.0)]]
                ]
        ].combinations()
        scenario = geomCase.scenario
        coords = geomCase.coords
    }

    def "CREATE | should fail when actor user does not exist"() {
        given: "a non-existent actor UUID"
        UUID missingUserId = UUID.randomUUID()
        def request = new CreateAdministrativeRegionRequest("Valid Region", null, validCoordinates())

        when: "attempting to create the region"
        regionService.createAdministrativeRegion(request, missingUserId)

        then: "HTTP 401 Unauthorized is thrown"
        def e = thrown(HttpStatusException)
        verifyAll {
            e.status == HttpStatus.UNAUTHORIZED
        }
    }

    def "CREATE | should default to level 2 when parent administrative region has null level"() {
        given: "a parent administrative region persisted with null level"
        AdministrativeRegion parent = dataBuilder.region().withName("Parent With Null Level").persist()
        track(parent)

        and: "a request to create a child region referencing the parent"
        def request = new CreateAdministrativeRegionRequest("Child With Level Fallback", parent.id(), validCoordinates())

        when: "creating the child region"
        AdministrativeRegion child = regionService.createAdministrativeRegion(request, testAdminUser.id())
        track(child)

        then: "the child region is assigned level 2"
        verifyAll(child) {
            id() != null
            parentRegionId() == parent.id()
            level() == 2
        }
    }

    def "UPDATE | should update an existing administrative region and record an audit log"() {
        given: "an existing administrative region"
        def createRequest = new CreateAdministrativeRegionRequest("Original Name", null, validCoordinates())
        AdministrativeRegion initial = regionService.createAdministrativeRegion(createRequest, testAdminUser.id())
        track(initial)

        and: "an update request"
        def updateRequest = new UpdateAdministrativeRegionRequest("Renamed Region", null, validCoordinates())

        when: "updating the administrative region"
        AdministrativeRegion updated = regionService.updateAdministrativeRegion(initial.id(), updateRequest, testAdminUser.id())

        then: "the region name is updated"
        verifyAll {
            updated.id() == initial.id()
            updated.name() == "Renamed Region"
        }

        and: "both CREATE and UPDATE audit logs are present"
        def logs = auditLogRepository.findByRegionId(initial.id(), CursoredPageable.from(10, Sort.UNSORTED))
        verifyAll {
            logs.content.size() == 2
            logs.content.any { it.action() == RegionAuditAction.UPDATE && it.metadata().contains("Original Name") && it.metadata().contains("Renamed Region") }
        }
    }

    def "UPDATE | should reject an administrative region setting itself as parent"() {
        given: "an existing administrative region"
        def createRequest = new CreateAdministrativeRegionRequest("Self Parent Region", null, validCoordinates())
        AdministrativeRegion region = regionService.createAdministrativeRegion(createRequest, testAdminUser.id())
        track(region)

        and: "an update request setting parentRegionId to its own ID"
        def updateRequest = new UpdateAdministrativeRegionRequest("Self Parent Region", region.id(), validCoordinates())

        when: "attempting to update the region"
        regionService.updateAdministrativeRegion(region.id(), updateRequest, testAdminUser.id())

        then: "HTTP 400 Bad Request is thrown"
        def e = thrown(HttpStatusException)
        verifyAll {
            e.status == HttpStatus.BAD_REQUEST
        }
    }

    def "UPDATE | should reject setting a non-existent parent administrative region"() {
        given: "an existing administrative region"
        def createRequest = new CreateAdministrativeRegionRequest("Region", null, validCoordinates())
        AdministrativeRegion region = regionService.createAdministrativeRegion(createRequest, testAdminUser.id())
        track(region)

        and: "an update request setting a non-existent parent ID"
        def updateRequest = new UpdateAdministrativeRegionRequest("Region", UUID.randomUUID(), validCoordinates())

        when: "attempting to update the region"
        regionService.updateAdministrativeRegion(region.id(), updateRequest, testAdminUser.id())

        then: "HTTP 400 Bad Request is thrown"
        def e = thrown(HttpStatusException)
        verifyAll {
            e.status == HttpStatus.BAD_REQUEST
        }
    }

    def "UPDATE | should return 404 when updating non-existent region"() {
        given: "a non-existent region ID"
        UUID missingId = UUID.randomUUID()
        def updateRequest = new UpdateAdministrativeRegionRequest("New Name", null, validCoordinates())

        when: "attempting to update"
        regionService.updateAdministrativeRegion(missingId, updateRequest, testAdminUser.id())

        then: "HTTP 404 Not Found is thrown"
        def e = thrown(HttpStatusException)
        verifyAll {
            e.status == HttpStatus.NOT_FOUND
        }
    }

    def "DELETE | should delete an administrative region and preserve immutable audit log"() {
        given: "an existing administrative region"
        def createRequest = new CreateAdministrativeRegionRequest("Region To Delete", null, validCoordinates())
        AdministrativeRegion region = regionService.createAdministrativeRegion(createRequest, testAdminUser.id())

        when: "deleting the administrative region"
        regionService.deleteAdministrativeRegion(region.id(), testAdminUser.id())

        then: "the region no longer exists in the repository"
        verifyAll {
            !regionRepository.existsById(region.id())
        }

        and: "both CREATE and DELETE audit logs persist intact"
        def logs = auditLogRepository.findByRegionId(region.id(), CursoredPageable.from(10, Sort.UNSORTED))
        verifyAll {
            logs.content.size() == 2
            logs.content.any { it.action() == RegionAuditAction.DELETE && it.metadata().contains("Region To Delete") }
        }
    }

    def "DELETE | should return 404 when deleting a non-existent administrative region"() {
        given: "a non-existent region ID"
        UUID missingId = UUID.randomUUID()

        when: "attempting to delete"
        regionService.deleteAdministrativeRegion(missingId, testAdminUser.id())

        then: "HTTP 404 Not Found is thrown"
        def e = thrown(HttpStatusException)
        verifyAll {
            e.status == HttpStatus.NOT_FOUND
        }
    }

    def "BOUNDARY | should apply ingested boundary to administrative region"() {
        given: "an existing administrative region"
        def createRequest = new CreateAdministrativeRegionRequest("Boundary Test Region", null, validCoordinates())
        AdministrativeRegion region = regionService.createAdministrativeRegion(createRequest, testAdminUser.id())
        track(region)

        and: "a valid geojson polygon string"
        String validGeoJson = '''{
            "type": "Polygon",
            "coordinates": [[
                [-105.1, 39.7],
                [-104.9, 39.7],
                [-104.9, 39.8],
                [-105.1, 39.8],
                [-105.1, 39.7]
            ]]
        }'''

        when: "applying the boundary update"
        IngestBoundaryResponse response = regionService.applyIngestedBoundary(
                region.id(),
                validGeoJson,
                0.001d,
                "https://test.gov",
                testAdminUser.id()
        )

        then: "the response indicates successful boundary application"
        verifyAll(response) {
            regionId() == region.id()
            name() == "Boundary Test Region"
            originalPoints() == 5
            simplifiedPoints() > 0
            valid()
        }

        and: "a BOUNDARY_INGEST audit log is recorded"
        def logs = auditLogRepository.findByRegionId(region.id(), CursoredPageable.from(10, Sort.UNSORTED))
        verifyAll {
            logs.content.size() == 2
            logs.content.any { it.action() == RegionAuditAction.BOUNDARY_INGEST && it.metadata().contains("https://test.gov") }
        }
    }

    @Unroll
    def "RESOLVE | resolves #scenario to #expectedCity and timezone"() {
        when: "resolving coordinates"
        Optional<RegionCoordinateResolution> result = regionService.resolveCoordinates(lat, lon)

        then: "civic boundaries and timezone are resolved"
        verifyAll {
            result.isPresent()
            result.get().state() == "CO"
            result.get().county() == "Denver County"
            result.get().city() == expectedCity
            result.get().timeZone() == "America/Denver"
        }

        where:
        scenario              | lat      | lon       || expectedCity
        "Denver city limits"  | 39.7392d | -104.9903d || "Denver City"
        "downtown core point" | 39.7450d | -104.9920d || "Denver"
    }

    def "RESOLVE | should return empty optional when coordinates are outside coverage"() {
        when: "resolving coordinates outside covered regions"
        Optional<RegionCoordinateResolution> result = regionService.resolveCoordinates(89.0d, -140.0d)

        then: "empty optional is returned"
        verifyAll {
            result.isEmpty()
        }
    }

    def "HIERARCHY | lists all states including Colorado"() {
        when: "querying all states"
        Page<RegionSummary> states = regionService.getStates(Pageable.from(0, 100))

        then: "Colorado is present"
        verifyAll {
            !states.content.isEmpty()
            states.content.any { it.stateCode() == "CO" || it.name().contains("Colorado") }
        }
    }

    def "HIERARCHY | lists counties in Colorado including Denver County"() {
        when: "querying counties for Colorado"
        Page<RegionSummary> counties = regionService.getCounties("CO", Pageable.from(0, 100))

        then: "Denver County is present"
        verifyAll {
            !counties.content.isEmpty()
            counties.content.any { it.name().contains("Denver County") }
        }
    }

    def "HIERARCHY | lists cities in Denver County"() {
        when: "querying cities for Denver County"
        Page<RegionSummary> cities = regionService.getCities("CO", "Denver County", Pageable.from(0, 100))

        then: "Denver cities are returned"
        verifyAll {
            !cities.content.isEmpty()
            cities.content.any { it.name().contains("Denver") }
        }
    }

    def "UPDATE | should preserve hierarchy level, country, state, and timezone metadata"() {
        given: "an existing state region with metadata"
        RegionSummary state = regionService.findState("CO").orElseThrow()

        and: "a county created under that state"
        def createRequest = new CreateAdministrativeRegionRequest("Preserved County", state.id(), validCoordinates())
        AdministrativeRegion created = regionService.createAdministrativeRegion(createRequest, testAdminUser.id())
        track(created)

        verifyAll {
            created.level() == 2
            created.countryCode() == "US"
            created.stateCode() == "CO"
            created.timeZone() == "America/Denver"
        }

        when: "updating the region name and coordinates"
        def updateRequest = new UpdateAdministrativeRegionRequest("Preserved County Renamed", state.id(), validCoordinates())
        AdministrativeRegion updated = regionService.updateAdministrativeRegion(created.id(), updateRequest, testAdminUser.id())

        then: "level, countryCode, stateCode, and timeZone are preserved"
        verifyAll {
            updated.id() == created.id()
            updated.name() == "Preserved County Renamed"
            updated.level() == 2
            updated.countryCode() == "US"
            updated.stateCode() == "CO"
            updated.timeZone() == "America/Denver"
        }

        and: "reloading from the database confirms metadata is preserved in persistence"
        AdministrativeRegion reloaded = regionRepository.findById(created.id()).orElseThrow()
        verifyAll {
            reloaded.level() == 2
            reloaded.countryCode() == "US"
            reloaded.stateCode() == "CO"
            reloaded.timeZone() == "America/Denver"
        }
    }

    @Unroll
    def "RESOLVE | returns empty for invalid coordinates (#scenario)"() {
        when: "resolving out-of-bounds or NaN coordinates"
        Optional<RegionCoordinateResolution> result = regionService.resolveCoordinates(lat, lon)

        then: "empty optional is returned without exception"
        result.isEmpty()

        where:
        scenario                   | lat        | lon
        "latitude above 90"        | 95.0d      | -104.9903d
        "latitude below -90"       | -95.0d     | 0.0d
        "longitude above 180"      | 0.0d       | 185.0d
        "longitude far below -180" | 39.7392d   | -200.0d
        "longitude below -180"     | 0.0d       | -185.0d
        "NaN latitude"             | Double.NaN | -104.9903d
        "NaN longitude"            | 39.7392d   | Double.NaN
    }

    @Unroll
    def "RESOLVE | reads state #expectedState from region name #regionName when state code is missing"() {
        given: "a region covering the test point with null stateCode"
        createRegionWithMetadata(regionName, 1, null, timeZone, minLon, 30.0d, maxLon, 31.0d)

        when: "resolving coordinates inside that region"
        Optional<RegionCoordinateResolution> res = regionService.resolveCoordinates(30.5d, testLon)

        then: "the expected state name or code is resolved"
        verifyAll {
            res.isPresent()
            res.get().state() == expectedState
        }

        where:
        regionName               | timeZone          | minLon | maxLon | testLon || expectedState
        "Texas"                  | "America/Chicago" | -98.0d | -97.0d | -97.5d  || "TX"
        "CO State Region"        | "America/Denver"  | -96.0d | -95.0d | -95.5d  || "CO"
        "Custom Territory State" | "America/Denver"  | -94.0d | -93.0d | -93.5d  || "Custom Territory"
    }

    def "RESOLVE | returns empty when a covering region has a blank name and no metadata"() {
        given: "a region with blank name and null metadata"
        createRegionWithMetadata("   ", 1, null, null, -92.0d, 30.0d, -91.0d, 31.0d)

        when: "resolving coordinates inside that region"
        Optional<RegionCoordinateResolution> emptyRes = regionService.resolveCoordinates(30.5d, -91.5d)

        then: "empty optional is returned when all civic components are null"
        emptyRes.isEmpty()
    }

    @Unroll
    def "HIERARCHY | finds Colorado when searching by #scenario"() {
        when: "searching for the state"
        Optional<RegionSummary> found = regionService.findState(query)

        then: "Colorado is returned"
        verifyAll {
            found.isPresent()
            found.get().stateCode() == "CO"
        }

        where:
        scenario                   | query
        "uppercase state code"     | "CO"
        "lowercase state code"     | "co"
        "full state name"          | "Colorado"
        "partial state name prefix"| "Colo"
    }

    @Unroll
    def "HIERARCHY | returns no state when searching with #scenario"() {
        when: "searching for an invalid or missing state"
        Optional<RegionSummary> found = regionService.findState(query)

        then: "empty optional is returned"
        found.isEmpty()

        where:
        scenario            | query
        "non-existent code" | "ZZ"
        "blank string"      | "   "
        "null value"        | null
    }

    @Unroll
    def "HIERARCHY | lists all counties when state filter is #scenario"() {
        when: "querying counties with no state filter"
        Page<RegionSummary> counties = regionService.getCounties(stateFilter, Pageable.from(0, 100))

        then: "all level 2 counties are returned"
        verifyAll {
            !counties.content.isEmpty()
            counties.content.every { it.level() == 2 }
        }

        where:
        scenario       | stateFilter
        "null"         | null
        "blank spaces" | "   "
    }

    def "HIERARCHY | returns no counties for an unknown state"() {
        when: "querying counties with a non-existent state"
        Page<RegionSummary> noCounties = regionService.getCounties("ZZ", Pageable.from(0, 20))

        then: "empty page is returned"
        verifyAll {
            noCounties.content.isEmpty()
            noCounties.totalSize == 0L
        }
    }

    def "HIERARCHY | lists all cities in a state when no county is given"() {
        when: "querying cities for state CO directly"
        Page<RegionSummary> cities = regionService.getCities("CO", null, Pageable.from(0, 100))

        then: "cities for Colorado are returned"
        verifyAll {
            !cities.content.isEmpty()
            cities.content.every { it.level() == 3 && it.stateCode() == "CO" }
        }
    }

    @Unroll
    def "HIERARCHY | returns no cities when #scenario"() {
        when: "querying cities with an unknown state or county"
        Page<RegionSummary> cities = regionService.getCities(stateCode, countyName, Pageable.from(0, 20))

        then: "empty page is returned"
        verifyAll {
            cities.content.isEmpty()
            cities.totalSize == 0L
        }

        where:
        scenario                          | stateCode | countyName
        "state is unknown"                | "ZZ"      | null
        "state is unknown with county"    | "ZZ"      | "Denver"
        "county is unknown"               | "CO"      | "Nonexistent County"
    }

    def "HIERARCHY | lists all cities when neither state nor county is given"() {
        when: "querying cities with null state and null county"
        Page<RegionSummary> allCities = regionService.getCities(null, null, Pageable.from(0, 100))

        then: "all level 3 cities are returned"
        verifyAll {
            !allCities.content.isEmpty()
            allCities.content.every { it.level() == 3 }
        }
    }

    @Unroll
    def "HIERARCHY | finds Denver cities when querying by #scenario"() {
        when: "querying cities"
        Page<RegionSummary> cities = regionService.getCities(stateCode, countyName, Pageable.from(0, 100))

        then: "Denver cities are returned"
        verifyAll {
            !cities.content.isEmpty()
            cities.content.any { it.name().contains("Denver") }
        }

        where:
        scenario                  | stateCode | countyName
        "county name without state" | null    | "Denver County"
        "county name prefix"        | "CO"    | "Denver"
    }

    def "HIERARCHY | handles county names ending with Region without error"() {
        given: "an existing state and a county ending with Region"
        RegionSummary co = regionService.findState("CO").orElseThrow()
        AdministrativeRegion adamsCounty = dataBuilder.region().withName("Adams Region").withParent(co.id()).persist()
        track(adamsCounty)

        when: "querying cities with the stripped county name"
        Page<RegionSummary> normalizedMatchCities = regionService.getCities("CO", "Adams", Pageable.from(0, 20))

        then: "cities query returns successfully"
        normalizedMatchCities != null
    }

    def "HIERARCHY | returns no cities when county name does not match"() {
        when: "querying cities with a non-existent county"
        Page<RegionSummary> noCities = regionService.getCities("CO", "NonExistent", Pageable.from(0, 20))

        then: "empty page is returned"
        verifyAll {
            noCities.content.isEmpty()
            noCities.totalSize == 0L
        }
    }

    def "GEOID | should find backfilled Colorado seed regions by geoid and leave downtown cores null"() {
        when: "looking up Colorado state, counties, and cities by geoid"
        Optional<AdministrativeRegion> colorado = regionRepository.findByGeoid("08")
        Optional<AdministrativeRegion> denverCounty = regionRepository.findByGeoid("08031")
        Optional<AdministrativeRegion> elPasoCounty = regionRepository.findByGeoid("08041")
        Optional<AdministrativeRegion> arapahoeCounty = regionRepository.findByGeoid("08005")
        Optional<AdministrativeRegion> denverCity = regionRepository.findByGeoid("0820000")
        Optional<AdministrativeRegion> downtownCore = regionRepository.findById(UUID.fromString("a0000000-0000-0000-0000-000000000004"))

        then: "expected seed rows have matching geoids and downtown core stays null"
        verifyAll {
            colorado.isPresent()
            colorado.get().name() == "Colorado State Region"
            denverCounty.isPresent()
            denverCounty.get().name() == "Denver County Region"
            elPasoCounty.isPresent()
            elPasoCounty.get().name() == "El Paso County Region"
            arapahoeCounty.isPresent()
            arapahoeCounty.get().name() == "Arapahoe County Region"
            denverCity.isPresent()
            denverCity.get().name() == "Denver City"
            downtownCore.isPresent()
            downtownCore.get().geoid() == null
        }
    }

    def "HIERARCHY | should exclude level 3 independent cities from getCounties"() {
        given: "a state and a level 3 independent city whose parentRegionId points directly to the state"
        AdministrativeRegion state = createRegionWithMetadata("Virginia State", 1, "VA", "America/New_York", -79.0, 36.5, -75.0, 39.5)
        Polygon countyPoly = spatialMappingService.toPolygon([
                new Coordinates(-78.0, 37.0),
                new Coordinates(-77.5, 37.0),
                new Coordinates(-77.5, 37.5),
                new Coordinates(-78.0, 37.5),
                new Coordinates(-78.0, 37.0)
        ])
        AdministrativeRegion realCounty = regionRepository.save(new AdministrativeRegion(
                null, "Henrico County", state.id(), countyPoly, 2, "US", "VA", "America/New_York", "51087"
        ))
        track(realCounty)

        Polygon cityPoly = spatialMappingService.toPolygon([
                new Coordinates(-77.6, 37.4),
                new Coordinates(-77.4, 37.4),
                new Coordinates(-77.4, 37.6),
                new Coordinates(-77.6, 37.6),
                new Coordinates(-77.6, 37.4)
        ])
        AdministrativeRegion independentCity = regionRepository.save(new AdministrativeRegion(
                null, "Richmond City", state.id(), cityPoly, 3, "US", "VA", "America/New_York", "5167000"
        ))
        track(independentCity)

        when: "querying counties for the state"
        Page<RegionSummary> counties = regionService.getCounties("VA", Pageable.from(0, 100))

        then: "only the level 2 county is returned and the level 3 independent city is excluded"
        verifyAll {
            counties.content.size() == 1
            counties.content[0].id() == realCounty.id()
            counties.content.every { it.level() == 2 }
            !counties.content.any { it.id() == independentCity.id() }
        }
    }

    def "HIERARCHY | should return multi-county city for every overlapping county"() {
        given: "a state with two adjacent counties"
        AdministrativeRegion state = createRegionWithMetadata("Test Multi County State", 1, "MC", "America/Denver", -106.0, 38.0, -104.0, 40.0)
        Polygon countyAPoly = spatialMappingService.toPolygon([
                new Coordinates(-105.5, 39.0),
                new Coordinates(-105.0, 39.0),
                new Coordinates(-105.0, 39.5),
                new Coordinates(-105.5, 39.5),
                new Coordinates(-105.5, 39.0)
        ])
        AdministrativeRegion countyA = regionRepository.save(new AdministrativeRegion(
                null, "Alpha County", state.id(), countyAPoly, 2, "US", "MC", "America/Denver", "99001"
        ))
        track(countyA)

        Polygon countyBPoly = spatialMappingService.toPolygon([
                new Coordinates(-105.0, 39.0),
                new Coordinates(-104.5, 39.0),
                new Coordinates(-104.5, 39.5),
                new Coordinates(-105.0, 39.5),
                new Coordinates(-105.0, 39.0)
        ])
        AdministrativeRegion countyB = regionRepository.save(new AdministrativeRegion(
                null, "Beta County", state.id(), countyBPoly, 2, "US", "MC", "America/Denver", "99003"
        ))
        track(countyB)

        and: "a city whose parentRegionId is Alpha County but whose geometry spans both Alpha and Beta"
        Polygon cityPoly = spatialMappingService.toPolygon([
                new Coordinates(-105.2, 39.1),
                new Coordinates(-104.8, 39.1),
                new Coordinates(-104.8, 39.3),
                new Coordinates(-105.2, 39.3),
                new Coordinates(-105.2, 39.1)
        ])
        AdministrativeRegion sharedCity = regionRepository.save(new AdministrativeRegion(
                null, "Splitville City", countyA.id(), cityPoly, 3, "US", "MC", "America/Denver", "9950000"
        ))
        track(sharedCity)

        when: "querying cities in Alpha County and Beta County"
        Page<RegionSummary> alphaCities = regionService.getCities("MC", "Alpha County", Pageable.from(0, 100))
        Page<RegionSummary> betaCities = regionService.getCities("MC", "Beta County", Pageable.from(0, 100))

        then: "Splitville City is returned for both counties"
        verifyAll {
            alphaCities.content.any { it.id() == sharedCity.id() }
            betaCities.content.any { it.id() == sharedCity.id() }
        }
    }

    @Unroll
    def "HIERARCHY | finds #regionName by lookup term #query"() {
        given: "a DC or US territory level 1 region"
        createRegionWithMetadata(regionName, 1, expectedCode, timeZone, minLon, minLat, maxLon, maxLat)

        expect: "findState resolves it to the expected state code"
        regionService.findState(query).map { it.stateCode() }.orElse(null) == expectedCode

        where:
        regionName                                   | expectedCode | timeZone              | minLon | minLat | maxLon | maxLat | query
        "District of Columbia"                       | "DC"         | "America/New_York"    | -77.1  | 38.8   | -76.9  | 39.0   | "DC"
        "District of Columbia"                       | "DC"         | "America/New_York"    | -77.1  | 38.8   | -76.9  | 39.0   | "District of Columbia"
        "Puerto Rico"                                | "PR"         | "America/Puerto_Rico" | -67.3  | 17.9   | -65.2  | 18.5   | "PR"
        "Puerto Rico"                                | "PR"         | "America/Puerto_Rico" | -67.3  | 17.9   | -65.2  | 18.5   | "Puerto Rico"
        "United States Virgin Islands"               | "VI"         | "America/St_Thomas"   | -65.1  | 17.6   | -64.5  | 18.4   | "VI"
        "United States Virgin Islands"               | "VI"         | "America/St_Thomas"   | -65.1  | 17.6   | -64.5  | 18.4   | "Virgin Islands"
        "United States Virgin Islands"               | "VI"         | "America/St_Thomas"   | -65.1  | 17.6   | -64.5  | 18.4   | "United States Virgin Islands"
        "Guam"                                       | "GU"         | "Pacific/Guam"        | 144.6  | 13.2   | 145.0  | 13.7   | "GU"
        "Guam"                                       | "GU"         | "Pacific/Guam"        | 144.6  | 13.2   | 145.0  | 13.7   | "Guam"
        "American Samoa"                             | "AS"         | "Pacific/Pago_Pago"   | -170.9 | -14.4  | -170.5 | -14.2  | "AS"
        "American Samoa"                             | "AS"         | "Pacific/Pago_Pago"   | -170.9 | -14.4  | -170.5 | -14.2  | "American Samoa"
        "Commonwealth of the Northern Mariana Islands" | "MP"       | "Pacific/Saipan"      | 145.1  | 14.1   | 145.8  | 15.3   | "MP"
        "Commonwealth of the Northern Mariana Islands" | "MP"       | "Pacific/Saipan"      | 145.1  | 14.1   | 145.8  | 15.3   | "Northern Mariana Islands"
    }

    def "RESOLVE | resolves territory state code from name when state code is missing"() {
        given: "a territory region without a state code"
        createRegionWithMetadata("Puerto Rico", 1, null, "America/Puerto_Rico", -60.0, 10.0, -59.0, 11.0)

        when: "resolving coordinates inside that region"
        Optional<RegionCoordinateResolution> prRes = regionService.resolveCoordinates(10.5d, -59.5d)

        then: "Puerto Rico state code PR is resolved"
        verifyAll {
            prRes.isPresent()
            prRes.get().state() == "PR"
        }
    }

    private DefaultAdministrativeRegionService buildUnitService(
            AdministrativeRegionRepository regionRepo,
            UserRepository userRepo,
            ObjectMapper mapper,
            RegionUserRepository regionUserRepo = null
    ) {
        AuthorizationService unitAuth = new AuthorizationService(
                Mock(PermissionQueryRepository),
                userRepo,
                Mock(LocationRepository),
                Mock(BoundaryRepository),
                new GeometryFactory()
        )
        return new DefaultAdministrativeRegionService(
                regionRepo,
                regionUserRepo ?: Mock(RegionUserRepository),
                unitAuth,
                spatialMappingService,
                Mock(AuditService),
                Mock(JdbcOperations),
                mapper
        )
    }

    def "RESOLVE | should ignore blank city, county, and timezone names when resolving coordinates"() {
        given: "regions with blank city, county, and timezone names under a valid state"
        createRegionWithMetadata("Test Blank State", 1, "TB", "   ", -85.0, 34.0, -84.0, 35.0)
        createRegionWithMetadata("   ", 2, "TB", "   ", -84.9, 34.6, -84.1, 34.9)
        createRegionWithMetadata("   ", 3, "TB", "   ", -84.8, 34.65, -84.2, 34.85)

        when: "resolving coordinates inside the blank-metadata regions"
        Optional<RegionCoordinateResolution> res = regionService.resolveCoordinates(34.75d, -84.5d)

        then: "only the state code is populated and blank fields resolve to null"
        verifyAll {
            res.isPresent()
            res.get().state() == "TB"
            res.get().county() == null
            res.get().city() == null
            res.get().timeZone() == null
        }
    }

    def "HIERARCHY | should find a state by single-letter prefix"() {
        when: "finding a state using a single-letter query"
        Optional<RegionSummary> bySingleChar = regionService.findState("C")

        then: "a matching state is returned"
        bySingleChar.isPresent()
    }

    def "HIERARCHY | should match normalized county prefix when state filter is blank"() {
        given: "a state, a county with leading spaces, and a city inside that county"
        AdministrativeRegion state = createRegionWithMetadata("Test Blank State", 1, "TB", "   ", -85.0, 34.0, -84.0, 35.0)
        Polygon countyPoly = spatialMappingService.toPolygon([
                new Coordinates(-84.5, 34.1),
                new Coordinates(-84.3, 34.1),
                new Coordinates(-84.3, 34.3),
                new Coordinates(-84.5, 34.3),
                new Coordinates(-84.5, 34.1)
        ])
        AdministrativeRegion spacedCounty = regionRepository.save(new AdministrativeRegion(
                null, "  Spacedville Region", state.id(), countyPoly, 2, "US", "TB", "America/New_York", "98001"
        ))
        track(spacedCounty)
        AdministrativeRegion cityInSpaced = regionRepository.save(new AdministrativeRegion(
                null, "Spaced City", spacedCounty.id(), countyPoly, 3, "US", "TB", "America/New_York", "9850001"
        ))
        track(cityInSpaced)

        when: "querying cities with a blank state and a normalized county prefix"
        Page<RegionSummary> cities = regionService.getCities("   ", "Spaced", Pageable.from(0, 100))

        then: "the city inside the matching county is returned"
        cities.content.any { it.id() == cityInSpaced.id() }
    }

    @Unroll
    def "HIERARCHY | ranks #scenario county match first"() {
        given: "a state with exact, stripped-Region, and prefix counties and one city inside each"
        AdministrativeRegion state = createRegionWithMetadata("Priority State", 1, "QY", "America/New_York", -79.0, 35.0, -76.0, 38.0)
        Polygon polyA = spatialMappingService.toPolygon([
                new Coordinates(-78.8, 36.0), new Coordinates(-78.4, 36.0),
                new Coordinates(-78.4, 36.4), new Coordinates(-78.8, 36.4), new Coordinates(-78.8, 36.0)
        ])
        Polygon polyB = spatialMappingService.toPolygon([
                new Coordinates(-78.2, 36.0), new Coordinates(-77.8, 36.0),
                new Coordinates(-77.8, 36.4), new Coordinates(-78.2, 36.4), new Coordinates(-78.2, 36.0)
        ])
        Polygon polyC = spatialMappingService.toPolygon([
                new Coordinates(-77.6, 36.0), new Coordinates(-77.2, 36.0),
                new Coordinates(-77.2, 36.4), new Coordinates(-77.6, 36.4), new Coordinates(-77.6, 36.0)
        ])
        Polygon polyD = spatialMappingService.toPolygon([
                new Coordinates(-77.0, 36.0), new Coordinates(-76.6, 36.0),
                new Coordinates(-76.6, 36.4), new Coordinates(-77.0, 36.4), new Coordinates(-77.0, 36.0)
        ])
        Polygon polyE = spatialMappingService.toPolygon([
                new Coordinates(-76.5, 36.0), new Coordinates(-76.1, 36.0),
                new Coordinates(-76.1, 36.4), new Coordinates(-76.5, 36.4), new Coordinates(-76.5, 36.0)
        ])
        def adaExtended = track(regionRepository.save(new AdministrativeRegion(
                null, "Ada Extended", state.id(), polyA, 2, "US", "QY", "America/New_York", "97001"
        )))
        def adaRegion = track(regionRepository.save(new AdministrativeRegion(
                null, "Ada Region", state.id(), polyB, 2, "US", "QY", "America/New_York", "97002"
        )))
        def adaExact = track(regionRepository.save(new AdministrativeRegion(
                null, "Ada", state.id(), polyC, 2, "US", "QY", "America/New_York", "97003"
        )))
        def betaExtended = track(regionRepository.save(new AdministrativeRegion(
                null, "Beta Extended", state.id(), polyD, 2, "US", "QY", "America/New_York", "97004"
        )))
        def betaRegion = track(regionRepository.save(new AdministrativeRegion(
                null, "Beta Region", state.id(), polyE, 2, "US", "QY", "America/New_York", "97005"
        )))
        track(regionRepository.save(new AdministrativeRegion(
                null, "Ada Prefix Town", adaExtended.id(), polyA, 3, "US", "QY", "America/New_York", "9750001"
        )))
        track(regionRepository.save(new AdministrativeRegion(
                null, "Ada Stripped Town", adaRegion.id(), polyB, 3, "US", "QY", "America/New_York", "9750002"
        )))
        track(regionRepository.save(new AdministrativeRegion(
                null, "Ada Exact Town", adaExact.id(), polyC, 3, "US", "QY", "America/New_York", "9750003"
        )))
        track(regionRepository.save(new AdministrativeRegion(
                null, "Beta Prefix Town", betaExtended.id(), polyD, 3, "US", "QY", "America/New_York", "9750004"
        )))
        track(regionRepository.save(new AdministrativeRegion(
                null, "Beta Stripped Town", betaRegion.id(), polyE, 3, "US", "QY", "America/New_York", "9750005"
        )))

        when: "querying cities by county term"
        Page<RegionSummary> cities = regionService.getCities("QY", queryTerm, Pageable.from(0, 20))

        then: "the expected ranked county's city is returned"
        cities.content*.name() == [expectedCityName]

        where:
        scenario                   | queryTerm | expectedCityName
        "exact over stripped"      | "Ada"     | "Ada Exact Town"
        "stripped over prefix"     | "Beta"    | "Beta Stripped Town"
        "prefix match"             | "Ada Ext" | "Ada Prefix Town"
    }

    def "UNIT | should return 404 when deleteAdministrativeRegion removes zero rows"() {
        given: "a region that does not exist when atomic delete executes"
        AdministrativeRegionRepository mockRegionRepo = Mock(AdministrativeRegionRepository)
        UserRepository mockUserRepo = Mock(UserRepository)
        ObjectMapper mockMapper = Mock(ObjectMapper)
        DefaultAdministrativeRegionService unitService = buildUnitService(mockRegionRepo, mockUserRepo, mockMapper)

        UUID actorId = UUID.randomUUID()
        UUID regionId = UUID.randomUUID()
        User admin = dataBuilder.user().asAdmin().build().withId(actorId)

        mockUserRepo.findById(actorId) >> Optional.of(admin)
        mockRegionRepo.deleteAndReturnName(regionId) >> Optional.empty()

        when: "deleting the region"
        unitService.deleteAdministrativeRegion(regionId, actorId)

        then: "404 Not Found is thrown"
        HttpStatusException delEx = thrown()
        delEx.status == HttpStatus.NOT_FOUND
    }

    def "UNIT | should return 500 when deleteAdministrativeRegion metadata serialization fails"() {
        given: "an object mapper that throws IOException when writing metadata"
        AdministrativeRegionRepository mockRegionRepo = Mock(AdministrativeRegionRepository)
        UserRepository mockUserRepo = Mock(UserRepository)
        ObjectMapper failingMapper = Mock(ObjectMapper) {
            writeValueAsString(_) >> { throw new IOException("JSON write failed") }
        }
        DefaultAdministrativeRegionService unitService = buildUnitService(mockRegionRepo, mockUserRepo, failingMapper)

        UUID actorId = UUID.randomUUID()
        UUID regionId = UUID.randomUUID()
        User admin = dataBuilder.user().asAdmin().build().withId(actorId)

        mockUserRepo.findById(actorId) >> Optional.of(admin)
        mockRegionRepo.deleteAndReturnName(regionId) >> Optional.of("Unit Region")

        when: "deleting the region"
        unitService.deleteAdministrativeRegion(regionId, actorId)

        then: "500 Internal Server Error is thrown"
        HttpStatusException jsonEx = thrown()
        jsonEx.status == HttpStatus.INTERNAL_SERVER_ERROR
    }

    @Unroll
    def "UNIT | should return empty optional from resolveCoordinates for #scenario"() {
        given: "a repository returning empty or blank covering regions"
        AdministrativeRegionRepository mockRegionRepo = Mock(AdministrativeRegionRepository)
        DefaultAdministrativeRegionService unitService = buildUnitService(mockRegionRepo, Mock(UserRepository), Mock(ObjectMapper))
        mockRegionRepo.findCoveringRegions(lat, -105.0d) >> coveringRegions

        when: "resolving coordinates"
        Optional<RegionCoordinateResolution> res = unitService.resolveCoordinates(lat, -105.0d)

        then: "empty optional is returned"
        res.isEmpty()

        where:
        scenario                   | lat   | coveringRegions
        "null covering list"       | 39.0d | null
        "regions with blank names" | 40.0d | [
                new CoveringRegion(UUID.randomUUID(), null, null, "US", null, null),
                new CoveringRegion(UUID.randomUUID(), null, 3, "US", null, null),
                new CoveringRegion(UUID.randomUUID(), "   ", 3, "US", null, null),
                new CoveringRegion(UUID.randomUUID(), null, 2, "US", null, null),
                new CoveringRegion(UUID.randomUUID(), "  ", 2, "US", null, null),
                new CoveringRegion(UUID.randomUUID(), null, 1, "US", "  ", null),
                new CoveringRegion(UUID.randomUUID(), "  ", 1, "US", "  ", "  ")
        ]
    }

    def "UNIT | should resolve timezone when covering region only has a timezone"() {
        given: "a covering region with only a timezone populated"
        AdministrativeRegionRepository mockRegionRepo = Mock(AdministrativeRegionRepository)
        DefaultAdministrativeRegionService unitService = buildUnitService(mockRegionRepo, Mock(UserRepository), Mock(ObjectMapper))
        mockRegionRepo.findCoveringRegions(41.0d, -105.0d) >> [
                new CoveringRegion(UUID.randomUUID(), null, 1, "US", null, "America/Denver")
        ]

        when: "resolving coordinates"
        Optional<RegionCoordinateResolution> tzOnlyRes = unitService.resolveCoordinates(41.0d, -105.0d)

        then: "the timezone is returned"
        verifyAll {
            tzOnlyRes.isPresent()
            tzOnlyRes.get().timeZone() == "America/Denver"
        }
    }

    def "UNIT | should return empty page when getCities finds no matching county"() {
        given: "a repository returning no matching county ID"
        AdministrativeRegionRepository mockRegionRepo = Mock(AdministrativeRegionRepository)
        DefaultAdministrativeRegionService unitService = buildUnitService(mockRegionRepo, Mock(UserRepository), Mock(ObjectMapper))
        mockRegionRepo.findMatchingCountyIdAnyState("Denver", "Denver%") >> Optional.empty()

        when: "querying cities by county name"
        Page<RegionSummary> cities = unitService.getCities(null, "Denver", Pageable.from(0, 20))

        then: "an empty page is returned"
        verifyAll {
            cities.content.isEmpty()
            cities.totalSize == 0L
        }
    }

    def "UNIT | should return empty page when getCities receives blank filters"() {
        given: "no level-3 cities in the repository"
        AdministrativeRegionRepository mockRegionRepo = Mock(AdministrativeRegionRepository)
        DefaultAdministrativeRegionService unitService = buildUnitService(mockRegionRepo, Mock(UserRepository), Mock(ObjectMapper))
        Pageable expected = Pageable.from(0, 20)
        mockRegionRepo.findSummariesByLevel(3, expected) >> Page.of([], expected, 0L)

        when: "querying cities with blank state and county filters"
        Page<RegionSummary> cities = unitService.getCities("   ", "   ", null)

        then: "an empty page is returned"
        verifyAll {
            cities.content.isEmpty()
            cities.totalSize == 0L
        }
    }

    @Unroll
    def "UNIT | should find state using term query fallback by #lookupType"() {
        given: "a direct code lookup miss and a term query match"
        AdministrativeRegionRepository mockRegionRepo = Mock(AdministrativeRegionRepository)
        DefaultAdministrativeRegionService unitService = buildUnitService(mockRegionRepo, Mock(UserRepository), Mock(ObjectMapper))
        RegionSummary match = new RegionSummary(UUID.randomUUID(), "Fallback State", null, 1, "US", "ZZ", null, null)
        mockRegionRepo.findFirstSummaryByLevelAndStateCode(1, query) >> Optional.empty()
        mockRegionRepo.findStateByTerm(query, "${query}%") >> Optional.of(match)

        when: "finding the state"
        Optional<RegionSummary> result = unitService.findState(query)

        then: "the matching state is found"
        verifyAll {
            result.isPresent()
            result.get() == match
        }

        where:
        lookupType   | query
        "state code" | "ZZ"
        "state name" | "Fallback State"
    }

    /********** Region User Membership & Specialist Lookups **********/

    def "MEMBERS | global admin can add, list, get, update, and delete region members"() {
        given: "an administrative region with a backup director and an eligible member"
        AdministrativeRegion region = dataBuilder.region().withName("Membership Region").persist()
        User backupDirector = dataBuilder.user().asDirector().persist()
        dataBuilder.regionUser().asRegionDirector(backupDirector, region).persist()
        User member = dataBuilder.user().asDirector().persist()

        when: "adding the member via AdministrativeRegionService"
        RegionUser created = regionService.addRegionUser(
                new CreateRegionUserRequest(member.id(), region.id(), RegionUserRole.REGION_AGENT),
                testAdminUser.id()
        )
        trackRegionUser(member.id(), region.id())

        then: "the membership is saved and readable"
        List<RegionUser> members = regionService.getRegionMembers(region.id(), testAdminUser.id())
        Optional<RegionUser> fetched = regionService.getRegionUser(member.id(), region.id(), testAdminUser.id())
        verifyAll {
            created.id() == new RegionUserId(member.id(), region.id())
            created.role() == RegionUserRole.REGION_AGENT
            members.size() == 2
            members.any { it.id() == created.id() }
            fetched.isPresent()
            fetched.get().role() == RegionUserRole.REGION_AGENT
        }

        when: "updating the member role"
        RegionUser updated = regionService.updateRegionUser(
                member.id(),
                region.id(),
                new UpdateRegionUserRequest(RegionUserRole.REGION_DIRECTOR),
                testAdminUser.id()
        )

        then: "the updated role is returned"
        updated.role() == RegionUserRole.REGION_DIRECTOR

        when: "deleting the member"
        regionService.deleteRegionUser(member.id(), region.id(), testAdminUser.id())

        then: "the membership is removed while the backup director remains"
        regionService.getRegionMembers(region.id(), testAdminUser.id())*.id() == [new RegionUserId(backupDirector.id(), region.id())]
    }

    @Unroll
    def "MEMBERS | #actorLabel gets #expectedStatus on #operation for missing or unauthorized region"(
            String actorLabel,
            TestPersonas.Persona actor,
            String operation,
            HttpStatus expectedStatus
    ) {
        given: "a non-existent region ID and target user"
        UUID missingRegionId = UUID.randomUUID()
        UUID targetUserId = TestPersonas.VICTOR_VOLUNTEER.id

        when: "calling the membership operation"
        switch (operation) {
            case "getRegionMembers" -> regionService.getRegionMembers(missingRegionId, actor.id)
            case "addRegionUser" -> regionService.addRegionUser(
                    new CreateRegionUserRequest(targetUserId, missingRegionId, RegionUserRole.REGION_AGENT),
                    actor.id
            )
            case "updateRegionUser" -> regionService.updateRegionUser(
                    targetUserId,
                    missingRegionId,
                    new UpdateRegionUserRequest(RegionUserRole.REGION_DIRECTOR),
                    actor.id
            )
            case "deleteRegionUser" -> regionService.deleteRegionUser(targetUserId, missingRegionId, actor.id)
        }

        then: "authorization runs before existence checks so unauthorized callers get 403 before 404"
        HttpStatusException ex = thrown()
        ex.status == expectedStatus

        where:
        [actorSpec, operation] << [
                [
                        [label: "standard user", persona: TestPersonas.VICTOR_VOLUNTEER, status: HttpStatus.FORBIDDEN],
                        [label: "region agent", persona: TestPersonas.CONNIE_COUNTY_AGENT, status: HttpStatus.FORBIDDEN],
                        [label: "unrelated director", persona: TestPersonas.DANIEL_COUNTY_DIRECTOR, status: HttpStatus.FORBIDDEN],
                        [label: "global admin", persona: TestPersonas.SARAH_ADMIN, status: HttpStatus.NOT_FOUND]
                ],
                ["getRegionMembers", "addRegionUser", "updateRegionUser", "deleteRegionUser"]
        ].combinations()
        actorLabel = actorSpec.label
        actor = actorSpec.persona
        expectedStatus = actorSpec.status
    }

    def "MEMBERS | addRegionUser throws 409 CONFLICT when membership already exists"() {
        given: "an existing region membership"
        AdministrativeRegion region = dataBuilder.region().withName("Duplicate Membership Region").persist()
        User member = dataBuilder.user().asAgent().persist()
        regionService.addRegionUser(new CreateRegionUserRequest(member.id(), region.id(), RegionUserRole.REGION_AGENT), testAdminUser.id())
        trackRegionUser(member.id(), region.id())

        when: "adding the same user to the same region again"
        regionService.addRegionUser(new CreateRegionUserRequest(member.id(), region.id(), RegionUserRole.REGION_DIRECTOR), testAdminUser.id())

        then: "HTTP 409 Conflict is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.CONFLICT
    }

    @Unroll
    def "MEMBERS | addRegionUser throws 404 NOT_FOUND when target user #scenario"() {
        given: "an administrative region and target user ID"
        AdministrativeRegion region = dataBuilder.region().withName("Missing Target User Region").persist()
        UUID targetUserId = isSoftDeleted
                ? dataBuilder.user().asAgent().withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC)).persist().id()
                : UUID.randomUUID()

        when: "adding the target user to the region"
        regionService.addRegionUser(new CreateRegionUserRequest(targetUserId, region.id(), RegionUserRole.REGION_AGENT), testAdminUser.id())

        then: "HTTP 404 Not Found is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.NOT_FOUND

        where:
        scenario          | isSoftDeleted
        "does not exist"  | false
        "is soft-deleted" | true
    }

    def "MEMBERS | getRegionUser allows self-view and region director, and rejects unauthorized viewers"() {
        given: "a region with a director and an agent"
        AdministrativeRegion region = dataBuilder.region().withName("View Auth Region").persist()
        User director = dataBuilder.user().asDirector().persist()
        User agent = dataBuilder.user().asAgent().persist()
        dataBuilder.regionUser().asRegionDirector(director, region).persist()
        dataBuilder.regionUser().asRegionAgent(agent, region).persist()

        expect: "self-view and region director view succeed"
        verifyAll {
            regionService.getRegionUser(agent.id(), region.id(), agent.id()).isPresent()
            regionService.getRegionUser(agent.id(), region.id(), director.id()).isPresent()
        }

        when: "an unrelated user tries to view the membership"
        regionService.getRegionUser(agent.id(), region.id(), TestPersonas.VICTOR_VOLUNTEER.id)

        then: "403 Forbidden is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.FORBIDDEN
    }

    def "COVERAGE | findCoveringRegions and findMostSpecificRegion return ordered covering regions"() {
        when: "looking up covering regions for downtown Denver"
        List<CoveringRegion> covering = regionService.findCoveringRegions(39.7450d, -104.9920d)
        Optional<CoveringRegion> mostSpecific = regionService.findMostSpecificRegion(39.7450d, -104.9920d)

        then: "covering regions are ordered from most specific to broadest"
        verifyAll {
            !covering.isEmpty()
            mostSpecific.isPresent()
            mostSpecific.get() == covering.first()
            covering.first().level() >= covering.last().level()
        }
    }

    @Unroll
    def "COVERAGE | returns empty for #scenario"() {
        expect: "both covering lookup methods return empty"
        verifyAll {
            regionService.findCoveringRegions(lat, lon).isEmpty()
            regionService.findMostSpecificRegion(lat, lon).isEmpty()
        }

        where:
        scenario           | lat        | lon
        "outside coverage" | 89.0d      | -140.0d
        "invalid lat > 90" | 91.0d      | 0.0d
        "invalid lon > 180"| 0.0d       | 181.0d
        "NaN lat"          | Double.NaN | -105.0d
    }

    def "SPECIALISTS | findSpecialistsForRegion orders agents before directors and excludes deleted or demoted users"() {
        given: "an isolated region with active agent, active director, deleted agent, and demoted standard user"
        AdministrativeRegion region = createRegionWithMetadata("Specialist Filter Region", 3, "ZZ", "America/Denver", -10.0d, 10.0d, -9.0d, 11.0d)
        User activeDirector = dataBuilder.user().asDirector().persist()
        User activeAgent = dataBuilder.user().asAgent().persist()
        User deletedAgent = dataBuilder.user().asAgent().withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC)).persist()
        User demotedUser = dataBuilder.user().withRole(UserRole.STANDARD_USER).persist()

        dataBuilder.regionUser().asRegionDirector(activeDirector, region).persist()
        dataBuilder.regionUser().asRegionAgent(activeAgent, region).persist()
        dataBuilder.regionUser().asRegionAgent(deletedAgent, region).persist()
        dataBuilder.regionUser().asRegionAgent(demotedUser, region).persist()

        when: "finding specialists for the region"
        List<RegionSpecialist> specialists = regionService.findSpecialistsForRegion(region.id())

        then: "only active agent and director are returned, with agent ordered first and distance 0.0"
        verifyAll {
            specialists.size() == 2
            specialists[0].userId() == activeAgent.id()
            specialists[0].regionRole() == RegionUserRole.REGION_AGENT
            specialists[0].regionId() == region.id()
            specialists[0].regionName() == "Specialist Filter Region"
            specialists[0].regionLevel() == 3
            specialists[0].distanceMeters() == 0.0d
            specialists[1].userId() == activeDirector.id()
            specialists[1].regionRole() == RegionUserRole.REGION_DIRECTOR
        }
    }

    def "SPECIALISTS | findNearestSpecialists prioritizes local covering staffed regions over closer unstaffed or outside regions"() {
        given: "an isolated area with covering staffed state/city regions, unstaffed covering regions, and an outside nearby staffed region"
        AdministrativeRegion coveringState = createRegionWithMetadata("Iso Covering State", 1, "IS", "America/Denver", 20.0d, 20.0d, 22.0d, 22.0d)
        AdministrativeRegion coveringCity = createRegionWithMetadata("Iso Covering City", 3, "IS", "America/Denver", 20.4d, 20.4d, 20.6d, 20.6d)
        AdministrativeRegion unstaffedCovering = createRegionWithMetadata("Iso Unstaffed Covering", 3, "IS", "America/Denver", 20.45d, 20.45d, 20.55d, 20.55d)
        AdministrativeRegion unstaffedOutsideCovering = createRegionWithMetadata("Iso Unstaffed Outside", 3, "IS", "America/Denver", 22.45d, 20.45d, 22.55d, 20.55d)
        AdministrativeRegion outsideNearby = createRegionWithMetadata("Iso Nearby Region", 3, "IS", "America/Denver", 22.2d, 20.4d, 22.4d, 20.6d)

        User stateDirector = dataBuilder.user().asDirector().persist()
        User cityAgent = dataBuilder.user().asAgent().persist()
        User nearbyAgent = dataBuilder.user().asAgent().persist()
        User deletedCityAgent = dataBuilder.user().asAgent().withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC)).persist()
        User demotedCityUser = dataBuilder.user().withRole(UserRole.STANDARD_USER).persist()

        dataBuilder.regionUser().asRegionDirector(stateDirector, coveringState).persist()
        dataBuilder.regionUser().asRegionAgent(cityAgent, coveringCity).persist()
        dataBuilder.regionUser().asRegionAgent(deletedCityAgent, coveringCity).persist()
        dataBuilder.regionUser().asRegionAgent(demotedCityUser, coveringCity).persist()
        dataBuilder.regionUser().asRegionAgent(nearbyAgent, outsideNearby).persist()

        when: "finding nearest specialists inside coveringCity and unstaffedCovering"
        List<RegionSpecialist> insideResults = regionService.findNearestSpecialists(20.5d, 20.5d, 50)

        then: "covering city agent comes before covering state director, both ahead of non-covering nearby agent, and unstaffed covering region is skipped"
        int cityIdx = insideResults.findIndexOf { it.userId() == cityAgent.id() }
        int stateIdx = insideResults.findIndexOf { it.userId() == stateDirector.id() }
        int nearbyIdx = insideResults.findIndexOf { it.userId() == nearbyAgent.id() }
        verifyAll {
            cityIdx >= 0
            stateIdx > cityIdx
            nearbyIdx > stateIdx
            insideResults[cityIdx].distanceMeters() == 0.0d
            insideResults[stateIdx].distanceMeters() == 0.0d
            insideResults[nearbyIdx].distanceMeters() > 0.0d
            !insideResults.any { it.regionId() == unstaffedCovering.id() }
            !insideResults.any { it.userId() in [deletedCityAgent.id(), demotedCityUser.id()] }
        }

        when: "finding nearest specialists inside unstaffedOutsideCovering near outsideNearby"
        List<RegionSpecialist> outsideResults = regionService.findNearestSpecialists(20.5d, 22.5d, 1)

        then: "unstaffed covering region is skipped and fallback returns the closest staffed region with positive distance"
        verifyAll {
            outsideResults.size() == 1
            outsideResults[0].userId() == nearbyAgent.id()
            outsideResults[0].regionId() != unstaffedOutsideCovering.id()
            outsideResults[0].distanceMeters() > 0.0d
        }
    }

    @Unroll
    def "SPECIALISTS | findNearestSpecialists clamps limit #requestedLimit to #expectedLimit"() {
        given: "a mocked RegionUserRepository"
        RegionUserRepository mockRegionUserRepo = Mock(RegionUserRepository)
        DefaultAdministrativeRegionService unitService = buildUnitService(
                Mock(AdministrativeRegionRepository),
                Mock(UserRepository),
                Mock(ObjectMapper),
                mockRegionUserRepo
        )

        when: "calling findNearestSpecialists with valid coordinates"
        unitService.findNearestSpecialists(39.7d, -104.9d, requestedLimit)

        then: "the limit is clamped between 1 and 50"
        1 * mockRegionUserRepo.findNearestActiveSpecialists(39.7d, -104.9d, expectedLimit) >> []

        where:
        requestedLimit    || expectedLimit
        Integer.MIN_VALUE || 1
        -10               || 1
        0                 || 1
        1                 || 1
        10                || 10
        50                || 50
        200               || 50
        Integer.MAX_VALUE || 50
    }

    @Unroll
    def "SPECIALISTS | findNearestSpecialists returns empty for invalid coordinates (#scenario)"() {
        given: "a mocked RegionUserRepository"
        RegionUserRepository mockRegionUserRepo = Mock(RegionUserRepository)
        DefaultAdministrativeRegionService unitService = buildUnitService(
                Mock(AdministrativeRegionRepository),
                Mock(UserRepository),
                Mock(ObjectMapper),
                mockRegionUserRepo
        )

        when: "calling findNearestSpecialists with invalid coordinates"
        List<RegionSpecialist> result = unitService.findNearestSpecialists(lat, lon, 10)

        then: "an empty list is returned without querying the repository"
        0 * mockRegionUserRepo.findNearestActiveSpecialists(_, _, _)
        result.isEmpty()

        where:
        scenario        | lat                      | lon
        "lat > 90"      | 95.0d                    | -104.9d
        "lat < -90"     | -95.0d                   | -104.9d
        "lon > 180"     | 39.7d                    | 185.0d
        "lon < -180"    | 39.7d                    | -185.0d
        "lat NaN"       | Double.NaN               | -104.9d
        "lon NaN"       | 39.7d                    | Double.NaN
        "lat +Infinity" | Double.POSITIVE_INFINITY | -104.9d
        "lat -Infinity" | Double.NEGATIVE_INFINITY | -104.9d
        "lon +Infinity" | 39.7d                    | Double.POSITIVE_INFINITY
        "lon -Infinity" | 39.7d                    | Double.NEGATIVE_INFINITY
    }

    @Unroll
    def "HIERARCHY | updateAdministrativeRegion rejects #hopCount-hop cycle with 400 BAD_REQUEST"() {
        given: "a #hopCount-hop chain of administrative regions"
        List<AdministrativeRegion> chain = []
        AdministrativeRegion previous = null
        (1..hopCount).each { int idx ->
            previous = dataBuilder.region()
                    .withName("Svc Reg Hop ${hopCount}-${idx} ${UUID.randomUUID().toString().take(6)}")
                    .withParent(previous)
                    .persist()
            chain.add(previous)
        }
        AdministrativeRegion root = chain.first()
        AdministrativeRegion leaf = chain.last()

        when: "moving root under leaf"
        regionService.updateAdministrativeRegion(
                root.id(),
                new UpdateAdministrativeRegionRequest(root.name(), leaf.id(), validCoordinates()),
                testAdminUser.id()
        )

        then: "400 Bad Request is thrown and root parentRegionId stays null"
        HttpStatusException ex = thrown()
        verifyAll {
            ex.status == HttpStatus.BAD_REQUEST
            regionRepository.findById(root.id()).orElseThrow().parentRegionId() == null
        }

        where:
        hopCount << [1, 2, 3, 4]
    }

    def "HIERARCHY | isAncestor handles missing parents and pre-existing cycles cleanly"() {
        given: "a corrupt 2-node region cycle injected via raw SQL and an unrelated region"
        def cycleA = dataBuilder.region().withName("Reg Cycle A").persist()
        def cycleB = dataBuilder.region().withName("Reg Cycle B").withParent(cycleA).persist()
        def unrelated = dataBuilder.region().withName("Reg Unrelated").persist()
        try (Connection conn = rawDataSource.connection;
             PreparedStatement ps = conn.prepareStatement("UPDATE administrative_regions SET parent_region_id = ? WHERE id = ?")) {
            ps.setObject(1, cycleB.id())
            ps.setObject(2, cycleA.id())
            ps.executeUpdate()
        }

        when: "checking isAncestor on a missing parent and across the pre-existing cycle"
        boolean missingParentResult = regionRepository.isAncestor(cycleA.id(), UUID.randomUUID())
        boolean cycleWalkResult = regionRepository.isAncestor(unrelated.id(), cycleA.id())
        AdministrativeRegion updated = regionService.updateAdministrativeRegion(
                cycleA.id(),
                new UpdateAdministrativeRegionRequest("Reg Cycle A Edited", cycleB.id(), validCoordinates()),
                testAdminUser.id()
        )

        then: "queries terminate cleanly and routine update keeping existing parent succeeds"
        verifyAll {
            !missingParentResult
            !cycleWalkResult
            updated.name() == "Reg Cycle A Edited"
            updated.parentRegionId() == cycleB.id()
        }
    }

    def "HIERARCHY | updateAdministrativeRegion returns 404 when both target region and parent are missing"() {
        when: "updating a missing region ID with a missing parentRegionId"
        regionService.updateAdministrativeRegion(
                UUID.randomUUID(),
                new UpdateAdministrativeRegionRequest("Missing Target", UUID.randomUUID(), validCoordinates()),
                testAdminUser.id()
        )

        then: "404 Not Found is returned before parent validation"
        HttpStatusException missingEx = thrown()
        missingEx.status == HttpStatus.NOT_FOUND
    }

    private static final String REGION_CYCLE_SQL = """
        WITH RECURSIVE walk (id, parent_region_id, path, has_cycle) AS (
            SELECT id, parent_region_id, ARRAY[id], FALSE FROM administrative_regions WHERE parent_region_id IS NOT NULL
            UNION ALL
            SELECT r.id, r.parent_region_id, w.path || r.id, r.id = ANY(w.path)
            FROM administrative_regions r JOIN walk w ON r.id = w.parent_region_id WHERE NOT w.has_cycle
        )
        SELECT EXISTS (SELECT 1 FROM walk WHERE has_cycle)
    """

    private void verifyOpposingRegionReparentRound(int round) {
        def regA = dataBuilder.region().withName("Svc Race Reg A ${round}").persist()
        def regB = dataBuilder.region().withName("Svc Race Reg B ${round}").persist()
        List<HttpStatus> statuses = runConcurrentStatusPair(
                {
                    regionService.updateAdministrativeRegion(
                            regA.id(),
                            new UpdateAdministrativeRegionRequest(regA.name(), regB.id(), validCoordinates()),
                            testAdminUser.id()
                    )
                    return HttpStatus.OK
                },
                {
                    regionService.updateAdministrativeRegion(
                            regB.id(),
                            new UpdateAdministrativeRegionRequest(regB.name(), regA.id(), validCoordinates()),
                            testAdminUser.id()
                    )
                    return HttpStatus.OK
                }
        )
        boolean hasCycle = queryBoolean(REGION_CYCLE_SQL)
        verifyAll {
            statuses.count { it == HttpStatus.OK } == 1
            statuses.count { it == HttpStatus.BAD_REQUEST } == 1
            !hasCycle
        }
    }

    def "HIERARCHY | concurrent updateAdministrativeRegion calls never commit a cycle"() {
        expect: "across 10 concurrent rounds, opposing reparents leave zero cycles in PostgreSQL"
        (1..10).each { int round ->
            verifyOpposingRegionReparentRound(round)
        }
    }

    @Unroll
    def "J4-1 | #actorType #method assigning REGION_DIRECTOR to #targetSystemRole returns #expectedStatus"() {
        given: "a region, an eligible actor, and a target user with role #targetSystemRole"
        AdministrativeRegion region = dataBuilder.region().withName("Svc J4-1 ${actorType} ${method} ${targetSystemRole}").persist()
        User directorActor = dataBuilder.user().asDirector().persist()
        dataBuilder.regionUser().asRegionDirector(directorActor, region).persist()
        User targetUser = dataBuilder.user().withRole(targetSystemRole).persist()
        if (method == "updateRegionUser") {
            dataBuilder.regionUser().asRegionAgent(targetUser, region).persist()
        }
        UUID actorId = actorType == "GLOBAL_ADMIN" ? testAdminUser.id() : directorActor.id()

        when: "assigning REGION_DIRECTOR via #method"
        HttpStatus actualStatus
        RegionUser result = null
        try {
            result = method == "addRegionUser"
                    ? regionService.addRegionUser(new CreateRegionUserRequest(targetUser.id(), region.id(), RegionUserRole.REGION_DIRECTOR), actorId)
                    : regionService.updateRegionUser(targetUser.id(), region.id(), new UpdateRegionUserRequest(RegionUserRole.REGION_DIRECTOR), actorId)
            actualStatus = HttpStatus.OK
            if (method == "addRegionUser") {
                trackRegionUser(targetUser.id(), region.id())
            }
        } catch (HttpStatusException ex) {
            actualStatus = ex.status
        }

        then: "eligibility matches #expectedStatus and persisted state is consistent"
        RegionUser persisted = regionUserRepository.findById(new RegionUserId(targetUser.id(), region.id())).orElse(null)
        verifyAll {
            actualStatus == expectedStatus
            if (expectedStatus == HttpStatus.OK) {
                result != null
                result.role() == RegionUserRole.REGION_DIRECTOR
                persisted != null
                persisted.role() == RegionUserRole.REGION_DIRECTOR
            } else if (method == "addRegionUser") {
                persisted == null
            } else {
                persisted != null
                persisted.role() == RegionUserRole.REGION_AGENT
            }
        }

        where:
        [actorType, method, targetSystemRole] << [
                ["GLOBAL_ADMIN", "REGION_DIRECTOR"],
                ["addRegionUser", "updateRegionUser"],
                UserRole.values().toList()
        ].combinations()
        expectedStatus = targetSystemRole.canBeRegionDirector() ? HttpStatus.OK : HttpStatus.BAD_REQUEST
    }

    @Unroll
    def "J4-3 | #actorType gets 409 CONFLICT when calling #operation on sole active REGION_DIRECTOR"() {
        given: "a region with one active REGION_DIRECTOR"
        AdministrativeRegion region = dataBuilder.region().withName("Svc Sole Dir ${actorType} ${operation}").persist()
        User director = dataBuilder.user().asDirector().persist()
        dataBuilder.regionUser().asRegionDirector(director, region).persist()
        UUID actorId = actorType == "self" ? director.id() : testAdminUser.id()

        when: "attempting to demote or remove the sole active director"
        if (operation == "deleteRegionUser") {
            regionService.deleteRegionUser(director.id(), region.id(), actorId)
        } else {
            regionService.updateRegionUser(
                    director.id(),
                    region.id(),
                    new UpdateRegionUserRequest(RegionUserRole.REGION_AGENT),
                    actorId
            )
        }

        then: "409 CONFLICT is thrown and the director assignment remains"
        HttpStatusException ex = thrown()
        verifyAll {
            ex.status == HttpStatus.CONFLICT
            regionUserRepository.findById(new RegionUserId(director.id(), region.id())).orElseThrow().role() == RegionUserRole.REGION_DIRECTOR
        }

        where:
        [actorType, operation] << [
                ["self", "GLOBAL_ADMIN"],
                ["updateRegionUser", "deleteRegionUser"]
        ].combinations()
    }

    @Unroll
    def "J4-3 | concurrent #operation calls never remove or demote the last active REGION_DIRECTOR"() {
        expect: "across 10 concurrent rounds, only one director leaves and one remains active"
        (1..10).each { int round ->
            AdministrativeRegion region = dataBuilder.region().withName("Svc Sole Dir Race ${operation} ${round}").persist()
            User directorA = dataBuilder.user().asDirector().persist()
            User directorB = dataBuilder.user().asDirector().persist()
            dataBuilder.regionUser().asRegionDirector(directorA, region).persist()
            dataBuilder.regionUser().asRegionDirector(directorB, region).persist()

            List<HttpStatus> statuses = runConcurrentStatusPair(
                    {
                        if (operation == "deleteRegionUser") {
                            regionService.deleteRegionUser(directorA.id(), region.id(), directorA.id())
                        } else {
                            regionService.updateRegionUser(
                                    directorA.id(),
                                    region.id(),
                                    new UpdateRegionUserRequest(RegionUserRole.REGION_AGENT),
                                    directorA.id()
                            )
                        }
                        return HttpStatus.OK
                    },
                    {
                        if (operation == "deleteRegionUser") {
                            regionService.deleteRegionUser(directorB.id(), region.id(), directorB.id())
                        } else {
                            regionService.updateRegionUser(
                                    directorB.id(),
                                    region.id(),
                                    new UpdateRegionUserRequest(RegionUserRole.REGION_AGENT),
                                    directorB.id()
                            )
                        }
                        return HttpStatus.OK
                    }
            )
            int remainingDirectors = regionUserRepository.findByIdRegionId(region.id())
                    .count { it.role() == RegionUserRole.REGION_DIRECTOR }
            verifyAll {
                statuses.count { it == HttpStatus.OK } == 1
                statuses.count { it == HttpStatus.CONFLICT } == 1
                remainingDirectors == 1
            }
        }

        where:
        operation << ["deleteRegionUser", "updateRegionUser"]
    }

    /********** Country-Neutral Region Summaries & Resolution **********/

    private AdministrativeRegion saveCountryRegion(
            String name,
            UUID parentId,
            int level,
            String countryCode,
            String stateCode,
            String timeZone,
            double baseLon,
            double baseLat,
            double size = 0.5d
    ) {
        Polygon poly = spatialMappingService.toPolygon([
                new Coordinates(baseLon, baseLat),
                new Coordinates(baseLon + size, baseLat),
                new Coordinates(baseLon + size, baseLat + size),
                new Coordinates(baseLon, baseLat + size),
                new Coordinates(baseLon, baseLat)
        ])
        AdministrativeRegion saved = regionRepository.save(new AdministrativeRegion(
                null, name, parentId, poly, level, countryCode, stateCode, timeZone, null
        ))
        return track(saved)
    }

    private Map<String, AdministrativeRegion> seedInternationalHierarchies() {
        def on = saveCountryRegion("Ontario", null, 1, "CA", "ON", "America/Toronto", -80.0d, 43.0d, 2.0d)
        def toronto = saveCountryRegion("Toronto", on.id(), 3, "CA", "ON", "America/Toronto", -79.5d, 43.6d, 0.4d)

        def idf = saveCountryRegion("Île-de-France", null, 1, "FR", "IDF", "Europe/Paris", 1.5d, 48.5d, 2.0d)
        def paris = saveCountryRegion("Paris", idf.id(), 3, "FR", "IDF", "Europe/Paris", 2.2d, 48.8d, 0.3d)

        def waAu = saveCountryRegion("Western Australia", null, 1, "AU", "WA", "Australia/Perth", 115.0d, -32.5d, 2.0d)
        def perth = saveCountryRegion("City of Perth", waAu.id(), 2, "AU", "WA", "Australia/Perth", 115.7d, -32.1d, 0.6d)
        def subiaco = saveCountryRegion("Subiaco", perth.id(), 3, "AU", "WA", "Australia/Perth", 115.8d, -32.0d, 0.2d)

        def waUs = saveCountryRegion("Washington", null, 1, "US", "WA", "America/Los_Angeles", -123.0d, 46.0d, 2.0d)
        def coMx = saveCountryRegion("Coahuila", null, 1, "MX", "CO", "America/Monterrey", -102.0d, 25.0d, 2.0d)

        return [
                on: on, toronto: toronto,
                idf: idf, paris: paris,
                waAu: waAu, perth: perth, subiaco: subiaco,
                waUs: waUs, coMx: coMx
        ]
    }

    @Unroll
    def "SUMMARY | formats subdivision code for #scenario"() {
        expect: "formatted subdivision code matches expected output"
        RegionSummary.formatSubdivisionCode(countryCode, stateCode) == expectedCode

        where:
        scenario                     | countryCode | stateCode   || expectedCode
        "null state code"            | "US"        | null        || null
        "blank state code"           | "CA"        | "   "       || null
        "null country code"          | null        | "on"        || "ON"
        "US Colorado"                | "us"        | "co"        || "US-CO"
        "Canada Ontario"             | "ca"        | " on "      || "CA-ON"
        "already prefixed code"      | "CA"        | "ca-on"     || "CA-ON"
        "trimmed prefixed code"      | "us"        | " us-wa "   || "US-WA"
    }

    @Unroll
    def "SUMMARY | finds #expectedName when searching summaries by #scenario"() {
        given: "multi-country region hierarchies"
        def regions = seedInternationalHierarchies()
        UUID parentId = useOntarioParent ? regions.on.id() : null

        when: "searching region summaries"
        Page<RegionSummary> page = regionService.searchRegionSummaries(
                country, level, parentId, query, Pageable.from(0, 20)
        )

        then: "only matching regions are returned with formatted subdivisionCode"
        verifyAll {
            !page.content.isEmpty()
            page.content.any { it.name() == expectedName && it.subdivisionCode() == expectedSubdivisionCode }
            !page.content.any { it.name() == unexpectedName }
        }

        where:
        scenario                       | country | level | useOntarioParent | query    || expectedName        | expectedSubdivisionCode | unexpectedName
        "Canada level 1"               | "ca"    | 1     | false            | null     || "Ontario"           | "CA-ON"                 | "Toronto"
        "Ontario prefix query"         | "CA"    | null  | false            | "Ont"    || "Ontario"           | "CA-ON"                 | "Toronto"
        "full subdivision code CA-ON"  | null    | 1     | false            | "ca-on"  || "Ontario"           | "CA-ON"                 | "Toronto"
        "short code FR-IDF"            | "FR"    | 1     | false            | "idf"    || "Île-de-France"     | "FR-IDF"                | "Paris"
        "parent region child filter"   | null    | null  | true             | null     || "Toronto"           | "CA-ON"                 | "Ontario"
        "AU WA separated from US WA"   | "AU"    | 1     | false            | "WA"     || "Western Australia" | "AU-WA"                 | "Washington"
        "US WA separated from AU WA"   | "US"    | 1     | false            | "WA"     || "Washington"        | "US-WA"                 | "Western Australia"
        "MX CO separated from US CO"   | "MX"    | 1     | false            | "CO"     || "Coahuila"          | "MX-CO"                 | "Colorado State Region"
    }

    @Unroll
    def "SUMMARY | handles #scenario without false subdivision code matches"() {
        given: "a region whose name does not start with the state or subdivision code"
        AdministrativeRegion region = saveCountryRegion(
                "Lower Canada", null, 1, countryCode, stateCode, "America/Toronto", -79.0d, 43.0d, 0.5d
        )

        when: "searching by expected query and non-matching double-prefixed query"
        Page<RegionSummary> matched = regionService.searchRegionSummaries(
                countryCode, 1, null, matchingQuery, Pageable.from(0, 20)
        )
        Page<RegionSummary> unmatched = regionService.searchRegionSummaries(
                countryCode, 1, null, nonMatchingQuery, Pageable.from(0, 20)
        )

        then: "expected query matches with normalized subdivisionCode and bogus query does not"
        verifyAll {
            matched.content.any { it.id() == region.id() && it.subdivisionCode() == expectedSubdivisionCode }
            !unmatched.content.any { it.id() == region.id() }
        }

        where:
        scenario                               | countryCode | stateCode  | matchingQuery | nonMatchingQuery || expectedSubdivisionCode
        "already prefixed and padded CA-ON"    | "CA"        | " CA-ON "  | "CA-ON"       | "CA-CA-ON"       || "CA-ON"
        "lowercase padded on matched by ON"    | "CA"        | " on "     | "ON"          | "CA-CA-ON"       || "CA-ON"
        "lowercase padded on matched by CA-ON" | "CA"        | " on "     | "CA-ON"       | "CA-CA-ON"       || "CA-ON"
    }

    @Unroll
    def "SUMMARY | keeps SQL and Java subdivisionCode parity when country_code has LIKE wildcard #scenario"() {
        given: "a region whose country_code contains a SQL LIKE wildcard character"
        AdministrativeRegion region = saveCountryRegion(
                "Wildcard Region", null, 1, countryCode, stateCode, "UTC", 10.0d, 10.0d, 0.5d
        )
        String expectedSubdivisionCode = RegionSummary.formatSubdivisionCode(countryCode, stateCode)

        when: "fetching the region summary via SQL search"
        Page<RegionSummary> page = regionService.searchRegionSummaries(
                countryCode, 1, null, expectedSubdivisionCode, Pageable.from(0, 20)
        )

        then: "SQL subdivisionCode matches RegionSummary.formatSubdivisionCode"
        RegionSummary summary = page.content.find { it.id() == region.id() }
        verifyAll {
            summary != null
            summary?.subdivisionCode() == expectedSubdivisionCode
        }

        where:
        scenario              | countryCode | stateCode
        "percent wildcard"    | "C%"        | "CA-ON"
        "underscore wildcard" | "C_"        | "CA-ON"
        "prefixed percent"    | "C%"        | "C%-ON"
    }

    def "SUMMARY | pages region summaries deterministically"() {
        given: "two level-1 regions in Australia"
        saveCountryRegion("New South Wales", null, 1, "AU", "NSW", "Australia/Sydney", 145.0d, -34.0d, 1.0d)
        saveCountryRegion("Queensland", null, 1, "AU", "QLD", "Australia/Brisbane", 145.0d, -26.0d, 1.0d)

        when: "requesting page 0 and page 1 with size 1"
        Page<RegionSummary> page0 = regionService.searchRegionSummaries("AU", 1, null, null, Pageable.from(0, 1))
        Page<RegionSummary> page1 = regionService.searchRegionSummaries("AU", 1, null, null, Pageable.from(1, 1))

        then: "pages return distinct ordered summaries"
        verifyAll {
            page0.content.size() == 1
            page1.content.size() == 1
            page0.content[0].id() != page1.content[0].id()
            page0.content[0].name() == "New South Wales"
            page1.content[0].name() == "Queensland"
            page0.totalSize == 2L
        }
    }

    @Unroll
    def "SUMMARY | lists direct child regions for #scenario"() {
        given: "Australia region hierarchy with level 2 council and level 3 suburb"
        def regions = seedInternationalHierarchies()
        UUID parentId = parentKey == "waAu" ? regions.waAu.id() : regions.perth.id()

        when: "fetching direct children of the parent region"
        Page<RegionSummary> children = regionService.getChildRegions(parentId, level, Pageable.from(0, 20))

        then: "expected direct children are returned"
        verifyAll {
            children.content*.name() == [expectedChildName]
            children.content[0].subdivisionCode() == "AU-WA"
        }

        where:
        scenario                   | parentKey | level || expectedChildName
        "Western Australia"        | "waAu"    | 2     || "City of Perth"
        "City of Perth without lvl"| "perth"   | null  || "Subiaco"
    }

    def "SUMMARY | throws 404 when getting children of unknown parent region"() {
        when: "requesting children for a missing parent UUID"
        regionService.getChildRegions(UUID.randomUUID(), null, Pageable.from(0, 20))

        then: "404 Not Found is thrown"
        HttpStatusException e = thrown()
        e.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "SUMMARY | rejects invalid #scenario with 400 BAD_REQUEST"() {
        when: "calling summary search or child lookup with invalid filter"
        if (target == "children") {
            regionService.getChildRegions(UUID.randomUUID(), level, Pageable.from(0, 20))
        } else {
            regionService.searchRegionSummaries(country, level, null, query, Pageable.from(0, 20))
        }

        then: "400 Bad Request is thrown"
        HttpStatusException e = thrown()
        e.status == HttpStatus.BAD_REQUEST

        where:
        scenario            | target      | country     | level | query
        "level below 1"     | "summaries" | null        | 0     | null
        "country null byte" | "summaries" | "CA\0"      | null  | null
        "country too long"  | "summaries" | "A" * 256   | null  | null
        "query null byte"   | "summaries" | null        | null  | "ON\0"
        "query too long"    | "summaries" | null        | null  | "A" * 256
        "child level 0"     | "children"  | null        | 0     | null
    }

    @Unroll
    def "RESOLVE | resolves #countryName coordinates with country-neutral fields and no US suffix stripping"() {
        given: "non-US regions whose names include US-like suffix words"
        def level1 = saveCountryRegion(l1Name, null, 1, isoCountry, stateCode, tz, minLon, minLat, 2.0d)
        if (l2Name != null) {
            saveCountryRegion(l2Name, level1.id(), 2, isoCountry, stateCode, tz, minLon + 0.1d, minLat + 0.1d, 1.0d)
        }
        saveCountryRegion(l3Name, level1.id(), 3, isoCountry, stateCode, tz, minLon + 0.2d, minLat + 0.2d, 0.5d)

        when: "resolving coordinates inside the non-US hierarchy"
        Optional<RegionCoordinateResolution> result = regionService.resolveCoordinates(minLat + 0.3d, minLon + 0.3d)

        then: "country-neutral and legacy fields match without US suffix stripping"
        verifyAll(result.orElseThrow()) {
            countryCode() == isoCountry.toUpperCase(Locale.ROOT)
            subdivisionName() == l1Name
            subdivisionCode() == expectedSubCode
            level2Name() == l2Name
            localityName() == l3Name
            timeZone() == tz
            state() == stateCode
            county() == l2Name
            city() == l3Name
        }

        where:
        countryName | isoCountry | stateCode | l1Name              | l2Name          | l3Name                | tz                | minLon | minLat || expectedSubCode
        "Canada"    | "CA"       | "ON"      | "Ontario"           | null            | "Toronto Downtown"    | "America/Toronto" | -80.0d | 43.0d  || "CA-ON"
        "France"    | "FR"       | "IDF"     | "Île-de-France"     | "Paris Region"  | "Paris City Core"     | "Europe/Paris"    | 1.5d   | 48.5d  || "FR-IDF"
        "Australia" | "AU"       | "WA"      | "Western Australia" | "City of Perth" | "Subiaco Downtown"    | "Australia/Perth" | 115.0d | -32.5d || "AU-WA"
    }

    def "CONSTRUCTOR | creates coordinate resolution with four legacy fields and null country fields"() {
        when: "constructing a coordinate resolution with the legacy 4-argument constructor"
        RegionCoordinateResolution resolved = new RegionCoordinateResolution("CO", "Denver County", "Denver", "America/Denver")

        then: "legacy fields match and country-neutral fields default to null"
        verifyAll(resolved) {
            state() == "CO"
            county() == "Denver County"
            city() == "Denver"
            timeZone() == "America/Denver"
            countryCode() == null
            subdivisionName() == null
            subdivisionCode() == null
            level2Name() == null
            localityName() == null
        }
    }

    def "UNIT | keeps non-US level 1 name intact when stateCode is missing"() {
        given: "a non-US covering region without a state code"
        AdministrativeRegionRepository mockRegionRepo = Mock(AdministrativeRegionRepository)
        DefaultAdministrativeRegionService unitService = buildUnitService(mockRegionRepo, Mock(UserRepository), Mock(ObjectMapper))
        mockRegionRepo.findCoveringRegions(48.1d, 11.5d) >> [
                new CoveringRegion(UUID.randomUUID(), "Bavaria State", 1, "DE", null, "Europe/Berlin")
        ]

        when: "resolving coordinates"
        RegionCoordinateResolution resolved = unitService.resolveCoordinates(48.1d, 11.5d).orElseThrow()

        then: "US suffix stripping and state map lookup do not run"
        verifyAll(resolved) {
            countryCode() == "DE"
            subdivisionName() == "Bavaria State"
            subdivisionCode() == null
            state() == "Bavaria State"
            timeZone() == "Europe/Berlin"
        }
    }
}
