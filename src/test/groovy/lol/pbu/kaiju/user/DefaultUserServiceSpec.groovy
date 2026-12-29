package lol.pbu.kaiju.user

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.read.ListAppender
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.boundary.BoundaryRepository
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.location.LocationRepository
import lol.pbu.kaiju.security.AuthorizationService
import lol.pbu.kaiju.security.PermissionQueryRepository
import org.locationtech.jts.geom.GeometryFactory
import org.postgresql.util.PSQLException
import org.postgresql.util.ServerErrorMessage
import org.slf4j.LoggerFactory
import spock.lang.Unroll

import java.sql.SQLException
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

@MicronautTest(transactional = false)
class DefaultUserServiceSpec extends BaseControllerSpec {

    @Inject
    UserService userService

    private Map createMockUserHarness(UserRole actorRole = UserRole.GLOBAL_ADMIN, boolean stubSave = true) {
        UserRepository mockUserRepo = Mock(UserRepository)
        AuthorizationService unitAuth = new AuthorizationService(
                Mock(PermissionQueryRepository),
                mockUserRepo,
                Mock(LocationRepository),
                Mock(BoundaryRepository),
                new GeometryFactory()
        )
        DefaultUserService unitService = new DefaultUserService(mockUserRepo, unitAuth)

        UUID actorId = UUID.randomUUID()
        UUID targetId = UUID.randomUUID()
        User actor = new User(actorId, "actor@example.com", actorRole, OffsetDateTime.now(ZoneOffset.UTC))
        User existing = new User(targetId, "old@example.com", UserRole.STANDARD_USER, OffsetDateTime.now(ZoneOffset.UTC))

        User currentTarget = existing
        mockUserRepo.findById(actorId) >> Optional.of(actor)
        if (stubSave) {
            mockUserRepo.save(_ as User) >> { User u -> u.withId(targetId) }
        }
        mockUserRepo.findById(targetId) >> { Optional.of(currentTarget) }
        mockUserRepo.updateUnboundEmailIfActive(targetId, _) >> { UUID id, String email ->
            currentTarget = currentTarget.withEmail(email)
            return 1L
        }
        mockUserRepo.updateRole(targetId, _) >> { UUID id, UserRole role ->
            currentTarget = currentTarget.withRole(role)
            return 1L
        }

        [
                unitService : unitService,
                mockUserRepo: mockUserRepo,
                actorId     : actorId,
                targetId    : targetId
        ]
    }

    @Unroll
    def "getUserByEmail returns #expectedPresent when looking up #scenario"() {
        given: "a persisted standard user"
        def target = dataBuilder.user().asStandardUser().persist()
        String query = useTargetUpperPadded ? "  ${target.email().toUpperCase(Locale.ROOT)}  " : rawInput

        when: "looking up the user by email"
        Optional<User> result = userService.getUserByEmail(query)

        then: "presence matches expectation"
        result.isPresent() == expectedPresent

        where:
        scenario                   | rawInput | useTargetUpperPadded || expectedPresent
        "null email"               | null     | false                || false
        "blank email"              | "   "    | false                || false
        "padded uppercase email"   | null     | true                 || true
    }

    def "getUsers returns a non-empty page of users"() {
        given: "a persisted user"
        dataBuilder.user().asStandardUser().persist()

        when: "listing users"
        def page = userService.getUsers(CursoredPageable.from(10, Sort.UNSORTED))

        then: "the page contains users"
        !page.content.isEmpty()
    }

    def "getCurrentUser throws NOT_FOUND when the user does not exist"() {
        when: "fetching the current user for an unknown ID"
        userService.getCurrentUser(UUID.randomUUID())

        then: "NOT_FOUND is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.NOT_FOUND
    }

    def "updateRole updates the role of an existing user"() {
        given: "a global admin and a standard user"
        def admin = dataBuilder.user().asAdmin().persist()
        def target = dataBuilder.user().asStandardUser().persist()

        when: "promoting the user to REGION_AGENT"
        User promoted = userService.updateRole(target.id(), UserRole.REGION_AGENT, admin.id())

        then: "the returned user has the updated role"
        promoted.role() == UserRole.REGION_AGENT
    }

    def "updateRole throws NOT_FOUND when the target user is missing"() {
        given: "a global admin"
        def admin = dataBuilder.user().asAdmin().persist()

        when: "updating the role of a missing user"
        userService.updateRole(UUID.randomUUID(), UserRole.REGION_AGENT, admin.id())

        then: "NOT_FOUND is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.NOT_FOUND
    }

    def "updateRole throws NOT_FOUND when the target user is soft-deleted"() {
        given: "a global admin and a soft-deleted user"
        def admin = dataBuilder.user().asAdmin().persist()
        def target = dataBuilder.user().asStandardUser().persist()
        userService.deleteUser(target.id(), admin.id())

        when: "updating the role of the soft-deleted user"
        userService.updateRole(target.id(), UserRole.REGION_AGENT, admin.id())

        then: "NOT_FOUND is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.NOT_FOUND
    }

    def "deleteUser throws NOT_FOUND when the target user is missing"() {
        given: "a global admin"
        def admin = dataBuilder.user().asAdmin().persist()

        when: "deleting a missing user"
        userService.deleteUser(UUID.randomUUID(), admin.id())

        then: "NOT_FOUND is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.NOT_FOUND
    }

    def "deleteUser removes an existing user"() {
        given: "a global admin and a disposable user"
        def admin = dataBuilder.user().asAdmin().persist()
        def disposable = dataBuilder.user().asStandardUser().persist()

        when: "deleting the user"
        userService.deleteUser(disposable.id(), admin.id())

        then: "the user can no longer be found"
        userService.getUserById(disposable.id(), admin.id()).isEmpty()
    }

    @Unroll
    def "createUser handles #scenario email"() {
        given: "a mocked DefaultUserService"
        def h = createMockUserHarness()

        when: "creating a user"
        User created = h.unitService.createUser(new User(null, inputEmail, null, null), h.actorId)

        then: "the email matches the expected value"
        created.email() == expectedEmail

        where:
        scenario                   | inputEmail                 || expectedEmail
        "null"                     | null                       || null
        "padded mixed-case"        | "  Created@Example.COM "   || "created@example.com"
    }

    @Unroll
    def "createUser sets #expectedRole when authorizeUserCreation allows #requestedRole"() {
        given: "a mocked DefaultUserService with a GLOBAL_ADMIN actor"
        def h = createMockUserHarness(UserRole.GLOBAL_ADMIN, false)

        when: "creating a user with role #requestedRole"
        User created = h.unitService.createUser(new User(null, "new@example.com", requestedRole, null), h.actorId)

        then: "save persists the resolved role and returns it"
        1 * h.mockUserRepo.save({ User u -> u.role() == expectedRole }) >> { User u -> u.withId(h.targetId) }
        verifyAll(created) {
            id() == h.targetId
            role() == expectedRole
        }

        where:
        requestedRole            || expectedRole
        null                     || UserRole.STANDARD_USER
        UserRole.STANDARD_USER   || UserRole.STANDARD_USER
        UserRole.REGION_AGENT    || UserRole.REGION_AGENT
        UserRole.REGION_DIRECTOR || UserRole.REGION_DIRECTOR
        UserRole.GLOBAL_ADMIN    || UserRole.GLOBAL_ADMIN
    }

    @Unroll
    def "createUser rejects elevated role #targetRole for #actorRole with 403 without saving"() {
        given: "a unit-tested DefaultUserService with non-admin actor #actorRole"
        def h = createMockUserHarness(actorRole, false)

        when: "creating a user with elevated role #targetRole"
        h.unitService.createUser(new User(null, "blocked@example.com", targetRole, null), h.actorId)

        then: "403 FORBIDDEN is thrown and save is never called"
        0 * h.mockUserRepo.save(_)
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.FORBIDDEN

        where:
        [actorRole, targetRole] << [
                [UserRole.STANDARD_USER, UserRole.REGION_AGENT, UserRole.REGION_DIRECTOR],
                [UserRole.REGION_AGENT, UserRole.REGION_DIRECTOR, UserRole.GLOBAL_ADMIN]
        ].combinations()
    }

    @Unroll
    def "updateUser handles #scenario email"() {
        given: "a mocked DefaultUserService"
        def h = createMockUserHarness()

        when: "updating a user"
        User updated = h.unitService.updateUser(h.targetId, new User(h.targetId, inputEmail, null, null), h.actorId)

        then: "the email matches the expected value"
        updated.email() == expectedEmail

        where:
        scenario                   | inputEmail                 || expectedEmail
        "null"                     | null                       || null
        "padded mixed-case"        | "  Updated@Example.COM "   || "updated@example.com"
    }

    @Unroll
    def "updateUser throws FORBIDDEN when a standard user updates #scenario"() {
        given: "two standard users"
        def actor = dataBuilder.user().asStandardUser().persist()
        def target = selfUpdate ? actor : dataBuilder.user().asStandardUser().persist()

        when: "the standard user tries to call updateUser"
        userService.updateUser(target.id(), User.forEmailUpdate(target.id(), "claimed-${UUID.randomUUID()}@example.com"), actor.id())

        then: "FORBIDDEN is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.FORBIDDEN

        where:
        scenario          | selfUpdate
        "their own email" | true
        "another user"    | false
    }

    def "updateUser throws CONFLICT when target user is bound to an external identity provider"() {
        given: "a global admin and an IdP-bound user"
        def admin = dataBuilder.user().asAdmin().persist()
        def boundUser = dataBuilder.user()
                .asStandardUser()
                .withIdentity(TEST_ISSUER, "sub-${UUID.randomUUID()}")
                .persist()

        when: "the admin tries to change the bound user's email"
        userService.updateUser(boundUser.id(), User.forEmailUpdate(boundUser.id(), "new-${UUID.randomUUID()}@example.com"), admin.id())

        then: "CONFLICT is thrown and email stays unchanged"
        HttpStatusException ex = thrown()
        verifyAll {
            ex.status == HttpStatus.CONFLICT
            userService.getUserById(boundUser.id(), admin.id()).get().email() == boundUser.email()
        }
    }

    def "updateUser throws CONFLICT when updating an unbound user to a duplicate email"() {
        given: "a global admin and two unbound users"
        def admin = dataBuilder.user().asAdmin().persist()
        def target = dataBuilder.user().asStandardUser().persist()
        def existing = dataBuilder.user().asStandardUser().persist()

        when: "the admin tries to update target to existing user's email"
        userService.updateUser(target.id(), User.forEmailUpdate(target.id(), existing.email()), admin.id())

        then: "CONFLICT is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.CONFLICT
    }

    def "updateUser throws NOT_FOUND when the target user is soft-deleted"() {
        given: "a global admin and a soft-deleted user"
        def admin = dataBuilder.user().asAdmin().persist()
        def target = dataBuilder.user().asStandardUser().persist()
        userService.deleteUser(target.id(), admin.id())

        when: "updating the soft-deleted user's email"
        userService.updateUser(target.id(), User.forEmailUpdate(target.id(), "new-${UUID.randomUUID()}@example.com"), admin.id())

        then: "NOT_FOUND is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "provisionOrGetUser rejects #scenario email over 255 characters with 401 UNAUTHORIZED"() {
        when: "provisioning with an overlong email"
        userService.provisionOrGetUser(TEST_ISSUER, "sub-${UUID.randomUUID()}", emailInput, UserRole.STANDARD_USER)

        then: "UNAUTHORIZED is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        scenario                     | emailInput
        "plain ASCII"                | "${'a' * 245}@example.com"
        "expanding Unicode lowercase" | "${'\u0130' * 130}@example.com"
    }

    @Unroll
    def "provisionOrGetUser rethrows #expectedType.simpleName without logging email PII when #scenario"() {
        given: "a mocked UserRepository that fails on save and a log appender"
        UserRepository repo = Mock(UserRepository)
        DefaultUserService svc = new DefaultUserService(
                repo,
                new AuthorizationService(Mock(PermissionQueryRepository), repo, Mock(LocationRepository), Mock(BoundaryRepository), new GeometryFactory())
        )
        String issuer = TEST_ISSUER
        String subject = "sub-${UUID.randomUUID()}"
        String secretEmail = "secret.user@example.com"
        repo.findByIssuerAndSubject(issuer, subject) >>> identityResponses
        repo.findByEmail(secretEmail) >>> lookupResponses
        repo.save(_ as User) >> { throw thrownError }
        Logger logger = (Logger) LoggerFactory.getLogger(DefaultUserService)
        ListAppender<ILoggingEvent> appender = new ListAppender<>()
        appender.start()
        logger.addAppender(appender)

        when: "provisioning the user"
        svc.provisionOrGetUser(issuer, subject, secretEmail, UserRole.STANDARD_USER)

        then: "the expected exception is thrown without email PII in message, cause, or logs"
        Throwable ex = thrown(Throwable)
        verifyAll {
            expectedType.isInstance(ex)
            exactMessage ? ex.message == expectedMessage : ex.message.startsWith(expectedMessage)
            !ex.message?.contains(secretEmail)
            !expectNoCause || ex.cause == null
            !appender.list.isEmpty()
            appender.list.every { event ->
                !event.formattedMessage.contains(secretEmail) &&
                        (event.throwableProxy == null || !ThrowableProxyUtil.asString(event.throwableProxy).contains(secretEmail))
            }
        }

        cleanup:
        logger.detachAppender(appender)
        appender.stop()

        where:
        scenario                                                    | thrownError                                                                                                                                                                          | identityResponses                    | lookupResponses                      || expectedType             | expectedMessage                                         | exactMessage | expectNoCause
        "save hits a non-unique SQLException"                       | new IllegalStateException("Connection error", new SQLException("Lost link", "08001"))                                                                                                | [Optional.empty()]                   | [Optional.empty()]                   || IllegalStateException    | "Connection error"                                      | true         | false
        "save hits a non-unique PSQLException"                      | new RuntimeException("Wrapped", new PSQLException(new ServerErrorMessage("SERROR\u0000C08001\u0000Mconnection lost\u0000DKey (email)=(secret.user@example.com) detail.\u0000")))  | [Optional.empty()]                   | [Optional.empty()]                   || RuntimeException         | "Wrapped"                                               | true         | false
        "save hits a RuntimeException without SQLException"         | new IllegalArgumentException("Unexpected failure")                                                                                                                                   | [Optional.empty()]                   | [Optional.empty()]                   || IllegalArgumentException | "Unexpected failure"                                    | true         | false
        "unique violation occurs and user still cannot be found"    | new RuntimeException("Duplicate key", new SQLException("Unique violation", "23505"))                                                                                                 | [Optional.empty(), Optional.empty()] | [Optional.empty(), Optional.empty()] || IllegalStateException    | "User record could not be found after unique violation" | false        | true
        "PSQLException unique violation and user cannot be found"   | new RuntimeException("Wrapped", new PSQLException(new ServerErrorMessage("SERROR\u0000C23505\u0000Mduplicate key\u0000DKey (email)=(secret.user@example.com) already exists.\u0000"))) | [Optional.empty(), Optional.empty()] | [Optional.empty(), Optional.empty()] || IllegalStateException    | "User record could not be found after unique violation" | false        | true
    }

    def "provisionOrGetUser resolves concurrent PSQLException unique violation and logs at INFO without email PII"() {
        given: "a mocked UserRepository hitting a concurrent 23505 race and then resolving the existing user"
        UserRepository repo = Mock(UserRepository)
        DefaultUserService svc = new DefaultUserService(
                repo,
                new AuthorizationService(Mock(PermissionQueryRepository), repo, Mock(LocationRepository), Mock(BoundaryRepository), new GeometryFactory())
        )
        String issuer = TEST_ISSUER
        String subject = "sub-${UUID.randomUUID()}"
        String secretEmail = "secret.user@example.com"
        User existing = new User(UUID.randomUUID(), secretEmail, UserRole.STANDARD_USER, OffsetDateTime.now(ZoneOffset.UTC), issuer, subject, null)
        repo.findByIssuerAndSubject(issuer, subject) >>> [Optional.empty(), Optional.of(existing)]
        repo.findByEmail(secretEmail) >> Optional.empty()
        repo.save(_ as User) >> {
            throw new RuntimeException(
                    "Wrapped",
                    new PSQLException(new ServerErrorMessage("SERROR\u0000C23505\u0000Mduplicate key\u0000DKey (email)=(secret.user@example.com) already exists.\u0000"))
            )
        }
        Logger logger = (Logger) LoggerFactory.getLogger(DefaultUserService)
        ListAppender<ILoggingEvent> appender = new ListAppender<>()
        appender.start()
        logger.addAppender(appender)

        when: "provisioning the user"
        User resolved = svc.provisionOrGetUser(issuer, subject, secretEmail, UserRole.STANDARD_USER)

        then: "existing user is returned and INFO log omits email PII"
        verifyAll {
            resolved.id() == existing.id()
            appender.list.any { it.level == Level.INFO }
            appender.list.every { event ->
                !event.formattedMessage.contains(secretEmail) &&
                        (event.throwableProxy == null || !ThrowableProxyUtil.asString(event.throwableProxy).contains(secretEmail))
            }
        }

        cleanup:
        logger.detachAppender(appender)
        appender.stop()
    }

    @Unroll
    def "provisionOrGetUser #scenario"() {
        given: "a mocked UserRepository simulating a concurrent race or conflict"
        def h = createMockUserHarness()
        UserRepository repo = h.mockUserRepo
        String issuer = TEST_ISSUER
        String subject = "sub-${UUID.randomUUID()}"
        String oldEmail = "old-${UUID.randomUUID()}@example.com"
        String newEmail = "new-${UUID.randomUUID()}@example.com"
        UUID userId = UUID.randomUUID()
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC)

        User boundUser = new User(userId, oldEmail, UserRole.STANDARD_USER, now, issuer, subject, null)
        User unboundUser = new User(userId, newEmail, UserRole.STANDARD_USER, now, null, null, null)

        if (matchedByIdentity) {
            repo.findByIssuerAndSubject(issuer, subject) >> Optional.of(boundUser)
            repo.updateEmailIfActive(userId, newEmail) >> {
                if (repoError != null) {
                    throw repoError
                }
                return 0L
            }
        } else {
            repo.findByIssuerAndSubject(issuer, subject) >> Optional.empty()
            repo.findByEmail(newEmail) >> Optional.of(unboundUser)
            repo.bindIdentity(userId, newEmail, issuer, subject) >> {
                if (repoError != null) {
                    throw repoError
                }
                return 0L
            }
            if (reloadMode != null) {
                User reloaded = reloadMode == "same"
                        ? unboundUser.withIdentity(issuer, subject)
                        : (reloadMode == "other"
                        ? unboundUser.withIdentity(issuer, "other-sub")
                        : unboundUser.withDeletedAt(now))
                repo.findById(userId) >> Optional.of(reloaded)
            }
        }

        when: "provisioning the user"
        User result = null
        HttpStatusException thrownEx = null
        try {
            result = h.unitService.provisionOrGetUser(issuer, subject, newEmail, UserRole.STANDARD_USER)
        } catch (HttpStatusException ex) {
            thrownEx = ex
        }

        then: "the expected outcome is observed"
        verifyAll {
            if (expectedStatus != null) {
                thrownEx != null
                thrownEx.status == expectedStatus
                result == null
            } else {
                thrownEx == null
                result != null
                result.id() == userId
                result.issuer() == issuer
                result.subject() == subject
                result.email() == newEmail
            }
        }

        where:
        scenario                                                      | matchedByIdentity | reloadMode | repoError                                                                       || expectedStatus
        "returns 401 when updateEmailIfActive hits concurrent delete" | true              | null       | null                                                                            || HttpStatus.UNAUTHORIZED
        "returns 401 when updateEmailIfActive hits email collision"   | true              | null       | new RuntimeException("Unique", new SQLException("Duplicate email", "23505"))    || HttpStatus.UNAUTHORIZED
        "returns reloaded user when bindIdentity lost to same id"     | false             | "same"     | null                                                                            || null
        "returns 401 when bindIdentity lost to different identity"    | false             | "other"    | null                                                                            || HttpStatus.UNAUTHORIZED
        "returns 401 when bindIdentity lost to soft-deleted user"     | false             | "deleted"  | null                                                                            || HttpStatus.UNAUTHORIZED
        "returns 401 when bindIdentity hits SQLState 23505"           | false             | null       | new RuntimeException("Unique", new SQLException("Duplicate identity", "23505")) || HttpStatus.UNAUTHORIZED
    }
}
