package lol.pbu.kaiju.boundary

import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import lol.pbu.kaiju.location.LocationRepository
import lol.pbu.kaiju.security.AuthorizationService
import lol.pbu.kaiju.security.PermissionQueryRepository
import lol.pbu.kaiju.shared.Coordinates
import lol.pbu.kaiju.shared.SpatialMappingService
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRepository
import lol.pbu.kaiju.user.UserRole
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.Polygon
import org.locationtech.jts.geom.PrecisionModel
import spock.lang.Specification
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset

class BoundaryServiceSpec extends Specification {

    BoundaryRepository boundaryRepository = Mock(BoundaryRepository)
    UserRepository userRepository = Mock(UserRepository)
    GeometryFactory geometryFactory = new GeometryFactory(new PrecisionModel(), 4326)
    SpatialMappingService spatialMappingService = new SpatialMappingService(geometryFactory)
    AuthorizationService authorizationService = new AuthorizationService(
            Mock(PermissionQueryRepository),
            userRepository,
            Mock(LocationRepository),
            boundaryRepository,
            geometryFactory
    )
    BoundaryService service = new BoundaryService(boundaryRepository, spatialMappingService, authorizationService)

    private static User actor(UUID id, UserRole role = UserRole.GLOBAL_ADMIN) {
        new User(id, "actor-${id}@example.com", role, OffsetDateTime.now(ZoneOffset.UTC))
    }

    private static List<Coordinates> validCoords() {
        [
                new Coordinates(0.0d, 0.0d),
                new Coordinates(0.0d, 1.0d),
                new Coordinates(1.0d, 1.0d),
                new Coordinates(1.0d, 0.0d),
                new Coordinates(0.0d, 0.0d)
        ]
    }

    private Polygon validPolygon() {
        geometryFactory.createPolygon([
                new Coordinate(0, 0),
                new Coordinate(0, 1),
                new Coordinate(1, 1),
                new Coordinate(1, 0),
                new Coordinate(0, 0)
        ] as Coordinate[])
    }

    @Unroll
    def "getBoundaries resolves pageable for #scenario"() {
        given: "a repository returning an empty page"
        CursoredPageable captured = null
        boundaryRepository.findAll(_ as CursoredPageable) >> { CursoredPageable p ->
            captured = p
            return CursoredPage.empty()
        }

        when: "listing boundaries"
        CursoredPage<Boundary> result = service.getBoundaries(inputPageable)

        then: "the resolved pageable applies default sort when unsorted"
        verifyAll {
            result.empty
            captured != null
            captured.size == expectedSize
            captured.sort.orderBy[0].property == expectedSort
        }

        where:
        scenario        | inputPageable                                             | expectedSize | expectedSort
        "null pageable" | null                                                      | 20           | BoundaryService.DEFAULT_SORT_FIELD
        "custom sort"   | CursoredPageable.from(15, Sort.of(Sort.Order.desc("id"))) | 15           | "id"
    }

    def "getBoundary returns repository result by id"() {
        given: "a boundary id"
        UUID id = UUID.randomUUID()
        Boundary expected = Boundary.forUpdate(id, "Zone A", validPolygon())
        boundaryRepository.findById(id) >> Optional.of(expected)

        when: "fetching the boundary"
        Optional<Boundary> result = service.getBoundary(id)

        then: "the matching boundary is returned"
        verifyAll {
            result.present
            result.get() == expected
        }
    }

    @Unroll
    def "#operation rejects invalid coordinates (#scenario) with 400 BAD_REQUEST before authorization"() {
        given: "an invalid coordinate list"
        UUID actorId = UUID.randomUUID()
        UUID id = UUID.randomUUID()

        when: "invoking the boundary write operation"
        if (operation == "createBoundary") {
            service.createBoundary(new CreateBoundaryRequest("Zone", coords), actorId)
        } else {
            service.updateBoundary(id, new UpdateBoundaryRequest("Zone", coords), actorId)
        }

        then: "400 BAD_REQUEST is thrown without calling authorization or repository"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.BAD_REQUEST
        0 * userRepository._
        0 * boundaryRepository._

        where:
        [operation, scenario, coords] << [
                ["createBoundary", "updateBoundary"],
                [
                        ["null list", null],
                        ["fewer than 3 points", [new Coordinates(0.0d, 0.0d), new Coordinates(1.0d, 1.0d)]],
                        ["degenerate closed 3-point ring", [new Coordinates(0.0d, 0.0d), new Coordinates(1.0d, 1.0d), new Coordinates(0.0d, 0.0d)]],
                        ["longitude out of bounds", [new Coordinates(181.0d, 0.0d), new Coordinates(0.0d, 1.0d), new Coordinates(1.0d, 1.0d)]],
                        ["latitude out of bounds", [new Coordinates(0.0d, -91.0d), new Coordinates(0.0d, 1.0d), new Coordinates(1.0d, 1.0d)]],
                        ["NaN coordinate", [new Coordinates(Double.NaN, 0.0d), new Coordinates(0.0d, 1.0d), new Coordinates(1.0d, 1.0d)]]
                ]
        ].combinations().collect { op, c -> [op, c[0], c[1]] }
    }

    @Unroll
    def "#operation rejects topologically invalid #scenario with 422 UNPROCESSABLE_ENTITY before authorization"() {
        given: "a topologically invalid polygon"
        UUID actorId = UUID.randomUUID()
        UUID id = UUID.randomUUID()

        when: "invoking the boundary write operation"
        if (operation == "createBoundary") {
            service.createBoundary(new CreateBoundaryRequest("Invalid Zone", coords), actorId)
        } else {
            service.updateBoundary(id, new UpdateBoundaryRequest("Invalid Zone", coords), actorId)
        }

        then: "422 UNPROCESSABLE_ENTITY is thrown without calling authorization or repository"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.UNPROCESSABLE_ENTITY
        0 * userRepository._
        0 * boundaryRepository._

        where:
        [operation, scenario, coords] << [
                ["createBoundary", "updateBoundary"],
                [
                        [
                                "self-intersecting bowtie",
                                [
                                        new Coordinates(0.0d, 0.0d),
                                        new Coordinates(1.0d, 1.0d),
                                        new Coordinates(1.0d, 0.0d),
                                        new Coordinates(0.0d, 1.0d)
                                ]
                        ],
                        [
                                "collinear triangle",
                                [
                                        new Coordinates(0.0d, 0.0d),
                                        new Coordinates(1.0d, 1.0d),
                                        new Coordinates(2.0d, 2.0d)
                                ]
                        ]
                ]
        ].combinations().collect { op, c -> [op, c[0], c[1]] }
    }

    def "createBoundary stops at 403 without saving when unauthorized"() {
        given: "a regional director outside the boundary area"
        UUID actorId = UUID.randomUUID()
        userRepository.findById(actorId) >> Optional.of(actor(actorId, UserRole.REGION_DIRECTOR))

        when: "creating a boundary"
        service.createBoundary(new CreateBoundaryRequest("Denied", validCoords()), actorId)

        then: "403 FORBIDDEN is thrown and save is never called"
        1 * boundaryRepository.isGeometryInDirectorRegion(actorId, _ as Polygon) >> false
        0 * boundaryRepository.save(_)
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.FORBIDDEN
    }

    def "createBoundary authorizes polygon and saves boundary"() {
        given: "an authorized caller and valid request"
        UUID actorId = UUID.randomUUID()
        UUID savedId = UUID.randomUUID()

        when: "creating a boundary"
        Boundary saved = service.createBoundary(new CreateBoundaryRequest("District 1", validCoords()), actorId)

        then: "authorization runs before save and persisted boundary is returned"
        1 * userRepository.findById(actorId) >> Optional.of(actor(actorId))
        then:
        1 * boundaryRepository.save(_ as Boundary) >> { Boundary b -> b.withId(savedId) }
        verifyAll(saved) {
            id() == savedId
            name() == "District 1"
            geom() instanceof Polygon
            geom().valid
        }
    }

    def "updateBoundary stops at 403 without updating when unauthorized"() {
        given: "a regional director without jurisdiction over the target boundary"
        UUID id = UUID.randomUUID()
        UUID actorId = UUID.randomUUID()
        userRepository.findById(actorId) >> Optional.of(actor(actorId, UserRole.REGION_DIRECTOR))

        when: "updating a boundary"
        service.updateBoundary(id, new UpdateBoundaryRequest("Denied", validCoords()), actorId)

        then: "403 FORBIDDEN is thrown and updateBoundary is never called"
        1 * boundaryRepository.isBoundaryInDirectorRegion(actorId, id) >> false
        0 * boundaryRepository.updateBoundary(_, _, _)
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.FORBIDDEN
    }

    def "updateBoundary checks authorization before update and throws 404 when missing"() {
        given: "an authorized update for a missing boundary"
        UUID id = UUID.randomUUID()
        UUID actorId = UUID.randomUUID()

        when: "updating the boundary"
        service.updateBoundary(id, new UpdateBoundaryRequest("Missing", validCoords()), actorId)

        then: "authorization runs before updateBoundary and 404 NOT_FOUND is thrown"
        1 * userRepository.findById(actorId) >> Optional.of(actor(actorId))
        then:
        1 * boundaryRepository.updateBoundary(id, "Missing", _ as Polygon) >> 0L
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.NOT_FOUND
    }

    def "updateBoundary authorizes polygon, updates repository, and returns updated boundary"() {
        given: "an existing boundary"
        UUID targetId = UUID.randomUUID()
        UUID actorId = UUID.randomUUID()

        when: "updating the boundary"
        Boundary updated = service.updateBoundary(targetId, new UpdateBoundaryRequest("Renamed", validCoords()), actorId)

        then: "authorization runs before update and updated boundary is returned"
        1 * userRepository.findById(actorId) >> Optional.of(actor(actorId))
        then:
        1 * boundaryRepository.updateBoundary(targetId, "Renamed", _ as Polygon) >> 1L
        verifyAll(updated) {
            id() == targetId
            name() == "Renamed"
            geom() instanceof Polygon
            geom().valid
        }
    }

    def "deleteBoundary stops at 403 without deleting when unauthorized"() {
        given: "a regional director without jurisdiction over the boundary"
        UUID id = UUID.randomUUID()
        UUID actorId = UUID.randomUUID()
        userRepository.findById(actorId) >> Optional.of(actor(actorId, UserRole.REGION_DIRECTOR))

        when: "deleting the boundary"
        service.deleteBoundary(id, actorId)

        then: "403 FORBIDDEN is thrown and removeById is never called"
        1 * boundaryRepository.isBoundaryInDirectorRegion(actorId, id) >> false
        0 * boundaryRepository.removeById(_)
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.FORBIDDEN
    }

    def "deleteBoundary checks authorization before delete and throws 404 when missing"() {
        given: "an authorized delete for a missing boundary"
        UUID id = UUID.randomUUID()
        UUID actorId = UUID.randomUUID()

        when: "deleting the boundary"
        service.deleteBoundary(id, actorId)

        then: "authorization runs before removeById and 404 NOT_FOUND is thrown"
        1 * userRepository.findById(actorId) >> Optional.of(actor(actorId))
        then:
        1 * boundaryRepository.removeById(id) >> 0L
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.NOT_FOUND
    }

    def "deleteBoundary succeeds when repository deletes a row"() {
        given: "an existing boundary"
        UUID id = UUID.randomUUID()
        UUID actorId = UUID.randomUUID()

        when: "deleting the boundary"
        service.deleteBoundary(id, actorId)

        then: "authorization and delete both run"
        1 * userRepository.findById(actorId) >> Optional.of(actor(actorId))
        then:
        1 * boundaryRepository.removeById(id) >> 1L
        noExceptionThrown()
    }
}
