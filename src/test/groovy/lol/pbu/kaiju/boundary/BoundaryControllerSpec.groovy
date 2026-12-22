package lol.pbu.kaiju.boundary

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.shared.Coordinates
import net.datafaker.Faker
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.Polygon
import org.locationtech.jts.geom.PrecisionModel
import spock.lang.Shared
import spock.lang.Unroll

import java.util.UUID

@MicronautTest(transactional = false)
class BoundaryControllerSpec extends BaseControllerSpec {

    private static final String BASE_PATH = "/boundaries"

    @Inject
    BoundaryRepository boundaryRepository

    @Shared
    Faker faker = new Faker()

    @Shared
    GeometryFactory geometryFactory = new GeometryFactory(new PrecisionModel(), 4326)

    private Polygon createPolygon() {
        Coordinate[] coords = [
                new Coordinate(0, 0),
                new Coordinate(0, 1),
                new Coordinate(1, 1),
                new Coordinate(1, 0),
                new Coordinate(0, 0)
        ]
        geometryFactory.createPolygon(coords)
    }

    private List<Coordinates> createCoordinates() {
        [
                new Coordinates(0.0, 0.0),
                new Coordinates(0.0, 1.0),
                new Coordinates(1.0, 1.0),
                new Coordinates(1.0, 0.0),
                new Coordinates(0.0, 0.0)
        ]
    }

    private Polygon createDenverPolygon() {
        Coordinate[] coords = [
                new Coordinate(-105.00, 39.73),
                new Coordinate(-104.98, 39.73),
                new Coordinate(-104.98, 39.75),
                new Coordinate(-105.00, 39.75),
                new Coordinate(-105.00, 39.73)
        ]
        geometryFactory.createPolygon(coords)
    }

    private List<Coordinates> createDenverCoordinates() {
        [
                new Coordinates(-105.00, 39.73),
                new Coordinates(-104.98, 39.73),
                new Coordinates(-104.98, 39.75),
                new Coordinates(-105.00, 39.75),
                new Coordinates(-105.00, 39.73)
        ]
    }

    def setup() {
        Coordinate[] coordsB = [
                new Coordinate(0, 0),
                new Coordinate(0, 2),
                new Coordinate(2, 2),
                new Coordinate(2, 0),
                new Coordinate(0, 0)
        ]
        dataBuilder.boundary().withName("Test Boundary A").persist()
        dataBuilder.boundary().withName("Test Boundary B").withGeometry(geometryFactory.createPolygon(coordsB)).persist()
    }

    /********** CREATE Tests **********/

    def "CREATE | should successfully save a valid boundary"() {
        given: "a new valid boundary request"
        String name = "Test Boundary ${faker.address().city()}"
        def request = new CreateBoundaryRequest(name, createCoordinates())

        when: "the boundary is added via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/boundaries", request)), Boundary)
        Boundary saved = track(response.body())

        then: "the boundary is persisted with 200 OK and generated ID"
        verifyAll {
            response.status == HttpStatus.OK
            saved.id() != null
            saved.name() == name
            saved.geom() != null
        }

        and: "it can be retrieved from the database"
        def result = boundaryRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            it != null
            it.id() == saved.id()
            it.name() == name
        }
    }

    def "CREATE | should allow regional director with region:manage claim to create a boundary"() {
        given: "a new valid boundary request within Denver County"
        String name = "Director Boundary ${faker.address().city()}"
        def request = new CreateBoundaryRequest(name, createDenverCoordinates())

        when: "the boundary is added by a regional director via HTTP POST"
        def response = client.exchange(asRegionDirector(HttpRequest.POST(BASE_PATH, request)), Boundary)
        Boundary saved = track(response.body())

        then: "the boundary is persisted with 200 OK and generated ID"
        verifyAll {
            response.status == HttpStatus.OK
            saved.id() != null
            saved.name() == name
            saved.geom() != null
        }

        and: "it can be retrieved from the database"
        def result = boundaryRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            it != null
            it.id() == saved.id()
            it.name() == name
        }
    }

    def "CREATE | should reject standard user attempting POST /boundaries with 403 FORBIDDEN"() {
        given: "a valid boundary request"
        def request = new CreateBoundaryRequest("Standard User Boundary", createCoordinates())

        when: "a standard user attempts to create a boundary via HTTP POST"
        client.exchange(asStandardUser(HttpRequest.POST(BASE_PATH, request)), Boundary)

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "CREATE | should reject regional agent without region:manage claim attempting POST /boundaries with 403 FORBIDDEN"() {
        given: "a valid boundary request"
        def request = new CreateBoundaryRequest("Agent Boundary", createCoordinates())

        when: "a regional agent attempts to create a boundary via HTTP POST"
        client.exchange(asRegionAgent(HttpRequest.POST(BASE_PATH, request)), Boundary)

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    @Unroll
    def "CREATE | should fail to save boundary with invalid data: #testCase"(String testCase, Map payload) {
        when: "an attempt is made to add a boundary with invalid data via HTTP POST"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/boundaries", payload)), Boundary)

        then: "a 400 Bad Request exception is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        testCase                    | payload
        "Null Name"                 | [name: null, coordinates: [[longitude: 0.0, latitude: 0.0], [longitude: 0.0, latitude: 1.0], [longitude: 1.0, latitude: 1.0]]]
        "Blank Name"                | [name: " ", coordinates: [[longitude: 0.0, latitude: 0.0], [longitude: 0.0, latitude: 1.0], [longitude: 1.0, latitude: 1.0]]]
        "Name Too Long"             | [name: "A" * 256, coordinates: [[longitude: 0.0, latitude: 0.0], [longitude: 0.0, latitude: 1.0], [longitude: 1.0, latitude: 1.0]]]
        "Null Coordinates"          | [name: "Valid Name", coordinates: null]
        "Less Than 3 Coordinates"   | [name: "Valid Name", coordinates: [[longitude: 0.0, latitude: 0.0], [longitude: 0.0, latitude: 1.0]]]
        "Longitude Out of Bounds"   | [name: "Valid Name", coordinates: [[longitude: 181.0, latitude: 0.0], [longitude: 0.0, latitude: 1.0], [longitude: 1.0, latitude: 1.0]]]
        "Latitude Out of Bounds"    | [name: "Valid Name", coordinates: [[longitude: 0.0, latitude: -91.0], [longitude: 0.0, latitude: 1.0], [longitude: 1.0, latitude: 1.0]]]
    }

    def "CREATE | should reject unauthenticated POST /boundaries with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to create a boundary"
        client.exchange(HttpRequest.POST("/boundaries", [
                name       : "Unauth Boundary",
                coordinates: [[longitude: 0.0, latitude: 0.0], [longitude: 0.0, latitude: 1.0], [longitude: 1.0, latitude: 1.0]]
        ]), Boundary)

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    @Unroll
    def "#method /boundaries rejects #scenario with #expectedStatus"() {
        given: "a target boundary when updating and an invalid geometry payload"
        String path = method == "POST"
                ? BASE_PATH
                : "${BASE_PATH}/${dataBuilder.boundary().withName("Geometry Check Target").withGeometry(createPolygon()).persist().id()}"
        def payload = [name: "Invalid Geometry Boundary", coordinates: coords]
        def request = method == "POST"
                ? HttpRequest.POST(path, payload)
                : HttpRequest.PUT(path, payload)

        when: "sending the request as a global admin"
        client.exchange(asGlobalAdmin(request), Boundary)

        then: "the expected HTTP error status is returned"
        def e = thrown(HttpClientResponseException)
        e.status == expectedStatus

        where:
        [method, scenario, coords, expectedStatus] << [
                ["POST", "PUT"],
                [
                        [
                                "self-intersecting bowtie polygon",
                                [
                                        [longitude: 0.0, latitude: 0.0],
                                        [longitude: 1.0, latitude: 1.0],
                                        [longitude: 1.0, latitude: 0.0],
                                        [longitude: 0.0, latitude: 1.0]
                                ],
                                HttpStatus.UNPROCESSABLE_ENTITY
                        ],
                        [
                                "degenerate closed 3-point ring",
                                [
                                        [longitude: 0.0, latitude: 0.0],
                                        [longitude: 1.0, latitude: 1.0],
                                        [longitude: 0.0, latitude: 0.0]
                                ],
                                HttpStatus.BAD_REQUEST
                        ]
                ]
        ].combinations().collect { m, c -> [m, c[0], c[1], c[2]] }
    }

    /********** READ Tests **********/

    def "READ | should retrieve an existing boundary by ID"() {
        given: "an existing boundary"
        def boundary = dataBuilder.boundary().withName("Test Boundary Read").withGeometry(createPolygon()).persist()
        UUID id = boundary.id()

        when: "the boundary is requested by its ID via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/boundaries/${id}")), Boundary)

        then: "the correct boundary is returned with 200 OK"
        verifyAll(response) {
            status == HttpStatus.OK
            body().id() == id
            body().name() == "Test Boundary Read"
        }
    }

    def "READ | should return 404 for a non-existent boundary ID"() {
        when: "a non-existent boundary is requested via HTTP GET"
        client.exchange(asGlobalAdmin(HttpRequest.GET("/boundaries/${UUID.randomUUID()}")), Boundary)

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "READ | should reject unauthenticated GET /boundaries/{id} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to get a boundary"
        client.exchange(HttpRequest.GET("/boundaries/${UUID.randomUUID()}"), Boundary)

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    /********** UPDATE Tests **********/

    def "UPDATE | should successfully update an existing boundary"() {
        given: "an existing boundary"
        def boundary = dataBuilder.boundary().withName("Original Boundary Name").withGeometry(createPolygon()).persist()
        UUID id = boundary.id()
        def newName = "Updated Boundary ${faker.address().city()}"
        def updateRequest = new UpdateBoundaryRequest(newName, createCoordinates())

        when: "the boundary is updated via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/boundaries/${id}", updateRequest)), Boundary)
        Boundary updated = response.body()

        then: "the returned boundary contains the updated data with 200 OK"
        verifyAll {
            response.status == HttpStatus.OK
            updated.id() == id
            updated.name() == newName
        }

        and: "the changes are persisted in the database"
        def dbResult = boundaryRepository.findById(id).orElse(null)
        verifyAll(dbResult) {
            dbResult != null
            name() == newName
        }
    }

    def "UPDATE | should fail to update a non-existent boundary"() {
        given: "a random non-existent ID and an update request"
        def nonExistentId = UUID.randomUUID()
        def updateRequest = new UpdateBoundaryRequest("Test Boundary", createCoordinates())

        when: "an update is attempted via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/boundaries/${nonExistentId}", updateRequest)), Boundary)

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "UPDATE | should fail to update boundary with invalid data: #testCase"(String testCase, Map payload) {
        given: "an existing boundary"
        def boundary = dataBuilder.boundary().withName("Test Update Invalid").withGeometry(createPolygon()).persist()
        UUID id = boundary.id()

        when: "an update with invalid data is attempted via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/boundaries/${id}", payload)), Boundary)

        then: "a 400 BAD REQUEST status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        testCase                  | payload
        "Blank Name"              | [name: " ", coordinates: [[longitude: 0.0, latitude: 0.0], [longitude: 0.0, latitude: 1.0], [longitude: 1.0, latitude: 1.0]]]
        "Less Than 3 Coordinates" | [name: "Valid", coordinates: [[longitude: 0.0, latitude: 0.0], [longitude: 0.0, latitude: 1.0]]]
    }

    def "UPDATE | should reject unauthenticated PUT /boundaries/{id} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to update a boundary"
        client.exchange(HttpRequest.PUT("/boundaries/${UUID.randomUUID()}", [
                name       : "Unauth Boundary",
                coordinates: [[longitude: 0.0, latitude: 0.0], [longitude: 0.0, latitude: 1.0], [longitude: 1.0, latitude: 1.0]]
        ]), Boundary)

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "UPDATE | should allow regional director with region:manage claim to update an existing boundary"() {
        given: "an existing boundary within Denver County"
        def boundary = dataBuilder.boundary().withName("Test Boundary Director Update").withGeometry(createDenverPolygon()).persist()
        UUID id = boundary.id()
        def newName = "Director Boundary Update ${faker.address().city()}"
        def updateRequest = new UpdateBoundaryRequest(newName, createDenverCoordinates())

        when: "the boundary is updated by a regional director via HTTP PUT"
        def response = client.exchange(asRegionDirector(HttpRequest.PUT("${BASE_PATH}/${id}", updateRequest)), Boundary)
        Boundary updated = response.body()

        then: "the returned boundary contains the updated data with 200 OK"
        verifyAll {
            response.status == HttpStatus.OK
            updated.id() == id
            updated.name() == newName
        }

        and: "the changes are persisted in the database"
        def dbResult = boundaryRepository.findById(id).orElse(null)
        verifyAll(dbResult) {
            dbResult != null
            name() == newName
        }
    }

    def "UPDATE | should reject regional director updating non-existent boundary with 403 FORBIDDEN (no existence oracle)"() {
        given: "an update request targeting a non-existent boundary ID"
        def updateRequest = new UpdateBoundaryRequest("Missing Update", createDenverCoordinates())

        when: "a regional director attempts to update a non-existent boundary"
        client.exchange(asRegionDirector(HttpRequest.PUT("${BASE_PATH}/${UUID.randomUUID()}", updateRequest)), Boundary)

        then: "a 403 FORBIDDEN response is returned instead of 404"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "UPDATE | should reject standard user attempting PUT /boundaries/{id} with 403 FORBIDDEN"() {
        given: "an update request and target boundary ID"
        def updateRequest = new UpdateBoundaryRequest("Unauthorized Update", createCoordinates())
        UUID id = UUID.randomUUID()

        when: "a standard user attempts to update a boundary via HTTP PUT"
        client.exchange(asStandardUser(HttpRequest.PUT("${BASE_PATH}/${id}", updateRequest)), Boundary)

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "UPDATE | should reject regional agent without region:manage claim attempting PUT /boundaries/{id} with 403 FORBIDDEN"() {
        given: "an update request and target boundary ID"
        def updateRequest = new UpdateBoundaryRequest("Unauthorized Update", createCoordinates())
        UUID id = UUID.randomUUID()

        when: "a regional agent attempts to update a boundary via HTTP PUT"
        client.exchange(asRegionAgent(HttpRequest.PUT("${BASE_PATH}/${id}", updateRequest)), Boundary)

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    /********** DELETE Tests **********/

    def "DELETE | should remove an existing boundary"() {
        given: "a new boundary to be deleted"
        def saved = dataBuilder.boundary().withName("Temporary Boundary to Delete").withGeometry(createPolygon()).persist()
        UUID id = saved.id()
        assert boundaryRepository.existsById(id)

        when: "the boundary is deleted via HTTP DELETE"
        def response = client.exchange(asGlobalAdmin(HttpRequest.DELETE("/boundaries/${id}")))

        then: "the response is 200 OK"
        response.status == HttpStatus.OK

        and: "the boundary no longer exists in the repository or database"
        verifyAll {
            !boundaryRepository.findById(id).isPresent()
            !boundaryRepository.existsById(id)
        }
    }

    def "DELETE | should fail to delete a non-existent boundary"() {
        given: "a random non-existent ID"
        def nonExistentId = UUID.randomUUID()

        when: "a delete is attempted via HTTP DELETE"
        client.exchange(asGlobalAdmin(HttpRequest.DELETE("/boundaries/${nonExistentId}")))

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "DELETE | should reject unauthenticated DELETE /boundaries/{id} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to delete a boundary"
        client.exchange(HttpRequest.DELETE("/boundaries/${UUID.randomUUID()}"))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "DELETE | should allow regional director with region:manage claim to remove an existing boundary"() {
        given: "a new boundary within Denver County to be deleted"
        def saved = dataBuilder.boundary().withName("Temporary Boundary Director Delete").withGeometry(createDenverPolygon()).persist()
        UUID id = saved.id()
        assert boundaryRepository.existsById(id)

        when: "the boundary is deleted by a regional director via HTTP DELETE"
        def response = client.exchange(asRegionDirector(HttpRequest.DELETE("${BASE_PATH}/${id}")))

        then: "the response is 200 OK"
        response.status == HttpStatus.OK

        and: "the boundary no longer exists in the repository or database"
        verifyAll {
            !boundaryRepository.findById(id).isPresent()
            !boundaryRepository.existsById(id)
        }
    }

    def "DELETE | should reject regional director deleting non-existent boundary with 403 FORBIDDEN (no existence oracle)"() {
        when: "a regional director attempts to delete a non-existent boundary"
        client.exchange(asRegionDirector(HttpRequest.DELETE("${BASE_PATH}/${UUID.randomUUID()}")))

        then: "a 403 FORBIDDEN response is returned instead of 404"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "DELETE | should reject standard user attempting DELETE /boundaries/{id} with 403 FORBIDDEN"() {
        when: "a standard user attempts to delete a boundary via HTTP DELETE"
        client.exchange(asStandardUser(HttpRequest.DELETE("${BASE_PATH}/${UUID.randomUUID()}")))

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "DELETE | should reject regional agent without region:manage claim attempting DELETE /boundaries/{id} with 403 FORBIDDEN"() {
        when: "a regional agent attempts to delete a boundary via HTTP DELETE"
        client.exchange(asRegionAgent(HttpRequest.DELETE("${BASE_PATH}/${UUID.randomUUID()}")))

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    /********** LIST Tests **********/

    def "LIST | should retrieve boundaries with pagination"() {
        when: "requesting boundaries via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/boundaries?size=5")), Map)

        then: "the response is 200 OK with content list"
        Map body = response.body()
        verifyAll {
            response.status == HttpStatus.OK
            body.content instanceof List
            body.content.size() >= 2
        }
    }

    def "LIST | should reject unauthenticated GET /boundaries with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to list boundaries"
        client.exchange(HttpRequest.GET("/boundaries"))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }
}
