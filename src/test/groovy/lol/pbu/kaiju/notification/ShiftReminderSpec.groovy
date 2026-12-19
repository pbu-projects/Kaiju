package lol.pbu.kaiju.notification

import io.micronaut.context.annotation.Property
import io.micronaut.context.event.ApplicationEventPublisher
import io.micronaut.test.annotation.MockBean
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import io.micronaut.transaction.TransactionOperations
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.organization.VerificationStatus
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.shift.Shift
import lol.pbu.kaiju.shift.ShiftSlot
import lol.pbu.kaiju.shift.ShiftSlotRepository
import lol.pbu.kaiju.signup.ShiftSignup
import lol.pbu.kaiju.signup.ShiftSignupRepository
import lol.pbu.kaiju.signup.SignupStatus
import lol.pbu.kaiju.user.User
import spock.lang.Unroll
import spock.util.concurrent.PollingConditions

import java.sql.Connection
import java.sql.PreparedStatement
import java.time.Duration
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@Property(name = "kaiju.notifications.enabled", value = "true")
@Property(name = "kaiju.notifications.max-attempts", value = "3")
@Property(name = "kaiju.notifications.retry-poll-interval", value = "1h")
@Property(name = "kaiju.notifications.reminder-poll-interval", value = "1h")
@Property(name = "kaiju.notifications.reminder-lead-time", value = "24h")
@Property(name = "kaiju.notifications.cleanup-interval", value = "24h")
@MicronautTest(transactional = false)
class ShiftReminderSpec extends BaseControllerSpec {

    @Inject
    ShiftReminderScheduler reminderScheduler

    @Inject
    NotificationRetryScheduler retryScheduler

    @Inject
    NotificationService notificationService

    @Inject
    ShiftReminderRepository shiftReminderRepository

    @Inject
    NotificationOutboxRepository outboxRepository

    @Inject
    NotificationRecipientRepository recipientRepository

    @Inject
    ShiftSignupRepository shiftSignupRepository

    @Inject
    ShiftSlotRepository shiftSlotRepository

    @Inject
    EmailTemplateRenderer templateRenderer

    @Inject
    NotificationProperties notificationProperties

    @Inject
    TransactionOperations<Connection> transactionOperations

    RecordingSender recordingSender = new RecordingSender()

    @MockBean(EmailSender)
    EmailSender emailSender() {
        return recordingSender
    }

    def setup() {
        recordingSender.reset()
    }

    private Map createReminderScenario(Map opts = [:]) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
        def orgBuilder = dataBuilder.organization()
                .withName("Reminder Org ${UUID.randomUUID().toString().take(8)}")
                .withPublic(opts.containsKey("isPublic") ? opts.isPublic as Boolean : true)
                .withVerificationStatus((opts.verificationStatus ?: VerificationStatus.VERIFIED) as VerificationStatus)
                .withVerificationExpiresAt(opts.verificationExpiresAt as OffsetDateTime)
        Organization org = orgBuilder.persist()

        boolean isVirtual = opts.containsKey("isVirtual") ? opts.isVirtual as boolean : false
        Location location = isVirtual ? null : dataBuilder.location()
                .withName("Community Hub")
                .withAddress("450 Oak Ave", "Denver", "CO", "80203", "US")
                .withTimezone("America/Denver")
                .persist()

        def projectBuilder = dataBuilder.project()
                .forOrg(org)
                .withTitle((opts.projectTitle ?: "Food Pantry ${UUID.randomUUID().toString().take(8)}") as String)
                .withDescription("Help pack food boxes.")
                .withStatus((opts.projectStatus ?: ProjectStatus.ACTIVE) as ProjectStatus)
        if (location != null) {
            projectBuilder.atLocation(location)
        }
        Project project = projectBuilder.persist()
        if (opts.projectDeletedAt != null) {
            markProjectDeleted(project.id(), opts.projectDeletedAt as OffsetDateTime)
        }

        OffsetDateTime shiftStart = (opts.shiftStart ?: now.plusHours(6)) as OffsetDateTime
        OffsetDateTime shiftEnd = shiftStart.plusHours(3)
        def shiftBuilder = dataBuilder.shift()
                .forProject(project)
                .withTimes(shiftStart, shiftEnd)
                .withCapacity(10)
        if (isVirtual) {
            shiftBuilder.asVirtual()
            if (opts.containsKey("timezone")) {
                shiftBuilder.withTimezone(opts.timezone as String)
            }
        } else {
            shiftBuilder.atLocation(location)
        }
        Shift shift = shiftBuilder.persist()

        ShiftSlot slot = null
        if (opts.slotStart != null) {
            OffsetDateTime slotStart = opts.slotStart as OffsetDateTime
            UUID slotId = dataBuilder.addShiftSlot(
                    shift.id(),
                    slotStart,
                    slotStart.plusHours(2),
                    (opts.slotTitle ?: "Morning Slot") as String,
                    5
            )
            slot = shiftSlotRepository.findById(slotId).orElseThrow()
        }

        User user = null
        ShiftSignup signup
        if (opts.guest == true) {
            String guestEmail = (opts.guestEmail ?: "guest-${UUID.randomUUID().toString().take(8)}@example.com") as String
            signup = shiftSignupRepository.save(ShiftSignup.forGuest(
                    shift,
                    slot,
                    (opts.guestName ?: "Guest Helper") as String,
                    guestEmail,
                    2,
                    null,
                    "token-hash-${UUID.randomUUID()}"
            ))
        } else {
            user = dataBuilder.user()
                    .asStandardUser()
                    .withDeletedAt(opts.userDeletedAt as OffsetDateTime)
                    .persist()
            signup = shiftSignupRepository.save(ShiftSignup.forUser(shift, slot, user, 1, null))
        }
        dataBuilder.trackShiftSignup(signup.id())

        if (opts.rawUserEmail != null && user != null) {
            executeSql("UPDATE users SET email = ? WHERE id = ?", opts.rawUserEmail as String, user.id())
        }
        if (opts.rawGuestEmail != null) {
            executeSql("UPDATE shift_signups SET guest_email = ? WHERE id = ?", opts.rawGuestEmail as String, signup.id())
        }

        if (opts.signupStatus == SignupStatus.CANCELLED) {
            shiftSignupRepository.markCancelled(signup.id(), now)
        }

        return [org: org, project: project, shift: shift, slot: slot, user: user, signup: signup]
    }

    private void trackOutboxForSignup(UUID signupId) {
        outboxRepository.findBySignupId(signupId).each { dataBuilder.trackNotificationOutbox(it.id()) }
    }

    private void executeSql(String sql, Object... params) {
        try (var conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            params.eachWithIndex { Object param, int idx ->
                stmt.setObject(idx + 1, param)
            }
            stmt.executeUpdate()
        }
    }

    private void markProjectDeleted(UUID projectId, OffsetDateTime deletedAt) {
        executeSql("UPDATE projects SET deleted_at = ? WHERE id = ?", deletedAt, projectId)
    }

    private void expireOrganization(UUID orgId, OffsetDateTime expiredAt) {
        executeSql("UPDATE organizations SET verification_expires_at = ? WHERE id = ?", expiredAt, orgId)
    }

    private void markUserDeleted(UUID userId, OffsetDateTime deletedAt) {
        executeSql("UPDATE users SET deleted_at = ? WHERE id = ?", deletedAt, userId)
    }

    private void makeOutboxDueNow(UUID outboxId) {
        executeSql("UPDATE notification_outbox SET next_retry_at = ? WHERE id = ?",
                OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1), outboxId)
    }

    def "sends reminders once for due member shift and guest slot signups without management links"() {
        given: "a member shift signup and a guest slot signup inside the 24h lead time"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
        def memberScenario = createReminderScenario(
                guest: false,
                shiftStart: now.plusHours(4),
                projectTitle: "Trail Repair ${UUID.randomUUID().toString().take(8)}"
        )
        def guestSlotScenario = createReminderScenario(
                guest: true,
                guestName: "Jordan Lee",
                shiftStart: now.plusHours(12),
                slotStart: now.plusHours(14),
                slotTitle: "Packing Slot",
                projectTitle: "Box Packing ${UUID.randomUUID().toString().take(8)}"
        )

        User member = memberScenario.user as User
        ShiftSignup memberSignup = memberScenario.signup as ShiftSignup
        ShiftSignup guestSignup = guestSlotScenario.signup as ShiftSignup
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "running enqueueDueReminders twice"
        reminderScheduler.enqueueDueReminders()
        reminderScheduler.enqueueDueReminders()
        trackOutboxForSignup(memberSignup.id())
        trackOutboxForSignup(guestSignup.id())

        then: "each recipient receives exactly one reminder email and outbox rows are SENT and scrubbed"
        List<NotificationOutbox> memberOutbox = []
        List<NotificationOutbox> guestOutbox = []
        conditions.eventually {
            assert recordingSender.sent.count { it.recipientEmail() == member.email() } == 1
            assert recordingSender.sent.count { it.recipientEmail() == guestSignup.guestEmail() } == 1
            memberOutbox = outboxRepository.findBySignupId(memberSignup.id())
            guestOutbox = outboxRepository.findBySignupId(guestSignup.id())
            assert memberOutbox.size() == 1 && memberOutbox[0].status() == NotificationStatus.SENT
            assert guestOutbox.size() == 1 && guestOutbox[0].status() == NotificationStatus.SENT
        }

        def memberEmails = recordingSender.sent.findAll { it.recipientEmail() == member.email() }
        def guestEmails = recordingSender.sent.findAll { it.recipientEmail() == guestSignup.guestEmail() }

        verifyAll {
            memberEmails.size() == 1
            memberEmails[0].subject().startsWith("Shift reminder: ")
            memberEmails[0].bodyText().startsWith("Hello,\n")
            !memberEmails[0].bodyText().contains("/signups/manage")
            !memberEmails[0].bodyHtml().contains("/signups/manage")

            guestEmails.size() == 1
            guestEmails[0].subject().startsWith("Shift reminder: ")
            guestEmails[0].bodyText().contains("Hello Jordan Lee,")
            guestEmails[0].bodyText().contains("Slot: Packing Slot")
            !guestEmails[0].bodyText().contains("/signups/manage")
            !guestEmails[0].bodyHtml().contains("/signups/manage")

            memberOutbox.size() == 1
            memberOutbox[0].eventType() == NotificationEventType.SHIFT_REMINDER
            memberOutbox[0].dedupeKey() == "SHIFT_REMINDER:${memberSignup.id()}:${(memberScenario.shift as Shift).startTime().toEpochSecond()}"
            memberOutbox[0].status() == NotificationStatus.SENT
            memberOutbox[0].bodyText() == null
            memberOutbox[0].bodyHtml() == null

            guestOutbox.size() == 1
            guestOutbox[0].eventType() == NotificationEventType.SHIFT_REMINDER
            guestOutbox[0].dedupeKey() == "SHIFT_REMINDER:${guestSignup.id()}:${(guestSlotScenario.slot as ShiftSlot).startTime().toEpochSecond()}"
            guestOutbox[0].status() == NotificationStatus.SENT
            guestOutbox[0].bodyText() == null
            guestOutbox[0].bodyHtml() == null
        }
    }

    @Unroll
    def "excludes signup from reminders for #scenario"() {
        given: "a signup matching '#scenario'"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
        Map created = createReminderScenario(scenarioOpts.call(now))
        ShiftSignup signup = created.signup as ShiftSignup

        when: "running enqueueDueReminders and querying due/eligible reminders"
        reminderScheduler.enqueueDueReminders()
        trackOutboxForSignup(signup.id())
        boolean dueFound = shiftReminderRepository.findDueReminders(now, now.plusHours(24), 100)
                .any { it.signupId() == signup.id() }
        boolean eligible = shiftReminderRepository.findEligibleReminder(signup.id(), now, now.plusHours(24)).isPresent()

        then: "no reminder is due, eligible, or queued"
        verifyAll {
            !dueFound
            !eligible
            outboxRepository.findBySignupId(signup.id()).isEmpty()
        }

        where:
        scenario                     | scenarioOpts
        "cancelled signup"           | { OffsetDateTime t -> [signupStatus: SignupStatus.CANCELLED, shiftStart: t.plusHours(5)] }
        "shift outside lead time"    | { OffsetDateTime t -> [shiftStart: t.plusHours(30)] }
        "slot outside lead time"     | { OffsetDateTime t -> [shiftStart: t.plusHours(5), slotStart: t.plusHours(30)] }
        "already-started shift"      | { OffsetDateTime t -> [shiftStart: t.minusMinutes(10)] }
        "already-started slot"       | { OffsetDateTime t -> [shiftStart: t.plusHours(5), slotStart: t.minusMinutes(10)] }
        "inactive project"           | { OffsetDateTime t -> [projectStatus: ProjectStatus.PENDING, shiftStart: t.plusHours(5)] }
        "soft-deleted project"       | { OffsetDateTime t -> [projectDeletedAt: t.minusHours(1), shiftStart: t.plusHours(5)] }
        "unverified organization"    | { OffsetDateTime t -> [verificationStatus: VerificationStatus.UNVERIFIED, shiftStart: t.plusHours(5)] }
        "private organization"       | { OffsetDateTime t -> [isPublic: false, shiftStart: t.plusHours(5)] }
        "expired organization"       | { OffsetDateTime t -> [verificationExpiresAt: t.minusMinutes(5), shiftStart: t.plusHours(5)] }
        "soft-deleted user"          | { OffsetDateTime t -> [userDeletedAt: t.minusHours(1), shiftStart: t.plusHours(5)] }
        "blank user email"           | { OffsetDateTime t -> [shiftStart: t.plusHours(5), rawUserEmail: ""] }
        "whitespace user email"      | { OffsetDateTime t -> [shiftStart: t.plusHours(5), rawUserEmail: "   \t\n "] }
        "control-char user email"    | { OffsetDateTime t -> [shiftStart: t.plusHours(5), rawUserEmail: "\u0007\u001B\u007F"] }
        "control-char guest email"   | { OffsetDateTime t -> [guest: true, shiftStart: t.plusHours(5), rawGuestEmail: "\t\u0007\u001B"] }
    }

    @Unroll
    def "skips stale reminder on retry and scrubs outbox body when #reason"() {
        given: "a reminder that fails initial delivery due to transient SMTP error"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
        Map created = createReminderScenario(scenarioOpts.call(now))
        ShiftSignup signup = created.signup as ShiftSignup
        Shift shift = created.shift as Shift
        ShiftSlot slot = created.slot as ShiftSlot
        User user = created.user as User
        Project project = created.project as Project
        Organization org = created.org as Organization
        String recipientEmail = user != null ? user.email() : signup.guestEmail()

        recordingSender.failure.set(new EmailDeliveryException("Temporary SMTP outage"))
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        reminderScheduler.enqueueDueReminders()
        trackOutboxForSignup(signup.id())
        conditions.eventually {
            def rows = outboxRepository.findBySignupId(signup.id())
            assert rows.size() == 1 && rows[0].status() == NotificationStatus.FAILED && rows[0].attemptCount() == 1
        }
        NotificationOutbox failedRow = outboxRepository.findBySignupId(signup.id()).first()

        when: "the signup becomes ineligible, SMTP recovers, and retryScheduler runs"
        invalidateAction.call(this, signup, shift, slot, project, org, user, now)
        recordingSender.failure.set(null)
        makeOutboxDueNow(failedRow.id())
        retryScheduler.pollDueNotifications()

        then: "no email is sent, outbox row is terminal FAILED with scrubbed bodies and skip reason"
        NotificationOutbox finalRow = outboxRepository.findById(failedRow.id()).get()
        verifyAll(finalRow) {
            status() == NotificationStatus.FAILED
            attemptCount() == 1
            bodyText() == null
            bodyHtml() == null
            lockedUntil() == null
            lastError() == "Skipped: signup is no longer eligible for reminder"
            recordingSender.sent.every { it.recipientEmail() != recipientEmail }
        }

        where:
        reason                                  | scenarioOpts                                                                             | invalidateAction
        "signup is cancelled"                   | { OffsetDateTime t -> [guest: false, shiftStart: t.plusHours(6)] }                       | { ShiftReminderSpec s, ShiftSignup su, Shift sh, ShiftSlot sl, Project p, Organization o, User u, OffsetDateTime t -> s.shiftSignupRepository.markCancelled(su.id(), t) } as Closure
        "guest signup is cancelled"             | { OffsetDateTime t -> [guest: true, shiftStart: t.plusHours(6)] }                        | { ShiftReminderSpec s, ShiftSignup su, Shift sh, ShiftSlot sl, Project p, Organization o, User u, OffsetDateTime t -> s.shiftSignupRepository.markCancelled(su.id(), t) } as Closure
        "shift already started"                 | { OffsetDateTime t -> [guest: false, shiftStart: t.plusHours(6)] }                       | { ShiftReminderSpec s, ShiftSignup su, Shift sh, ShiftSlot sl, Project p, Organization o, User u, OffsetDateTime t -> s.executeSql("UPDATE shifts SET start_time = ?, end_time = ? WHERE id = ?", t.minusMinutes(5), t.plusHours(2), sh.id()) } as Closure
        "slot already started"                  | { OffsetDateTime t -> [guest: false, shiftStart: t.plusHours(4), slotStart: t.plusHours(6)] } | { ShiftReminderSpec s, ShiftSignup su, Shift sh, ShiftSlot sl, Project p, Organization o, User u, OffsetDateTime t -> s.executeSql("UPDATE shift_slots SET start_time = ?, end_time = ? WHERE id = ?", t.minusMinutes(5), t.plusHours(2), sl.id()) } as Closure
        "project is deleted"                    | { OffsetDateTime t -> [guest: false, shiftStart: t.plusHours(6)] }                       | { ShiftReminderSpec s, ShiftSignup su, Shift sh, ShiftSlot sl, Project p, Organization o, User u, OffsetDateTime t -> s.markProjectDeleted(p.id(), t) } as Closure
        "project status changed from ACTIVE"    | { OffsetDateTime t -> [guest: false, shiftStart: t.plusHours(6)] }                       | { ShiftReminderSpec s, ShiftSignup su, Shift sh, ShiftSlot sl, Project p, Organization o, User u, OffsetDateTime t -> s.executeSql("UPDATE projects SET status = 'PENDING' WHERE id = ?", p.id()) } as Closure
        "org is made private"                   | { OffsetDateTime t -> [guest: false, shiftStart: t.plusHours(6)] }                       | { ShiftReminderSpec s, ShiftSignup su, Shift sh, ShiftSlot sl, Project p, Organization o, User u, OffsetDateTime t -> s.executeSql("UPDATE organizations SET is_public = FALSE WHERE id = ?", o.id()) } as Closure
        "org verification is revoked"           | { OffsetDateTime t -> [guest: false, shiftStart: t.plusHours(6)] }                       | { ShiftReminderSpec s, ShiftSignup su, Shift sh, ShiftSlot sl, Project p, Organization o, User u, OffsetDateTime t -> s.executeSql("UPDATE organizations SET verification_status = 'REVOKED' WHERE id = ?", o.id()) } as Closure
        "org is expired"                        | { OffsetDateTime t -> [guest: false, shiftStart: t.plusHours(6)] }                       | { ShiftReminderSpec s, ShiftSignup su, Shift sh, ShiftSlot sl, Project p, Organization o, User u, OffsetDateTime t -> s.expireOrganization(o.id(), t.minusMinutes(1)) } as Closure
        "user is deleted"                       | { OffsetDateTime t -> [guest: false, shiftStart: t.plusHours(6)] }                       | { ShiftReminderSpec s, ShiftSignup su, Shift sh, ShiftSlot sl, Project p, Organization o, User u, OffsetDateTime t -> s.markUserDeleted(u.id(), t) } as Closure
        "shift postponed past reminderLeadTime" | { OffsetDateTime t -> [guest: false, shiftStart: t.plusHours(6)] }                       | { ShiftReminderSpec s, ShiftSignup su, Shift sh, ShiftSlot sl, Project p, Organization o, User u, OffsetDateTime t -> s.executeSql("UPDATE shifts SET start_time = ?, end_time = ? WHERE id = ?", t.plusHours(30), t.plusHours(33), sh.id()) } as Closure
        "shift rescheduled within lead time"    | { OffsetDateTime t -> [guest: false, shiftStart: t.plusHours(6)] }                       | { ShiftReminderSpec s, ShiftSignup su, Shift sh, ShiftSlot sl, Project p, Organization o, User u, OffsetDateTime t -> s.executeSql("UPDATE shifts SET start_time = ?, end_time = ? WHERE id = ?", t.plusHours(10), t.plusHours(13), sh.id()) } as Closure
    }

    def "re-renders shift reminder from fresh data on retry when details change within lead time"() {
        given: "a reminder whose initial delivery fails"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
        Map created = createReminderScenario(
                guest: false,
                shiftStart: now.plusHours(6),
                projectTitle: "Original Pantry ${UUID.randomUUID().toString().take(8)}"
        )
        ShiftSignup signup = created.signup as ShiftSignup
        User user = created.user as User
        Project project = created.project as Project

        recordingSender.failure.set(new EmailDeliveryException("Temporary SMTP error"))
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        reminderScheduler.enqueueDueReminders()
        trackOutboxForSignup(signup.id())
        conditions.eventually {
            def rows = outboxRepository.findBySignupId(signup.id())
            assert rows.size() == 1 && rows[0].status() == NotificationStatus.FAILED
        }
        NotificationOutbox failedRow = outboxRepository.findBySignupId(signup.id()).first()

        when: "the project title is updated before retry and SMTP recovers"
        String updatedTitle = "Updated Pantry ${UUID.randomUUID().toString().take(8)}"
        executeSql("UPDATE projects SET title = ? WHERE id = ?", updatedTitle, project.id())
        recordingSender.failure.set(null)
        makeOutboxDueNow(failedRow.id())
        retryScheduler.pollDueNotifications()

        then: "the delivered reminder uses the freshly rendered project title"
        def sentToUser = recordingSender.sent.findAll { it.recipientEmail() == user.email() }
        NotificationOutbox finalRow = outboxRepository.findById(failedRow.id()).get()
        verifyAll {
            sentToUser.size() == 1
            sentToUser[0].subject() == "Shift reminder: ${updatedTitle}"
            sentToUser[0].bodyText().contains(updatedTitle)
            !sentToUser[0].bodyText().contains("Original Pantry")
            finalRow.status() == NotificationStatus.SENT
            finalRow.bodyText() == null
        }
    }

    def "concurrent enqueueDueReminders queues and sends each reminder exactly once"() {
        given: "an active due signup"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
        Map created = createReminderScenario(guest: false, shiftStart: now.plusHours(4))
        ShiftSignup signup = created.signup as ShiftSignup
        User user = created.user as User
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "8 virtual threads call enqueueDueReminders concurrently"
        runConcurrentEnqueue(8)
        trackOutboxForSignup(signup.id())

        then: "ON CONFLICT DO NOTHING ensures exactly one outbox row and one email sent"
        List<NotificationOutbox> outboxRows = []
        conditions.eventually {
            assert recordingSender.sent.count { it.recipientEmail() == user.email() } == 1
            outboxRows = outboxRepository.findBySignupId(signup.id())
            assert outboxRows.size() == 1 && outboxRows[0].status() == NotificationStatus.SENT
        }
        verifyAll {
            recordingSender.sent.count { it.recipientEmail() == user.email() } == 1
            outboxRows.size() == 1
            outboxRows[0].status() == NotificationStatus.SENT
        }
    }

    def "findDueReminders paginates deterministically across shift and slot signups with keyset cursor"() {
        given: "5 due signups mixing shift and slot signups, with two sharing the same start time"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
        OffsetDateTime sharedTime = now.plusHours(5)
        def s1 = createReminderScenario(guest: true, shiftStart: now.plusHours(2))
        def s2 = createReminderScenario(guest: false, shiftStart: now.plusHours(3), slotStart: sharedTime)
        def s3 = createReminderScenario(guest: true, shiftStart: sharedTime)
        def s4 = createReminderScenario(guest: false, shiftStart: now.plusHours(7))
        def s5 = createReminderScenario(guest: true, shiftStart: now.plusHours(4), slotStart: now.plusHours(9))
        Set<UUID> createdIds = [s1, s2, s3, s4, s5].collect { (it.signup as ShiftSignup).id() } as Set<UUID>

        when: "draining findDueReminders in pages of size 2 using keyset cursor"
        List<UpcomingShiftReminder> collected = []
        OffsetDateTime afterStart = null
        UUID afterId = null
        while (true) {
            List<UpcomingShiftReminder> page = shiftReminderRepository.findDueReminders(
                    now, now.plusHours(24), afterStart, afterId, 2
            )
            if (page.isEmpty()) {
                break
            }
            collected.addAll(page)
            if (page.size() < 2) {
                break
            }
            UpcomingShiftReminder last = page.last()
            afterStart = last.startTime()
            afterId = last.signupId()
        }

        List<UpcomingShiftReminder> ours = collected.findAll { createdIds.contains(it.signupId()) }

        then: "all 5 are returned once in deterministic (startTime, signupId) order"
        List<UUID> expectedTiedOrder = [(s2.signup as ShiftSignup).id(), (s3.signup as ShiftSignup).id()]
                .sort { a, b -> a.toString() <=> b.toString() }
        verifyAll {
            ours.size() == 5
            ours*.signupId().toSet().size() == 5
            ours[0].signupId() == (s1.signup as ShiftSignup).id()
            ours[1..2]*.signupId() == expectedTiedOrder
            ours[3].signupId() == (s4.signup as ShiftSignup).id()
            ours[4].signupId() == (s5.signup as ShiftSignup).id()
        }
    }

    def "enqueueDueReminders drains more than BATCH_SIZE reminders across multiple batches"() {
        given: "105 due guest signups on an active shift"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
        Map base = createReminderScenario(guest: true, shiftStart: now.plusHours(6))
        Shift shift = base.shift as Shift
        ShiftSignup firstSignup = base.signup as ShiftSignup
        String batchTag = UUID.randomUUID().toString().take(8)
        List<String> expectedEmails = [firstSignup.guestEmail()]

        try (var conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement("""
                     INSERT INTO shift_signups (shift_id, guest_name, guest_email, group_size, management_token_hash, status)
                     VALUES (?, ?, ?, 1, ?, 'REGISTERED')
                     """)) {
            (1..104).each { idx ->
                String email = "batch-${batchTag}-${idx}@example.com"
                expectedEmails.add(email)
                stmt.setObject(1, shift.id())
                stmt.setString(2, "Guest ${idx}")
                stmt.setString(3, email)
                stmt.setString(4, "hash-${batchTag}-${idx}")
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
        def conditions = new PollingConditions(timeout: 10, initialDelay: 0.05, delay: 0.05)

        when: "running enqueueDueReminders once"
        reminderScheduler.enqueueDueReminders()

        then: "all 105 reminders are drained across batches and delivered"
        conditions.eventually {
            Set<String> sentSet = recordingSender.sent*.recipientEmail() as Set<String>
            expectedEmails.every { sentSet.contains(it) }
        }
        verifyAll {
            recordingSender.sent.count { it.recipientEmail() in expectedEmails } == 105
        }
    }

    def "enqueueDueReminders isolates failing rows and advances cursor past poison items"() {
        given: "5 due signups where item #2 (the batch 1 cursor boundary) throws during queuing"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
        def scenarios = (1..5).collect { idx ->
            createReminderScenario(guest: false, shiftStart: now.plusHours(2 + idx))
        }
        ShiftSignup poisonSignup = scenarios[1].signup as ShiftSignup
        NotificationService failingForOne = new NotificationService(
                notificationProperties,
                new NotificationRepositories(outboxRepository, recipientRepository, shiftReminderRepository),
                templateRenderer,
                recordingSender,
                Stub(ApplicationEventPublisher),
                transactionOperations,
                Executors.newVirtualThreadPerTaskExecutor()
        ) {
            @Override
            boolean queueShiftReminder(UpcomingShiftReminder reminder) {
                if (reminder.signupId() == poisonSignup.id()) {
                    throw new IllegalStateException("Simulated poison reminder")
                }
                return notificationService.queueShiftReminder(reminder)
            }
        }
        def boundedScheduler = new ShiftReminderScheduler(
                notificationProperties, shiftReminderRepository, failingForOne, transactionOperations
        )
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "draining with batchSize=2 across multiple pages"
        boundedScheduler.enqueueDueReminders(2, 20)
        scenarios.each { trackOutboxForSignup((it.signup as ShiftSignup).id()) }

        then: "the 4 healthy reminders are queued and delivered while the poison row is skipped cleanly"
        List<String> healthyEmails = [0, 2, 3, 4].collect { (scenarios[it].user as User).email() }
        String poisonEmail = (scenarios[1].user as User).email()
        conditions.eventually {
            Set<String> sentSet = recordingSender.sent*.recipientEmail() as Set<String>
            healthyEmails.every { sentSet.contains(it) }
        }
        verifyAll {
            healthyEmails.every { email -> recordingSender.sent.count { it.recipientEmail() == email } == 1 }
            recordingSender.sent.every { it.recipientEmail() != poisonEmail }
            outboxRepository.findBySignupId(poisonSignup.id()).isEmpty()
        }
    }

    def "cleanupExpiredNotifications deletes expired terminal-skipped SHIFT_REMINDER rows"() {
        given: "a terminal-skipped SHIFT_REMINDER row whose next_retry_at is older than retentionDays"
        String recipient = "expired-skip-${UUID.randomUUID()}@example.com"
        OffsetDateTime past = OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(10)
        UUID outboxId = outboxRepository.insertIfAbsent(new NewNotificationOutbox(
                NotificationEventType.SHIFT_REMINDER,
                null,
                "SHIFT_REMINDER:skip-clean:${UUID.randomUUID()}",
                new EmailMessage(recipient, "Shift reminder: Stale", "Body", "<p>Body</p>"),
                past
        )).orElseThrow()
        dataBuilder.trackNotificationOutbox(outboxId)
        retryScheduler.pollDueNotifications()
        executeSql("UPDATE notification_outbox SET next_retry_at = ? WHERE id = ?",
                OffsetDateTime.now(ZoneOffset.UTC).minusDays(35), outboxId)

        when: "running scheduled cleanup"
        retryScheduler.cleanupExpiredNotifications()

        then: "the expired terminal-skipped SHIFT_REMINDER row is deleted"
        outboxRepository.findById(outboxId).isEmpty()
    }

    def "queueShiftReminder returns false and skips outbox when notifications are disabled"() {
        given: "a NotificationService configured with notifications disabled"
        def disabledProperties = new NotificationProperties(
                false,
                "noreply@volunteer.monster",
                "Volunteer Monster",
                "https://volunteer.monster",
                "/signups/manage",
                3,
                Duration.ofMinutes(2),
                4,
                Duration.ofSeconds(30),
                Duration.ofHours(24),
                Duration.ofHours(24),
                Duration.ofHours(2),
                Duration.ofMinutes(15),
                30,
                SmtpProperties.defaults()
        )
        def disabledService = new NotificationService(
                disabledProperties,
                new NotificationRepositories(outboxRepository, recipientRepository, shiftReminderRepository),
                templateRenderer,
                recordingSender,
                Stub(ApplicationEventPublisher),
                transactionOperations,
                Executors.newVirtualThreadPerTaskExecutor()
        )
        UUID signupId = UUID.randomUUID()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusHours(5)
        def reminder = new UpcomingShiftReminder(
                signupId,
                "disabled-${UUID.randomUUID()}@example.com",
                null,
                1,
                "Park Cleanup",
                null,
                "Helping Hands",
                null,
                null,
                start,
                start.plusHours(2),
                true,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null
        )

        when: "queuing the shift reminder"
        boolean queued = disabledService.queueShiftReminder(reminder)

        then: "false is returned and no outbox row or email is created"
        verifyAll {
            !queued
            outboxRepository.findBySignupId(signupId).isEmpty()
            recordingSender.sent.isEmpty()
        }
    }

    def "skips shift reminder outbox item with null signupId and scrubs bodies"() {
        given: "a SHIFT_REMINDER outbox row with null signupId"
        String recipient = "orphan-reminder-${UUID.randomUUID()}@example.com"
        OffsetDateTime past = OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(10)
        UUID outboxId = outboxRepository.insertIfAbsent(new NewNotificationOutbox(
                NotificationEventType.SHIFT_REMINDER,
                null,
                "SHIFT_REMINDER:orphan:${UUID.randomUUID()}",
                new EmailMessage(recipient, "Shift reminder: Orphan", "Body", "<p>Body</p>"),
                past
        )).orElseThrow()
        dataBuilder.trackNotificationOutbox(outboxId)

        when: "polling due notifications"
        retryScheduler.pollDueNotifications()

        then: "the orphan reminder is not sent and is marked FAILED with scrubbed bodies"
        NotificationOutbox row = outboxRepository.findById(outboxId).get()
        verifyAll(row) {
            status() == NotificationStatus.FAILED
            bodyText() == null
            bodyHtml() == null
            lastError() == "Skipped: signup is no longer eligible for reminder"
            recordingSender.sent.every { it.recipientEmail() != recipient }
        }
    }

    def "skips last-minute bookings within reminderMinBookingLeadTime buffer"() {
        given: "a last-minute signup created 90m before start and an earlier signup created 3h before start"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
        def lastMinuteShiftScenario = createReminderScenario(guest: false, shiftStart: now.plusMinutes(90))
        def lastMinuteSlotScenario = createReminderScenario(
                guest: true,
                shiftStart: now.plusMinutes(60),
                slotStart: now.plusMinutes(90)
        )
        def eligibleScenario = createReminderScenario(guest: false, shiftStart: now.plusHours(3))

        ShiftSignup lastMinuteShiftSignup = lastMinuteShiftScenario.signup as ShiftSignup
        ShiftSignup lastMinuteSlotSignup = lastMinuteSlotScenario.signup as ShiftSignup
        ShiftSignup eligibleSignup = eligibleScenario.signup as ShiftSignup
        User eligibleUser = eligibleScenario.user as User
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "running enqueueDueReminders with the 2h minimum booking lead time"
        reminderScheduler.enqueueDueReminders()
        trackOutboxForSignup(lastMinuteShiftSignup.id())
        trackOutboxForSignup(lastMinuteSlotSignup.id())
        trackOutboxForSignup(eligibleSignup.id())

        then: "only the signup created at least 2h before start receives a reminder"
        conditions.eventually {
            assert recordingSender.sent.count { it.recipientEmail() == eligibleUser.email() } == 1
            def eligibleOutbox = outboxRepository.findBySignupId(eligibleSignup.id())
            assert eligibleOutbox.size() == 1 && eligibleOutbox[0].status() == NotificationStatus.SENT
        }
        verifyAll {
            outboxRepository.findBySignupId(lastMinuteShiftSignup.id()).isEmpty()
            outboxRepository.findBySignupId(lastMinuteSlotSignup.id()).isEmpty()
            outboxRepository.findBySignupId(eligibleSignup.id()).size() == 1
            recordingSender.sent.every { it.recipientEmail() != (lastMinuteShiftScenario.user as User).email() }
            recordingSender.sent.every { it.recipientEmail() != lastMinuteSlotSignup.guestEmail() }
        }
    }

    def "sends a new reminder when a shift is rescheduled to a new start time"() {
        given: "a signup whose initial shift reminder was already sent"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
        OffsetDateTime initialStart = now.plusHours(6)
        def created = createReminderScenario(guest: false, shiftStart: initialStart)
        Shift shift = created.shift as Shift
        ShiftSignup signup = created.signup as ShiftSignup
        User user = created.user as User
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        reminderScheduler.enqueueDueReminders()
        trackOutboxForSignup(signup.id())
        conditions.eventually {
            assert recordingSender.sent.count { it.recipientEmail() == user.email() } == 1
            def initialOutbox = outboxRepository.findBySignupId(signup.id())
            assert initialOutbox.size() == 1 && initialOutbox[0].status() == NotificationStatus.SENT
        }

        when: "the shift is rescheduled to a new start time inside the reminder window and scheduler runs again"
        OffsetDateTime rescheduledStart = now.plusHours(10)
        executeSql(
                "UPDATE shifts SET start_time = ?, end_time = ? WHERE id = ?",
                rescheduledStart,
                rescheduledStart.plusHours(3),
                shift.id()
        )
        reminderScheduler.enqueueDueReminders()
        trackOutboxForSignup(signup.id())

        then: "a second reminder is queued and delivered with the new start time dedupe key"
        List<NotificationOutbox> outboxRows = []
        conditions.eventually {
            assert recordingSender.sent.count { it.recipientEmail() == user.email() } == 2
            outboxRows = outboxRepository.findBySignupId(signup.id())
            assert outboxRows.size() == 2
            assert outboxRows.every { it.status() == NotificationStatus.SENT }
        }
        verifyAll {
            outboxRows.size() == 2
            outboxRows*.dedupeKey() as Set == [
                    "SHIFT_REMINDER:${signup.id()}:${initialStart.toEpochSecond()}",
                    "SHIFT_REMINDER:${signup.id()}:${rescheduledStart.toEpochSecond()}"
            ] as Set
            outboxRows.every { it.status() == NotificationStatus.SENT }
        }
    }

    def "projects and renders virtual shift reminders in the shift timezone across shift, slot, and eligible lookups"() {
        given: "a virtual shift reminder with America/Denver, a virtual slot reminder with America/New_York, and a virtual shift reminder with null timezone"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
        def virtualDenver = createReminderScenario(
                isVirtual: true,
                timezone: "America/Denver",
                shiftStart: now.plusHours(5),
                projectTitle: "Virtual Denver ${UUID.randomUUID().toString().take(8)}"
        )
        def virtualNySlot = createReminderScenario(
                isVirtual: true,
                timezone: "America/New_York",
                shiftStart: now.plusHours(6),
                slotStart: now.plusHours(7),
                slotTitle: "Remote NY Slot",
                projectTitle: "Virtual NY Slot ${UUID.randomUUID().toString().take(8)}"
        )
        def virtualUtc = createReminderScenario(
                isVirtual: true,
                timezone: null,
                shiftStart: now.plusHours(8),
                projectTitle: "Virtual UTC ${UUID.randomUUID().toString().take(8)}"
        )

        ShiftSignup denverSignup = virtualDenver.signup as ShiftSignup
        ShiftSignup nySlotSignup = virtualNySlot.signup as ShiftSignup
        ShiftSignup utcSignup = virtualUtc.signup as ShiftSignup

        when: "querying eligible reminder and running enqueueDueReminders"
        def eligibleDenver = shiftReminderRepository.findEligibleReminder(denverSignup.id(), now, now.plusHours(24)).orElseThrow()
        def eligibleNySlot = shiftReminderRepository.findEligibleReminder(nySlotSignup.id(), now, now.plusHours(24)).orElseThrow()
        def eligibleUtc = shiftReminderRepository.findEligibleReminder(utcSignup.id(), now, now.plusHours(24)).orElseThrow()

        reminderScheduler.enqueueDueReminders()
        trackOutboxForSignup(denverSignup.id())
        trackOutboxForSignup(nySlotSignup.id())
        trackOutboxForSignup(utcSignup.id())

        then: "both repository queries and rendered reminder emails use the virtual shift timezone or fall back to UTC"
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)
        conditions.eventually {
            assert recordingSender.sent.count { it.recipientEmail() == (virtualDenver.user as User).email() } == 1
            assert recordingSender.sent.count { it.recipientEmail() == (virtualNySlot.user as User).email() } == 1
            assert recordingSender.sent.count { it.recipientEmail() == (virtualUtc.user as User).email() } == 1
        }
        EmailMessage denverMsg = recordingSender.sent.find { it.recipientEmail() == (virtualDenver.user as User).email() }
        EmailMessage nySlotMsg = recordingSender.sent.find { it.recipientEmail() == (virtualNySlot.user as User).email() }
        EmailMessage utcMsg = recordingSender.sent.find { it.recipientEmail() == (virtualUtc.user as User).email() }

        def timeFmt = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
        def dateTimeFmt = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy, h:mm a", Locale.US)
        def zoneFmt = DateTimeFormatter.ofPattern("z", Locale.US)
        def formatExpectedRange = { OffsetDateTime startTime, OffsetDateTime endTime, String zoneName ->
            ZoneId zone = ZoneId.of(zoneName)
            def localStart = startTime.atZoneSameInstant(zone)
            def localEnd = endTime.atZoneSameInstant(zone)
            String zoneLabel = zoneName == "UTC" ? "UTC" : zoneFmt.format(localStart)
            localStart.toLocalDate() == localEnd.toLocalDate()
                    ? "${timeFmt.format(localStart)} - ${timeFmt.format(localEnd)} ${zoneLabel}"
                    : "${dateTimeFmt.format(localStart)} - ${dateTimeFmt.format(localEnd)} ${zoneLabel}"
        }
        Shift denverShift = virtualDenver.shift as Shift
        ShiftSlot nySlot = virtualNySlot.slot as ShiftSlot
        Shift utcShift = virtualUtc.shift as Shift
        String expectedDenverRange = formatExpectedRange(denverShift.startTime(), denverShift.endTime(), "America/Denver")
        String expectedNySlotRange = formatExpectedRange(nySlot.startTime(), nySlot.endTime(), "America/New_York")
        String expectedUtcRange = formatExpectedRange(utcShift.startTime(), utcShift.endTime(), "UTC")

        verifyAll {
            eligibleDenver.virtualShift()
            eligibleDenver.timezone() == "America/Denver"
            eligibleNySlot.virtualShift()
            eligibleNySlot.timezone() == "America/New_York"
            eligibleUtc.virtualShift()
            eligibleUtc.timezone() == "UTC"

            denverMsg.bodyText().contains("Where: Virtual / Remote")
            denverMsg.bodyText().contains(expectedDenverRange)
            denverMsg.bodyHtml().contains(expectedDenverRange)
            nySlotMsg.bodyText().contains("Slot: Remote NY Slot")
            nySlotMsg.bodyText().contains(expectedNySlotRange)
            nySlotMsg.bodyHtml().contains(expectedNySlotRange)
            utcMsg.bodyText().contains("Where: Virtual / Remote")
            utcMsg.bodyText().contains(expectedUtcRange)
            utcMsg.bodyHtml().contains(expectedUtcRange)
        }
    }

    private void runConcurrentEnqueue(int workers) {
        def ready = new CountDownLatch(workers)
        def start = new CountDownLatch(1)
        def done = new CountDownLatch(workers)
        def pool = Executors.newVirtualThreadPerTaskExecutor()
        try {
            workers.times {
                pool.submit { runEnqueueWorker(ready, start, done) }
            }
            assert ready.await(5, TimeUnit.SECONDS)
            start.countDown()
            assert done.await(10, TimeUnit.SECONDS)
        } finally {
            pool.close()
        }
    }

    private void runEnqueueWorker(CountDownLatch ready, CountDownLatch start, CountDownLatch done) {
        ready.countDown()
        start.await(5, TimeUnit.SECONDS)
        try {
            reminderScheduler.enqueueDueReminders()
        } finally {
            done.countDown()
        }
    }

    static class RecordingSender implements EmailSender {
        final List<EmailMessage> sent = new CopyOnWriteArrayList<>()
        final AtomicReference<RuntimeException> failure = new AtomicReference<>()

        @Override
        void send(EmailMessage message) {
            RuntimeException ex = failure.get()
            if (ex != null) {
                throw ex
            }
            sent.add(message)
        }

        void reset() {
            sent.clear()
            failure.set(null)
        }
    }
}
