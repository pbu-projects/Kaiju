package lol.pbu.kaiju.region

import io.micronaut.core.type.Argument
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.annotation.MockBean
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.audit.AdministrativeRegionAuditLogRepository
import lol.pbu.kaiju.audit.RegionAuditAction
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.shared.Coordinates
import net.datafaker.Faker
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.PrecisionModel
import spock.lang.Shared
import spock.lang.Unroll

import java.util.UUID

@MicronautTest(transactional = false)
class AdministrativeRegionControllerSpec extends BaseControllerSpec {

    @Inject
    AdministrativeRegionRepository administrativeRegionRepository

    @Inject
    AdministrativeRegionAuditLogRepository auditLogRepository

    @Shared
    StubUsBoundarySyncService syncStub = new StubUsBoundarySyncService()

    @MockBean(UsBoundarySyncService)
    UsBoundarySyncService usBoundarySyncServiceMock() {
        return syncStub
    }

    static class StubUsBoundarySyncService extends UsBoundarySyncService {
        Closure<UsSyncResult> syncStatesHandler
        Closure<UsSyncResult> syncCountiesHandler
        Closure<UsSyncResult> syncPlacesHandler
        int callCount = 0

        StubUsBoundarySyncService() {
            super(null, null, null)
        }

        @Override
        UsSyncResult syncStates(UUID actorUserId) {
            callCount++
            return syncStatesHandler.call(actorUserId)
        }

        @Override
        UsSyncResult syncStateCounties(String stateCode, UUID actorUserId) {
            callCount++
            return syncCountiesHandler.call(stateCode, actorUserId)
        }

        @Override
        UsSyncResult syncStatePlaces(String stateCode, boolean includeCdps, UUID actorUserId) {
            callCount++
            return syncPlacesHandler.call(stateCode, includeCdps, actorUserId)
        }
    }

    @Shared
    Faker faker = new Faker()

    @Shared
    GeometryFactory geometryFactory = new GeometryFactory(new PrecisionModel(), 4326)

    private Geometry createTestPolygon() {
        Coordinate[] coords = [
                new Coordinate(-105.0, 39.0),
                new Coordinate(-104.0, 39.0),
                new Coordinate(-104.0, 40.0),
                new Coordinate(-105.0, 40.0),
                new Coordinate(-105.0, 39.0)
        ]
        return geometryFactory.createPolygon(coords)
    }

    private List<Coordinates> createCoordinates() {
        [
                new Coordinates(-105.0, 39.0),
                new Coordinates(-104.0, 39.0),
                new Coordinates(-104.0, 40.0),
                new Coordinates(-105.0, 40.0),
                new Coordinates(-105.0, 39.0)
        ]
    }

    /********** CREATE Tests **********/

    def "CREATE | should successfully save a valid administrative region"() {
        given: "a new valid administrative region request"
        String regionName = "Region ${faker.address().state()}"
        def request = new CreateAdministrativeRegionRequest(regionName, null, createCoordinates())

        when: "the administrative region is added via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/administrative-regions", request)), AdministrativeRegion)
        AdministrativeRegion saved = track(response.body())

        then: "the administrative region is persisted with 200 OK and generated ID"
        verifyAll {
            response.status == HttpStatus.OK
            saved.id() != null
            saved.name() == regionName
            saved.geom() != null
        }

        and: "it can be retrieved from the database"
        def result = administrativeRegionRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            result != null
            id() == saved.id()
            name() == saved.name()
        }
    }

    @Unroll
    def "CREATE | should fail to save administrative region with invalid data: #testCase"(String testCase, Map payload) {
        when: "an attempt is made to add an administrative region with invalid data via HTTP POST"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/administrative-regions", payload)), AdministrativeRegion)

        then: "a 400 Bad Request exception is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        testCase                    | payload
        "Null Name"                 | [name: null, coordinates: [[longitude: -105.0, latitude: 39.0], [longitude: -104.0, latitude: 39.0], [longitude: -104.0, latitude: 40.0]]]
        "Blank Name"                | [name: "   ", coordinates: [[longitude: -105.0, latitude: 39.0], [longitude: -104.0, latitude: 39.0], [longitude: -104.0, latitude: 40.0]]]
        "Name Too Long"             | [name: "A" * 256, coordinates: [[longitude: -105.0, latitude: 39.0], [longitude: -104.0, latitude: 39.0], [longitude: -104.0, latitude: 40.0]]]
        "Null Coordinates"          | [name: "Valid Region", coordinates: null]
        "Less Than 3 Coordinates"   | [name: "Valid Region", coordinates: [[longitude: -105.0, latitude: 39.0], [longitude: -104.0, latitude: 39.0]]]
        "Longitude Out of Bounds"   | [name: "Valid Region", coordinates: [[longitude: 181.0, latitude: 39.0], [longitude: -104.0, latitude: 39.0], [longitude: -104.0, latitude: 40.0]]]
        "Latitude Out of Bounds"    | [name: "Valid Region", coordinates: [[longitude: -105.0, latitude: -91.0], [longitude: -104.0, latitude: 39.0], [longitude: -104.0, latitude: 40.0]]]
    }

    def "CREATE | should reject unauthenticated POST /administrative-regions with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to create an administrative region"
        client.exchange(HttpRequest.POST("/administrative-regions", [
                name       : "Unauth Region",
                coordinates: [[longitude: -105.0, latitude: 39.0], [longitude: -104.0, latitude: 39.0], [longitude: -104.0, latitude: 40.0]]
        ]), AdministrativeRegion)

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    @Unroll
    def "#method /administrative-regions rejects #scenario with #expectedStatus"(
            String method,
            String scenario,
            List coordinates,
            HttpStatus expectedStatus,
            String expectedMessageFragment
    ) {
        given: "a target region when updating and an invalid geometry payload"
        Geometry originalGeom = createTestPolygon()
        AdministrativeRegion target = method == "PUT"
                ? dataBuilder.region().withName("Original Region Name").withGeometry(originalGeom).persist()
                : null
        String path = method == "POST"
                ? "/administrative-regions"
                : "/administrative-regions/${target.id()}"
        Map payload = [name: "Invalid Geometry Region", coordinates: coordinates]
        def request = method == "POST"
                ? HttpRequest.POST(path, payload)
                : HttpRequest.PUT(path, payload)

        when: "sending the request as a global admin"
        client.exchange(asGlobalAdmin(request), AdministrativeRegion)

        then: "the expected HTTP status and JSON error message are returned without modifying persisted PUT targets"
        HttpClientResponseException e = thrown(HttpClientResponseException)
        Map parsedError = e.response.getBody(Map).orElse([:])
        String topMessage = parsedError?.message?.toString() ?: ""
        List<String> embeddedMessages = ((parsedError?._embedded?.errors ?: []) as List<Map>)
                .collect { it.message?.toString() ?: "" }
        String rawBody = e.response.getBody(String).orElse("")
        AdministrativeRegion reloaded = target != null
                ? administrativeRegionRepository.findById(target.id()).orElse(null)
                : null
        verifyAll {
            e.status == expectedStatus
            topMessage.contains(expectedMessageFragment) ||
                    embeddedMessages.any { it.contains(expectedMessageFragment) } ||
                    rawBody.contains(expectedMessageFragment)
            target == null || (reloaded != null && reloaded.name() == "Original Region Name" && reloaded.geom().equalsExact(originalGeom))
        }

        where:
        [method, geomCase] << [
                ["POST", "PUT"],
                [
                        [
                                scenario: "closed 3-point ring",
                                coords  : [[longitude: 0.0, latitude: 0.0], [longitude: 1.0, latitude: 1.0], [longitude: 0.0, latitude: 0.0]],
                                status  : HttpStatus.BAD_REQUEST,
                                message : "A polygon requires at least 3 vertices forming a closed ring."
                        ],
                        [
                                scenario: "null entry inside coordinates",
                                coords  : [[longitude: 0.0, latitude: 0.0], null, [longitude: 1.0, latitude: 1.0]],
                                status  : HttpStatus.BAD_REQUEST,
                                message : "Polygon coordinates must not contain null elements."
                        ],
                        [
                                scenario: "fractional out-of-bounds longitude",
                                coords  : [[longitude: 180.5, latitude: 39.0], [longitude: -104.0, latitude: 39.0], [longitude: -104.0, latitude: 40.0]],
                                status  : HttpStatus.BAD_REQUEST,
                                message : "Coordinate out of WGS84 bounds"
                        ],
                        [
                                scenario: "self-intersecting bowtie",
                                coords  : [[longitude: 0.0, latitude: 0.0], [longitude: 2.0, latitude: 2.0], [longitude: 2.0, latitude: 0.0], [longitude: 0.0, latitude: 2.0], [longitude: 0.0, latitude: 0.0]],
                                status  : HttpStatus.UNPROCESSABLE_ENTITY,
                                message : "Region geometry is topologically invalid"
                        ],
                        [
                                scenario: "collinear triangle",
                                coords  : [[longitude: 0.0, latitude: 0.0], [longitude: 1.0, latitude: 1.0], [longitude: 2.0, latitude: 2.0]],
                                status  : HttpStatus.UNPROCESSABLE_ENTITY,
                                message : "Region geometry is topologically invalid"
                        ],
                        [
                                scenario: "4-point collapsed ring",
                                coords  : [[longitude: 0.0, latitude: 0.0], [longitude: 1.0, latitude: 0.0], [longitude: 1.0, latitude: 0.0], [longitude: 0.0, latitude: 0.0]],
                                status  : HttpStatus.UNPROCESSABLE_ENTITY,
                                message : "Region geometry is topologically invalid"
                        ]
                ]
        ].combinations()
        scenario = geomCase.scenario
        coordinates = geomCase.coords
        expectedStatus = geomCase.status
        expectedMessageFragment = geomCase.message
    }

    @Unroll
    def "#callerLabel gets #expectedStatus on #method /administrative-regions with bad geometry before validation"(
            String callerLabel,
            String method,
            HttpStatus expectedStatus
    ) {
        given: "a persisted target region when updating and a closed 3-point ring payload"
        UUID targetId = method == "PUT"
                ? dataBuilder.region().withName("Auth Check Region").withGeometry(createTestPolygon()).persist().id()
                : null
        String path = method == "POST"
                ? "/administrative-regions"
                : "/administrative-regions/${targetId}"
        Map payload = [
                name       : "Blocked Region",
                coordinates: [[longitude: 0.0, latitude: 0.0], [longitude: 1.0, latitude: 1.0], [longitude: 0.0, latitude: 0.0]]
        ]
        def baseRequest = method == "POST"
                ? HttpRequest.POST(path, payload)
                : HttpRequest.PUT(path, payload)
        def request = switch (callerLabel) {
            case "unauthenticated" -> baseRequest
            case "standardVolunteer" -> asVolunteer(baseRequest)
            case "regionAgent" -> asRegionAgent(baseRequest)
            case "regionDirector" -> asRegionDirector(baseRequest)
            default -> throw new IllegalArgumentException("Unknown caller: ${callerLabel}")
        }

        when: "sending the bad-geometry request as #callerLabel"
        client.exchange(request, AdministrativeRegion)

        then: "security annotation rejects the caller before geometry validation"
        HttpClientResponseException e = thrown(HttpClientResponseException)
        e.status == expectedStatus

        where:
        [callerSpec, method] << [
                [
                        [label: "unauthenticated", status: HttpStatus.UNAUTHORIZED],
                        [label: "standardVolunteer", status: HttpStatus.FORBIDDEN],
                        [label: "regionAgent", status: HttpStatus.FORBIDDEN],
                        [label: "regionDirector", status: HttpStatus.FORBIDDEN]
                ],
                ["POST", "PUT"]
        ].combinations()
        callerLabel = callerSpec.label
        expectedStatus = callerSpec.status
    }

    /********** READ Tests **********/

    def "READ | should retrieve an existing administrative region by ID"() {
        given: "an existing administrative region"
        def geom = createTestPolygon()
        def region = dataBuilder.region().withName("Test Region Read").withGeometry(geom).persist()
        UUID id = region.id()

        when: "the administrative region is requested by its ID via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/administrative-regions/${id}")), AdministrativeRegion)

        then: "200 OK is returned with the correct administrative region"
        verifyAll(response) {
            status == HttpStatus.OK
            body().id() == id
            body().name() == "Test Region Read"
        }
    }

    def "READ | should return 404 for a non-existent administrative region ID"() {
        when: "a non-existent administrative region is requested via HTTP GET"
        client.exchange(asGlobalAdmin(HttpRequest.GET("/administrative-regions/${UUID.randomUUID()}")), AdministrativeRegion)

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "READ | should reject unauthenticated GET /administrative-regions/{id} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to get an administrative region"
        client.exchange(HttpRequest.GET("/administrative-regions/${UUID.randomUUID()}"), AdministrativeRegion)

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    /********** UPDATE Tests **********/

    def "UPDATE | should successfully update an existing administrative region"() {
        given: "an existing administrative region"
        def geom = createTestPolygon()
        def region = dataBuilder.region().withName("Original Region Name").withGeometry(geom).persist()
        UUID id = region.id()
        def newName = "Updated Region ${faker.address().state()}"
        def updateRequest = new UpdateAdministrativeRegionRequest(newName, null, createCoordinates())

        when: "the administrative region is updated via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/administrative-regions/${id}", updateRequest)), AdministrativeRegion)
        AdministrativeRegion updated = response.body()

        then: "the returned administrative region contains the updated data with 200 OK"
        verifyAll {
            response.status == HttpStatus.OK
            updated.id() == id
            updated.name() == newName
        }

        and: "the changes are persisted in the database"
        def dbResult = administrativeRegionRepository.findById(id).orElse(null)
        verifyAll(dbResult) {
            dbResult != null
            name() == newName
        }
    }

    def "UPDATE | should fail to update a non-existent administrative region"() {
        given: "a random non-existent ID and an update request"
        def nonExistentId = UUID.randomUUID()
        def updateRequest = new UpdateAdministrativeRegionRequest("Test Region", null, createCoordinates())

        when: "an update is attempted via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/administrative-regions/${nonExistentId}", updateRequest)), AdministrativeRegion)

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "UPDATE | should fail to update administrative region with invalid data: #testCase"(String testCase, Map payload) {
        given: "an existing administrative region"
        def region = dataBuilder.region().withName("Test Update Invalid").withGeometry(createTestPolygon()).persist()
        UUID id = region.id()

        when: "an update with invalid data is attempted via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/administrative-regions/${id}", payload)), AdministrativeRegion)

        then: "a 400 BAD REQUEST status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        testCase                  | payload
        "Blank Name"              | [name: " ", coordinates: [[longitude: -105.0, latitude: 39.0], [longitude: -104.0, latitude: 39.0], [longitude: -104.0, latitude: 40.0]]]
        "Less Than 3 Coordinates" | [name: "Valid", coordinates: [[longitude: -105.0, latitude: 39.0], [longitude: -104.0, latitude: 39.0]]]
    }

    def "UPDATE | should reject unauthenticated PUT /administrative-regions/{id} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to update an administrative region"
        client.exchange(HttpRequest.PUT("/administrative-regions/${UUID.randomUUID()}", [
                name       : "Unauth Region",
                coordinates: [[longitude: -105.0, latitude: 39.0], [longitude: -104.0, latitude: 39.0], [longitude: -104.0, latitude: 40.0]]
        ]), AdministrativeRegion)

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    /********** DELETE Tests **********/

    def "DELETE | should remove an existing administrative region"() {
        given: "a new administrative region to be deleted"
        def saved = dataBuilder.region().withName("Temporary Region to Delete").withGeometry(createTestPolygon()).persist()
        UUID id = saved.id()
        assert administrativeRegionRepository.existsById(id)

        when: "the administrative region is deleted via HTTP DELETE"
        def response = client.exchange(asGlobalAdmin(HttpRequest.DELETE("/administrative-regions/${id}")))

        then: "the response is 200 OK and region no longer exists in repository or database"
        verifyAll {
            response.status == HttpStatus.OK
            !administrativeRegionRepository.findById(id).isPresent()
            !administrativeRegionRepository.existsById(id)
        }
    }

    def "DELETE | should fail to delete a non-existent administrative region"() {
        given: "a random non-existent ID"
        def nonExistentId = UUID.randomUUID()

        when: "a delete is attempted via HTTP DELETE"
        client.exchange(asGlobalAdmin(HttpRequest.DELETE("/administrative-regions/${nonExistentId}")))

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "DELETE | should reject unauthenticated DELETE /administrative-regions/{id} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to delete an administrative region"
        client.exchange(HttpRequest.DELETE("/administrative-regions/${UUID.randomUUID()}"))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    /********** LIST Tests **********/

    def "LIST | should retrieve administrative regions with pagination"() {
        given: "persisted administrative regions"
        dataBuilder.region().withName("Test Region Paging 1").withGeometry(createTestPolygon()).persist()
        dataBuilder.region().withName("Test Region Paging 2").withGeometry(createTestPolygon()).persist()

        when: "requesting administrative regions via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/administrative-regions?size=5")), Map)

        then: "the response is 200 OK with content list"
        Map body = response.body()
        verifyAll {
            response.status == HttpStatus.OK
            body.content instanceof List
            body.content.size() >= 2
        }
    }

    def "LIST | should reject unauthenticated GET /administrative-regions with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to list administrative regions"
        client.exchange(HttpRequest.GET("/administrative-regions"))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    /********** US SYNC Tests **********/

    def "SYNC | global admin can sync US states"() {
        given: "a stubbed sync result"
        def expected = new UsSyncResult("US", 1, 50, 6, 0, 0, [])
        UUID capturedActor = null
        syncStub.syncStatesHandler = { UUID actorId ->
            capturedActor = actorId
            return expected
        }

        when: "a global admin triggers US state sync"
        def response = client.exchange(
                asGlobalAdmin(HttpRequest.POST("/administrative-regions/sync/us/states", "")),
                UsSyncResult
        )

        then: "the sync service is called and 200 OK is returned"
        verifyAll(response) {
            status == HttpStatus.OK
            body() == expected
            capturedActor != null
        }
    }

    def "SYNC | global admin can sync US counties for a state"() {
        given: "a stubbed county sync result"
        def expected = new UsSyncResult("CO", 2, 64, 0, 0, 0, [])
        String capturedState = null
        syncStub.syncCountiesHandler = { String stateCode, UUID actorId ->
            capturedState = stateCode
            return expected
        }

        when: "a global admin triggers county sync for CO"
        def response = client.exchange(
                asGlobalAdmin(HttpRequest.POST("/administrative-regions/sync/us/states/CO/counties", "")),
                UsSyncResult
        )

        then: "the sync service is called and 200 OK is returned"
        verifyAll(response) {
            status == HttpStatus.OK
            body() == expected
            capturedState == "CO"
        }
    }

    @Unroll
    def "SYNC | global admin can sync US places when #scenario"() {
        given: "a stubbed place sync result"
        def expected = new UsSyncResult("CO", 3, 270, expectedCdpsCount, 0, 0, [])
        Boolean capturedIncludeCdps = null
        syncStub.syncPlacesHandler = { String stateCode, boolean includeCdps, UUID actorId ->
            capturedIncludeCdps = includeCdps
            return expected
        }

        when: "a global admin triggers place sync"
        def response = client.exchange(
                asGlobalAdmin(HttpRequest.POST(path, "")),
                UsSyncResult
        )

        then: "includeCdps matches the query parameter and 200 OK is returned"
        verifyAll(response) {
            status == HttpStatus.OK
            body() == expected
            capturedIncludeCdps == expectedIncludeCdps
        }

        where:
        scenario                     | path                                                               | expectedIncludeCdps | expectedCdpsCount
        "includeCdps is omitted"     | "/administrative-regions/sync/us/states/CO/places"                 | false               | 0
        "includeCdps=true is passed" | "/administrative-regions/sync/us/states/CO/places?includeCdps=true" | true               | 200
    }

    def "SYNC | non-admin cannot trigger US boundary sync"() {
        given: "a reset stub call counter"
        syncStub.callCount = 0

        when: "a standard user attempts to trigger US state sync"
        client.exchange(
                asStandardUser(HttpRequest.POST("/administrative-regions/sync/us/states", "")),
                UsSyncResult
        )

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        verifyAll {
            e.status == HttpStatus.FORBIDDEN
            syncStub.callCount == 0
        }
    }

    /********** Lookup & Specialist Endpoints **********/

    def "RESOLVE | resolves Denver coordinates via GET /administrative-regions/resolve"() {
        when: "resolving downtown Denver coordinates"
        def response = client.exchange(
                asStandardUser(HttpRequest.GET("/administrative-regions/resolve?lat=39.7450&lon=-104.9920")),
                RegionCoordinateResolution
        )

        then: "200 OK is returned with state, county, city, timezone, and country-neutral fields"
        verifyAll(response.body()) {
            response.status == HttpStatus.OK
            state() == "CO"
            county() == "Denver County"
            city() == "Denver"
            timeZone() == "America/Denver"
            countryCode() == "US"
            subdivisionName() == "Colorado"
            subdivisionCode() == "US-CO"
            level2Name() == "Denver County"
            localityName() == "Denver"
        }
    }

    @Unroll
    def "RESOLVE | resolves #countryName coordinates via GET /administrative-regions/resolve"() {
        given: "a multi-level non-US region hierarchy"
        def l1 = saveHttpRegion(l1Name, null, 1, isoCountry, stateCode, tz, minLon, minLat, 2.0d)
        if (l2Name != null) {
            saveHttpRegion(l2Name, l1.id(), 2, isoCountry, stateCode, tz, minLon + 0.1d, minLat + 0.1d, 1.0d)
        }
        saveHttpRegion(l3Name, l1.id(), 3, isoCountry, stateCode, tz, minLon + 0.2d, minLat + 0.2d, 0.5d)

        when: "resolving coordinates inside that region"
        def response = client.exchange(
                asStandardUser(HttpRequest.GET("/administrative-regions/resolve?lat=${minLat + 0.3d}&lon=${minLon + 0.3d}")),
                RegionCoordinateResolution
        )

        then: "200 OK returns country-neutral fields without US suffix stripping"
        verifyAll(response.body()) {
            response.status == HttpStatus.OK
            countryCode() == isoCountry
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
        countryName | isoCountry | stateCode | l1Name              | l2Name          | l3Name             | tz                | minLon | minLat || expectedSubCode
        "Canada"    | "CA"       | "ON"      | "Ontario"           | null            | "Toronto Downtown" | "America/Toronto" | -80.0d | 43.0d  || "CA-ON"
        "France"    | "FR"       | "IDF"     | "Île-de-France"     | "Paris Region"  | "Paris City Core"  | "Europe/Paris"    | 1.5d   | 48.5d  || "FR-IDF"
        "Australia" | "AU"       | "WA"      | "Western Australia" | "City of Perth" | "Subiaco Downtown" | "Australia/Perth" | 115.0d | -32.5d || "AU-WA"
    }

    def "RESOLVE | returns 404 when coordinates are outside covered regions"() {
        when: "resolving coordinates outside any region"
        client.exchange(
                asStandardUser(HttpRequest.GET("/administrative-regions/resolve?lat=89.0&lon=-140.0")),
                RegionCoordinateResolution
        )

        then: "404 NOT_FOUND is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "RESOLVE | returns 400 BAD_REQUEST for invalid coordinates: #scenario"() {
        when: "calling resolve with out-of-range coordinates"
        client.exchange(
                asStandardUser(HttpRequest.GET("/administrative-regions/resolve?lat=${lat}&lon=${lon}")),
                RegionCoordinateResolution
        )

        then: "400 BAD_REQUEST is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        scenario              | lat         | lon
        "lat > 90"            | 91          | -105
        "lat > 90 (90.5)"     | 90.5        | -105
        "lat < -90"           | -91         | -105
        "lat < -90 (-90.5)"   | -90.5       | -105
        "lon > 180"           | 39.7        | 181
        "lon > 180 (180.5)"   | 39.7        | 180.5
        "lon < -180"          | 39.7        | -181
        "lon < -180 (-180.5)" | 39.7        | -180.5
        "lat NaN"             | "NaN"       | -105
        "lon NaN"             | 39.7        | "NaN"
        "lat Infinity"        | "Infinity"  | -105
        "lat -Infinity"       | "-Infinity" | -105
        "lon Infinity"        | 39.7        | "Infinity"
        "lon -Infinity"       | 39.7        | "-Infinity"
    }

    def "HIERARCHY | GET states, state lookup, counties, and cities return RegionSummary without geom"() {
        when: "fetching states, CO state, CO counties, and Denver cities"
        def statesResp = client.exchange(
                asStandardUser(HttpRequest.GET("/administrative-regions/states")),
                Map
        )
        def coResp = client.exchange(
                asStandardUser(HttpRequest.GET("/administrative-regions/states/CO")),
                Map
        )
        def countiesResp = client.exchange(
                asStandardUser(HttpRequest.GET("/administrative-regions/counties?state=CO")),
                Map
        )
        def citiesResp = client.exchange(
                asStandardUser(HttpRequest.GET("/administrative-regions/cities?state=CO&county=Denver")),
                Map
        )

        then: "all hierarchy endpoints return 200 OK with expected summaries, subdivisionCode, and no geom field"
        Map statesPage = statesResp.body()
        Map coBody = coResp.body()
        Map countiesPage = countiesResp.body()
        Map citiesPage = citiesResp.body()
        verifyAll {
            statesResp.status == HttpStatus.OK
            (statesPage.content as List<Map>).any { it.stateCode == "CO" && it.subdivisionCode == "US-CO" }
            (statesPage.content as List<Map>).every { !it.containsKey("geom") }
            statesPage.totalSize >= 1L
            coResp.status == HttpStatus.OK
            coBody.stateCode == "CO"
            coBody.subdivisionCode == "US-CO"
            !coBody.containsKey("geom")
            countiesResp.status == HttpStatus.OK
            (countiesPage.content as List<Map>).any { it.name.toString().contains("Denver County") }
            (countiesPage.content as List<Map>).every { !it.containsKey("geom") }
            countiesPage.totalSize >= 1L
            citiesResp.status == HttpStatus.OK
            (citiesPage.content as List<Map>).any { it.name.toString().contains("Denver") }
            (citiesPage.content as List<Map>).every { !it.containsKey("geom") }
            citiesPage.totalSize >= 1L
        }
    }

    @Unroll
    def "HIERARCHY | GET /administrative-regions/summaries filters by #scenario without geom"() {
        given: "multi-country hierarchies with colliding short codes"
        def regions = seedHttpInternationalHierarchies()
        String path = buildSummaryPath(queryTemplate, regions)

        when: "querying /administrative-regions/summaries"
        def response = client.exchange(asStandardUser(HttpRequest.GET(path)), Map)

        then: "matching summaries are returned without geom"
        Map body = response.body()
        List<Map> content = body.content as List<Map>
        verifyAll {
            response.status == HttpStatus.OK
            !content.isEmpty()
            content.every { !it.containsKey("geom") }
            content.any { it.name == expectedName && it.subdivisionCode == expectedSubCode }
            !content.any { it.name == excludedName }
        }

        where:
        scenario                     | queryTemplate                             || expectedName        | expectedSubCode | excludedName
        "country CA and level 1"     | "country=CA&level=1"                      || "Ontario"           | "CA-ON"         | "Toronto"
        "full code q=CA-ON"          | "q=CA-ON"                                 || "Ontario"           | "CA-ON"         | "Washington"
        "parentRegionId for Ontario" | "parentRegionId={on}"                     || "Toronto"           | "CA-ON"         | "Ontario"
        "prefix q=Subi in AU"        | "country=AU&q=Subi"                       || "Subiaco"           | "AU-WA"         | "City of Perth"
        "AU WA isolated from US WA"  | "country=AU&level=1&q=WA"                 || "Western Australia" | "AU-WA"         | "Washington"
        "US WA isolated from AU WA"  | "country=US&level=1&q=WA"                 || "Washington"        | "US-WA"         | "Western Australia"
        "MX CO isolated from US CO"  | "country=MX&level=1&q=CO"                 || "Coahuila"          | "MX-CO"         | "Colorado State Region"
    }

    def "HIERARCHY | GET /administrative-regions/summaries supports pagination"() {
        given: "two level-1 regions in France"
        saveHttpRegion("Bretagne", null, 1, "FR", "BRE", "Europe/Paris", -4.0d, 48.0d, 1.0d)
        saveHttpRegion("Normandie", null, 1, "FR", "NOR", "Europe/Paris", -1.0d, 49.0d, 1.0d)

        when: "requesting page 0 and page 1 with size=1"
        Map page0 = client.exchange(asStandardUser(HttpRequest.GET("/administrative-regions/summaries?country=FR&level=1&page=0&size=1")), Map).body()
        Map page1 = client.exchange(asStandardUser(HttpRequest.GET("/administrative-regions/summaries?country=FR&level=1&page=1&size=1")), Map).body()

        then: "distinct ordered pages are returned without geom"
        List<Map> content0 = page0.content as List<Map>
        List<Map> content1 = page1.content as List<Map>
        verifyAll {
            content0.size() == 1
            content1.size() == 1
            content0[0].id != content1[0].id
            content0[0].name == "Bretagne"
            content1[0].name == "Normandie"
            page0.totalSize == 2L
            !content0[0].containsKey("geom")
            !content1[0].containsKey("geom")
        }
    }

    @Unroll
    def "HIERARCHY | GET /administrative-regions/{id}/children lists children for #scenario"() {
        given: "Australia hierarchy with level 2 council and level 3 suburb"
        def regions = seedHttpInternationalHierarchies()
        UUID parentId = parentKey == "waAu" ? regions.waAu.id() : regions.perth.id()
        String levelQuery = level != null ? "?level=${level}" : ""

        when: "calling /administrative-regions/{id}/children"
        def response = client.exchange(
                asStandardUser(HttpRequest.GET("/administrative-regions/${parentId}/children${levelQuery}")),
                Map
        )

        then: "expected child summaries are returned without geom"
        List<Map> content = response.body().content as List<Map>
        verifyAll {
            response.status == HttpStatus.OK
            content.size() == 1
            content[0].name == expectedChildName
            content[0].subdivisionCode == "AU-WA"
            !content[0].containsKey("geom")
        }

        where:
        scenario           | parentKey | level || expectedChildName
        "level 2 filter"   | "waAu"    | 2     || "City of Perth"
        "no level filter"  | "perth"   | null  || "Subiaco"
    }

    def "HIERARCHY | GET /administrative-regions/{id}/children supports pagination"() {
        given: "a province with two child cities"
        def on = saveHttpRegion("Ontario", null, 1, "CA", "ON", "America/Toronto", -80.0d, 43.0d, 2.0d)
        saveHttpRegion("Ottawa", on.id(), 3, "CA", "ON", "America/Toronto", -75.8d, 45.3d, 0.3d)
        saveHttpRegion("Toronto", on.id(), 3, "CA", "ON", "America/Toronto", -79.5d, 43.6d, 0.4d)

        when: "requesting page 0 and page 1 with size=1"
        Map page0 = client.exchange(asStandardUser(HttpRequest.GET("/administrative-regions/${on.id()}/children?page=0&size=1")), Map).body()
        Map page1 = client.exchange(asStandardUser(HttpRequest.GET("/administrative-regions/${on.id()}/children?page=1&size=1")), Map).body()

        then: "distinct child pages are returned"
        verifyAll {
            (page0.content as List<Map>).size() == 1
            (page1.content as List<Map>).size() == 1
            page0.content[0].name == "Ottawa"
            page1.content[0].name == "Toronto"
            page0.totalSize == 2L
        }
    }

    def "HIERARCHY | GET /administrative-regions/{id}/children returns 404 for unknown parent"() {
        when: "requesting children for an unknown region ID"
        client.exchange(
                asStandardUser(HttpRequest.GET("/administrative-regions/${UUID.randomUUID()}/children")),
                Map
        )

        then: "404 NOT_FOUND is returned"
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "HIERARCHY | returns paged #label summaries without geometry"() {
        given: "multiple level-1 states, level-2 counties, and level-3 cities in a test state"
        def stateA = dataBuilder.region().withName("Alpha Paging State").persist()
        regionRepositoryUpdate(stateA.id(), 1, "QX")
        def stateB = dataBuilder.region().withName("Beta Paging State").persist()
        regionRepositoryUpdate(stateB.id(), 1, "QY")
        def county1 = dataBuilder.region().withName("Alpha Paging County").withParent(stateA).persist()
        regionRepositoryUpdate(county1.id(), 2, "QX")
        def county2 = dataBuilder.region().withName("Beta Paging County").withParent(stateA).persist()
        regionRepositoryUpdate(county2.id(), 2, "QX")
        def city1 = dataBuilder.region().withName("Alpha Paging City").withParent(county1).persist()
        regionRepositoryUpdate(city1.id(), 3, "QX")
        def city2 = dataBuilder.region().withName("Beta Paging City").withParent(county1).persist()
        regionRepositoryUpdate(city2.id(), 3, "QX")

        when: "requesting page 0 and page 1 with size=1"
        Map page0 = client.exchange(asStandardUser(HttpRequest.GET("${basePath}page=0&size=1")), Map).body()
        Map page1 = client.exchange(asStandardUser(HttpRequest.GET("${basePath}page=1&size=1")), Map).body()

        then: "pages have size 1, distinct items, totalSize >= 2, and no geom"
        List<Map> content0 = page0.content as List<Map>
        List<Map> content1 = page1.content as List<Map>
        verifyAll {
            content0.size() == 1
            content1.size() == 1
            content0[0].id != content1[0].id
            page0.pageable.size == 1
            page0.pageable.number == 0
            page1.pageable.number == 1
            (page0.totalSize as long) >= 2L
            !content0[0].containsKey("geom")
            !content1[0].containsKey("geom")
        }

        where:
        label      | basePath
        "states"   | "/administrative-regions/states?"
        "counties" | "/administrative-regions/counties?state=QX&"
        "cities"   | "/administrative-regions/cities?state=QX&"
    }

    def "HIERARCHY | GET /administrative-regions/cities returns empty page for unknown state even when county exists"() {
        when: "querying an unknown state with a valid county name"
        def response = client.exchange(
                asStandardUser(HttpRequest.GET("/administrative-regions/cities?state=ZZ&county=Denver")),
                Map
        )

        then: "200 OK is returned with an empty page"
        Map body = response.body()
        verifyAll {
            response.status == HttpStatus.OK
            (body.content as List).isEmpty()
            body.totalSize == 0L
        }
    }

    @Unroll
    def "HIERARCHY | rejects #scenario with 400 BAD_REQUEST on #endpoint"() {
        when: "querying #endpoint with #scenario"
        client.exchange(asStandardUser(HttpRequest.GET(path)), Map)

        then: "400 BAD_REQUEST is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        endpoint                           | scenario                 | path
        "/administrative-regions/states"   | "null byte in path"      | "/administrative-regions/states/CO%00"
        "/administrative-regions/states"   | "only null byte"         | "/administrative-regions/states/%00"
        "/administrative-regions/states"   | "state over 255"         | "/administrative-regions/states/${'A' * 256}"
        "/administrative-regions/counties" | "null byte state"        | "/administrative-regions/counties?state=CO%00"
        "/administrative-regions/counties" | "only null byte"         | "/administrative-regions/counties?state=%00"
        "/administrative-regions/counties" | "spaced null byte"       | "/administrative-regions/counties?state=%20%00%20"
        "/administrative-regions/counties" | "state over 255"         | "/administrative-regions/counties?state=${'A' * 256}"
        "/administrative-regions/counties" | "blank state over 255"   | "/administrative-regions/counties?state=${'%20' * 256}"
        "/administrative-regions/cities"   | "null byte state"        | "/administrative-regions/cities?state=CO%00"
        "/administrative-regions/cities"   | "only null byte state"   | "/administrative-regions/cities?state=%00"
        "/administrative-regions/cities"   | "state over 255"         | "/administrative-regions/cities?state=${'A' * 256}"
        "/administrative-regions/cities"   | "null byte county"       | "/administrative-regions/cities?county=Denver%00"
        "/administrative-regions/cities"   | "only null byte"         | "/administrative-regions/cities?county=%00"
        "/administrative-regions/cities"   | "county over 255"        | "/administrative-regions/cities?county=${'A' * 256}"
        "/administrative-regions/cities"   | "blank county over 255"  | "/administrative-regions/cities?county=${'%20' * 256}"
        "/administrative-regions/summaries"| "level=0"                | "/administrative-regions/summaries?level=0"
        "/administrative-regions/summaries"| "null byte country"      | "/administrative-regions/summaries?country=CA%00"
        "/administrative-regions/summaries"| "country over 255"       | "/administrative-regions/summaries?country=${'A' * 256}"
        "/administrative-regions/summaries"| "null byte q"            | "/administrative-regions/summaries?q=ON%00"
        "/administrative-regions/summaries"| "q over 255"             | "/administrative-regions/summaries?q=${'A' * 256}"
        "/administrative-regions/{id}/children" | "level=0"           | "/administrative-regions/${TestPersonas.COLORADO_STATE_REGION_ID}/children?level=0"
    }

    private AdministrativeRegion saveHttpRegion(
            String name,
            UUID parentId,
            int level,
            String countryCode,
            String stateCode,
            String timeZone,
            double minLon,
            double minLat,
            double size = 0.5d
    ) {
        Coordinate[] coords = [
                new Coordinate(minLon, minLat),
                new Coordinate(minLon + size, minLat),
                new Coordinate(minLon + size, minLat + size),
                new Coordinate(minLon, minLat + size),
                new Coordinate(minLon, minLat)
        ]
        AdministrativeRegion saved = administrativeRegionRepository.save(new AdministrativeRegion(
                null,
                name,
                parentId,
                geometryFactory.createPolygon(coords),
                level,
                countryCode,
                stateCode,
                timeZone,
                null
        ))
        return track(saved)
    }

    private Map<String, AdministrativeRegion> seedHttpInternationalHierarchies() {
        def on = saveHttpRegion("Ontario", null, 1, "CA", "ON", "America/Toronto", -80.0d, 43.0d, 2.0d)
        def toronto = saveHttpRegion("Toronto", on.id(), 3, "CA", "ON", "America/Toronto", -79.5d, 43.6d, 0.4d)
        def idf = saveHttpRegion("Île-de-France", null, 1, "FR", "IDF", "Europe/Paris", 1.5d, 48.5d, 2.0d)
        def waAu = saveHttpRegion("Western Australia", null, 1, "AU", "WA", "Australia/Perth", 115.0d, -32.5d, 2.0d)
        def perth = saveHttpRegion("City of Perth", waAu.id(), 2, "AU", "WA", "Australia/Perth", 115.7d, -32.1d, 0.6d)
        def subiaco = saveHttpRegion("Subiaco", perth.id(), 3, "AU", "WA", "Australia/Perth", 115.8d, -32.0d, 0.2d)
        def waUs = saveHttpRegion("Washington", null, 1, "US", "WA", "America/Los_Angeles", -123.0d, 46.0d, 2.0d)
        def coMx = saveHttpRegion("Coahuila", null, 1, "MX", "CO", "America/Monterrey", -102.0d, 25.0d, 2.0d)
        return [on: on, toronto: toronto, idf: idf, waAu: waAu, perth: perth, subiaco: subiaco, waUs: waUs, coMx: coMx]
    }

    private static String buildSummaryPath(String template, Map<String, AdministrativeRegion> regions) {
        String resolved = template.replace("{on}", regions.on.id().toString())
        return "/administrative-regions/summaries?${resolved}"
    }

    private void regionRepositoryUpdate(UUID id, int level, String stateCode) {
        try (def conn = rawDataSource.connection;
             def stmt = conn.prepareStatement("UPDATE administrative_regions SET level = ?, state_code = ?, country_code = 'US', geoid = NULL WHERE id = ?")) {
            stmt.setInt(1, level)
            stmt.setString(2, stateCode)
            stmt.setObject(3, id)
            stmt.executeUpdate()
        }
    }

    def "HIERARCHY | GET /administrative-regions/states/{state} returns 404 for unknown state"() {
        when: "fetching an unknown state"
        client.exchange(
                asStandardUser(HttpRequest.GET("/administrative-regions/states/ZZ")),
                AdministrativeRegion
        )

        then: "404 NOT_FOUND is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "HIERARCHY | rejects unauthenticated GET #path with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller hits a lookup endpoint"
        client.exchange(HttpRequest.GET(path))

        then: "401 UNAUTHORIZED is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED

        where:
        path << [
                "/administrative-regions/resolve?lat=39.7&lon=-104.9",
                "/administrative-regions/summaries",
                "/administrative-regions/${TestPersonas.COLORADO_STATE_REGION_ID}/children",
                "/administrative-regions/states",
                "/administrative-regions/states/CO",
                "/administrative-regions/counties?state=CO",
                "/administrative-regions/cities?state=CO&county=Denver",
                "/administrative-regions/${TestPersonas.DENVER_COUNTY_REGION_ID}/members",
                "/administrative-regions/specialists/nearest?lat=39.7&lon=-104.9"
        ]
    }

    @Unroll
    def "MEMBERS | #callerLabel gets 200 OK on GET /administrative-regions/{id}/members"() {
        when: "requesting Denver County members"
        def response = client.exchange(
                asPersona(HttpRequest.GET("/administrative-regions/${TestPersonas.DENVER_COUNTY_REGION_ID}/members"), caller),
                Argument.listOf(Map)
        )

        then: "authorized callers receive the region's members"
        verifyAll {
            response.status == HttpStatus.OK
            !response.body().isEmpty()
            response.body().every { it.id.regionId == TestPersonas.DENVER_COUNTY_REGION_ID.toString() }
        }

        where:
        callerLabel       | caller
        "global admin"    | TestPersonas.SARAH_ADMIN
        "region director" | TestPersonas.DANIEL_COUNTY_DIRECTOR
    }

    @Unroll
    def "MEMBERS | rejects #callerLabel on GET /administrative-regions/{id}/members with 403 FORBIDDEN"() {
        when: "an unauthorized caller requests region members"
        client.exchange(
                asPersona(HttpRequest.GET("/administrative-regions/${regionId}/members"), caller),
                Argument.listOf(Map)
        )

        then: "403 FORBIDDEN is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN

        where:
        callerLabel                               | caller                              | regionId
        "standard user"                           | TestPersonas.VICTOR_VOLUNTEER       | TestPersonas.DENVER_COUNTY_REGION_ID
        "region agent"                            | TestPersonas.CONNIE_COUNTY_AGENT    | TestPersonas.DENVER_COUNTY_REGION_ID
        "cross-region director"                   | TestPersonas.ETHAN_SIBLING_DIRECTOR | TestPersonas.DENVER_COUNTY_REGION_ID
        "cross-region director on missing region" | TestPersonas.ETHAN_SIBLING_DIRECTOR | UUID.randomUUID()
    }

    def "MEMBERS | rejects demoted standard user with stale REGION_DIRECTOR row on GET /administrative-regions/{id}/members with 403 FORBIDDEN"() {
        given: "a region and a demoted STANDARD_USER who still has a REGION_DIRECTOR row"
        def region = dataBuilder.region().withName("Stale Members Region").persist()
        def demotedUser = dataBuilder.user().asStandardUser().withEmail("demoted-members-dir@example.com").persist()
        dataBuilder.regionUser().asRegionDirector(demotedUser.id(), region.id()).persist()

        when: "the demoted user requests region members with a stale director token"
        client.exchange(
                asRegionDirector(HttpRequest.GET("/administrative-regions/${region.id()}/members"), demotedUser.id().toString()),
                Argument.listOf(Map)
        )

        then: "403 FORBIDDEN is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "MEMBERS | returns 404 NOT_FOUND for global admin requesting missing region members"() {
        when: "a global admin requests members for a non-existent region"
        client.exchange(
                asGlobalAdmin(HttpRequest.GET("/administrative-regions/${UUID.randomUUID()}/members")),
                Argument.listOf(Map)
        )

        then: "404 NOT_FOUND is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "SPECIALISTS | allows #callerLabel to query GET /administrative-regions/specialists/nearest without exposing email"() {
        when: "querying nearest specialists for Denver"
        def response = client.exchange(
                asPersona(HttpRequest.GET("/administrative-regions/specialists/nearest?lat=39.7450&lon=-104.9920&limit=5"), caller),
                Argument.listOf(Map)
        )

        then: "200 OK is returned with non-empty specialists and no email/PII fields"
        verifyAll {
            response.status == HttpStatus.OK
            !response.body().isEmpty()
            response.body().size() <= 5
            response.body().every { !it.containsKey("email") }
        }

        where:
        callerLabel       | caller
        "global admin"    | TestPersonas.SARAH_ADMIN
        "region director" | TestPersonas.DANIEL_COUNTY_DIRECTOR
        "region agent"    | TestPersonas.CONNIE_COUNTY_AGENT
    }

    def "SPECIALISTS | rejects standard user querying nearest specialists with 403 FORBIDDEN"() {
        when: "a standard user requests nearest specialists"
        client.exchange(
                asStandardUser(HttpRequest.GET("/administrative-regions/specialists/nearest?lat=39.7450&lon=-104.9920")),
                Argument.listOf(Map)
        )

        then: "403 FORBIDDEN is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    @Unroll
    def "SPECIALISTS | returns 400 BAD_REQUEST for invalid query parameter: #scenario"() {
        when: "calling nearest specialists with invalid parameters"
        client.exchange(
                asGlobalAdmin(HttpRequest.GET("/administrative-regions/specialists/nearest?${query}")),
                Argument.listOf(Map)
        )

        then: "400 BAD_REQUEST is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        scenario              | query
        "lat > 90"            | "lat=91&lon=-104.9"
        "lat > 90 (90.5)"     | "lat=90.5&lon=-104.9"
        "lat < -90 (-90.5)"   | "lat=-90.5&lon=-104.9"
        "lon > 180 (180.5)"   | "lat=39.7&lon=180.5"
        "lon < -180"          | "lat=39.7&lon=-181"
        "lon < -180 (-180.5)" | "lat=39.7&lon=-180.5"
        "lat NaN"             | "lat=NaN&lon=-104.9"
        "lon NaN"             | "lat=39.7&lon=NaN"
        "lat Infinity"        | "lat=Infinity&lon=-104.9"
        "lat -Infinity"       | "lat=-Infinity&lon=-104.9"
        "lon Infinity"        | "lat=39.7&lon=Infinity"
        "lon -Infinity"       | "lat=39.7&lon=-Infinity"
        "limit < 1 (0)"       | "lat=39.7&lon=-104.9&limit=0"
        "limit < 1 (-1)"      | "lat=39.7&lon=-104.9&limit=-1"
        "limit > 50"          | "lat=39.7&lon=-104.9&limit=51"
    }

    @Unroll
    def "DELETE | returns 409 Conflict without audit log when region is referenced by #referenceType"(String referenceType) {
        given: "an administrative region referenced by #referenceType"
        def region = dataBuilder.region()
                .withName("Referenced Region ${UUID.randomUUID().toString().take(8)}")
                .withGeometry(createTestPolygon())
                .persist()
        if (referenceType == "child region") {
            dataBuilder.region()
                    .withName("Child Region ${UUID.randomUUID().toString().take(8)}")
                    .withParent(region)
                    .withGeometry(createTestPolygon())
                    .persist()
        } else {
            def org = dataBuilder.organization().persist()
            def projectBuilder = dataBuilder.project().forOrg(org).inRegion(region)
            if (referenceType == "soft-deleted project") {
                projectBuilder.deleted()
            }
            projectBuilder.persist()
        }

        when: "global admin attempts to delete the referenced region"
        client.exchange(asGlobalAdmin(HttpRequest.DELETE("/administrative-regions/${region.id()}")))

        then: "409 Conflict is returned, the region remains, and no DELETE audit row is written"
        def e = thrown(HttpClientResponseException)
        String rawBody = e.response.getBody(String).orElse("")
        String message = e.response.getBody(Map).orElse([:]).message?.toString()
        def auditLogs = auditLogRepository.findByRegionId(
                region.id(),
                CursoredPageable.from(50, Sort.of(Sort.Order.asc("id")))
        ).content
        verifyAll {
            e.status == HttpStatus.CONFLICT
            message == "Resource cannot be deleted because it is referenced by other records"
            !rawBody.contains("administrative_regions")
            !rawBody.contains("projects")
            !rawBody.contains("DELETE")
            administrativeRegionRepository.existsById(region.id())
            auditLogs.every { it.action() != RegionAuditAction.DELETE }
        }

        where:
        referenceType << ["child region", "active project", "soft-deleted project"]
    }

    private boolean hasAnyRegionCycle() {
        return queryBoolean("""
            WITH RECURSIVE walk (id, parent_region_id, path, has_cycle) AS (
                SELECT id, parent_region_id, ARRAY[id], FALSE
                FROM administrative_regions
                WHERE parent_region_id IS NOT NULL
                UNION ALL
                SELECT r.id, r.parent_region_id, w.path || r.id, r.id = ANY(w.path)
                FROM administrative_regions r
                JOIN walk w ON r.id = w.parent_region_id
                WHERE NOT w.has_cycle
            )
            SELECT EXISTS (SELECT 1 FROM walk WHERE has_cycle)
        """)
    }

    private void verifyConcurrentHttpReparentRound(int round) {
        def regA = dataBuilder.region().withName("Race Reg A ${round}").withGeometry(createTestPolygon()).persist()
        def regB = dataBuilder.region().withName("Race Reg B ${round}").withGeometry(createTestPolygon()).persist()
        def reqA = asGlobalAdmin(HttpRequest.PUT(
                "/administrative-regions/${regA.id()}",
                new UpdateAdministrativeRegionRequest(regA.name(), regB.id(), createCoordinates())
        ))
        def reqB = asGlobalAdmin(HttpRequest.PUT(
                "/administrative-regions/${regB.id()}",
                new UpdateAdministrativeRegionRequest(regB.name(), regA.id(), createCoordinates())
        ))
        List<HttpStatus> statuses = runConcurrentStatusPair(
                { client.exchange(reqA, AdministrativeRegion).status },
                { client.exchange(reqB, AdministrativeRegion).status }
        )
        verifyAll {
            statuses.count { it == HttpStatus.OK } == 1
            statuses.count { it == HttpStatus.BAD_REQUEST } == 1
            !hasAnyRegionCycle()
        }
    }

    @Unroll
    def "HIERARCHY | rejects #hopCount-hop region cycle via HTTP PUT with 400 BAD_REQUEST"() {
        given: "a chain of #hopCount administrative regions"
        List<AdministrativeRegion> chain = []
        AdministrativeRegion previous = null
        (1..hopCount).each { int idx ->
            previous = dataBuilder.region()
                    .withName("Reg Hop ${hopCount}-${idx} ${UUID.randomUUID().toString().take(6)}")
                    .withParent(previous)
                    .withGeometry(createTestPolygon())
                    .persist()
            chain.add(previous)
        }
        AdministrativeRegion root = chain.first()
        AdministrativeRegion leaf = chain.last()

        when: "moving the root region under the leaf region"
        client.exchange(
                asGlobalAdmin(HttpRequest.PUT(
                        "/administrative-regions/${root.id()}",
                        new UpdateAdministrativeRegionRequest(root.name(), leaf.id(), createCoordinates())
                )),
                AdministrativeRegion
        )

        then: "400 Bad Request is returned and root parentRegionId stays null"
        def ex = thrown(HttpClientResponseException)
        verifyAll {
            ex.status == HttpStatus.BAD_REQUEST
            administrativeRegionRepository.findById(root.id()).orElseThrow().parentRegionId() == null
        }

        where:
        hopCount << [1, 2, 3, 4]
    }

    def "HIERARCHY | concurrent opposing region reparents never commit a cycle"() {
        expect: "across 10 rounds of opposing concurrent reparents, at most one succeeds and zero cycles exist"
        (1..10).each { int round ->
            verifyConcurrentHttpReparentRound(round)
        }
    }

    @Unroll
    def "HIERARCHY | allows moving a region to #targetDescription"() {
        given: "a region tree with root, two siblings, and a child under sibling 1"
        def root = dataBuilder.region().withName("Reg Root ${targetKey}").withGeometry(createTestPolygon()).persist()
        def sibling1 = dataBuilder.region().withName("Reg Sibling 1 ${targetKey}").withParent(root).withGeometry(createTestPolygon()).persist()
        def sibling2 = dataBuilder.region().withName("Reg Sibling 2 ${targetKey}").withParent(root).withGeometry(createTestPolygon()).persist()
        def child = dataBuilder.region().withName("Reg Moving Child ${targetKey}").withParent(sibling1).withGeometry(createTestPolygon()).persist()
        UUID newParentId = targetKey == "sibling" ? sibling2.id() : null

        when: "updating the child region's parentRegionId"
        def resp = client.exchange(
                asGlobalAdmin(HttpRequest.PUT(
                        "/administrative-regions/${child.id()}",
                        new UpdateAdministrativeRegionRequest(child.name(), newParentId, createCoordinates())
                )),
                AdministrativeRegion
        )

        then: "200 OK is returned and parentRegionId matches the target"
        verifyAll {
            resp.status == HttpStatus.OK
            resp.body().parentRegionId() == newParentId
            administrativeRegionRepository.findById(child.id()).orElseThrow().parentRegionId() == newParentId
        }

        where:
        targetKey | targetDescription
        "sibling" | "a non-descendant sibling"
        "root"    | "root (null parent)"
    }
}
