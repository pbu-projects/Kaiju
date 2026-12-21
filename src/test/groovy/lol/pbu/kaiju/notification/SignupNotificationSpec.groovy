package lol.pbu.kaiju.notification

import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpRequest
import io.micronaut.test.annotation.MockBean
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.plan.PersonalPlanView
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.shift.Shift
import lol.pbu.kaiju.signup.ManagedSignupView
import lol.pbu.kaiju.signup.ShiftRosterEntryView
import lol.pbu.kaiju.signup.ShiftSignupView
import lol.pbu.kaiju.signup.SignupStatus
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRepository
import spock.util.concurrent.PollingConditions

import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

@Property(name = "kaiju.notifications.enabled", value = "true")
@Property(name = "kaiju.notifications.retry-poll-interval", value = "1h")
@Property(name = "kaiju.notifications.cleanup-interval", value = "24h")
@MicronautTest(transactional = false)
class SignupNotificationSpec extends BaseControllerSpec {

    @Inject
    NotificationOutboxRepository outboxRepository

    @Inject
    NotificationService notificationService

    @Inject
    UserRepository userRepository

    RecordingSender recordingSender = new RecordingSender()

    @MockBean(EmailSender)
    EmailSender emailSender() {
        return recordingSender
    }

    def setup() {
        recordingSender.sent.clear()
    }

    private Shift createPublicShift() {
        Organization org = dataBuilder.organization()
                .withName("Notify Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
                .persist()
        Location location = dataBuilder.location()
                .withName("Denver Pantry")
                .withAddress("450 Oak Ave", "Denver", "CO", "80203", "US")
                .withTimezone("America/Denver")
                .persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Park Cleanup ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Help clean the park.")
                .withStatus(ProjectStatus.ACTIVE)
                .atLocation(location)
                .persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).truncatedTo(ChronoUnit.SECONDS)
        return dataBuilder.shift()
                .forProject(project)
                .atLocation(location)
                .withTimes(start, start.plusHours(3))
                .withCapacity(10)
                .persist()
    }

    def "sends guest booking confirmation with management link and sends cancellation once only"() {
        given: "an active public shift"
        Shift shift = createPublicShift()
        String guestEmail = "guest-${UUID.randomUUID().toString().take(8)}@example.com"
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "a guest books the shift"
        HttpResponse<ShiftSignupView> bookResponse = client.exchange(
                HttpRequest.POST("/shifts/${shift.id()}/signups", [
                        guestName : "Alex Rivera",
                        guestEmail: guestEmail,
                        groupSize : 2
                ]),
                ShiftSignupView
        )
        ShiftSignupView booking = bookResponse.body()
        dataBuilder.trackShiftSignup(booking.id())

        then: "confirmation email is sent with the guest management URL and outbox bodies are scrubbed"
        bookResponse.status == HttpStatus.CREATED
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == guestEmail } == 1
        }
        EmailMessage confirmedEmail = recordingSender.sent.find { it.recipientEmail() == guestEmail }
        verifyAll(confirmedEmail) {
            subject().startsWith("Booking confirmed: ")
            bodyText().contains("Hello Alex Rivera,")
            bodyText().contains("/signups/manage?token=${booking.managementToken()}")
            bodyText().contains("2 volunteers")
            bodyHtml().contains("/signups/manage?token=${booking.managementToken()}")
        }
        conditions.eventually {
            def rows = outboxRepository.findBySignupId(booking.id())
            rows.size() == 1 && rows[0].status() == NotificationStatus.SENT && rows[0].bodyText() == null
        }

        when: "cancelling the guest signup twice with the management token"
        HttpResponse<ManagedSignupView> firstCancel = client.exchange(
                HttpRequest.POST("/signups/manage/cancel", [token: booking.managementToken()]),
                ManagedSignupView
        )
        HttpResponse<ManagedSignupView> secondCancel = client.exchange(
                HttpRequest.POST("/signups/manage/cancel", [token: booking.managementToken()]),
                ManagedSignupView
        )

        then: "only one cancellation email is sent"
        verifyAll {
            firstCancel.status == HttpStatus.OK
            firstCancel.body().status() == SignupStatus.CANCELLED
            secondCancel.status == HttpStatus.OK
            secondCancel.body().status() == SignupStatus.CANCELLED
        }
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == guestEmail } == 2
        }
        Thread.sleep(200)
        def allForGuest = recordingSender.sent.findAll { it.recipientEmail() == guestEmail }
        def outboxRows = outboxRepository.findBySignupId(booking.id())
        verifyAll {
            allForGuest.size() == 2
            allForGuest[1].subject().startsWith("Booking cancelled: ")
            allForGuest[1].bodyText().contains("has been cancelled")
            outboxRows*.eventType() == [NotificationEventType.BOOKING_CONFIRMED, NotificationEventType.BOOKING_CANCELLED]
            outboxRows.every { it.status() == NotificationStatus.SENT && it.bodyText() == null && it.bodyHtml() == null }
        }
    }

    def "sends user booking confirmation without guest token and avoids duplicates on idempotent replay"() {
        given: "a signed-in volunteer and a public shift"
        Shift shift = createPublicShift()
        User volunteer = dataBuilder.user().asStandardUser().persist()
        String idempotencyKey = "idem-${UUID.randomUUID()}"
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "posting the same user signup twice with the same Idempotency-Key"
        MutableHttpRequest<Object> req1 = HttpRequest.POST("/shifts/${shift.id()}/signups", [groupSize: 1])
                .header("Idempotency-Key", idempotencyKey)
        asStandardUser(req1, volunteer.id().toString())
        HttpResponse<ShiftSignupView> firstResp = client.exchange(req1, ShiftSignupView)
        dataBuilder.trackShiftSignup(firstResp.body().id())

        MutableHttpRequest<Object> req2 = HttpRequest.POST("/shifts/${shift.id()}/signups", [groupSize: 1])
                .header("Idempotency-Key", idempotencyKey)
        asStandardUser(req2, volunteer.id().toString())
        HttpResponse<ShiftSignupView> replayResp = client.exchange(req2, ShiftSignupView)

        then: "only one confirmation email is queued and sent, with no guest management link"
        verifyAll {
            firstResp.status == HttpStatus.CREATED
            replayResp.status == HttpStatus.OK
            replayResp.body().id() == firstResp.body().id()
        }
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == volunteer.email() } == 1
        }
        Thread.sleep(200)
        def sentToUser = recordingSender.sent.findAll { it.recipientEmail() == volunteer.email() }
        def outboxRows = outboxRepository.findBySignupId(firstResp.body().id())
        verifyAll {
            sentToUser.size() == 1
            sentToUser[0].bodyText().startsWith("Hello,\n")
            !sentToUser[0].bodyText().contains("/signups/manage")
            !sentToUser[0].bodyHtml().contains("/signups/manage")
            outboxRows.size() == 1
            outboxRows[0].status() == NotificationStatus.SENT
        }
    }

    def "cancelling a user signup via personal plan sends cancellation email once"() {
        given: "a signed-in volunteer with an active shift signup"
        Shift shift = createPublicShift()
        User volunteer = dataBuilder.user().asStandardUser().persist()
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        MutableHttpRequest<Object> bookReq = HttpRequest.POST("/shifts/${shift.id()}/signups", [groupSize: 1])
        asStandardUser(bookReq, volunteer.id().toString())
        HttpResponse<ShiftSignupView> bookResp = client.exchange(bookReq, ShiftSignupView)
        ShiftSignupView booking = bookResp.body()
        dataBuilder.trackShiftSignup(booking.id())
        assert bookResp.status == HttpStatus.CREATED
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == volunteer.email() } == 1
        }

        when: "the volunteer cancels the signup twice through POST /users/me/plans/{signupId}/cancel"
        MutableHttpRequest<Object> firstCancelReq = HttpRequest.POST("/users/me/plans/${booking.id()}/cancel", null)
        asStandardUser(firstCancelReq, volunteer.id().toString())
        HttpResponse<PersonalPlanView> firstCancelResp = client.exchange(firstCancelReq, PersonalPlanView)

        MutableHttpRequest<Object> secondCancelReq = HttpRequest.POST("/users/me/plans/${booking.id()}/cancel", null)
        asStandardUser(secondCancelReq, volunteer.id().toString())
        HttpResponse<PersonalPlanView> secondCancelResp = client.exchange(secondCancelReq, PersonalPlanView)

        then: "both calls return 200 OK with CANCELLED status and only one BOOKING_CANCELLED email is sent"
        verifyAll {
            firstCancelResp.status == HttpStatus.OK
            firstCancelResp.body().id() == booking.id()
            firstCancelResp.body().status() == SignupStatus.CANCELLED
            secondCancelResp.status == HttpStatus.OK
            secondCancelResp.body().id() == booking.id()
            secondCancelResp.body().status() == SignupStatus.CANCELLED
        }
        conditions.eventually {
            def rows = outboxRepository.findBySignupId(booking.id())
            recordingSender.sent.count { it.recipientEmail() == volunteer.email() } == 2 &&
                    rows.size() == 2 &&
                    rows.every { it.status() == NotificationStatus.SENT && it.bodyText() == null && it.bodyHtml() == null }
        }
        def sentToUser = recordingSender.sent.findAll { it.recipientEmail() == volunteer.email() }
        def outboxRows = outboxRepository.findBySignupId(booking.id())
        verifyAll {
            sentToUser.size() == 2
            sentToUser[1].subject().startsWith("Booking cancelled: ")
            sentToUser[1].bodyText().startsWith("Hello,\n")
            sentToUser[1].bodyText().contains("has been cancelled")
            outboxRows*.eventType() == [NotificationEventType.BOOKING_CONFIRMED, NotificationEventType.BOOKING_CANCELLED]
            outboxRows.count { it.eventType() == NotificationEventType.BOOKING_CANCELLED } == 1
            outboxRows.every { it.status() == NotificationStatus.SENT && it.bodyText() == null && it.bodyHtml() == null }
        }
    }

    def "virtual shift booking confirmation and cancellation emails format times in shift timezone"() {
        given: "a public virtual shift with America/Denver timezone and a signed-in volunteer"
        Organization org = dataBuilder.organization()
                .withName("Virtual Notify Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
                .persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Virtual Phone Bank ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Help call volunteers remotely.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).withHour(18).withMinute(0).truncatedTo(ChronoUnit.MINUTES)
        OffsetDateTime end = start.plusHours(2)
        def denverZone = ZoneId.of("America/Denver")
        def timeFmt = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
        def zoneFmt = DateTimeFormatter.ofPattern("z", Locale.US)
        def localStart = start.atZoneSameInstant(denverZone)
        def localEnd = end.atZoneSameInstant(denverZone)
        String expectedRange = "${timeFmt.format(localStart)} - ${timeFmt.format(localEnd)} ${zoneFmt.format(localStart)}"

        Shift virtualShift = dataBuilder.shift()
                .forProject(project)
                .asVirtual()
                .withTimezone("America/Denver")
                .withTimes(start, end)
                .withCapacity(10)
                .persist()
        User volunteer = dataBuilder.user().asStandardUser().persist()
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "the volunteer books and then cancels the virtual shift"
        MutableHttpRequest<Object> bookReq = HttpRequest.POST("/shifts/${virtualShift.id()}/signups", [groupSize: 1])
        asStandardUser(bookReq, volunteer.id().toString())
        ShiftSignupView booking = client.exchange(bookReq, ShiftSignupView).body()
        dataBuilder.trackShiftSignup(booking.id())

        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == volunteer.email() } == 1
        }

        MutableHttpRequest<Object> cancelReq = HttpRequest.POST("/users/me/plans/${booking.id()}/cancel", null)
        asStandardUser(cancelReq, volunteer.id().toString())
        client.exchange(cancelReq, PersonalPlanView)

        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == volunteer.email() } == 2
        }

        then: "both emails show local Denver time instead of UTC"
        def sentToUser = recordingSender.sent.findAll { it.recipientEmail() == volunteer.email() }
        verifyAll {
            sentToUser.size() == 2
            sentToUser[0].bodyText().contains("Where: Virtual / Remote")
            sentToUser[0].bodyText().contains(expectedRange)
            sentToUser[1].bodyText().contains(expectedRange)
        }
    }

    def "organizer removing a signup queues one cancellation email and avoids duplicates on repeat delete"() {
        given: "an active shift with a booked volunteer signup and an org manager"
        Shift shift = createPublicShift()
        User volunteer = dataBuilder.user().asStandardUser().persist()
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        MutableHttpRequest<Object> bookReq = HttpRequest.POST("/shifts/${shift.id()}/signups", [groupSize: 1])
        asStandardUser(bookReq, volunteer.id().toString())
        HttpResponse<ShiftSignupView> bookResp = client.exchange(bookReq, ShiftSignupView)
        ShiftSignupView booking = bookResp.body()
        dataBuilder.trackShiftSignup(booking.id())
        assert bookResp.status == HttpStatus.CREATED
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == volunteer.email() } == 1
        }

        User manager = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgManager(manager, shift.project().organization()).persist()

        when: "the organizer removes the signup twice via DELETE /shifts/{id}/signups/{signupId}"
        MutableHttpRequest<Object> firstDeleteReq = HttpRequest.DELETE("/shifts/${shift.id()}/signups/${booking.id()}")
        asStandardUser(firstDeleteReq, manager.id().toString())
        HttpResponse<ShiftRosterEntryView> firstDeleteResp = client.exchange(firstDeleteReq, ShiftRosterEntryView)

        MutableHttpRequest<Object> secondDeleteReq = HttpRequest.DELETE("/shifts/${shift.id()}/signups/${booking.id()}")
        asStandardUser(secondDeleteReq, manager.id().toString())
        HttpResponse<ShiftRosterEntryView> secondDeleteResp = client.exchange(secondDeleteReq, ShiftRosterEntryView)

        then: "both calls return 200 OK with CANCELLED status and exactly one BOOKING_CANCELLED row is queued and sent"
        verifyAll {
            firstDeleteResp.status == HttpStatus.OK
            firstDeleteResp.body().status() == SignupStatus.CANCELLED
            secondDeleteResp.status == HttpStatus.OK
            secondDeleteResp.body().status() == SignupStatus.CANCELLED
        }
        conditions.eventually {
            def rows = outboxRepository.findBySignupId(booking.id())
            recordingSender.sent.count { it.recipientEmail() == volunteer.email() } == 2 &&
                    rows.size() == 2 &&
                    rows.every { it.status() == NotificationStatus.SENT && it.bodyText() == null && it.bodyHtml() == null }
        }
        Thread.sleep(200)
        def sentToUser = recordingSender.sent.findAll { it.recipientEmail() == volunteer.email() }
        def outboxRows = outboxRepository.findBySignupId(booking.id())
        verifyAll {
            sentToUser.size() == 2
            sentToUser[1].subject().startsWith("Booking cancelled: ")
            sentToUser[1].bodyText().contains("has been cancelled")
            outboxRows*.eventType() == [NotificationEventType.BOOKING_CONFIRMED, NotificationEventType.BOOKING_CANCELLED]
            outboxRows.count { it.eventType() == NotificationEventType.BOOKING_CANCELLED } == 1
            outboxRows.every { it.status() == NotificationStatus.SENT && it.bodyText() == null && it.bodyHtml() == null }
        }
    }

    def "organizer removing a soft-deleted user's signup does not queue a cancellation email"() {
        given: "an active shift with a booked volunteer who is later soft-deleted"
        Shift shift = createPublicShift()
        User volunteer = dataBuilder.user().asStandardUser().persist()
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        MutableHttpRequest<Object> bookReq = HttpRequest.POST("/shifts/${shift.id()}/signups", [groupSize: 1])
        asStandardUser(bookReq, volunteer.id().toString())
        ShiftSignupView booking = client.exchange(bookReq, ShiftSignupView).body()
        dataBuilder.trackShiftSignup(booking.id())
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == volunteer.email() } == 1
        }

        userRepository.softDeleteById(volunteer.id(), OffsetDateTime.now(ZoneOffset.UTC))

        User manager = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgManager(manager, shift.project().organization()).persist()

        when: "the organizer removes the soft-deleted user's signup"
        MutableHttpRequest<Object> deleteReq = HttpRequest.DELETE("/shifts/${shift.id()}/signups/${booking.id()}")
        asStandardUser(deleteReq, manager.id().toString())
        HttpResponse<ShiftRosterEntryView> deleteResp = client.exchange(deleteReq, ShiftRosterEntryView)
        Thread.sleep(200)

        then: "removal succeeds with masked PII and no BOOKING_CANCELLED outbox row is queued"
        def outboxRows = outboxRepository.findBySignupId(booking.id())
        verifyAll(deleteResp.body()) {
            deleteResp.status == HttpStatus.OK
            status() == SignupStatus.CANCELLED
            userId() == null
            email() == null
            displayName() == "Deleted user"
        }
        verifyAll {
            outboxRows*.eventType() == [NotificationEventType.BOOKING_CONFIRMED]
            recordingSender.sent.count { it.recipientEmail() == volunteer.email() } == 1
        }
    }

    def "skips queued BOOKING_CANCELLED delivery if user is soft-deleted before sending"() {
        given: "an active user signup with a queued BOOKING_CANCELLED outbox row"
        Shift shift = createPublicShift()
        User volunteer = dataBuilder.user().asStandardUser().persist()
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        MutableHttpRequest<Object> bookReq = HttpRequest.POST("/shifts/${shift.id()}/signups", [groupSize: 1])
        asStandardUser(bookReq, volunteer.id().toString())
        ShiftSignupView booking = client.exchange(bookReq, ShiftSignupView).body()
        dataBuilder.trackShiftSignup(booking.id())
        conditions.eventually {
            recordingSender.sent.count { it.recipientEmail() == volunteer.email() } == 1
        }

        UUID cancelOutboxId = outboxRepository.insertIfAbsent(new NewNotificationOutbox(
                NotificationEventType.BOOKING_CANCELLED,
                booking.id(),
                "BOOKING_CANCELLED:${booking.id()}",
                new EmailMessage(
                        volunteer.email(),
                        "Booking cancelled: Test",
                        "Your booking has been cancelled.",
                        "<p>Your booking has been cancelled.</p>"
                ),
                OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(5)
        )).orElseThrow()
        dataBuilder.trackNotificationOutbox(cancelOutboxId)

        when: "the user is soft-deleted before the queued cancellation is delivered"
        userRepository.softDeleteById(volunteer.id(), OffsetDateTime.now(ZoneOffset.UTC))
        notificationService.deliverOutboxItem(cancelOutboxId)

        then: "the outbox row is terminally skipped and no cancellation email is sent"
        NotificationOutbox row = outboxRepository.findById(cancelOutboxId).orElseThrow()
        verifyAll(row) {
            status() == NotificationStatus.FAILED
            bodyText() == null
            bodyHtml() == null
            lastError() == "Skipped: user was soft-deleted"
        }
        recordingSender.sent.count { it.recipientEmail() == volunteer.email() } == 1
    }

    static class RecordingSender implements EmailSender {
        final List<EmailMessage> sent = new CopyOnWriteArrayList<>()

        @Override
        void send(EmailMessage message) {
            sent.add(message)
        }
    }
}
