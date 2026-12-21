package lol.pbu.kaiju.signup

import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.uri.UriBuilder
import io.micronaut.test.annotation.MockBean
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.notification.EmailDeliveryException
import lol.pbu.kaiju.notification.EmailMessage
import lol.pbu.kaiju.notification.EmailSender
import lol.pbu.kaiju.notification.NotificationEventType
import lol.pbu.kaiju.notification.NotificationOutbox
import lol.pbu.kaiju.notification.NotificationOutboxRepository
import lol.pbu.kaiju.notification.NotificationRetryScheduler
import lol.pbu.kaiju.notification.NotificationStatus
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.shift.Shift
import lol.pbu.kaiju.shift.ShiftSlot
import lol.pbu.kaiju.shift.ShiftSlotRepository
import lol.pbu.kaiju.user.User
import spock.lang.Unroll
import spock.util.concurrent.PollingConditions

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@Property(name = "kaiju.notifications.enabled", value = "true")
@Property(name = "kaiju.notifications.max-attempts", value = "3")
@Property(name = "kaiju.notifications.retry-poll-interval", value = "1h")
@Property(name = "kaiju.notifications.cleanup-interval", value = "24h")
@MicronautTest(transactional = false)
class SignupResendControllerSpec extends BaseControllerSpec {

    private static final String EXPECTED_UNIFORM_MESSAGE =
            "If we found an active guest signup for that email on this shift, we sent a new management link."

    @Inject
    NotificationOutboxRepository outboxRepository

    @Inject
    NotificationRetryScheduler retryScheduler

    @Inject
    ShiftSignupRepository shiftSignupRepository

    @Inject
    ShiftSlotRepository shiftSlotRepository

    @Inject
    ManagementTokenService managementTokenService

    RecordingEmailSender recordingSender = new RecordingEmailSender()

    @MockBean(EmailSender)
    EmailSender emailSender() {
        return recordingSender
    }

    def setup() {
        recordingSender.reset()
    }

    private Map createShiftFixture(Map opts = [:]) {
        ProjectStatus projectStatus = (opts.projectStatus ?: ProjectStatus.ACTIVE) as ProjectStatus
        String orgMode = opts.orgMode as String
        boolean deleted = opts.containsKey("deleted") ? opts.deleted as boolean : false
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
        OffsetDateTime shiftStart = (opts.shiftStart ?: now.plusDays(2)) as OffsetDateTime
        OffsetDateTime shiftEnd = (opts.shiftEnd ?: shiftStart.plusHours(4)) as OffsetDateTime
        int slotCount = opts.containsKey("slotCount") ? opts.slotCount as int : 0

        def orgBuilder = dataBuilder.organization()
                .withName("Resend Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
        if (orgMode != null) {
            orgBuilder.withRestrictedMode(orgMode)
        }
        Organization org = orgBuilder.persist()

        Location location = dataBuilder.location()
                .withName("Denver Pantry")
                .withAddress("450 Oak Ave", "Denver", "CO", "80203", "US")
                .withTimezone("America/Denver")
                .persist()

        def projectBuilder = dataBuilder.project()
                .forOrg(org)
                .withTitle("Park Cleanup ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Help clean up the community park.")
                .withStatus(projectStatus)
                .atLocation(location)
        if (deleted) {
            projectBuilder.deleted()
        }
        Project project = projectBuilder.persist()

        Shift shift = dataBuilder.shift()
                .forProject(project)
                .atLocation(location)
                .withTimes(shiftStart, shiftEnd)
                .withCapacity(30)
                .persist()

        List<ShiftSlot> slots = (0..<slotCount).collect { int idx ->
            OffsetDateTime sStart = shiftStart.plusMinutes(idx * 30L)
            UUID slotId = dataBuilder.addShiftSlot(shift.id(), sStart, sStart.plusMinutes(30), "Slot ${idx + 1}", 10, null)
            return shiftSlotRepository.findById(slotId).orElseThrow()
        }

        return [org: org, location: location, project: project, shift: shift, slots: slots]
    }

    private ShiftSignupView bookGuest(UUID shiftId, String email, UUID slotId = null, String idempotencyKey = null) {
        Map<String, Object> body = [
                guestName : "Alex Rivera",
                guestEmail: email,
                groupSize : 1
        ]
        if (slotId != null) {
            body.slotId = slotId
        }
        def request = HttpRequest.POST("/shifts/${shiftId}/signups", body)
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey)
        }
        HttpResponse<ShiftSignupView> response = client.exchange(request, ShiftSignupView)
        assert response.status == HttpStatus.CREATED
        ShiftSignupView view = response.body()
        dataBuilder.trackShiftSignup(view.id())
        return view
    }

    private ShiftSignup insertDirectGuestSignup(Shift shift, String guestEmail, SignupStatus status = SignupStatus.REGISTERED, ShiftSlot slot = null) {
        String rawToken = managementTokenService.generateToken()
        String tokenHash = managementTokenService.hashToken(rawToken)
        ShiftSignup signup = ShiftSignup.forGuest(shift, slot, "Guest Volunteer", guestEmail, 1, null, tokenHash)
        if (status != SignupStatus.REGISTERED) {
            signup = signup.withStatus(status, OffsetDateTime.now(ZoneOffset.UTC))
        }
        ShiftSignup saved = shiftSignupRepository.save(signup)
        dataBuilder.trackShiftSignup(saved.id())
        return saved
    }

    private HttpResponse<ResendManagementLinkResponse> postResend(
            Object shiftIdOrPath,
            Object emailOrPayload,
            String callerRole = "anonymous"
    ) {
        Map body = emailOrPayload instanceof Map ? emailOrPayload as Map : [email: emailOrPayload]
        MutableHttpRequest<?> request = withCallerRole(
                HttpRequest.POST("/shifts/${shiftIdOrPath}/signups/resend-link", body),
                callerRole
        )
        return client.exchange(request, ResendManagementLinkResponse)
    }

    private <T> MutableHttpRequest<T> withCallerRole(MutableHttpRequest<T> request, String callerRole) {
        return switch (callerRole) {
            case "anonymous" -> request
            case "standardUser" -> asStandardUser(request)
            case "orgMember" -> asOrgMember(request)
            case "orgManager" -> asOrgManager(request)
            case "orgAdmin" -> asOrgAdmin(request)
            case "regionAgent" -> asRegionAgent(request)
            case "regionDirector" -> asRegionDirector(request)
            case "globalAdmin" -> asGlobalAdmin(request)
            default -> throw new IllegalArgumentException("Unknown callerRole: ${callerRole}")
        }
    }

    private HttpResponse<ManagedSignupView> lookupManage(String mode, String token) {
        def request = switch (mode) {
            case "GET + header" -> HttpRequest.GET("/signups/manage").header(SignupController.MANAGEMENT_TOKEN_HEADER, token)
            case "GET + query" -> HttpRequest.GET(UriBuilder.of("/signups/manage").queryParam("token", token).build().toString())
            case "POST + header" -> HttpRequest.POST("/signups/manage", null).header(SignupController.MANAGEMENT_TOKEN_HEADER, token)
            case "POST + body" -> HttpRequest.POST("/signups/manage", [token: token])
            default -> throw new IllegalArgumentException("Unknown lookup mode: ${mode}")
        }
        return client.exchange(request, ManagedSignupView)
    }

    private HttpResponse<ManagedSignupView> cancelManage(String mode, String token) {
        def request = switch (mode) {
            case "header" -> HttpRequest.POST("/signups/manage/cancel", null).header(SignupController.MANAGEMENT_TOKEN_HEADER, token)
            case "query" -> HttpRequest.POST(UriBuilder.of("/signups/manage/cancel").queryParam("token", token).build().toString(), null)
            case "body" -> HttpRequest.POST("/signups/manage/cancel", [token: token])
            default -> throw new IllegalArgumentException("Unknown cancel mode: ${mode}")
        }
        return client.exchange(request, ManagedSignupView)
    }

    private static List<String> extractManageTokens(String bodyText) {
        def matcher = (bodyText =~ /\/signups\/manage\?token=([^\s&"<]+)/)
        return matcher.collect { it[1] as String }
    }

    private List<NotificationOutbox> findResendOutboxRows(String recipientEmail) {
        List<UUID> ids = []
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(
                     "SELECT id FROM notification_outbox WHERE event_type = 'MANAGEMENT_LINK_RESEND' AND LOWER(recipient_email) = LOWER(?) ORDER BY created_at ASC, id ASC"
             )) {
            stmt.setString(1, recipientEmail)
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getObject("id", UUID))
                }
            }
        }
        ids.each { dataBuilder.trackNotificationOutbox(it) }
        return ids.collect { outboxRepository.findById(it).orElseThrow() }
    }

    private int countRecoveryTokensForSignup(UUID signupId) {
        return queryCount("SELECT COUNT(*) FROM shift_signup_recovery_tokens WHERE signup_id = ?", signupId)
    }

    private int countRecoveryTokensForShift(UUID shiftId) {
        return queryCount(
                "SELECT COUNT(*) FROM shift_signup_recovery_tokens rt JOIN shift_signups s ON s.id = rt.signup_id WHERE s.shift_id = ?",
                shiftId
        )
    }

    private int queryCount(String sql, Object param) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setObject(1, param)
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0
            }
        }
    }

    private void executeSql(String sql, Object... params) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            params.eachWithIndex { Object param, int idx ->
                stmt.setObject(idx + 1, param)
            }
            stmt.executeUpdate()
        }
    }

    private String uniqueEmail(String prefix = "guest") {
        return "${prefix}-${UUID.randomUUID().toString().take(8)}@example.com"
    }

    private static List<Throwable> runConcurrently(List<Closure> tasks) {
        int workers = tasks.size()
        ExecutorService executor = Executors.newFixedThreadPool(workers)
        CountDownLatch ready = new CountDownLatch(workers)
        CountDownLatch start = new CountDownLatch(1)
        CountDownLatch done = new CountDownLatch(workers)
        ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>()
        try {
            tasks.each { Closure task ->
                executor.submit(runBehindLatch(task, ready, start, done, errors))
            }
            assert ready.await(10, TimeUnit.SECONDS)
            start.countDown()
            assert done.await(30, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }
        return errors.toList()
    }

    private static Runnable runBehindLatch(
            Closure task,
            CountDownLatch ready,
            CountDownLatch start,
            CountDownLatch done,
            ConcurrentLinkedQueue<Throwable> errors
    ) {
        return {
            ready.countDown()
            start.await()
            try {
                task.call()
            } catch (Throwable t) {
                errors.add(t)
            } finally {
                done.countDown()
            }
        } as Runnable
    }

    // ==================== Journey 1: Guest recovery & management ====================

    def "guest requests resend with mixed-case spaced email and uses recovery link across manage and cancel"() {
        given: "a guest who booked a shift and received their booking confirmation"
        Shift shift = createShiftFixture().shift as Shift
        String guestEmail = uniqueEmail("journey1")
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        ShiftSignupView booking = bookGuest(shift.id(), guestEmail)
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == guestEmail } == 1
        }
        recordingSender.sent.clear()

        when: "requesting a link resend using mixed casing and surrounding spaces"
        String spacedMixedEmail = "  ${guestEmail.toUpperCase(Locale.ROOT)}  "
        HttpResponse<ResendManagementLinkResponse> resendResp = postResend(shift.id(), spacedMixedEmail)

        then: "202 Accepted is returned with no-store cache header and one async resend email is sent"
        verifyAll {
            resendResp.status == HttpStatus.ACCEPTED
            resendResp.header(HttpHeaders.CACHE_CONTROL) == "no-store"
            resendResp.body().message() == EXPECTED_UNIFORM_MESSAGE
        }
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == guestEmail } == 1
        }
        EmailMessage resendEmail = recordingSender.sent.find { it.recipientEmail() == guestEmail }
        List<String> tokens = extractManageTokens(resendEmail.bodyText())
        verifyAll {
            resendEmail.subject().startsWith("Your signup management link: ")
            tokens.size() == 1
            resendEmail.bodyHtml().contains("/signups/manage?token=${tokens[0]}")
        }
        String recoveryToken = tokens[0]

        and: "the outbox row is marked SENT with scrubbed body_text and body_html"
        conditions.eventually {
            def rows = findResendOutboxRows(guestEmail)
            rows.size() == 1 && rows[0].status() == NotificationStatus.SENT
        }
        NotificationOutbox sentRow = findResendOutboxRows(guestEmail).first()
        verifyAll(sentRow) {
            eventType() == NotificationEventType.MANAGEMENT_LINK_RESEND
            signupId() == null
            shiftId() == shift.id()
            status() == NotificationStatus.SENT
            bodyText() == null
            bodyHtml() == null
        }

        when: "the guest opens the recovery link across GET, POST, and cancel delivery modes"
        HttpResponse<ManagedSignupView> getHeader = lookupManage("GET + header", recoveryToken)
        HttpResponse<ManagedSignupView> getQuery = lookupManage("GET + query", recoveryToken)
        HttpResponse<ManagedSignupView> postHeader = lookupManage("POST + header", recoveryToken)
        HttpResponse<ManagedSignupView> postBody = lookupManage("POST + body", recoveryToken)
        HttpResponse<ManagedSignupView> cancelHeader = cancelManage("header", recoveryToken)
        HttpResponse<ManagedSignupView> cancelQuery = cancelManage("query", recoveryToken)
        HttpResponse<ManagedSignupView> cancelBody = cancelManage("body", recoveryToken)

        then: "all lookup and cancel delivery modes work and show the booking"
        verifyAll {
            [getHeader, getQuery, postHeader, postBody].every {
                it.status == HttpStatus.OK && it.body().id() == booking.id() && it.body().status() == SignupStatus.REGISTERED
            }
            [cancelHeader, cancelQuery, cancelBody].every {
                it.status == HttpStatus.OK && it.body().id() == booking.id() && it.body().status() == SignupStatus.CANCELLED
            }
        }
    }

    def "original management token and prior recovery tokens stay valid, and terminal failures scrub bodies"() {
        given: "a guest who booked a shift and requested two recovery emails"
        Shift shift = createShiftFixture().shift as Shift
        String guestEmail = uniqueEmail("valid-links")
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        ShiftSignupView booking = bookGuest(shift.id(), guestEmail)
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == guestEmail } == 1
        }
        recordingSender.sent.clear()

        postResend(shift.id(), guestEmail)
        conditions.eventually {
            def rows = findResendOutboxRows(guestEmail)
            rows.size() == 1 && rows[0].status() == NotificationStatus.SENT
        }
        String recoveryToken1 = extractManageTokens(recordingSender.sent[0].bodyText())[0]
        recordingSender.sent.clear()

        and: "the cooldown window passes and a second resend is sent"
        executeSql(
                "UPDATE notification_outbox SET created_at = NOW() - INTERVAL '20 minutes' WHERE event_type = 'MANAGEMENT_LINK_RESEND' AND LOWER(recipient_email) = LOWER(?)",
                guestEmail
        )
        postResend(shift.id(), guestEmail)
        conditions.eventually {
            def rows = findResendOutboxRows(guestEmail)
            rows.size() == 2 && rows.every { it.status() == NotificationStatus.SENT }
        }
        String recoveryToken2 = extractManageTokens(recordingSender.sent[0].bodyText())[0]

        expect: "original token and both unexpired recovery tokens all still work"
        verifyAll {
            lookupManage("GET + query", booking.managementToken()).body().id() == booking.id()
            lookupManage("GET + query", recoveryToken1).body().id() == booking.id()
            lookupManage("GET + query", recoveryToken2).body().id() == booking.id()
            recoveryToken1 != recoveryToken2
            recoveryToken1 != booking.managementToken()
        }

        when: "another guest resend fails until maxAttempts is reached"
        String failEmail = uniqueEmail("terminal-fail")
        ShiftSignupView failBooking = bookGuest(shift.id(), failEmail)
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == failEmail } == 1
        }
        recordingSender.failingRecipients.add(failEmail)
        postResend(shift.id(), failEmail)
        conditions.eventually {
            def rows = findResendOutboxRows(failEmail)
            rows.size() == 1 && rows[0].status() == NotificationStatus.FAILED && rows[0].attemptCount() == 1
        }
        UUID failOutboxId = findResendOutboxRows(failEmail)[0].id()
        2.times {
            executeSql("UPDATE notification_outbox SET next_retry_at = NOW() - INTERVAL '1 second' WHERE id = ?", failOutboxId)
            retryScheduler.pollDueNotifications()
        }

        then: "terminal FAILED outbox row scrubs body_text and body_html to null"
        NotificationOutbox terminal = outboxRepository.findById(failOutboxId).orElseThrow()
        verifyAll(terminal) {
            status() == NotificationStatus.FAILED
            attemptCount() == 3
            bodyText() == null
            bodyHtml() == null
            failBooking.managementToken() != null
        }
    }

    def "idempotency replay still returns 200 OK without token and resend restores access"() {
        given: "a guest signup created with an Idempotency-Key"
        Shift shift = createShiftFixture().shift as Shift
        String guestEmail = uniqueEmail("idem-resend")
        String idemKey = "idem-${UUID.randomUUID()}"
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        ShiftSignupView first = bookGuest(shift.id(), guestEmail, null, idemKey)
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == guestEmail } == 1
        }
        recordingSender.sent.clear()

        when: "replaying the booking request with the same Idempotency-Key"
        HttpResponse<ShiftSignupView> replay = client.exchange(
                HttpRequest.POST("/shifts/${shift.id()}/signups", [
                        guestName : "Alex Rivera",
                        guestEmail: guestEmail,
                        groupSize : 1
                ]).header("Idempotency-Key", idemKey),
                ShiftSignupView
        )

        then: "200 OK is returned with managementToken null"
        verifyAll {
            replay.status == HttpStatus.OK
            replay.body().id() == first.id()
            replay.body().managementToken() == null
        }

        when: "the guest calls resend-link to recover access"
        HttpResponse<ResendManagementLinkResponse> resendResp = postResend(shift.id(), guestEmail)

        then: "the guest receives a working recovery link"
        resendResp.status == HttpStatus.ACCEPTED
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == guestEmail } == 1
        }
        String recoveryToken = extractManageTokens(recordingSender.sent[0].bodyText())[0]
        lookupManage("GET + query", recoveryToken).body().id() == first.id()
    }

    def "multi-slot shift sends one combined email for 6 slots and cancelling one slot keeps cooldown"() {
        given: "a shift with 6 slots booked by the same guest"
        def ctx = createShiftFixture(slotCount: 6)
        Shift shift = ctx.shift as Shift
        List<ShiftSlot> slots = ctx.slots as List<ShiftSlot>
        String guestEmail = uniqueEmail("multislot")
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        List<ShiftSignupView> bookings = slots.collect { ShiftSlot slot ->
            bookGuest(shift.id(), guestEmail, slot.id())
        }
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == guestEmail } == 6
        }
        recordingSender.sent.clear()

        when: "requesting a resend for the multi-slot shift"
        HttpResponse<ResendManagementLinkResponse> resendResp = postResend(shift.id(), guestEmail)

        then: "1 combined email with all 6 slot links is queued and sent"
        resendResp.status == HttpStatus.ACCEPTED
        conditions.eventually {
            def rows = findResendOutboxRows(guestEmail)
            rows.size() == 1 && rows[0].status() == NotificationStatus.SENT &&
                    recordingSender.sent.count { it.recipientEmail() == guestEmail } == 1
        }
        List<EmailMessage> sentResends = recordingSender.sent.findAll { it.recipientEmail() == guestEmail }
        List<String> recoveryTokens = extractManageTokens(sentResends[0].bodyText())
        verifyAll {
            sentResends.size() == 1
            findResendOutboxRows(guestEmail).size() == 1
            recoveryTokens.size() == 6
            slots.every { sentResends[0].bodyText().contains(it.title()) && sentResends[0].bodyHtml().contains(it.title()) }
        }

        and: "each recovery token opens its corresponding slot signup"
        List<UUID> resolvedSlotIds = recoveryTokens.collect { token ->
            lookupManage("GET + query", token).body().slotId()
        }
        resolvedSlotIds as Set == slots*.id() as Set

        when: "cancelling slot 1 and immediately calling resend-link again"
        HttpResponse<ManagedSignupView> cancelResp = cancelManage("body", recoveryTokens[0])
        HttpResponse<ResendManagementLinkResponse> secondResend = postResend(shift.id(), guestEmail)

        then: "cancelling slot 1 does not bypass the cooldown for the remaining slots"
        verifyAll {
            cancelResp.status == HttpStatus.OK
            cancelResp.body().status() == SignupStatus.CANCELLED
            secondResend.status == HttpStatus.ACCEPTED
            findResendOutboxRows(guestEmail).size() == 1
            recordingSender.sent.count { it.recipientEmail() == guestEmail && it.subject().startsWith("Your signup management") } == 1
            bookings.size() == 6
        }
    }

    def "multi-slot resend still delivers on retry when slot 1 is cancelled before retry while slot 2 stays active"() {
        given: "a multi-slot guest booking where resend fails on attempt 1"
        def ctx = createShiftFixture(slotCount: 2)
        Shift shift = ctx.shift as Shift
        List<ShiftSlot> slots = ctx.slots as List<ShiftSlot>
        String guestEmail = uniqueEmail("partial-cancel-retry")
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        List<ShiftSignupView> bookings = slots.collect { ShiftSlot slot ->
            bookGuest(shift.id(), guestEmail, slot.id())
        }
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == guestEmail } == 2
        }
        recordingSender.sent.clear()

        recordingSender.failingRecipients.add(guestEmail)
        postResend(shift.id(), guestEmail)
        conditions.eventually {
            def rows = findResendOutboxRows(guestEmail)
            rows.size() == 1 && rows[0].status() == NotificationStatus.FAILED && rows[0].attemptCount() == 1
        }
        NotificationOutbox failedRow = findResendOutboxRows(guestEmail)[0]
        recordingSender.failingRecipients.remove(guestEmail)

        when: "slot 1 is cancelled before retry delivery runs"
        cancelManage("body", bookings[0].managementToken())
        executeSql("UPDATE notification_outbox SET next_retry_at = NOW() - INTERVAL '1 second' WHERE id = ?", failedRow.id())
        retryScheduler.pollDueNotifications()

        then: "slot 2 keeps the outbox row eligible and the combined email is delivered"
        NotificationOutbox sentRow = outboxRepository.findById(failedRow.id()).orElseThrow()
        List<EmailMessage> sentResends = recordingSender.sent.findAll {
            it.recipientEmail() == guestEmail && it.subject().startsWith("Your signup management")
        }
        verifyAll {
            failedRow.signupId() == null
            failedRow.shiftId() == shift.id()
            sentRow.status() == NotificationStatus.SENT
            sentRow.bodyText() == null
            sentRow.bodyHtml() == null
            sentResends.size() == 1
        }
        List<String> recoveryTokens = extractManageTokens(sentResends[0].bodyText())
        verifyAll {
            recoveryTokens.size() == 2
            lookupManage("GET + query", recoveryTokens[0]).body().status() == SignupStatus.CANCELLED
            lookupManage("GET + query", recoveryTokens[1]).body().status() == SignupStatus.REGISTERED
        }
    }

    def "cleanupExpiredNotifications deletes expired recovery tokens while keeping unexpired ones"() {
        given: "two active guest signups with recovery tokens where one token is expired"
        Shift shift = createShiftFixture().shift as Shift
        String expiredEmail = uniqueEmail("token-expired")
        String activeEmail = uniqueEmail("token-active")
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        ShiftSignupView expiredBooking = bookGuest(shift.id(), expiredEmail)
        ShiftSignupView activeBooking = bookGuest(shift.id(), activeEmail)
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() in [expiredEmail, activeEmail] } == 2
        }
        recordingSender.sent.clear()

        postResend(shift.id(), expiredEmail)
        postResend(shift.id(), activeEmail)
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() in [expiredEmail, activeEmail] } == 2
        }
        String activeToken = extractManageTokens(
                recordingSender.sent.find { it.recipientEmail() == activeEmail }.bodyText()
        )[0]
        executeSql(
                "UPDATE shift_signup_recovery_tokens SET expires_at = NOW() - INTERVAL '1 minute' WHERE signup_id = ?",
                expiredBooking.id()
        )

        when: "running scheduled cleanup"
        retryScheduler.cleanupExpiredNotifications()

        then: "only the expired recovery token is deleted and the unexpired one still works"
        verifyAll {
            countRecoveryTokensForSignup(expiredBooking.id()) == 0
            countRecoveryTokensForSignup(activeBooking.id()) == 1
            lookupManage("GET + query", activeToken).body().id() == activeBooking.id()
        }
    }

    def "past slot on future shift is excluded from resend email and recovery tokens"() {
        given: "an ongoing shift ending in the future with one ended slot and one upcoming slot"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
        def ctx = createShiftFixture(shiftStart: now.minusHours(4), shiftEnd: now.plusHours(4))
        Shift shift = ctx.shift as Shift
        UUID endedSlotId = dataBuilder.addShiftSlot(shift.id(), now.minusHours(3), now.minusHours(1), "Ended Morning Slot", 5, null)
        UUID futureSlotId = dataBuilder.addShiftSlot(shift.id(), now.plusHours(1), now.plusHours(3), "Upcoming Afternoon Slot", 5, null)
        ShiftSlot endedSlot = shiftSlotRepository.findById(endedSlotId).orElseThrow()
        ShiftSlot futureSlot = shiftSlotRepository.findById(futureSlotId).orElseThrow()

        String guestEmail = uniqueEmail("past-slot")
        ShiftSignup endedSignup = insertDirectGuestSignup(shift, guestEmail, SignupStatus.REGISTERED, endedSlot)
        ShiftSignup futureSignup = insertDirectGuestSignup(shift, guestEmail, SignupStatus.REGISTERED, futureSlot)
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "requesting a link resend"
        HttpResponse<ResendManagementLinkResponse> resendResp = postResend(shift.id(), guestEmail)

        then: "only the upcoming slot is included in the email and recovery tokens"
        resendResp.status == HttpStatus.ACCEPTED
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == guestEmail } == 1
        }
        EmailMessage email = recordingSender.sent.find { it.recipientEmail() == guestEmail }
        List<String> tokens = extractManageTokens(email.bodyText())
        verifyAll {
            tokens.size() == 1
            email.bodyText().contains("Upcoming Afternoon Slot")
            !email.bodyText().contains("Ended Morning Slot")
            countRecoveryTokensForSignup(endedSignup.id()) == 0
            countRecoveryTokensForSignup(futureSignup.id()) == 1
            lookupManage("GET + query", tokens[0]).body().id() == futureSignup.id()
        }
    }

    def "expired recovery token returns 404 while original management token keeps working"() {
        given: "a guest signup with an expired recovery token"
        Shift shift = createShiftFixture().shift as Shift
        String guestEmail = uniqueEmail("expired-token")
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        ShiftSignupView booking = bookGuest(shift.id(), guestEmail)
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == guestEmail } == 1
        }
        recordingSender.sent.clear()

        postResend(shift.id(), guestEmail)
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == guestEmail } == 1
        }
        String recoveryToken = extractManageTokens(recordingSender.sent[0].bodyText())[0]
        executeSql(
                "UPDATE shift_signup_recovery_tokens SET expires_at = NOW() - INTERVAL '1 minute' WHERE signup_id = ?",
                booking.id()
        )

        when: "looking up the signup with the expired recovery token"
        lookupManage("GET + query", recoveryToken)

        then: "404 Not Found is returned with Cache-Control no-store"
        def lookupEx = thrown(HttpClientResponseException)
        verifyAll {
            lookupEx.status == HttpStatus.NOT_FOUND
            lookupEx.response.header(HttpHeaders.CACHE_CONTROL) == "no-store"
        }

        when: "cancelling the signup with the expired recovery token"
        cancelManage("body", recoveryToken)

        then: "404 Not Found is returned with Cache-Control no-store"
        def cancelEx = thrown(HttpClientResponseException)
        verifyAll {
            cancelEx.status == HttpStatus.NOT_FOUND
            cancelEx.response.header(HttpHeaders.CACHE_CONTROL) == "no-store"
        }

        and: "the original management token still loads and cancels the signup"
        verifyAll {
            lookupManage("GET + query", booking.managementToken()).status == HttpStatus.OK
            cancelManage("header", booking.managementToken()).body().status() == SignupStatus.CANCELLED
        }
    }

    def "claiming guest signups deletes recovery tokens so both original and recovery links return 404"() {
        given: "a guest signup with an active recovery token and a verified user with the same email"
        Shift shift = createShiftFixture().shift as Shift
        String email = uniqueEmail("claim-cleanup")
        User user = dataBuilder.user().withEmail(email).asStandardUser().persist()
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        ShiftSignupView booking = bookGuest(shift.id(), email)
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == email } == 1
        }
        recordingSender.sent.clear()

        postResend(shift.id(), email)
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == email } == 1
        }
        String recoveryToken = extractManageTokens(recordingSender.sent[0].bodyText())[0]
        assert countRecoveryTokensForSignup(booking.id()) == 1

        when: "the verified user claims their guest signups"
        HttpResponse<ClaimSignupsResult> claimResp = client.exchange(
                asStandardUser(HttpRequest.POST("/users/me/claim-signups", null), user.id().toString()),
                ClaimSignupsResult
        )

        then: "the signup is claimed and recovery tokens are deleted"
        verifyAll {
            claimResp.status == HttpStatus.OK
            claimResp.body().claimedCount() == 1
            countRecoveryTokensForSignup(booking.id()) == 0
        }

        when: "checking the original token"
        lookupManage("GET + query", booking.managementToken())

        then: "404 Not Found is returned"
        def exOrig = thrown(HttpClientResponseException)
        exOrig.status == HttpStatus.NOT_FOUND

        when: "checking the recovery token"
        cancelManage("body", recoveryToken)

        then: "404 Not Found is returned"
        def exRec = thrown(HttpClientResponseException)
        exRec.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "delivery-time check skips resend email and scrubs outbox bodies when #scenario before send"() {
        given: "a resend email queued while SMTP temporarily fails on attempt 1"
        def ctx = createShiftFixture(slotCount: slotCount)
        Shift shift = ctx.shift as Shift
        List<ShiftSlot> slots = ctx.slots as List<ShiftSlot>
        String email = uniqueEmail("skip-${action}-${slotCount}")
        User user = action == "claimed" ? dataBuilder.user().withEmail(email).asStandardUser().persist() : null
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        List<ShiftSignupView> bookings = slots.isEmpty()
                ? [bookGuest(shift.id(), email)]
                : slots.collect { ShiftSlot slot -> bookGuest(shift.id(), email, slot.id()) }
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == email } == bookings.size()
        }
        recordingSender.sent.clear()

        recordingSender.failingRecipients.add(email)
        postResend(shift.id(), email)
        conditions.eventually {
            def rows = findResendOutboxRows(email)
            rows.size() == 1 && rows[0].status() == NotificationStatus.FAILED && rows[0].attemptCount() == 1
        }
        UUID resendOutboxId = findResendOutboxRows(email)[0].id()
        recordingSender.failingRecipients.remove(email)

        when: "all signups are #scenario before the retry runs"
        if (action == "cancelled") {
            bookings.each { cancelManage("body", it.managementToken()) }
        } else {
            client.exchange(
                    asStandardUser(HttpRequest.POST("/users/me/claim-signups", null), user.id().toString()),
                    ClaimSignupsResult
            )
        }
        executeSql("UPDATE notification_outbox SET next_retry_at = NOW() - INTERVAL '1 second' WHERE id = ?", resendOutboxId)
        retryScheduler.pollDueNotifications()

        then: "no resend email is sent and the outbox row is scrubbed"
        NotificationOutbox skippedRow = outboxRepository.findById(resendOutboxId).orElseThrow()
        verifyAll(skippedRow) {
            status() == NotificationStatus.FAILED
            bodyText() == null
            bodyHtml() == null
            lastError().contains("Skipped:")
            recordingSender.sent.count { it.recipientEmail() == email && it.subject().startsWith("Your signup management") } == 0
        }

        where:
        scenario                     | action      | slotCount
        "single signup is cancelled" | "cancelled" | 0
        "single signup is claimed"   | "claimed"   | 0
        "all slots are cancelled"    | "cancelled" | 2
        "all slots are claimed"      | "claimed"   | 2
    }

    // ==================== Journey 2: Anti-Enumeration ====================

    @Unroll
    def "anti-enumeration: #scenario returns identical 202 Accepted and queues zero emails"() {
        given: "a target shift and signup matching #scenario"
        String email = uniqueEmail("antienum")
        UUID targetShiftId
        UUID trackSignupId = null
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)

        switch (setupType) {
            case "unknownEmail":
                targetShiftId = (createShiftFixture().shift as Shift).id()
                break
            case "guestStatus":
                Shift shift = createShiftFixture().shift as Shift
                targetShiftId = shift.id()
                trackSignupId = insertDirectGuestSignup(shift, email, guestStatus).id()
                break
            case "authUser":
                Shift shift = createShiftFixture().shift as Shift
                targetShiftId = shift.id()
                User volunteer = dataBuilder.user().withEmail(email).asStandardUser().persist()
                ShiftSignup userSignup = dataBuilder.track(shiftSignupRepository.save(ShiftSignup.forUser(shift, null, volunteer, 1, null)))
                trackSignupId = userSignup.id()
                break
            case "missingShift":
                targetShiftId = UUID.randomUUID()
                break
            case "projectStatus":
                Shift shift = createShiftFixture(projectStatus: projStatus).shift as Shift
                trackSignupId = insertDirectGuestSignup(shift, email).id()
                targetShiftId = shift.id()
                break
            case "deletedProject":
                Shift shift = createShiftFixture().shift as Shift
                trackSignupId = insertDirectGuestSignup(shift, email).id()
                executeSql("UPDATE projects SET deleted_at = NOW() WHERE id = ?", shift.project().id())
                targetShiftId = shift.id()
                break
            case "orgMode":
                Shift shift = createShiftFixture(orgMode: orgMode).shift as Shift
                trackSignupId = insertDirectGuestSignup(shift, email).id()
                targetShiftId = shift.id()
                break
            case "endedShift":
                Shift shift = createShiftFixture(shiftStart: now.minusHours(5), shiftEnd: now.minusHours(1)).shift as Shift
                trackSignupId = insertDirectGuestSignup(shift, email).id()
                targetShiftId = shift.id()
                break
            default:
                throw new IllegalArgumentException("Unknown setupType: ${setupType}")
        }

        when: "calling POST /shifts/{id}/signups/resend-link"
        HttpResponse<ResendManagementLinkResponse> response = postResend(targetShiftId, email)

        then: "identical 202 Accepted is returned with zero outbox rows and zero recovery tokens"
        verifyAll {
            response.status == HttpStatus.ACCEPTED
            response.header(HttpHeaders.CACHE_CONTROL) == "no-store"
            response.body().message() == EXPECTED_UNIFORM_MESSAGE
            findResendOutboxRows(email).isEmpty()
            recordingSender.sent.count { it.recipientEmail() == email } == 0
            trackSignupId == null || countRecoveryTokensForSignup(trackSignupId) == 0
        }

        where:
        scenario                   | setupType        | guestStatus             | projStatus                   | orgMode
        "unknown email"            | "unknownEmail"   | null                    | null                         | null
        "CANCELLED guest signup"   | "guestStatus"    | SignupStatus.CANCELLED  | null                         | null
        "ATTENDED guest signup"    | "guestStatus"    | SignupStatus.ATTENDED   | null                         | null
        "NO_SHOW guest signup"     | "guestStatus"    | SignupStatus.NO_SHOW    | null                         | null
        "authenticated user"       | "authUser"       | null                    | null                         | null
        "nonexistent shiftId"      | "missingShift"   | null                    | null                         | null
        "DRAFT project"            | "projectStatus"  | null                    | ProjectStatus.DRAFT          | null
        "PENDING project"          | "projectStatus"  | null                    | ProjectStatus.PENDING        | null
        "PENDING_UPDATE project"   | "projectStatus"  | null                    | ProjectStatus.PENDING_UPDATE | null
        "FLAGGED project"          | "projectStatus"  | null                    | ProjectStatus.FLAGGED        | null
        "REJECTED project"         | "projectStatus"  | null                    | ProjectStatus.REJECTED       | null
        "soft-deleted project"     | "deletedProject" | null                    | null                         | null
        "private organization"     | "orgMode"        | null                    | null                         | "private"
        "unverified organization"  | "orgMode"        | null                    | null                         | "unverified"
        "suspended organization"   | "orgMode"        | null                    | null                         | "suspended"
        "revoked organization"     | "orgMode"        | null                    | null                         | "revoked"
        "expired organization"     | "orgMode"        | null                    | null                         | "expired"
        "ended shift"              | "endedShift"     | null                    | null                         | null
    }

    @Unroll
    def "resend-link returns 202 Accepted for #callerRole caller when email is #emailScenario"() {
        given: "an active shift and target email (#emailScenario)"
        Shift shift = createShiftFixture().shift as Shift
        String email = uniqueEmail("role-${callerRole.toLowerCase(Locale.ROOT)}")
        ShiftSignup signup = hasActiveSignup ? insertDirectGuestSignup(shift, email) : null
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "calling POST /shifts/{id}/signups/resend-link as #callerRole"
        HttpResponse<ResendManagementLinkResponse> response = postResend(shift.id(), email, callerRole)

        then: "202 Accepted with Cache-Control no-store and the uniform message is returned"
        verifyAll {
            response.status == HttpStatus.ACCEPTED
            response.header(HttpHeaders.CACHE_CONTROL) == "no-store"
            response.body()?.message() == EXPECTED_UNIFORM_MESSAGE
        }

        and: "email sending and recovery tokens match whether an active guest signup exists"
        if (hasActiveSignup) {
            conditions.eventually {
                def rows = findResendOutboxRows(email)
                assert rows.size() == 1
                assert rows[0].status() == NotificationStatus.SENT
                assert recordingSender.sent.count { it.recipientEmail() == email } == 1
            }
            EmailMessage resendEmail = recordingSender.sent.find { it.recipientEmail() == email }
            List<String> tokens = extractManageTokens(resendEmail.bodyText())
            HttpResponse<ManagedSignupView> manageResponse = tokens.size() == 1
                    ? lookupManage("GET + query", tokens[0])
                    : null
            verifyAll {
                tokens.size() == 1
                countRecoveryTokensForSignup(signup.id()) == 1
                manageResponse != null
                manageResponse?.status == HttpStatus.OK
                manageResponse?.body()?.id() == signup.id()
                manageResponse?.body()?.status() == SignupStatus.REGISTERED
            }
        } else {
            verifyAll {
                findResendOutboxRows(email).isEmpty()
                recordingSender.sent.count { it.recipientEmail() == email } == 0
                countRecoveryTokensForShift(shift.id()) == 0
            }
        }

        where:
        [callerRole, hasActiveSignup] << [
                [
                        "anonymous",
                        "standardUser",
                        "orgMember",
                        "orgManager",
                        "orgAdmin",
                        "regionAgent",
                        "regionDirector",
                        "globalAdmin"
                ],
                [true, false]
        ].combinations()
        emailScenario = hasActiveSignup ? "an active guest signup" : "an unknown email"
    }

    @Unroll
    def "invalid resend input (#scenario) returns 400 Bad Request"() {
        given: "an active shift"
        UUID shiftId = pathOverride != null ? null : (createShiftFixture().shift as Shift).id()
        Object targetId = pathOverride ?: shiftId

        when: "sending invalid resend input"
        postResend(targetId, payload)

        then: "400 Bad Request is returned with Cache-Control no-store"
        def ex = thrown(HttpClientResponseException)
        verifyAll {
            ex.status == HttpStatus.BAD_REQUEST
            ex.response.header(HttpHeaders.CACHE_CONTROL) == "no-store"
        }

        where:
        scenario                   | pathOverride | payload
        "blank email"              | null         | [email: "   "]
        "empty email"              | null         | [email: ""]
        "null email"               | null         | [email: null]
        "missing email field"      | null         | [:]
        "malformed email"          | null         | [email: "not-an-email"]
        "email over 255 chars"     | null         | [email: ("a" * 244) + "@example.com"]
        "malformed shift UUID"     | "not-a-uuid" | [email: "guest@example.com"]
    }

    // ==================== Journey 3: Cooldown, Daily Cap & Concurrency ====================

    def "per-shift cooldown blocks repeat resend inside window and allows resend after expiry"() {
        given: "a guest signed up for two different shifts"
        Shift shift1 = createShiftFixture().shift as Shift
        Shift shift2 = createShiftFixture().shift as Shift
        String email = uniqueEmail("cooldown")
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        bookGuest(shift1.id(), email)
        bookGuest(shift2.id(), email)
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == email } == 2
        }
        recordingSender.sent.clear()

        when: "resending twice on shift 1 inside the cooldown window"
        HttpResponse<ResendManagementLinkResponse> first = postResend(shift1.id(), email)
        HttpResponse<ResendManagementLinkResponse> blocked = postResend(shift1.id(), email)

        then: "both return identical 202 Accepted and only 1 resend email is queued"
        verifyAll {
            first.status == HttpStatus.ACCEPTED
            blocked.status == HttpStatus.ACCEPTED
            blocked.body() == first.body()
            findResendOutboxRows(email).size() == 1
        }

        when: "requesting a resend on shift 2 for the same email"
        HttpResponse<ResendManagementLinkResponse> otherShift = postResend(shift2.id(), email)

        then: "shift 2 is allowed independently of shift 1 cooldown"
        otherShift.status == HttpStatus.ACCEPTED
        conditions.eventually {
            findResendOutboxRows(email).size() == 2
        }

        when: "the shift 1 cooldown expires and resend is requested again"
        UUID shift1ResendId = findResendOutboxRows(email).first().id()
        executeSql("UPDATE notification_outbox SET created_at = NOW() - INTERVAL '16 minutes' WHERE id = ?", shift1ResendId)
        HttpResponse<ResendManagementLinkResponse> afterCooldown = postResend(shift1.id(), email)

        then: "a new resend email is queued for shift 1"
        afterCooldown.status == HttpStatus.ACCEPTED
        conditions.eventually {
            findResendOutboxRows(email).size() == 3
        }
    }

    def "daily per-email cap applies across shifts including FAILED rows and ignores BOOKING_CONFIRMED"() {
        given: "one guest booked on 6 different shifts (creating 6 BOOKING_CONFIRMED rows)"
        String email = uniqueEmail("dailycap")
        List<Shift> shifts = (1..6).collect { createShiftFixture().shift as Shift }
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        shifts.each { Shift s -> bookGuest(s.id(), email) }
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == email } == 6
        }
        recordingSender.sent.clear()

        when: "sending resend-link on shifts 1..5 where shift 1 fails terminally"
        recordingSender.failingRecipients.add(email)
        postResend(shifts[0].id(), email)
        conditions.eventually {
            def rows = findResendOutboxRows(email)
            rows.size() == 1 && rows[0].status() == NotificationStatus.FAILED
        }
        UUID failedResendId = findResendOutboxRows(email)[0].id()
        recordingSender.failingRecipients.remove(email)

        (1..4).each { int idx ->
            postResend(shifts[idx].id(), email)
        }
        conditions.eventually {
            findResendOutboxRows(email).size() == 5
        }

        and: "requesting resend-link on shift 6 within 24 hours"
        HttpResponse<ResendManagementLinkResponse> cappedResponse = postResend(shifts[5].id(), email)

        then: "BOOKING_CONFIRMED rows did not block shifts 1..5, FAILED row counted toward cap, and shift 6 is throttled"
        verifyAll {
            cappedResponse.status == HttpStatus.ACCEPTED
            cappedResponse.body().message() == EXPECTED_UNIFORM_MESSAGE
            outboxRepository.findById(failedResendId).orElseThrow().status() == NotificationStatus.FAILED
            findResendOutboxRows(email).size() == 5
        }

        when: "the 24-hour window passes and shift 6 requests resend again"
        executeSql(
                "UPDATE notification_outbox SET created_at = NOW() - INTERVAL '25 hours' WHERE event_type = 'MANAGEMENT_LINK_RESEND' AND LOWER(recipient_email) = LOWER(?)",
                email
        )
        HttpResponse<ResendManagementLinkResponse> afterCap = postResend(shifts[5].id(), email)

        then: "shift 6 queues a new resend email"
        afterCap.status == HttpStatus.ACCEPTED
        conditions.eventually {
            findResendOutboxRows(email).size() == 6
        }
    }

    def "concurrent resend requests for the same shift and email queue only one email"() {
        given: "an active guest signup"
        Shift shift = createShiftFixture().shift as Shift
        String email = uniqueEmail("concurrent-resend")
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        bookGuest(shift.id(), email)
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == email } == 1
        }
        recordingSender.sent.clear()

        int workers = 6
        ConcurrentLinkedQueue<HttpResponse<ResendManagementLinkResponse>> responses = new ConcurrentLinkedQueue<>()

        when: "6 threads send resend-link at the exact same time"
        List<Throwable> errors = runConcurrently((1..workers).collect {
            { -> responses.add(postResend(shift.id(), email)) }
        })

        then: "all 6 requests return 202 Accepted and only 1 resend email is queued"
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == email } == 1
        }
        verifyAll {
            errors.isEmpty()
            responses.size() == workers
            responses.every { it.status == HttpStatus.ACCEPTED && it.body().message() == EXPECTED_UNIFORM_MESSAGE }
            findResendOutboxRows(email).size() == 1
            recordingSender.sent.count { it.recipientEmail() == email } == 1
        }
    }

    def "concurrent resend and claimGuestSignups on multi-slot signups leave zero active recovery tokens"() {
        given: "a guest with 4 slot bookings and a verified user with the same email"
        def ctx = createShiftFixture(slotCount: 4)
        Shift shift = ctx.shift as Shift
        List<ShiftSlot> slots = ctx.slots as List<ShiftSlot>
        String email = uniqueEmail("race-claim")
        User user = dataBuilder.user().withEmail(email).asStandardUser().persist()
        List<ShiftSignupView> bookings = slots.collect { ShiftSlot slot -> bookGuest(shift.id(), email, slot.id()) }

        ConcurrentLinkedQueue<HttpStatus> resendStatuses = new ConcurrentLinkedQueue<>()
        ConcurrentLinkedQueue<ClaimSignupsResult> claimResults = new ConcurrentLinkedQueue<>()

        when: "resend and claimGuestSignups race concurrently"
        List<Closure> tasks = (1..2).collect {
            { -> resendStatuses.add(postResend(shift.id(), email).status) }
        } + [
                { ->
                    claimResults.add(client.exchange(
                            asStandardUser(HttpRequest.POST("/users/me/claim-signups", null), user.id().toString()),
                            ClaimSignupsResult
                    ).body())
                }
        ]
        List<Throwable> errors = runConcurrently(tasks)

        then: "no deadlocks or errors occur, all 4 signups are claimed, and zero recovery tokens remain"
        verifyAll {
            errors.isEmpty()
            resendStatuses.size() == 2
            resendStatuses.every { it == HttpStatus.ACCEPTED }
            claimResults.size() == 1
            claimResults.first().claimedCount() == 4
            bookings.every { countRecoveryTokensForSignup(it.id()) == 0 }
            bookings.every { shiftSignupRepository.findById(it.id()).orElseThrow().user()?.id() == user.id() }
        }
    }

    def "concurrent resend and cancelManagedSignup on multi-slot signups complete without deadlocks"() {
        given: "a guest with 4 slot bookings on one shift"
        def ctx = createShiftFixture(slotCount: 4)
        Shift shift = ctx.shift as Shift
        List<ShiftSlot> slots = ctx.slots as List<ShiftSlot>
        String email = uniqueEmail("race-cancel")
        List<ShiftSignupView> bookings = slots.collect { ShiftSlot slot -> bookGuest(shift.id(), email, slot.id()) }

        ConcurrentLinkedQueue<HttpStatus> resendStatuses = new ConcurrentLinkedQueue<>()
        ConcurrentLinkedQueue<HttpStatus> cancelStatuses = new ConcurrentLinkedQueue<>()

        when: "resend and slot cancellations run concurrently"
        List<Closure> tasks = [
                { -> resendStatuses.add(postResend(shift.id(), email).status) }
        ] + bookings.collect { ShiftSignupView booking ->
            { -> cancelStatuses.add(cancelManage("body", booking.managementToken()).status) }
        }
        List<Throwable> errors = runConcurrently(tasks)

        then: "all calls succeed without deadlocks and every slot ends CANCELLED"
        verifyAll {
            errors.isEmpty()
            resendStatuses.toList() == [HttpStatus.ACCEPTED]
            cancelStatuses.size() == 4
            cancelStatuses.every { it == HttpStatus.OK }
            bookings.every { shiftSignupRepository.findById(it.id()).orElseThrow().status() == SignupStatus.CANCELLED }
        }
    }

    static class RecordingEmailSender implements EmailSender {
        final List<EmailMessage> sent = new CopyOnWriteArrayList<>()
        final Set<String> failingRecipients = ConcurrentHashMap.newKeySet()
        final AtomicReference<RuntimeException> failure = new AtomicReference<>()

        @Override
        void send(EmailMessage message) {
            RuntimeException ex = failure.get()
            if (ex != null) {
                throw ex
            }
            if (failingRecipients.contains(message.recipientEmail())) {
                throw new EmailDeliveryException("Simulated failure for " + message.recipientEmail())
            }
            sent.add(message)
        }

        void reset() {
            sent.clear()
            failingRecipients.clear()
            failure.set(null)
        }
    }
}
