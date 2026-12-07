package lol.pbu.kaiju.service

import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.controller.BaseControllerSpec
import lol.pbu.kaiju.domain.User
import lol.pbu.kaiju.model.UserRole
import lol.pbu.kaiju.repository.UserRepository
import spock.lang.Unroll

import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.Future

@MicronautTest(transactional = false)
class UserServiceConcurrencySpec extends BaseControllerSpec {

    @Inject
    UserService userService

    @Inject
    UserRepository userRepository

    def "JIT Provisioning | canonicalizes mixed-case and untrimmed email"() {
        given: "a mixed-case and untrimmed email"
        def rawEmail = "   Canonical-${UUID.randomUUID()}@EXAMPLE.COM   "
        def canonicalEmail = rawEmail.toLowerCase(Locale.ROOT).trim()
        def subject = "sub-${UUID.randomUUID()}"

        when: "provisioning with untrimmed mixed-case email"
        def user1 = track(userService.provisionOrGetUser(TEST_ISSUER, subject, rawEmail, UserRole.STANDARD_USER))

        and: "retrieving with canonical lowercase email"
        def user2 = userService.provisionOrGetUser(TEST_ISSUER, subject, canonicalEmail, UserRole.STANDARD_USER)

        then: "both calls return the same persisted user with canonical lowercase email"
        verifyAll {
            user1.id() == user2.id()
            user1.email() == canonicalEmail
            user2.email() == canonicalEmail
            userRepository.findByEmail(canonicalEmail).isPresent()
        }
    }

    private List<Map> runConcurrentTasks(List<Closure<User>> actions) {
        CyclicBarrier startGate = new CyclicBarrier(actions.size())
        try (def executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Map>> futures = actions.collect { Closure<User> action ->
                executor.submit(toConcurrentTask(startGate, action))
            }
            return futures.collect { it.get() }
        }
    }

    private Callable<Map> toConcurrentTask(CyclicBarrier startGate, Closure<User> action) {
        return { ->
            startGate.await()
            try {
                return [user: action.call(), error: null]
            } catch (Throwable t) {
                return [user: null, error: t]
            }
        } as Callable<Map>
    }

    private List<User> runConcurrently(int concurrency, Closure<User> action) {
        List<Map> outcomes = runConcurrentTasks((1..concurrency).collect { action })
        Throwable firstError = outcomes.findResults { it.error }.find()
        if (firstError != null) {
            throw firstError
        }
        return outcomes.collect { it.user as User }
    }

    def "JIT Provisioning | handles concurrent insertion for same email gracefully via SQLState 23505"() {
        given: "a shared email address"
        def email = "concurrent-${UUID.randomUUID()}@example.com"
        def subject = "sub-${UUID.randomUUID()}"
        int concurrency = 16

        when: "16 virtual threads attempt to provision the same user concurrently"
        List<User> results = runConcurrently(concurrency) {
            userService.provisionOrGetUser(TEST_ISSUER, subject, email, UserRole.STANDARD_USER)
        }
        results*.id().unique().each { trackUser(it) }

        then: "all tasks succeed and return the exact same user ID"
        def firstUserId = results[0].id()
        verifyAll {
            results.size() == concurrency
            results.every { it.id() == firstUserId }
            results.every { it.email() == email }
            userRepository.findByEmail(email).isPresent()
        }
    }

    def "JIT Provisioning | handles concurrent bindIdentity race on an existing unbound user"() {
        given: "an existing unbound user"
        def existingUser = dataBuilder.user().asStandardUser().persist()
        def subject = "sub-race-${UUID.randomUUID()}"
        int concurrency = 16

        when: "16 virtual threads concurrently provision and bind the same identity to that user"
        List<User> results = runConcurrently(concurrency) {
            userService.provisionOrGetUser(TEST_ISSUER, subject, existingUser.email(), UserRole.STANDARD_USER)
        }

        then: "all threads resolve to the exact same user ID and bind issuer and subject cleanly"
        User persisted = userRepository.findById(existingUser.id()).orElse(null)
        verifyAll {
            results.size() == concurrency
            results.every { it.id() == existingUser.id() }
            results.every { it.issuer() == TEST_ISSUER }
            results.every { it.subject() == subject }
            persisted != null
            persisted.issuer() == TEST_ISSUER
            persisted.subject() == subject
        }
    }

    @Unroll
    def "JIT Provisioning | rejects #scenario when different subjects race on the same email"() {
        given: "a target email address"
        User existing = preExistingUnbound ? dataBuilder.user().asStandardUser().persist() : null
        String email = existing != null ? existing.email() : "race-diff-${UUID.randomUUID()}@example.com"
        int concurrency = 16
        List<String> subjects = (1..concurrency).collect { "sub-diff-${it}-${UUID.randomUUID()}".toString() }

        when: "16 virtual threads with different subjects race on the same email"
        List<Map> outcomes = runConcurrentTasks(subjects.collect { String sub ->
            { -> userService.provisionOrGetUser(TEST_ISSUER, sub, email, UserRole.STANDARD_USER) }
        })
        outcomes.findResults { it.user?.id() }.unique().each { trackUser(it) }
        userRepository.findByEmail(email).ifPresent { trackUser(it.id()) }

        then: "exactly one wins, the rest fail with 401 UNAUTHORIZED, and the winner's identity is stored"
        List<Map> successes = outcomes.findAll { it.error == null }
        List<Throwable> errors = outcomes.findResults { it.error }
        User winner = successes.size() == 1 ? (successes[0].user as User) : null
        User persisted = userRepository.findByEmail(email).orElse(null)
        verifyAll {
            successes.size() == 1
            errors.size() == concurrency - 1
            errors.every { it instanceof HttpStatusException && ((HttpStatusException) it).status == HttpStatus.UNAUTHORIZED }
            winner != null
            persisted != null
            persisted.id() == winner.id()
            existing == null || persisted.id() == existing.id()
            persisted.issuer() == TEST_ISSUER
            persisted.subject() == winner.subject()
        }

        where:
        scenario                    | preExistingUnbound
        "duplicate insert"          | false
        "unbound user bindIdentity" | true
    }

    def "JIT Provisioning | serializes concurrent updateUser and bindIdentity cleanly on an unbound user"() {
        given: "a global admin"
        User admin = dataBuilder.user().asAdmin().persist()

        when: "updateUser races against provisionOrGetUser across multiple rounds"
        List<Map> rounds = (1..10).collect {
            User unboundUser = dataBuilder.user().asStandardUser().persist()
            String oldEmail = unboundUser.email()
            String newEmail = "updated-${UUID.randomUUID()}@example.com"
            String subject = "sub-race-${UUID.randomUUID()}"

            List<Map> outcomes = runConcurrentTasks([
                    { -> userService.updateUser(unboundUser.id(), User.forEmailUpdate(unboundUser.id(), newEmail), admin.id()) },
                    { -> userService.provisionOrGetUser(TEST_ISSUER, subject, oldEmail, UserRole.STANDARD_USER) }
            ])
            outcomes.findResults { it.user?.id() }.unique().each { trackUser(it) }
            User persisted = userRepository.findById(unboundUser.id()).orElse(null)
            return [
                    unboundUser     : unboundUser,
                    oldEmail        : oldEmail,
                    newEmail        : newEmail,
                    subject         : subject,
                    updateOutcome   : outcomes[0],
                    provisionOutcome: outcomes[1],
                    persisted       : persisted
            ]
        }

        then: "no stale email or unbound overwrite survives in any round"
        verifyAll {
            rounds.every { Map r ->
                Map updateOutcome = r.updateOutcome as Map
                Map provisionOutcome = r.provisionOutcome as Map
                User persisted = r.persisted as User
                User unboundUser = r.unboundUser as User

                boolean validUpdateError = updateOutcome.error == null
                        || (updateOutcome.error instanceof HttpStatusException
                        && ((HttpStatusException) updateOutcome.error).status == HttpStatus.CONFLICT)
                boolean validProvisionError = provisionOutcome.error == null
                        || (provisionOutcome.error instanceof HttpStatusException
                        && ((HttpStatusException) provisionOutcome.error).status == HttpStatus.UNAUTHORIZED)

                if (!validUpdateError || !validProvisionError || persisted == null) {
                    return false
                }
                if (provisionOutcome.error == null && (provisionOutcome.user as User).id() == unboundUser.id()) {
                    return updateOutcome.error instanceof HttpStatusException
                            && ((HttpStatusException) updateOutcome.error).status == HttpStatus.CONFLICT
                            && persisted.email() == r.oldEmail
                            && persisted.issuer() == TEST_ISSUER
                            && persisted.subject() == r.subject
                }
                return updateOutcome.error == null
                        && (updateOutcome.user as User).email() == r.newEmail
                        && persisted.email() == r.newEmail
                        && persisted.issuer() == null
                        && persisted.subject() == null
                        && (provisionOutcome.error != null || (provisionOutcome.user as User).id() != unboundUser.id())
            }
        }
    }

    def "JIT Provisioning | retrieves existing user without creating a duplicate"() {
        given: "an existing user created with data builder"
        def existingUser = dataBuilder.user().persist()
        def subject = "sub-${UUID.randomUUID()}"

        when: "retrieving the user by email"
        def retrieved = userService.provisionOrGetUser(TEST_ISSUER, subject, existingUser.email(), UserRole.STANDARD_USER)

        then: "the retrieved user matches the existing user"
        verifyAll {
            retrieved.id() == existingUser.id()
            retrieved.email() == existingUser.email()
            retrieved.role() == existingUser.role()
        }
    }
}
