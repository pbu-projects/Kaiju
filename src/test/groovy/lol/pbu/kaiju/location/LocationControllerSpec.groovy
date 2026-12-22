package lol.pbu.kaiju.location

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import net.datafaker.Faker
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.Point
import org.locationtech.jts.geom.PrecisionModel
import spock.lang.Shared
import spock.lang.Unroll

import java.util.UUID

@MicronautTest(transactional = false)
class LocationControllerSpec extends BaseControllerSpec {

    private static final String BASE_PATH = "/locations"

    @Inject
    LocationRepository locationRepository

    @Shared
    Faker faker = new Faker()

    @Shared
    GeometryFactory geometryFactory = new GeometryFactory(new PrecisionModel(), 4326)

    private Point createPoint(double lon = 0, double lat = 0) {
        geometryFactory.createPoint(new Coordinate(lon, lat))
    }

    /********** CREATE Tests **********/

    @Unroll
    def "CREATE | should successfully save a valid location: #country"(String country, String address, String city, String stateProvince, String postalCode, String countryCode, double lon, double lat) {
        given: "a new valid location request"
        String name = "Test ${faker.company().name()}"
        def request = new CreateLocationRequest(name, address, city, stateProvince, postalCode, countryCode, lon, lat)

        when: "the location is added via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/locations", request)), Location)
        Location saved = track(response.body())

        then: "the location is persisted with 200 OK and generated ID"
        verifyAll {
            response.status == HttpStatus.OK
            saved.id() != null
            saved.name() == name
            saved.countryCode() == countryCode
            saved.geom() != null
        }

        and: "it can be retrieved from the database"
        def result = locationRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            it != null
            it.id() == saved.id()
            it.name() == name
        }

        where:
        country     | address         | city      | stateProvince | postalCode | countryCode | lon      | lat
        "UK"        | "10 Downing St" | "London"  | null          | "SW1A 2AA" | "GB"        | -0.1276  | 51.5072
        "Canada"    | "1 Front St W"  | "Toronto" | "ON"          | "M5J 2X5"  | "CA"        | -79.3786 | 43.6465
        "Japan"     | "千代田区1-1"   | "東京都"  | null          | "100-0001" | "JP"        | 139.7528 | 35.6852
        "Australia" | "Sydney Opera"  | "Sydney"  | "NSW"         | "2000"     | "AU"        | 151.2153 | -33.8568
    }

    @Unroll
    def "CREATE | should fail to save location with invalid data: #testCase"(String testCase, Map payload) {
        when: "an attempt is made to add a location with invalid data via HTTP POST"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/locations", payload)), Location)

        then: "a 400 Bad Request exception is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        [testCase, payload] << {
            def validData = [
                    name         : "Valid Name",
                    addressLine  : "Valid Address",
                    city         : "Valid City",
                    stateProvince: "ST",
                    postalCode   : "12345",
                    countryCode  : "US",
                    longitude    : -104.99,
                    latitude     : 39.74
            ]

            def invalidCases = [
                    [field: 'name', value: null, caseName: "Null Name"],
                    [field: 'name', value: ' ', caseName: "Blank Name"],
                    [field: 'addressLine', value: null, caseName: "Null Address"],
                    [field: 'city', value: null, caseName: "Null City"],
                    [field: 'countryCode', value: null, caseName: "Null Country"],
                    [field: 'countryCode', value: 'U', caseName: "Short Country"],
                    [field: 'countryCode', value: 'USA', caseName: "Long Country"],
                    [field: 'longitude', value: null, caseName: "Null Longitude"],
                    [field: 'longitude', value: 181.0, caseName: "Longitude Out of Bounds Max"],
                    [field: 'longitude', value: -181.0, caseName: "Longitude Out of Bounds Min"],
                    [field: 'latitude', value: null, caseName: "Null Latitude"],
                    [field: 'latitude', value: 91.0, caseName: "Latitude Out of Bounds Max"],
                    [field: 'latitude', value: -91.0, caseName: "Latitude Out of Bounds Min"]
            ]

            return invalidCases.collect { invalidCase ->
                def props = new HashMap(validData)
                props[invalidCase.field] = invalidCase.value
                [invalidCase.caseName, props]
            }
        }()
    }

    def "CREATE | should reject unauthenticated POST /locations with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to create a location"
        client.exchange(HttpRequest.POST("/locations", [
                name       : "Unauth Location",
                addressLine: "123 Street",
                city       : "City",
                countryCode: "US",
                longitude  : -104.99,
                latitude   : 39.74
        ]), Location)

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "CREATE | should allow regional director with region:manage claim to create a location"() {
        given: "a new valid location request"
        String name = "Director Location ${faker.company().name()}"
        def request = new CreateLocationRequest(name, "123 Main St", "Denver", "CO", "80202", "US", -104.99, 39.74)

        when: "the location is added by a regional director via HTTP POST"
        def response = client.exchange(asRegionDirector(HttpRequest.POST(BASE_PATH, request)), Location)
        Location saved = track(response.body())

        then: "the location is persisted with 200 OK and generated ID"
        verifyAll {
            response.status == HttpStatus.OK
            saved.id() != null
            saved.name() == name
            saved.countryCode() == "US"
            saved.geom() != null
        }

        and: "it can be retrieved from the database"
        def result = locationRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            it != null
            it.id() == saved.id()
            it.name() == name
        }
    }

    def "CREATE | should reject standard user attempting POST /locations with 403 FORBIDDEN"() {
        given: "a valid location request"
        def request = new CreateLocationRequest("Standard User Location", "123 Main St", "Denver", "CO", "80202", "US", -104.99, 39.74)

        when: "a standard user attempts to create a location via HTTP POST"
        client.exchange(asStandardUser(HttpRequest.POST(BASE_PATH, request)), Location)

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "CREATE | should reject regional agent without region:manage claim attempting POST /locations with 403 FORBIDDEN"() {
        given: "a valid location request"
        def request = new CreateLocationRequest("Agent Location", "123 Main St", "Denver", "CO", "80202", "US", -104.99, 39.74)

        when: "a regional agent attempts to create a location via HTTP POST"
        client.exchange(asRegionAgent(HttpRequest.POST(BASE_PATH, request)), Location)

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "CREATE | should automatically resolve timezone for coordinates inside known boundary"() {
        given: "a location in Denver"
        String name = "Test Denver Location ${faker.company().name()}"
        def request = new CreateLocationRequest(name, "123 Main St", "Denver", "CO", "80202", "US", -104.9903, 39.7392)

        when: "the location is added via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, request)), Location)
        Location saved = track(response.body())

        then: "the location is persisted with timezone America/Denver"
        verifyAll {
            response.status == HttpStatus.OK
            saved.timezone() == "America/Denver"
        }

        and: "the timezone is persisted in the database"
        def result = locationRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            result != null
            timezone() == "America/Denver"
        }
    }

    def "CREATE | should leave timezone null gracefully when coordinates are outside known boundaries"() {
        given: "a location outside known boundaries"
        String name = "Test London Location ${faker.company().name()}"
        def request = new CreateLocationRequest(name, "10 Downing St", "London", null, "SW1A 2AA", "GB", -0.1276, 51.5072)

        when: "the location is added via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, request)), Location)
        Location saved = track(response.body())

        then: "the location is persisted with null timezone without error"
        verifyAll {
            response.status == HttpStatus.OK
            saved.timezone() == null
        }

        and: "the timezone in the database is null"
        def result = locationRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            result != null
            timezone() == null
        }
    }

    def "CREATE | should persist explicit fallback timezone when coordinates are outside boundary polygons"() {
        given: "a location outside known boundaries with an explicit fallback timezone"
        String name = "Test London With Fallback ${faker.company().name()}"
        def request = new CreateLocationRequest(
                name,
                "10 Downing St",
                "London",
                null,
                "SW1A 2AA",
                "GB",
                -0.1276,
                51.5072,
                "Europe/London"
        )

        when: "the location is added via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, request)), Location)
        Location saved = track(response.body())

        then: "the location is persisted with the fallback timezone"
        verifyAll {
            response.status == HttpStatus.OK
            saved.timezone() == "Europe/London"
        }

        and: "the database reflects the fallback timezone"
        def result = locationRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            result != null
            timezone() == "Europe/London"
        }
    }

    def "CREATE | normalizes blank timezone to PostGIS lookup and trims padded timezone"() {
        given: "a Denver request with blank timezone and a London request with padded timezone"
        def blankTzRequest = new CreateLocationRequest(
                "Blank TZ ${faker.company().name()}",
                "1600 Glenarm Pl",
                "Denver",
                "CO",
                "80202",
                "US",
                -104.9903,
                39.7392,
                "   "
        )
        def paddedTzRequest = new CreateLocationRequest(
                "Padded TZ ${faker.company().name()}",
                "10 Downing St",
                "London",
                null,
                "SW1A 2AA",
                "GB",
                -0.1276,
                51.5072,
                "  Europe/London  "
        )

        when: "creating both locations via HTTP POST"
        Location denverSaved = track(client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, blankTzRequest)), Location).body())
        Location londonSaved = track(client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, paddedTzRequest)), Location).body())

        then: "blank timezone falls back to PostGIS lookup and padded timezone is trimmed"
        verifyAll {
            denverSaved.timezone() == "America/Denver"
            londonSaved.timezone() == "Europe/London"
        }
    }

    /********** READ Tests **********/

    def "READ | should retrieve an existing location by ID"() {
        given: "an existing location"
        def location = dataBuilder.location().withName("Test Location Read").withAddress("123 Main St", "City", "UT", "84000", "US").withGeometry(createPoint()).persist()
        UUID id = location.id()

        when: "the location is requested by its ID via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/locations/${id}")), Location)

        then: "the correct location is returned with 200 OK"
        verifyAll(response) {
            status == HttpStatus.OK
            body().id() == id
            body().name() == "Test Location Read"
        }
    }

    def "READ | should include timezone when retrieving location by ID"() {
        given: "an existing location with timezone in Denver"
        def request = new CreateLocationRequest("Test Denver Read ${faker.company().name()}", "1600 Glenarm Pl", "Denver", "CO", "80202", "US", -104.9903, 39.7392)
        def created = track(client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, request)), Location).body())
        assert created.timezone() == "America/Denver"

        when: "the location is requested by its ID via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("${BASE_PATH}/${created.id()}")), Location)

        then: "the returned location includes the timezone field"
        verifyAll(response) {
            status == HttpStatus.OK
            body().timezone() == "America/Denver"
        }
    }

    def "READ | should return 404 for a non-existent location ID"() {
        when: "a non-existent location is requested via HTTP GET"
        client.exchange(asGlobalAdmin(HttpRequest.GET("/locations/${UUID.randomUUID()}")), Location)

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "READ | should reject unauthenticated GET /locations/{id} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to get a location"
        client.exchange(HttpRequest.GET("/locations/${UUID.randomUUID()}"), Location)

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    /********** UPDATE Tests **********/

    def "UPDATE | should successfully update an existing location"() {
        given: "an existing location to update"
        def location = dataBuilder.location().withName("Original Location Name").withAddress("123 Main St", "Original City", "UT", "84000", "US").withGeometry(createPoint()).persist()
        UUID id = location.id()
        def newName = "Updated ${faker.commerce().productName()}"
        def newCity = faker.address().city()
        def updateRequest = new UpdateLocationRequest(newName, "Updated Address", newCity, "UT", "84000", "US", -105.0, 40.0)

        when: "the location is updated via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/locations/${id}", updateRequest)), Location)
        Location updated = response.body()

        then: "the returned location contains the updated data with 200 OK"
        verifyAll {
            response.status == HttpStatus.OK
            updated.id() == id
            updated.name() == newName
            updated.city() == newCity
        }

        and: "the changes are persisted in the database"
        def dbResult = locationRepository.findById(id).orElse(null)
        verifyAll(dbResult) {
            dbResult != null
            name() == newName
            city() == newCity
        }
    }

    @Unroll
    def "UPDATE | should update resolved timezone when coordinates change to #city"() {
        given: "an existing location in Denver"
        def request = new CreateLocationRequest("Test TZ Move ${faker.company().name()}", "123 Main St", "Denver", "CO", "80202", "US", -104.9903, 39.7392)
        Location created = track(client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, request)), Location).body())
        assert created.timezone() == "America/Denver"

        when: "updating the location coordinates"
        def updateRequest = new UpdateLocationRequest(
                created.name(),
                created.addressLine(),
                city,
                state,
                postalCode,
                countryCode,
                longitude,
                latitude
        )
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("${BASE_PATH}/${created.id()}", updateRequest)), Location)
        Location updated = response.body()

        then: "the response reflects the expected timezone"
        verifyAll {
            response.status == HttpStatus.OK
            updated.timezone() == expectedTimezone
        }

        and: "the database reflects the updated timezone"
        def dbResult = locationRepository.findById(created.id()).orElse(null)
        verifyAll(dbResult) {
            dbResult != null
            timezone() == expectedTimezone
        }

        where:
        city      | state | postalCode | countryCode | longitude | latitude | expectedTimezone
        "Chicago" | "IL"  | "60601"    | "US"        | -87.6298d | 41.8781d | "America/Chicago"
        "London"  | null  | "SW1A 2AA" | "GB"        | -0.1276d  | 51.5072d | null
    }

    def "UPDATE | should preserve existing timezone when updating non-coordinate fields"() {
        given: "an existing location in Denver with resolved timezone"
        def request = new CreateLocationRequest("Denver Original ${faker.company().name()}", "123 Main St", "Denver", "CO", "80202", "US", -104.9903, 39.7392)
        Location created = track(client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, request)), Location).body())
        assert created.timezone() == "America/Denver"

        when: "updating only the location name without altering coordinates"
        def newName = "Denver Renamed ${faker.company().name()}"
        def updateRequest = new UpdateLocationRequest(
                newName,
                created.addressLine(),
                created.city(),
                created.stateProvince(),
                created.postalCode(),
                created.countryCode(),
                -104.9903,
                39.7392
        )
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("${BASE_PATH}/${created.id()}", updateRequest)), Location)
        Location updated = response.body()

        then: "the name is updated and the timezone is preserved"
        verifyAll {
            response.status == HttpStatus.OK
            updated.name() == newName
            updated.timezone() == "America/Denver"
        }

        and: "the database preserves the timezone"
        def result = locationRepository.findById(created.id()).orElse(null)
        verifyAll(result) {
            result != null
            timezone() == "America/Denver"
        }
    }

    def "UPDATE | preserves existing timezone when blank timezone is sent with unchanged coordinates"() {
        given: "an existing location in Denver with resolved timezone"
        def request = new CreateLocationRequest("Blank Update TZ ${faker.company().name()}", "123 Main St", "Denver", "CO", "80202", "US", -104.9903, 39.7392)
        Location created = track(client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, request)), Location).body())

        when: "updating the location with blank timezone and unchanged coordinates"
        def updateRequest = new UpdateLocationRequest(
                "Blank Update TZ Renamed ${faker.company().name()}",
                created.addressLine(),
                created.city(),
                created.stateProvince(),
                created.postalCode(),
                created.countryCode(),
                -104.9903,
                39.7392,
                "   "
        )
        Location updated = client.exchange(asGlobalAdmin(HttpRequest.PUT("${BASE_PATH}/${created.id()}", updateRequest)), Location).body()

        then: "existing timezone is preserved"
        updated.timezone() == "America/Denver"
    }

    def "UPDATE | should apply explicit fallback timezone when moving to unmapped coordinates"() {
        given: "an existing location in Denver"
        def request = new CreateLocationRequest("Denver To London ${faker.company().name()}", "123 Main St", "Denver", "CO", "80202", "US", -104.9903, 39.7392)
        Location created = track(client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, request)), Location).body())
        assert created.timezone() == "America/Denver"

        when: "updating to London coordinates with an explicit fallback timezone"
        def updateRequest = new UpdateLocationRequest(
                created.name(),
                "10 Downing St",
                "London",
                null,
                "SW1A 2AA",
                "GB",
                -0.1276,
                51.5072,
                "Europe/London"
        )
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("${BASE_PATH}/${created.id()}", updateRequest)), Location)
        Location updated = response.body()

        then: "the timezone is set to the provided fallback"
        verifyAll {
            response.status == HttpStatus.OK
            updated.timezone() == "Europe/London"
        }

        and: "the database reflects the fallback timezone"
        def result = locationRepository.findById(created.id()).orElse(null)
        verifyAll(result) {
            result != null
            timezone() == "Europe/London"
        }
    }

    def "UPDATE | should override timezone when explicit timezone is passed with unchanged coordinates"() {
        given: "an existing location in Denver"
        def request = new CreateLocationRequest("Denver Override ${faker.company().name()}", "123 Main St", "Denver", "CO", "80202", "US", -104.9903, 39.7392)
        Location created = track(client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, request)), Location).body())
        assert created.timezone() == "America/Denver"

        when: "updating with the same coordinates but an explicit timezone override"
        def updateRequest = new UpdateLocationRequest(
                created.name(),
                created.addressLine(),
                created.city(),
                created.stateProvince(),
                created.postalCode(),
                created.countryCode(),
                -104.9903,
                39.7392,
                "America/Boise"
        )
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("${BASE_PATH}/${created.id()}", updateRequest)), Location)
        Location updated = response.body()

        then: "the explicit timezone override is applied"
        verifyAll {
            response.status == HttpStatus.OK
            updated.timezone() == "America/Boise"
        }

        and: "the database reflects the updated timezone"
        def result = locationRepository.findById(created.id()).orElse(null)
        verifyAll(result) {
            result != null
            timezone() == "America/Boise"
        }
    }

    def "UPDATE | should resolve timezone when updating an existing location that had null timezone"() {
        given: "an existing location outside boundaries with null timezone"
        def request = new CreateLocationRequest("London Original ${faker.company().name()}", "10 Downing St", "London", null, "SW1A 2AA", "GB", -0.1276, 51.5072)
        Location created = track(client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, request)), Location).body())
        assert created.timezone() == null

        when: "updating the location to Denver coordinates"
        def updateRequest = new UpdateLocationRequest(
                created.name(),
                "1600 Glenarm Pl",
                "Denver",
                "CO",
                "80202",
                "US",
                -104.9903,
                39.7392
        )
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("${BASE_PATH}/${created.id()}", updateRequest)), Location)
        Location updated = response.body()

        then: "the timezone is resolved to America/Denver"
        verifyAll {
            response.status == HttpStatus.OK
            updated.timezone() == "America/Denver"
        }
    }

    def "UPDATE | applies fallback timezone when existing location had null timezone and coordinates stay the same"() {
        given: "an existing location outside known boundaries with null timezone"
        def createRequest = new CreateLocationRequest("London Null TZ ${faker.company().name()}", "10 Downing St", "London", null, "SW1A 2AA", "GB", -0.1276, 51.5072)
        Location created = track(client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, createRequest)), Location).body())
        assert created.timezone() == null

        when: "updating the location with identical coordinates and an explicit timezone"
        def updateRequest = new UpdateLocationRequest(
                created.name(),
                created.addressLine(),
                created.city(),
                created.stateProvince(),
                created.postalCode(),
                created.countryCode(),
                -0.1276,
                51.5072,
                "Europe/London"
        )
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("${BASE_PATH}/${created.id()}", updateRequest)), Location)
        Location updated = response.body()

        then: "the fallback timezone is applied"
        verifyAll {
            response.status == HttpStatus.OK
            updated.timezone() == "Europe/London"
        }
    }

    def "UPDATE | should fail to update a non-existent location"() {
        given: "a random non-existent ID"
        def nonExistentId = UUID.randomUUID()
        def updateRequest = new UpdateLocationRequest("Test", "Addr", "City", "ST", "12345", "US", 0.0, 0.0)

        when: "an update is attempted via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/locations/${nonExistentId}", updateRequest)), Location)

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "UPDATE | should fail to update location with invalid data: #testCase"(String testCase, Map payload) {
        given: "an existing location"
        def location = dataBuilder.location().withName("Test Update Invalid").withAddress("123 St", "City", "UT", "84000", "US").withGeometry(createPoint()).persist()
        UUID id = location.id()

        when: "an update with invalid data is attempted via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/locations/${id}", payload)), Location)

        then: "a 400 BAD REQUEST status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        testCase        | payload
        "Blank Name"    | [name: " ", addressLine: "A", city: "C", countryCode: "US", longitude: 0.0, latitude: 0.0]
        "Short Country" | [name: "N", addressLine: "A", city: "C", countryCode: "U", longitude: 0.0, latitude: 0.0]
    }

    def "UPDATE | should reject unauthenticated PUT /locations/{id} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to update a location"
        client.exchange(HttpRequest.PUT("/locations/${UUID.randomUUID()}", [
                name       : "Unauth Location",
                addressLine: "123 Street",
                city       : "City",
                countryCode: "US",
                longitude  : -104.99,
                latitude   : 39.74
        ]), Location)

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "UPDATE | should allow regional director with region:manage claim to update an existing location"() {
        given: "an existing location in Denver County"
        def location = dataBuilder.location().withName("Original Location Director").withAddress("123 Main St", "Denver", "CO", "80202", "US").withGeometry(createPoint(-104.9903, 39.7392)).persist()
        UUID id = location.id()
        def newName = "Director Location Update ${faker.company().name()}"
        def updateRequest = new UpdateLocationRequest(newName, "456 Update Ave", "Denver", "CO", "80202", "US", -104.99, 39.74)

        when: "the location is updated by a regional director via HTTP PUT"
        def response = client.exchange(asRegionDirector(HttpRequest.PUT("${BASE_PATH}/${id}", updateRequest)), Location)
        Location updated = response.body()

        then: "the returned location contains the updated data with 200 OK"
        verifyAll {
            response.status == HttpStatus.OK
            updated.id() == id
            updated.name() == newName
            updated.city() == "Denver"
        }

        and: "the changes are persisted in the database"
        def dbResult = locationRepository.findById(id).orElse(null)
        verifyAll(dbResult) {
            dbResult != null
            name() == newName
            city() == "Denver"
        }
    }

    def "UPDATE | should reject regional director updating non-existent location with 403 FORBIDDEN (no existence oracle)"() {
        given: "an update request targeting a non-existent location ID"
        def updateRequest = new UpdateLocationRequest("Missing Update", "123 Main St", "Denver", "CO", "80202", "US", -104.99, 39.74)

        when: "a regional director attempts to update a non-existent location"
        client.exchange(asRegionDirector(HttpRequest.PUT("${BASE_PATH}/${UUID.randomUUID()}", updateRequest)), Location)

        then: "a 403 FORBIDDEN response is returned instead of 404"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "UPDATE | should reject standard user attempting PUT /locations/{id} with 403 FORBIDDEN"() {
        given: "an update request and target location ID"
        def updateRequest = new UpdateLocationRequest("Unauthorized Update", "123 Main St", "Denver", "CO", "80202", "US", -104.99, 39.74)
        UUID id = UUID.randomUUID()

        when: "a standard user attempts to update a location via HTTP PUT"
        client.exchange(asStandardUser(HttpRequest.PUT("${BASE_PATH}/${id}", updateRequest)), Location)

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "UPDATE | should reject regional agent without region:manage claim attempting PUT /locations/{id} with 403 FORBIDDEN"() {
        given: "an update request and target location ID"
        def updateRequest = new UpdateLocationRequest("Unauthorized Update", "123 Main St", "Denver", "CO", "80202", "US", -104.99, 39.74)
        UUID id = UUID.randomUUID()

        when: "a regional agent attempts to update a location via HTTP PUT"
        client.exchange(asRegionAgent(HttpRequest.PUT("${BASE_PATH}/${id}", updateRequest)), Location)

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    /********** DELETE Tests **********/

    def "DELETE | should remove an existing location"() {
        given: "a new location to be deleted"
        def saved = dataBuilder.location().withName("Test Delete Location").withAddress("123 Delete St", "Delete City", "UT", "00000", "US").withGeometry(createPoint()).persist()
        UUID id = saved.id()
        assert locationRepository.existsById(id)

        when: "the location is deleted via HTTP DELETE"
        def response = client.exchange(asGlobalAdmin(HttpRequest.DELETE("/locations/${id}")))

        then: "the response is 200 OK"
        response.status == HttpStatus.OK

        and: "the location no longer exists in the repository or database"
        verifyAll {
            !locationRepository.findById(id).isPresent()
            !locationRepository.existsById(id)
        }
    }

    def "DELETE | should fail to delete a non-existent location"() {
        given: "a random non-existent ID"
        def nonExistentId = UUID.randomUUID()

        when: "a delete is attempted via HTTP DELETE"
        client.exchange(asGlobalAdmin(HttpRequest.DELETE("/locations/${nonExistentId}")))

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "DELETE | should reject unauthenticated DELETE /locations/{id} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to delete a location"
        client.exchange(HttpRequest.DELETE("/locations/${UUID.randomUUID()}"))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "DELETE | should allow regional director with region:manage claim to remove an existing location"() {
        given: "a new location in Denver County to be deleted"
        def saved = dataBuilder.location().withName("Director Delete Location").withAddress("123 Delete St", "Denver", "CO", "80202", "US").withGeometry(createPoint(-104.9903, 39.7392)).persist()
        UUID id = saved.id()
        assert locationRepository.existsById(id)

        when: "the location is deleted by a regional director via HTTP DELETE"
        def response = client.exchange(asRegionDirector(HttpRequest.DELETE("${BASE_PATH}/${id}")))

        then: "the response is 200 OK"
        response.status == HttpStatus.OK

        and: "the location no longer exists in the repository or database"
        verifyAll {
            !locationRepository.findById(id).isPresent()
            !locationRepository.existsById(id)
        }
    }

    def "DELETE | should reject regional director deleting non-existent location with 403 FORBIDDEN (no existence oracle)"() {
        when: "a regional director attempts to delete a non-existent location"
        client.exchange(asRegionDirector(HttpRequest.DELETE("${BASE_PATH}/${UUID.randomUUID()}")))

        then: "a 403 FORBIDDEN response is returned instead of 404"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "DELETE | should reject standard user attempting DELETE /locations/{id} with 403 FORBIDDEN"() {
        when: "a standard user attempts to delete a location via HTTP DELETE"
        client.exchange(asStandardUser(HttpRequest.DELETE("${BASE_PATH}/${UUID.randomUUID()}")))

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "DELETE | should reject regional agent without region:manage claim attempting DELETE /locations/{id} with 403 FORBIDDEN"() {
        when: "a regional agent attempts to delete a location via HTTP DELETE"
        client.exchange(asRegionAgent(HttpRequest.DELETE("${BASE_PATH}/${UUID.randomUUID()}")))

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    /********** LIST Tests **********/

    def "LIST | should retrieve locations with pagination"() {
        given: "two persisted locations"
        dataBuilder.location().withName("Test Paging Loc 1").withAddress("123 St", "City", "UT", "84000", "US").withGeometry(createPoint()).persist()
        dataBuilder.location().withName("Test Paging Loc 2").withAddress("456 St", "City", "UT", "84000", "US").withGeometry(createPoint()).persist()

        when: "requesting locations via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/locations?size=5")), Map)

        then: "the response is 200 OK with content list"
        Map body = response.body()
        verifyAll {
            response.status == HttpStatus.OK
            body.content instanceof List
            body.content.size() >= 2
        }
    }

    def "LIST | should include timezone field in location list items"() {
        given: "a persisted location in Denver"
        String denverName = "AAAA Denver List ${UUID.randomUUID().toString().substring(0, 8)}"
        def request = new CreateLocationRequest(denverName, "123 Main St", "Denver", "CO", "80202", "US", -104.9903, 39.7392)
        Location created = track(client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, request)), Location).body())
        assert created.timezone() == "America/Denver"

        when: "requesting locations via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET(BASE_PATH)), Map)

        then: "the response includes the location with its timezone"
        Map body = response.body()
        List items = body.content as List
        def item = items.find { it.id == created.id().toString() }
        verifyAll {
            response.status == HttpStatus.OK
            item != null
            item.timezone == "America/Denver"
        }
    }

    def "LIST | should reject unauthenticated GET /locations with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to list locations"
        client.exchange(HttpRequest.GET("/locations"))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "CREATE and UPDATE | persists, trims, and clears accessibilityNotes"() {
        given: "a create request with padded accessibilityNotes"
        def createRequest = new CreateLocationRequest(
                "Accessible Center ${UUID.randomUUID().toString().take(8)}",
                "1600 Glenarm Pl",
                "Denver",
                "CO",
                "80202",
                "US",
                -104.9903d,
                39.7392d,
                "America/Denver",
                "  Wheelchair ramp on north side; elevator to 2nd floor  "
        )

        when: "creating the location"
        def createResponse = client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, createRequest)), Location)
        Location created = track(createResponse.body())

        then: "trimmed accessibilityNotes are returned and saved"
        verifyAll(created) {
            createResponse.status == HttpStatus.OK
            accessibilityNotes() == "Wheelchair ramp on north side; elevator to 2nd floor"
            locationRepository.findById(id()).orElseThrow().accessibilityNotes() == "Wheelchair ramp on north side; elevator to 2nd floor"
        }

        when: "updating the location with blank accessibilityNotes"
        def updateRequest = new UpdateLocationRequest(
                created.name(),
                created.addressLine(),
                created.city(),
                created.stateProvince(),
                created.postalCode(),
                created.countryCode(),
                -104.9903d,
                39.7392d,
                "America/Denver",
                "   "
        )
        Location updated = client.exchange(asGlobalAdmin(HttpRequest.PUT("${BASE_PATH}/${created.id()}", updateRequest)), Location).body()

        then: "accessibilityNotes are cleared to null"
        verifyAll(updated) {
            accessibilityNotes() == null
            locationRepository.findById(created.id()).orElseThrow().accessibilityNotes() == null
        }
    }

    def "CREATE | rejects accessibilityNotes longer than 2000 characters with 400 BAD_REQUEST"() {
        given: "a create request with oversized accessibilityNotes"
        def request = new CreateLocationRequest(
                "Too Long Notes",
                "1600 Glenarm Pl",
                "Denver",
                "CO",
                "80202",
                "US",
                -104.9903d,
                39.7392d,
                "America/Denver",
                "a" * 2001
        )

        when: "creating the location"
        client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, request)), Location)

        then: "400 BAD_REQUEST is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST
    }

    @Unroll
    def "DELETE | #callerLabel gets #expectedStatus deleting a location referenced by a shift"(
            String callerLabel,
            HttpStatus expectedStatus
    ) {
        given: "a Denver location referenced by an active shift"
        def org = dataBuilder.organization().persist()
        def location = dataBuilder.location()
                .withName("Shift Referenced Location ${UUID.randomUUID().toString().take(8)}")
                .withAddress("1600 Stout St", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7392d)
                .persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .atLocation(location)
                .persist()
        dataBuilder.shift()
                .forProject(project)
                .atLocation(location)
                .persist()
        def baseRequest = HttpRequest.DELETE("${BASE_PATH}/${location.id()}")
        def request = switch (callerLabel) {
            case "globalAdmin" -> asGlobalAdmin(baseRequest)
            case "regionDirector" -> asRegionDirector(baseRequest)
            case "standardUser" -> asStandardUser(baseRequest)
            default -> asRegionAgent(baseRequest)
        }

        when: "attempting to delete the referenced location"
        client.exchange(request)

        then: "expected error status is returned without SQL leak and location remains"
        def e = thrown(HttpClientResponseException)
        String rawBody = e.response.getBody(String).orElse("")
        String message = e.response.getBody(Map).orElse([:]).message?.toString()
        verifyAll {
            e.status == expectedStatus
            locationRepository.existsById(location.id())
            expectedStatus != HttpStatus.CONFLICT || message == "Resource cannot be deleted because it is referenced by other records"
            !rawBody.contains("shifts_location_id_fkey")
            !rawBody.contains("DELETE")
        }

        where:
        callerLabel      | expectedStatus
        "globalAdmin"    | HttpStatus.CONFLICT
        "regionDirector" | HttpStatus.CONFLICT
        "standardUser"   | HttpStatus.FORBIDDEN
        "regionAgent"    | HttpStatus.FORBIDDEN
    }
}
