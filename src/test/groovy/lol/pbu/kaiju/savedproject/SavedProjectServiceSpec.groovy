package lol.pbu.kaiju.savedproject

import io.micronaut.data.exceptions.DataAccessException
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import lol.pbu.kaiju.domain.User
import lol.pbu.kaiju.model.ProjectSearchCard
import lol.pbu.kaiju.model.UserRole
import lol.pbu.kaiju.repository.BoundaryRepository
import lol.pbu.kaiju.repository.LocationRepository
import lol.pbu.kaiju.repository.PermissionQueryRepository
import lol.pbu.kaiju.repository.ProjectContributionRepository
import lol.pbu.kaiju.repository.ProjectRepository
import lol.pbu.kaiju.repository.UserRepository
import lol.pbu.kaiju.security.AuthorizationService
import lol.pbu.kaiju.service.ProjectReadService
import lol.pbu.kaiju.service.ShiftService
import org.locationtech.jts.geom.GeometryFactory
import org.postgresql.util.PSQLState
import spock.lang.Specification
import spock.lang.Unroll

import java.sql.SQLException
import java.time.OffsetDateTime
import java.time.ZoneOffset

class SavedProjectServiceSpec extends Specification {

    SavedProjectRepository savedProjectRepository = Mock(SavedProjectRepository)
    UserRepository userRepository = Mock(UserRepository)
    AuthorizationService authorizationService = new AuthorizationService(
            Mock(PermissionQueryRepository),
            userRepository,
            Mock(LocationRepository),
            Mock(BoundaryRepository),
            new GeometryFactory()
    )
    ProjectReadService projectReadService = new ProjectReadService(
            Mock(ProjectRepository),
            Mock(ProjectContributionRepository),
            Mock(ShiftService),
            authorizationService
    )
    SavedProjectService service = new SavedProjectService(
            savedProjectRepository,
            userRepository,
            projectReadService,
            authorizationService
    )

    private static User activeUser(UUID id) {
        return new User(id, "user-${id}@example.com", UserRole.STANDARD_USER, OffsetDateTime.now(ZoneOffset.UTC))
    }

    @Unroll
    def "saveProject throws 401 UNAUTHORIZED when actor is #scenario"() {
        given: "a missing or soft-deleted actor user"
        UUID actorId = UUID.randomUUID()
        UUID projectId = UUID.randomUUID()
        userRepository.lockActiveByIdForShare(actorId) >> Optional.empty()

        when: "saving a project"
        service.saveProject(actorId, projectId)

        then: "401 UNAUTHORIZED is thrown and repository save is never called"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.UNAUTHORIZED
        0 * savedProjectRepository.saveIfVisible(_, _)

        where:
        scenario << ["missing", "soft-deleted"]
    }

    def "saveProject throws 404 NOT_FOUND when project is not visible or missing"() {
        given: "an active actor and an invisible project"
        UUID actorId = UUID.randomUUID()
        UUID projectId = UUID.randomUUID()
        userRepository.lockActiveByIdForShare(actorId) >> Optional.of(actorId)
        savedProjectRepository.saveIfVisible(actorId, projectId) >> false

        when: "saving the project"
        service.saveProject(actorId, projectId)

        then: "404 NOT_FOUND is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.NOT_FOUND
    }

    def "saveProject succeeds when actor is active and project is visible"() {
        given: "an active actor and a visible project"
        UUID actorId = UUID.randomUUID()
        UUID projectId = UUID.randomUUID()
        userRepository.lockActiveByIdForShare(actorId) >> Optional.of(actorId)
        savedProjectRepository.saveIfVisible(actorId, projectId) >> true

        when: "saving the project"
        service.saveProject(actorId, projectId)

        then: "no exception is thrown"
        noExceptionThrown()
    }

    @Unroll
    def "saveProject translates #scenario into 404 NOT_FOUND"() {
        given: "an active actor and a repository raising a DataAccessException wrapping FK violation"
        UUID actorId = UUID.randomUUID()
        UUID projectId = UUID.randomUUID()
        userRepository.lockActiveByIdForShare(actorId) >> Optional.of(actorId)
        SQLException fkException = new SQLException("FK violation", PSQLState.FOREIGN_KEY_VIOLATION.getState())
        Throwable cause = nested ? new RuntimeException("wrapper", fkException) : fkException
        savedProjectRepository.saveIfVisible(actorId, projectId) >> {
            throw new DataAccessException("Constraint failed", cause)
        }

        when: "saving the project"
        service.saveProject(actorId, projectId)

        then: "404 NOT_FOUND is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.NOT_FOUND

        where:
        scenario                   | nested
        "direct FK SQLException"   | false
        "nested FK SQLException"   | true
    }

    @Unroll
    def "saveProject rethrows DataAccessException when #scenario"() {
        given: "an active actor and a non-FK DataAccessException"
        UUID actorId = UUID.randomUUID()
        UUID projectId = UUID.randomUUID()
        userRepository.lockActiveByIdForShare(actorId) >> Optional.of(actorId)
        DataAccessException failure = new DataAccessException("Database failure", cause)
        savedProjectRepository.saveIfVisible(actorId, projectId) >> { throw failure }

        when: "saving the project"
        service.saveProject(actorId, projectId)

        then: "the original DataAccessException is rethrown"
        DataAccessException ex = thrown()
        ex.is(failure)

        where:
        scenario                   | cause
        "cause is null"            | null
        "cause is non-SQL error"   | new IllegalStateException("Unexpected state")
        "SQLException is non-FK"   | new SQLException("Unique violation", PSQLState.UNIQUE_VIOLATION.getState())
    }

    def "listSavedProjects normalizes pageable and delegates to repository"() {
        given: "an active actor and a non-standard pageable"
        UUID actorId = UUID.randomUUID()
        User actor = activeUser(actorId)
        Pageable requested = Pageable.from(1, 500, Sort.of(Sort.Order.asc("title")))
        Pageable captured = null
        userRepository.findById(actorId) >> Optional.of(actor)
        savedProjectRepository.findSavedProjectCards(actorId, _ as Pageable) >> { UUID id, Pageable p ->
            captured = p
            return Page.of([], p, 0L)
        }

        when: "listing saved projects"
        Page<ProjectSearchCard> result = service.listSavedProjects(actorId, requested)

        then: "pageable size is capped to 100 and sort is stripped"
        verifyAll {
            result.totalSize == 0
            captured != null
            captured.number == 1
            captured.size == 100
            captured.sort.orderBy.isEmpty()
        }
    }

    def "listSavedProjects throws 401 UNAUTHORIZED when actor is missing"() {
        given: "a missing actor"
        UUID actorId = UUID.randomUUID()
        userRepository.findById(actorId) >> Optional.empty()

        when: "listing saved projects"
        service.listSavedProjects(actorId, null)

        then: "401 UNAUTHORIZED is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.UNAUTHORIZED
    }

    def "removeSavedProject requires active actor and deletes saved row"() {
        given: "an active actor and a project ID"
        UUID actorId = UUID.randomUUID()
        UUID projectId = UUID.randomUUID()
        userRepository.findById(actorId) >> Optional.of(activeUser(actorId))

        when: "removing the saved project"
        service.removeSavedProject(actorId, projectId)

        then: "deleteSavedProject is invoked once"
        1 * savedProjectRepository.deleteSavedProject(actorId, projectId)
    }
}
