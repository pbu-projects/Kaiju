package lol.pbu.kaiju.location

import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import lol.pbu.kaiju.boundary.BoundaryRepository
import lol.pbu.kaiju.security.AuthorizationService
import lol.pbu.kaiju.security.PermissionQueryRepository
import lol.pbu.kaiju.shared.SpatialMappingService
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRepository
import lol.pbu.kaiju.user.UserRole
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.Point
import org.locationtech.jts.geom.PrecisionModel
import spock.lang.Specification
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset

class LocationServiceSpec extends Specification {

    LocationRepository locationRepository = Mock(LocationRepository)
    UserRepository userRepository = Mock(UserRepository)
    GeometryFactory geometryFactory = new GeometryFactory(new PrecisionModel(), 4326)
    SpatialMappingService spatialMappingService = new SpatialMappingService(geometryFactory)
    AuthorizationService authorizationService = new AuthorizationService(
            Mock(PermissionQueryRepository),
            userRepository,
            locationRepository,
            Mock(BoundaryRepository),
            geometryFactory
    )
    LocationService service = new LocationService(locationRepository, spatialMappingService, authorizationService)

    private Point point(double lon = -104.9903, double lat = 39.7392) {
        geometryFactory.createPoint(new Coordinate(lon, lat))
    }

    private static User actor(UUID id, UserRole role = UserRole.GLOBAL_ADMIN) {
        new User(id, "actor-${id}@example.com", role, OffsetDateTime.now(ZoneOffset.UTC))
    }

    @Unroll
    def "getLocations resolves pageable for #scenario"() {
        given: "a repository returning an empty page"
        CursoredPageable captured = null
        locationRepository.findAll(_ as CursoredPageable) >> { CursoredPageable p ->
            captured = p
            return CursoredPage.empty()
        }

        when: "listing locations"
        CursoredPage<Location> result = service.getLocations(inputPageable)

        then: "the resolved pageable applies default sort when unsorted"
        verifyAll {
            result.empty
            captured != null
            captured.size == expectedSize
            captured.sort.orderBy[0].property == expectedSort
        }

        where:
        scenario        | inputPageable                                               | expectedSize | expectedSort
        "null pageable" | null                                                        | 20           | LocationService.DEFAULT_SORT_FIELD
        "custom sort"   | CursoredPageable.from(10, Sort.of(Sort.Order.desc("city"))) | 10           | "city"
    }

    def "getLocation returns repository result by id"() {
        given: "a location id"
        UUID id = UUID.randomUUID()
        Location expected = new Location(id, "Hall", "1 Main St", "Denver", "CO", "80202", "US", point())
        locationRepository.findById(id) >> Optional.of(expected)

        when: "fetching the location"
        Optional<Location> result = service.getLocation(id)

        then: "the matching location is returned"
        verifyAll {
            result.present
            result.get() == expected
        }
    }

    @Unroll
    def "resolveTimezone returns #expected when point is null and fallback is #scenario"() {
        when: "resolving timezone with a null point"
        String result = service.resolveTimezone(null, fallback)

        then: "the normalized fallback is returned without querying PostGIS"
        0 * locationRepository.findTimezoneByPoint(_)
        result == expected

        where:
        scenario          | fallback  | expected
        "padded fallback" | "  UTC  " | "UTC"
        "null"            | null      | null
        "blank"           | "   "     | null
    }

    def "resolveTimezone returns PostGIS match when present"() {
        given: "a point inside a known timezone boundary"
        Point denver = point()
        locationRepository.findTimezoneByPoint(denver) >> Optional.of("America/Denver")

        when: "resolving timezone"
        String result = service.resolveTimezone(denver, "UTC")

        then: "the boundary match takes precedence over fallback"
        result == "America/Denver"
    }

    @Unroll
    def "#operation rejects invalid coordinates (#scenario) with 400 BAD_REQUEST"() {
        given: "a request with invalid coordinates"
        UUID actorId = UUID.randomUUID()
        UUID id = UUID.randomUUID()

        when: "invoking the location write operation"
        if (operation == "createLocation") {
            CreateLocationRequest request = new CreateLocationRequest(
                    "Bad Coords", "1 Main St", "Denver", "CO", "80202", "US", lon, lat
            )
            service.createLocation(request, actorId)
        } else {
            UpdateLocationRequest request = new UpdateLocationRequest(
                    "Bad Coords", "1 Main St", "Denver", "CO", "80202", "US", lon, lat
            )
            service.updateLocation(id, request, actorId)
        }

        then: "400 BAD_REQUEST is thrown before authorization or repository lookup"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.BAD_REQUEST
        0 * userRepository._
        0 * locationRepository._

        where:
        [operation, scenario, lon, lat] << [
                ["createLocation", "updateLocation"],
                [
                        ["both null", null, null],
                        ["null longitude", null, 39.7392d],
                        ["null latitude", -104.9903d, null],
                        ["NaN longitude", Double.NaN, 39.7392d],
                        ["NaN latitude", -104.9903d, Double.NaN],
                        ["+Inf latitude", -104.9903d, Double.POSITIVE_INFINITY],
                        ["-Inf longitude", Double.NEGATIVE_INFINITY, 39.7392d],
                        ["lon > 180", 180.1d, 39.7392d],
                        ["lon < -180", -180.1d, 39.7392d],
                        ["lat > 90", -104.9903d, 90.1d],
                        ["lat < -90", -104.9903d, -90.1d]
                ]
        ].combinations().collect { op, c -> [op, c[0], c[1], c[2]] }
    }

    def "createLocation stops at 403 without saving when unauthorized"() {
        given: "a regional director without jurisdiction over the target coordinates"
        UUID actorId = UUID.randomUUID()
        CreateLocationRequest request = new CreateLocationRequest(
                "Forbidden", "1 Main St", "Denver", "CO", "80202", "US", -104.9903d, 39.7392d
        )
        userRepository.findById(actorId) >> Optional.of(actor(actorId, UserRole.REGION_DIRECTOR))

        when: "creating the location"
        service.createLocation(request, actorId)

        then: "403 FORBIDDEN is thrown and save is never called"
        1 * locationRepository.isPointInDirectorRegion(actorId, _ as Point) >> false
        0 * locationRepository.save(_)
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.FORBIDDEN
    }

    def "createLocation authorizes, resolves timezone, and saves location"() {
        given: "a valid location create request and global admin actor"
        UUID actorId = UUID.randomUUID()
        CreateLocationRequest request = new CreateLocationRequest(
                "Community Center", "1600 Glenarm Pl", "Denver", "CO", "80202", "US",
                -104.9903d, 39.7392d, null, "  Ramp at main door  "
        )

        when: "creating the location"
        Location saved = service.createLocation(request, actorId)

        then: "authorization runs before save and persisted fields match"
        1 * userRepository.findById(actorId) >> Optional.of(actor(actorId))
        then:
        1 * locationRepository.findTimezoneByPoint(_ as Point) >> Optional.of("America/Denver")
        1 * locationRepository.save(_ as Location) >> { Location loc -> loc.withId(UUID.randomUUID()) }
        verifyAll(saved) {
            id() != null
            name() == "Community Center"
            timezone() == "America/Denver"
            accessibilityNotes() == "Ramp at main door"
            geom().x == -104.9903d
            geom().y == 39.7392d
        }
    }

    def "updateLocation checks authorization before lookup and throws 404 when missing"() {
        given: "a missing location id and an authorized caller"
        UUID id = UUID.randomUUID()
        UUID actorId = UUID.randomUUID()
        UpdateLocationRequest request = new UpdateLocationRequest(
                "Missing", "1 Main St", "Denver", "CO", "80202", "US", -104.9903d, 39.7392d
        )

        when: "updating the missing location"
        service.updateLocation(id, request, actorId)

        then: "authorization runs before findById and 404 NOT_FOUND is thrown"
        1 * userRepository.findById(actorId) >> Optional.of(actor(actorId))
        then:
        1 * locationRepository.findById(id) >> Optional.empty()
        0 * locationRepository.update(_)
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.NOT_FOUND
    }

    def "updateLocation stops at 403 without looking up location when unauthorized"() {
        given: "a regional director without jurisdiction over the target location"
        UUID id = UUID.randomUUID()
        UUID actorId = UUID.randomUUID()
        UpdateLocationRequest request = new UpdateLocationRequest(
                "Forbidden", "1 Main St", "Denver", "CO", "80202", "US", -104.9903d, 39.7392d
        )
        userRepository.findById(actorId) >> Optional.of(actor(actorId, UserRole.REGION_DIRECTOR))

        when: "updating the location"
        service.updateLocation(id, request, actorId)

        then: "403 FORBIDDEN is thrown and findById is never called"
        1 * locationRepository.isLocationInDirectorRegion(actorId, id) >> false
        0 * locationRepository.findById(_)
        0 * locationRepository.update(_)
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.FORBIDDEN
    }

    def "updateLocation resolves timezone when existing location has null geometry"() {
        given: "an existing location with null geometry"
        UUID locId = UUID.randomUUID()
        UUID actorId = UUID.randomUUID()
        Location existingNoGeom = new Location(locId, "Legacy Site", "1 Main St", "Denver", "CO", "80202", "US", null, "America/Denver")
        userRepository.findById(actorId) >> Optional.of(actor(actorId))
        locationRepository.findById(locId) >> Optional.of(existingNoGeom)
        locationRepository.findTimezoneByPoint(_ as Point) >> Optional.of("America/Chicago")
        locationRepository.update(_ as Location) >> { Location loc -> loc }
        UpdateLocationRequest updateRequest = new UpdateLocationRequest(
                "Legacy Site", "1 Main St", "Chicago", "IL", "60601", "US", -87.6298d, 41.8781d
        )

        when: "updating the location"
        Location updated = service.updateLocation(locId, updateRequest, actorId)

        then: "timezone is resolved from the new point instead of reading existing null geometry"
        verifyAll(updated) {
            id() == locId
            timezone() == "America/Chicago"
            geom() != null
        }
    }

    def "updateLocation preserves existing timezone when coordinates are unchanged and no timezone override is sent"() {
        given: "an existing Denver location with resolved timezone"
        UUID id = UUID.randomUUID()
        UUID actorId = UUID.randomUUID()
        Location existing = new Location(id, "Old Name", "1 Main St", "Denver", "CO", "80202", "US", point(), "America/Denver")
        userRepository.findById(actorId) >> Optional.of(actor(actorId))
        locationRepository.findById(id) >> Optional.of(existing)
        locationRepository.update(_ as Location) >> { Location loc -> loc }
        UpdateLocationRequest request = new UpdateLocationRequest(
                "New Name", "1 Main St", "Denver", "CO", "80202", "US", -104.9903d, 39.7392d, "   "
        )

        when: "updating without changing coordinates"
        Location updated = service.updateLocation(id, request, actorId)

        then: "existing timezone is kept without re-querying PostGIS"
        0 * locationRepository.findTimezoneByPoint(_)
        verifyAll(updated) {
            name() == "New Name"
            timezone() == "America/Denver"
        }
    }

    def "updateLocation overrides timezone when coordinates are unchanged and explicit timezone is sent"() {
        given: "an existing Denver location"
        UUID id = UUID.randomUUID()
        UUID actorId = UUID.randomUUID()
        Location existing = new Location(id, "Site", "1 Main St", "Denver", "CO", "80202", "US", point(), "America/Denver")
        userRepository.findById(actorId) >> Optional.of(actor(actorId))
        locationRepository.findById(id) >> Optional.of(existing)
        locationRepository.update(_ as Location) >> { Location loc -> loc }
        UpdateLocationRequest request = new UpdateLocationRequest(
                "Site", "1 Main St", "Denver", "CO", "80202", "US", -104.9903d, 39.7392d, "  America/Boise  "
        )

        when: "updating with an explicit timezone override"
        Location updated = service.updateLocation(id, request, actorId)

        then: "the normalized requested timezone replaces the existing one"
        0 * locationRepository.findTimezoneByPoint(_)
        updated.timezone() == "America/Boise"
    }

    def "deleteLocation checks authorization before delete and throws 404 when missing"() {
        given: "an authorized delete for a missing location"
        UUID id = UUID.randomUUID()
        UUID actorId = UUID.randomUUID()

        when: "deleting the location"
        service.deleteLocation(id, actorId)

        then: "authorization runs before removeById and 404 NOT_FOUND is thrown"
        1 * userRepository.findById(actorId) >> Optional.of(actor(actorId))
        then:
        1 * locationRepository.removeById(id) >> 0L
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.NOT_FOUND
    }

    def "deleteLocation stops at 403 without deleting when unauthorized"() {
        given: "a regional director without jurisdiction over the location"
        UUID id = UUID.randomUUID()
        UUID actorId = UUID.randomUUID()
        userRepository.findById(actorId) >> Optional.of(actor(actorId, UserRole.REGION_DIRECTOR))

        when: "deleting the location"
        service.deleteLocation(id, actorId)

        then: "403 FORBIDDEN is thrown and removeById is never called"
        1 * locationRepository.isLocationInDirectorRegion(actorId, id) >> false
        0 * locationRepository.removeById(_)
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.FORBIDDEN
    }

    def "deleteLocation succeeds when repository deletes a row"() {
        given: "an existing location"
        UUID id = UUID.randomUUID()
        UUID actorId = UUID.randomUUID()

        when: "deleting the location"
        service.deleteLocation(id, actorId)

        then: "authorization and delete both run"
        1 * userRepository.findById(actorId) >> Optional.of(actor(actorId))
        then:
        1 * locationRepository.removeById(id) >> 1L
        noExceptionThrown()
    }
}
