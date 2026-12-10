package lol.pbu.kaiju.controller

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.http.uri.UriBuilder
import io.micronaut.security.authentication.Authentication
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.domain.Organization
import lol.pbu.kaiju.domain.Project
import lol.pbu.kaiju.domain.Shift
import lol.pbu.kaiju.domain.ShiftSignup
import lol.pbu.kaiju.domain.ShiftSlot
import lol.pbu.kaiju.domain.User
import lol.pbu.kaiju.model.ClaimSignupsResult
import lol.pbu.kaiju.model.ManagedSignupView
import lol.pbu.kaiju.model.ProjectStatus
import lol.pbu.kaiju.model.ShiftSignupView
import lol.pbu.kaiju.model.SignupStatus
import lol.pbu.kaiju.repository.ShiftSignupRepository
import lol.pbu.kaiju.repository.ShiftSlotRepository
import lol.pbu.kaiju.service.ManagementTokenService
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@MicronautTest(transactional = false)
class SignupClaimControllerSpec extends BaseControllerSpec {

    @Inject
    UserController userController

    @Inject
    ShiftSignupRepository shiftSignupRepository

    @Inject
    ShiftSlotRepository shiftSlotRepository

    @Inject
    ManagementTokenService managementTokenService

    private Map createShiftFixture(List<String> slotTitles = []) {
        Organization org = dataBuilder.organization()
                .withName("Claim Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
                .persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Claim Project ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Project for claiming guest signups.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).truncatedTo(ChronoUnit.SECONDS)
        Shift shift = dataBuilder.shift()
                .forProject(project)
                .asVirtual()
                .withTimes(start, start.plusHours(4))
                .withCapacity(20)
                .persist()
        List<ShiftSlot> slots = slotTitles.withIndex().collect { String title, int idx ->
            OffsetDateTime slotStart = start.plusHours(idx)
            UUID slotId = dataBuilder.addShiftSlot(shift.id(), slotStart, slotStart.plusHours(1), title, 10, null)
            return shiftSlotRepository.findById(slotId).orElseThrow()
        }
        return [org: org, project: project, shift: shift, slots: slots]
    }

    private ShiftSignupView postGuestSignup(UUID shiftId, String guestName, String guestEmail, UUID slotId = null) {
        Map<String, Object> body = [
                guestName : guestName,
                guestEmail: guestEmail,
                groupSize : 1
        ]
        if (slotId != null) {
            body.slotId = slotId
        }
        HttpResponse<ShiftSignupView> response = client.exchange(
                HttpRequest.POST("/shifts/${shiftId}/signups", body),
                ShiftSignupView
        )
        assert response.status == HttpStatus.CREATED
        ShiftSignupView view = response.body()
        dataBuilder.trackShiftSignup(view.id())
        return view
    }

    private ShiftSignup insertDirectGuestSignup(Shift shift, String guestEmail, SignupStatus status = SignupStatus.REGISTERED, ShiftSlot slot = null) {
        String rawToken = managementTokenService.generateToken()
        String tokenHash = managementTokenService.hashToken(rawToken)
        ShiftSignup signup = ShiftSignup.forGuest(
                shift,
                slot,
                "Guest Volunteer",
                guestEmail,
                1,
                null,
                tokenHash
        )
        if (status != SignupStatus.REGISTERED) {
            signup = signup.withStatus(status, OffsetDateTime.now(ZoneOffset.UTC))
        }
        ShiftSignup saved = shiftSignupRepository.save(signup)
        dataBuilder.trackShiftSignup(saved.id())
        return saved
    }

    private ShiftSignup insertDirectUserSignup(
            Shift shift,
            User user,
            ShiftSlot slot = null,
            SignupStatus status = SignupStatus.REGISTERED
    ) {
        ShiftSignup signup = ShiftSignup.forUser(shift, slot, user, 1, null)
        if (status != SignupStatus.REGISTERED) {
            signup = signup.withStatus(status, OffsetDateTime.now(ZoneOffset.UTC))
        }
        ShiftSignup saved = shiftSignupRepository.save(signup)
        dataBuilder.trackShiftSignup(saved.id())
        return saved
    }

    private HttpResponse<ClaimSignupsResult> postClaimSignupsWithClaims(Map<String, Object> claims) {
        String token = tokenGenerator.generateToken(claims).orElseThrow()
        return client.exchange(
                HttpRequest.POST("/users/me/claim-signups", null).bearerAuth(token),
                ClaimSignupsResult
        )
    }

    private HttpResponse<ClaimSignupsResult> postClaimSignupsAsUser(User user) {
        return client.exchange(
                asStandardUser(HttpRequest.POST("/users/me/claim-signups", null), user.id().toString()),
                ClaimSignupsResult
        )
    }

    private HttpResponse<ManagedSignupView> getManagedSignup(String token) {
        String uri = UriBuilder.of("/signups/manage").queryParam("token", token).build().toString()
        return client.exchange(HttpRequest.GET(uri), ManagedSignupView)
    }

    def "unauthenticated POST /users/me/claim-signups returns 401 Unauthorized"() {
        when: "an unauthenticated caller tries to claim signups"
        client.exchange(HttpRequest.POST("/users/me/claim-signups", null), ClaimSignupsResult)

        then: "401 Unauthorized is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.UNAUTHORIZED
    }

    @Unroll
    def "POST /users/me/claim-signups rejects JWT without verified email (#label) with 401"() {
        given: "a user and a matching guest signup"
        String email = "unverified-${UUID.randomUUID().toString().take(8)}@example.com"
        User user = dataBuilder.user().withEmail(email).asStandardUser().persist()
        Shift shift = createShiftFixture().shift as Shift
        ShiftSignup guest = insertDirectGuestSignup(shift, email)

        and: "JWT claims with #label"
        Map<String, Object> claims = [
                sub  : user.id().toString(),
                email: email,
                iss  : TEST_ISSUER,
                aud  : TEST_AUDIENCE,
                roles: [user.role().name()]
        ]
        if (includeClaim) {
            claims.email_verified = claimValue
        }

        when: "calling POST /users/me/claim-signups with that token"
        postClaimSignupsWithClaims(claims)

        then: "401 Unauthorized is returned and the guest signup remains unclaimed"
        def ex = thrown(HttpClientResponseException)
        verifyAll {
            ex.status == HttpStatus.UNAUTHORIZED
            shiftSignupRepository.findById(guest.id()).orElseThrow().user() == null
        }

        where:
        label                    | includeClaim | claimValue
        "email_verified=false"   | true         | false
        "email_verified='false'" | true         | "false"
        "email_verified omitted" | false        | null
    }

    @Unroll
    def "UserController.claimSignups throws 403 Forbidden when email_verified is #label"() {
        given: "a user with a matching guest signup"
        String email = "forbidden-${UUID.randomUUID().toString().take(8)}@example.com"
        User user = dataBuilder.user().withEmail(email).asStandardUser().persist()
        Shift shift = createShiftFixture().shift as Shift
        ShiftSignup guest = insertDirectGuestSignup(shift, email)
        Authentication auth = Authentication.build(user.id().toString(), [user.role().name()], attributes)

        when: "claimSignups is invoked with an unverified Authentication"
        userController.claimSignups(auth)

        then: "403 Forbidden is thrown and the guest signup remains unclaimed"
        def ex = thrown(HttpStatusException)
        verifyAll {
            ex.status == HttpStatus.FORBIDDEN
            shiftSignupRepository.findById(guest.id()).orElseThrow().user() == null
        }

        where:
        label     | attributes
        "false"   | [email_verified: false]
        "omitted" | [:]
    }

    def "verified user claims matching shift, slot, and cancelled guest signups and clears guest fields"() {
        given: "a verified user and shifts with matching and non-matching guest signups"
        String userEmail = "claimer.${UUID.randomUUID().toString().take(8)}@example.com"
        String otherEmail = "other.${UUID.randomUUID().toString().take(8)}@example.com"
        User user = dataBuilder.user().withEmail(userEmail).asStandardUser().persist()

        def ctx1 = createShiftFixture()
        Shift shift1 = ctx1.shift as Shift
        def ctx2 = createShiftFixture(["Morning Slot"])
        Shift shift2 = ctx2.shift as Shift
        ShiftSlot slot2 = (ctx2.slots as List<ShiftSlot>).first()
        def ctx3 = createShiftFixture()
        Shift shift3 = ctx3.shift as Shift

        ShiftSignupView shiftGuest = postGuestSignup(shift1.id(), "Alex Rivera", userEmail.toUpperCase())
        ShiftSignupView slotGuest = postGuestSignup(shift2.id(), "Alex Rivera", userEmail.replace("claimer", "Claimer"), slot2.id())
        ShiftSignup cancelledGuest = insertDirectGuestSignup(shift3, userEmail, SignupStatus.CANCELLED)
        ShiftSignupView otherGuest = postGuestSignup(shift1.id(), "Other Guest", otherEmail)

        when: "the verified user calls POST /users/me/claim-signups"
        HttpResponse<ClaimSignupsResult> response = postClaimSignupsAsUser(user)
        ClaimSignupsResult result = response.body()

        then: "all 3 matching signups are claimed and guest fields are cleared"
        verifyAll(result) {
            response.status == HttpStatus.OK
            claimedCount() == 3
            skippedConflicts() == 0
            claimedSignups().size() == 3
            claimedSignups().collect { it.id() } as Set == [shiftGuest.id(), slotGuest.id(), cancelledGuest.id()] as Set
            claimedSignups().every {
                it.userId() == user.id() &&
                        it.guestName() == null &&
                        it.guestEmail() == null &&
                        it.managementToken() == null
            }
        }

        and: "the database rows have userId set and guest fields plus token hash cleared"
        [shiftGuest.id(), slotGuest.id(), cancelledGuest.id()].each { UUID id ->
            ShiftSignup updated = shiftSignupRepository.findById(id).orElseThrow()
            verifyAll(updated) {
                updated.user()?.id() == user.id()
                updated.guestName() == null
                updated.guestEmail() == null
                updated.managementTokenHash() == null
            }
        }

        and: "the cancelled row kept its CANCELLED status"
        shiftSignupRepository.findById(cancelledGuest.id()).orElseThrow().status() == SignupStatus.CANCELLED

        and: "another user's guest signup was left untouched"
        ShiftSignup untouched = shiftSignupRepository.findById(otherGuest.id()).orElseThrow()
        verifyAll(untouched) {
            untouched.user() == null
            untouched.guestName() == "Other Guest"
            untouched.guestEmail() == otherEmail
            untouched.managementTokenHash() != null
        }

        when: "looking up the claimed guest signups by their old management tokens"
        getManagedSignup(shiftGuest.managementToken())

        then: "404 Not Found is returned for the cleared shift token"
        def ex1 = thrown(HttpClientResponseException)
        ex1.status == HttpStatus.NOT_FOUND

        when: "looking up the claimed slot guest signup by its old management token"
        getManagedSignup(slotGuest.managementToken())

        then: "404 Not Found is returned for the cleared slot token"
        def ex2 = thrown(HttpClientResponseException)
        ex2.status == HttpStatus.NOT_FOUND

        and: "the untouched other guest signup can still be managed by its token"
        getManagedSignup(otherGuest.managementToken()).status == HttpStatus.OK
    }

    def "re-running POST /users/me/claim-signups is idempotent"() {
        given: "a verified user who already claimed a guest signup"
        String email = "idempotent.${UUID.randomUUID().toString().take(8)}@example.com"
        User user = dataBuilder.user().withEmail(email).asStandardUser().persist()
        Shift shift = createShiftFixture().shift as Shift
        postGuestSignup(shift.id(), "Repeat Guest", email)

        HttpResponse<ClaimSignupsResult> first = postClaimSignupsAsUser(user)
        assert first.body().claimedCount() == 1

        when: "the user calls POST /users/me/claim-signups a second time"
        HttpResponse<ClaimSignupsResult> second = postClaimSignupsAsUser(user)
        ClaimSignupsResult result = second.body()

        then: "200 OK is returned with zero claimed or skipped signups"
        verifyAll(result) {
            second.status == HttpStatus.OK
            claimedCount() == 0
            skippedConflicts() == 0
            claimedSignups().isEmpty()
        }
    }

    @Unroll
    def "skips conflicting active guest signup on #conflictScope and claims non-conflicting ones"() {
        given: "a verified user with an existing active signup and both conflicting and non-conflicting guest signups"
        String email = "conflict.${UUID.randomUUID().toString().take(8)}@example.com"
        User user = dataBuilder.user().withEmail(email).asStandardUser().persist()

        def ctx1 = createShiftFixture(conflictScope == "slot" ? ["Slot A", "Slot B"] : [])
        Shift shift1 = ctx1.shift as Shift
        List<ShiftSlot> slots = ctx1.slots as List<ShiftSlot>
        Shift shift2 = createShiftFixture().shift as Shift

        ShiftSignup conflictingGuest
        ShiftSignup nonConflictingGuest
        if (conflictScope == "shift") {
            insertDirectUserSignup(shift1, user, null)
            conflictingGuest = insertDirectGuestSignup(shift1, email, SignupStatus.REGISTERED, null)
            nonConflictingGuest = insertDirectGuestSignup(shift2, email, SignupStatus.REGISTERED, null)
        } else {
            insertDirectUserSignup(shift1, user, slots[0])
            conflictingGuest = insertDirectGuestSignup(shift1, email, SignupStatus.REGISTERED, slots[0])
            nonConflictingGuest = insertDirectGuestSignup(shift1, email, SignupStatus.REGISTERED, slots[1])
        }

        when: "the verified user calls POST /users/me/claim-signups"
        HttpResponse<ClaimSignupsResult> response = postClaimSignupsAsUser(user)
        ClaimSignupsResult result = response.body()

        then: "200 OK is returned with 1 claimed and 1 skipped conflict"
        verifyAll(result) {
            response.status == HttpStatus.OK
            claimedCount() == 1
            skippedConflicts() == 1
            claimedSignups().size() == 1
            claimedSignups().first().id() == nonConflictingGuest.id()
        }

        and: "the conflicting guest signup stays unclaimed while the non-conflicting one is claimed"
        ShiftSignup stillGuest = shiftSignupRepository.findById(conflictingGuest.id()).orElseThrow()
        ShiftSignup nowClaimed = shiftSignupRepository.findById(nonConflictingGuest.id()).orElseThrow()
        verifyAll {
            stillGuest.user() == null
            stillGuest.guestEmail() == email
            stillGuest.managementTokenHash() != null
            nowClaimed.user()?.id() == user.id()
            nowClaimed.guestEmail() == null
            nowClaimed.managementTokenHash() == null
        }

        where:
        conflictScope << ["shift", "slot"]
    }

    def "cancelled user signup does not block claiming an active guest signup on the same shift"() {
        given: "a verified user with a cancelled signup and an active guest signup on the same shift"
        String email = "cancelled-ok.${UUID.randomUUID().toString().take(8)}@example.com"
        User user = dataBuilder.user().withEmail(email).asStandardUser().persist()
        Shift shift = createShiftFixture().shift as Shift

        ShiftSignup cancelledUserSignup = insertDirectUserSignup(shift, user, null, SignupStatus.CANCELLED)
        ShiftSignup activeGuestSignup = insertDirectGuestSignup(shift, email, SignupStatus.REGISTERED, null)

        when: "the verified user calls POST /users/me/claim-signups"
        HttpResponse<ClaimSignupsResult> response = postClaimSignupsAsUser(user)
        ClaimSignupsResult result = response.body()

        then: "the active guest signup is claimed without conflict and the cancelled user signup stays intact"
        ShiftSignup claimedRow = shiftSignupRepository.findById(activeGuestSignup.id()).orElseThrow()
        ShiftSignup cancelledRow = shiftSignupRepository.findById(cancelledUserSignup.id()).orElseThrow()
        verifyAll {
            response.status == HttpStatus.OK
            result.claimedCount() == 1
            result.skippedConflicts() == 0
            result.claimedSignups()*.id() == [activeGuestSignup.id()]
            claimedRow.user()?.id() == user.id()
            claimedRow.status() == SignupStatus.REGISTERED
            claimedRow.guestEmail() == null
            cancelledRow.user()?.id() == user.id()
            cancelledRow.status() == SignupStatus.CANCELLED
        }
    }

    def "skips conflicting ATTENDED guest signup when user already has an active signup"() {
        given: "a verified user with an active signup and an ATTENDED guest signup on the same shift"
        String email = "attended-conflict.${UUID.randomUUID().toString().take(8)}@example.com"
        User user = dataBuilder.user().withEmail(email).asStandardUser().persist()
        Shift shift = createShiftFixture().shift as Shift

        insertDirectUserSignup(shift, user, null, SignupStatus.REGISTERED)
        ShiftSignup attendedGuest = insertDirectGuestSignup(shift, email, SignupStatus.ATTENDED, null)

        when: "the verified user calls POST /users/me/claim-signups"
        HttpResponse<ClaimSignupsResult> response = postClaimSignupsAsUser(user)
        ClaimSignupsResult result = response.body()

        then: "the ATTENDED guest signup is skipped as a conflict and remains unclaimed"
        ShiftSignup stillGuest = shiftSignupRepository.findById(attendedGuest.id()).orElseThrow()
        verifyAll {
            response.status == HttpStatus.OK
            result.claimedCount() == 0
            result.skippedConflicts() == 1
            result.claimedSignups().isEmpty()
            stillGuest.user() == null
            stillGuest.status() == SignupStatus.ATTENDED
            stillGuest.guestEmail() == email
            stillGuest.managementTokenHash() != null
        }
    }

    def "concurrent claimGuestSignups and createSignup serialize without duplicate active user signups"() {
        given: "a verified user and a shift with an unclaimed active guest signup for that email"
        String email = "race.${UUID.randomUUID().toString().take(8)}@example.com"
        User user = dataBuilder.user().withEmail(email).asStandardUser().persist()
        Shift shift = createShiftFixture().shift as Shift
        ShiftSignup guestSignup = insertDirectGuestSignup(shift, email, SignupStatus.REGISTERED, null)

        ExecutorService executor = Executors.newFixedThreadPool(2)
        CountDownLatch ready = new CountDownLatch(2)
        CountDownLatch start = new CountDownLatch(1)
        CountDownLatch done = new CountDownLatch(2)
        ConcurrentLinkedQueue<HttpStatus> bookingStatuses = new ConcurrentLinkedQueue<>()
        ConcurrentLinkedQueue<ClaimSignupsResult> claimResults = new ConcurrentLinkedQueue<>()
        ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>()

        when: "claim-signups and authenticated booking run concurrently for the same user and shift"
        try {
            executor.submit({
                ready.countDown()
                start.await()
                try {
                    claimResults.add(postClaimSignupsAsUser(user).body())
                } catch (Throwable t) {
                    errors.add(t)
                } finally {
                    done.countDown()
                }
            } as Runnable)

            executor.submit({
                ready.countDown()
                start.await()
                try {
                    attemptConcurrentBooking(shift.id(), user, bookingStatuses, errors)
                } finally {
                    done.countDown()
                }
            } as Runnable)

            assert ready.await(10, TimeUnit.SECONDS)
            start.countDown()
            assert done.await(30, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }

        then: "exactly one active user signup exists for the shift and no duplicate or deadlock occurred"
        List<ShiftSignup> activeSignups = shiftSignupRepository.findByShiftIdAndStatus(shift.id(), SignupStatus.REGISTERED)
        List<ShiftSignup> userActiveSignups = activeSignups.findAll { it.user()?.id() == user.id() }
        HttpStatus bookingStatus = bookingStatuses.peek()
        ClaimSignupsResult claimResult = claimResults.peek()
        ShiftSignup persistedGuest = shiftSignupRepository.findById(guestSignup.id()).orElseThrow()
        boolean bookedFirst = bookingStatus == HttpStatus.CREATED
        int expectedClaimed = bookedFirst ? 0 : 1
        int expectedSkipped = bookedFirst ? 1 : 0
        UUID expectedGuestOwnerId = bookedFirst ? null : user.id()

        verifyAll {
            errors.isEmpty()
            bookingStatuses.size() == 1
            claimResults.size() == 1
            bookingStatus in [HttpStatus.CREATED, HttpStatus.CONFLICT]
            userActiveSignups.size() == 1
            claimResult.claimedCount() == expectedClaimed
            claimResult.skippedConflicts() == expectedSkipped
            persistedGuest.user()?.id() == expectedGuestOwnerId
        }
    }

    private void attemptConcurrentBooking(UUID shiftId, User user, Queue<HttpStatus> bookingStatuses, Queue<Throwable> errors) {
        try {
            HttpResponse<ShiftSignupView> response = client.exchange(
                    asStandardUser(HttpRequest.POST("/shifts/${shiftId}/signups", [groupSize: 1]), user.id().toString()),
                    ShiftSignupView
            )
            if (response.body()?.id() != null) {
                dataBuilder.trackShiftSignup(response.body().id())
            }
            bookingStatuses.add(response.status)
        } catch (HttpClientResponseException ex) {
            bookingStatuses.add(ex.status)
        } catch (Throwable t) {
            errors.add(t)
        }
    }
}
