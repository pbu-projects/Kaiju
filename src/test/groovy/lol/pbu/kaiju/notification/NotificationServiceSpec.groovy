package lol.pbu.kaiju.notification

import io.micronaut.context.annotation.Property
import io.micronaut.test.annotation.MockBean
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import io.micronaut.transaction.TransactionOperations
import jakarta.inject.Inject
import lol.pbu.kaiju.controller.BaseControllerSpec
import lol.pbu.kaiju.domain.NotificationOutbox
import lol.pbu.kaiju.model.NotificationEventType
import lol.pbu.kaiju.model.NotificationStatus
import lol.pbu.kaiju.repository.NotificationOutboxRepository
import spock.util.concurrent.PollingConditions

import java.sql.Connection
import java.sql.PreparedStatement
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@Property(name = "kaiju.notifications.enabled", value = "true")
@Property(name = "kaiju.notifications.max-attempts", value = "3")
@Property(name = "kaiju.notifications.retry-poll-interval", value = "1h")
@Property(name = "kaiju.notifications.cleanup-interval", value = "24h")
@MicronautTest(transactional = false)
class NotificationServiceSpec extends BaseControllerSpec {

    @Inject
    NotificationService notificationService

    @Inject
    NotificationRetryScheduler retryScheduler

    @Inject
    NotificationOutboxRepository outboxRepository

    @Inject
    TransactionOperations<Connection> transactionOperations

    RecordingEmailSender recordingEmailSender = new RecordingEmailSender()

    @MockBean(EmailSender)
    EmailSender emailSender() {
        return recordingEmailSender
    }

    def setup() {
        recordingEmailSender.reset()
    }

    private List<UUID> findOutboxIdsByRecipient(String recipientEmail) {
        List<UUID> ids = []
        try (var conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement("SELECT id FROM notification_outbox WHERE recipient_email = ?")) {
            stmt.setString(1, recipientEmail)
            try (var rs = stmt.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getObject("id", UUID))
                }
            }
        }
        ids.each { dataBuilder.trackNotificationOutbox(it) }
        return ids
    }

    def "commits outbox row, dispatches AFTER_COMMIT on virtual thread, and scrubs bodies after send"() {
        given: "a unique recipient email"
        String recipient = "happy-${UUID.randomUUID()}@example.com"
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "queuing an email inside a committed transaction"
        transactionOperations.executeWrite {
            notificationService.queueEmail(
                    NotificationEventType.BOOKING_CONFIRMED,
                    null,
                    "test:${UUID.randomUUID()}",
                    new EmailMessage(recipient, "Confirmed", "Secret token=abc", "<p>Secret token=abc</p>")
            )
            return null
        }

        then: "EmailSender delivers once and the outbox row is marked SENT with scrubbed bodies"
        conditions.eventually {
            recordingEmailSender.sent.any { it.recipientEmail() == recipient }
        }
        List<UUID> ids = findOutboxIdsByRecipient(recipient)
        ids.size() == 1
        conditions.eventually {
            NotificationOutbox row = outboxRepository.findById(ids[0]).orElse(null)
            row != null && row.status() == NotificationStatus.SENT
        }
        NotificationOutbox row = outboxRepository.findById(ids[0]).get()
        verifyAll(row) {
            status() == NotificationStatus.SENT
            sentAt() != null
            lockedUntil() == null
            bodyText() == null
            bodyHtml() == null
            lastError() == null
        }
    }

    def "does not persist outbox row or call EmailSender when caller transaction rolls back"() {
        given: "a unique recipient email"
        String recipient = "rollback-${UUID.randomUUID()}@example.com"

        when: "queuing an email inside a transaction that throws and rolls back"
        try {
            transactionOperations.executeWrite {
                notificationService.queueEmail(
                        NotificationEventType.BOOKING_CONFIRMED,
                        null,
                        "rb:${UUID.randomUUID()}",
                        new EmailMessage(recipient, "Should Rollback", "Body", "<p>Body</p>")
                )
                throw new IllegalStateException("Simulated rollback")
            }
        } catch (IllegalStateException ignored) {
        }
        Thread.sleep(200)

        then: "no outbox row exists and EmailSender was never called for that recipient"
        verifyAll {
            findOutboxIdsByRecipient(recipient).isEmpty()
            recordingEmailSender.sent.every { it.recipientEmail() != recipient }
        }
    }

    def "retries failed deliveries and scrubs bodies once maxAttempts is reached"() {
        given: "an EmailSender that fails initially and a queued notification"
        String recipient = "retry-${UUID.randomUUID()}@example.com"
        recordingEmailSender.failure.set(new EmailDeliveryException("SMTP 421 temporary failure"))
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "queuing the email"
        transactionOperations.executeWrite {
            notificationService.queueEmail(
                    NotificationEventType.BOOKING_CONFIRMED,
                    null,
                    "retry:${UUID.randomUUID()}",
                    new EmailMessage(recipient, "Retry Test", "Private link", "<p>Private link</p>")
            )
            return null
        }
        List<UUID> ids = findOutboxIdsByRecipient(recipient)
        assert ids.size() == 1
        UUID outboxId = ids[0]

        then: "first attempt fails non-terminally and retains bodies"
        conditions.eventually {
            NotificationOutbox row = outboxRepository.findById(outboxId).orElse(null)
            row != null && row.status() == NotificationStatus.FAILED && row.attemptCount() == 1
        }
        NotificationOutbox afterFirst = outboxRepository.findById(outboxId).get()
        verifyAll(afterFirst) {
            bodyText() == "Private link"
            bodyHtml() == "<p>Private link</p>"
            lastError().contains("SMTP 421")
            nextRetryAt().isAfter(OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(5))
        }

        when: "making it due again and retrying until maxAttempts (3)"
        makeDueNow(outboxId)
        retryScheduler.pollDueNotifications()
        makeDueNow(outboxId)
        retryScheduler.pollDueNotifications()

        and: "polling again after terminal failure even if EmailSender recovers"
        recordingEmailSender.failure.set(null)
        makeDueNow(outboxId)
        retryScheduler.pollDueNotifications()

        then: "row stops at maxAttempts with scrubbed bodies and is never sent after terminal failure"
        NotificationOutbox terminal = outboxRepository.findById(outboxId).get()
        verifyAll(terminal) {
            status() == NotificationStatus.FAILED
            attemptCount() == 3
            bodyText() == null
            bodyHtml() == null
            recordingEmailSender.sent.every { it.recipientEmail() != recipient }
        }
    }

    def "retry scheduler delivers a previously failed email when SMTP recovers before maxAttempts"() {
        given: "an email that failed once"
        String recipient = "recover-${UUID.randomUUID()}@example.com"
        recordingEmailSender.failure.set(new EmailDeliveryException("Temporary glitch"))
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        transactionOperations.executeWrite {
            notificationService.queueEmail(
                    NotificationEventType.BOOKING_CANCELLED,
                    null,
                    "rec:${UUID.randomUUID()}",
                    new EmailMessage(recipient, "Cancelled", "Cancelled text", "<p>Cancelled html</p>")
            )
            return null
        }
        List<UUID> ids = findOutboxIdsByRecipient(recipient)
        assert ids.size() == 1
        UUID outboxId = ids[0]
        conditions.eventually {
            def row = outboxRepository.findById(outboxId).orElse(null)
            row != null && row.status() == NotificationStatus.FAILED && row.attemptCount() == 1
        }

        when: "SMTP recovers, the row becomes due, and retry scheduler runs"
        recordingEmailSender.failure.set(null)
        makeDueNow(outboxId)
        retryScheduler.pollDueNotifications()

        then: "the email is sent and marked SENT with scrubbed bodies"
        NotificationOutbox sentRow = outboxRepository.findById(outboxId).get()
        verifyAll(sentRow) {
            status() == NotificationStatus.SENT
            sentAt() != null
            bodyText() == null
            bodyHtml() == null
            recordingEmailSender.sent.count { it.recipientEmail() == recipient } == 1
        }
    }

    def "concurrent claim and retry workers send the same outbox item at most once"() {
        given: "a pending outbox row inserted directly"
        String recipient = "race-${UUID.randomUUID()}@example.com"
        UUID outboxId = outboxRepository.insertIfAbsent(
                NotificationEventType.BOOKING_CONFIRMED,
                null,
                "race:${UUID.randomUUID()}",
                recipient,
                "Race Test",
                "Body",
                "<p>Body</p>",
                OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(1)
        ).orElseThrow()
        dataBuilder.trackNotificationOutbox(outboxId)

        when: "8 concurrent workers race deliverOutboxItem and pollDueNotifications"
        int workers = 8
        def ready = new CountDownLatch(workers)
        def start = new CountDownLatch(1)
        def done = new CountDownLatch(workers)
        def pool = Executors.newVirtualThreadPerTaskExecutor()
        try {
            workers.times { idx ->
                pool.submit {
                    ready.countDown()
                    start.await(5, TimeUnit.SECONDS)
                    try {
                        if (idx % 2 == 0) {
                            notificationService.deliverOutboxItem(outboxId)
                        } else {
                            retryScheduler.pollDueNotifications()
                        }
                    } finally {
                        done.countDown()
                    }
                }
            }
            assert ready.await(5, TimeUnit.SECONDS)
            start.countDown()
            assert done.await(10, TimeUnit.SECONDS)
        } finally {
            pool.close()
        }

        then: "exactly one email was delivered for this recipient"
        verifyAll {
            recordingEmailSender.sent.count { it.recipientEmail() == recipient } == 1
            outboxRepository.findById(outboxId).get().status() == NotificationStatus.SENT
        }
    }

    def "cleanupExpiredNotifications removes old completed rows and NoopEmailSender is safe"() {
        given: "an old SENT outbox row past the retention window"
        String recipient = "cleanup-${UUID.randomUUID()}@example.com"
        OffsetDateTime oldTime = OffsetDateTime.now(ZoneOffset.UTC).minusDays(45)
        UUID oldId = outboxRepository.insertIfAbsent(
                NotificationEventType.BOOKING_CONFIRMED,
                null,
                "cleanup:${UUID.randomUUID()}",
                recipient,
                "Old Sent",
                "Body",
                "<p>Body</p>",
                oldTime
        ).orElseThrow()
        dataBuilder.trackNotificationOutbox(oldId)
        def claimedOld = outboxRepository.claimById(oldId, oldTime, oldTime.plusMinutes(2), 3).get()
        outboxRepository.markSent(oldId, claimedOld.lockedUntil(), oldTime)

        when: "running scheduled cleanup and invoking NoopEmailSender"
        retryScheduler.cleanupExpiredNotifications()
        new NoopEmailSender().send(new EmailMessage(recipient, "Disabled", "Secret token=123", null))

        then: "the expired row is removed"
        outboxRepository.findById(oldId).isEmpty()
    }

    def "batch delivery isolates single-item failure and skips items with expired leases"() {
        given: "three due rows where the first recipient fails and the other two succeed"
        String failRecipient = "batch-fail-${UUID.randomUUID()}@example.com"
        String okRecipient1 = "batch-ok1-${UUID.randomUUID()}@example.com"
        String okRecipient2 = "batch-ok2-${UUID.randomUUID()}@example.com"
        recordingEmailSender.failingRecipients.add(failRecipient)

        OffsetDateTime past = OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(10)
        UUID failId = outboxRepository.insertIfAbsent(
                NotificationEventType.BOOKING_CONFIRMED, null, "bf:${UUID.randomUUID()}",
                failRecipient, "Fail", "Body", "<p>Body</p>", past
        ).orElseThrow()
        UUID okId1 = outboxRepository.insertIfAbsent(
                NotificationEventType.BOOKING_CONFIRMED, null, "bo1:${UUID.randomUUID()}",
                okRecipient1, "Ok 1", "Body", "<p>Body</p>", past
        ).orElseThrow()
        UUID okId2 = outboxRepository.insertIfAbsent(
                NotificationEventType.BOOKING_CONFIRMED, null, "bo2:${UUID.randomUUID()}",
                okRecipient2, "Ok 2", "Body", "<p>Body</p>", past
        ).orElseThrow()
        [failId, okId1, okId2].each { dataBuilder.trackNotificationOutbox(it) }

        and: "a pre-expired claimed item passed directly to deliverClaimedItem"
        String expiredRecipient = "expired-lease-${UUID.randomUUID()}@example.com"
        NotificationOutbox expiredItem = new NotificationOutbox(
                UUID.randomUUID(),
                NotificationEventType.BOOKING_CONFIRMED,
                null,
                null,
                expiredRecipient,
                "Expired",
                "Body",
                "<p>Body</p>",
                NotificationStatus.PROCESSING,
                0,
                past,
                past,
                null,
                past,
                null
        )

        when: "polling due notifications in parallel batch and attempting expired item"
        retryScheduler.pollDueNotifications()
        notificationService.deliverClaimedItem(expiredItem)

        then: "successful items are sent and scrubbed, failed item is FAILED, and expired-lease item is never sent"
        verifyAll {
            outboxRepository.findById(failId).get().status() == NotificationStatus.FAILED
            outboxRepository.findById(failId).get().attemptCount() == 1
            outboxRepository.findById(okId1).get().status() == NotificationStatus.SENT
            outboxRepository.findById(okId1).get().bodyText() == null
            outboxRepository.findById(okId2).get().status() == NotificationStatus.SENT
            outboxRepository.findById(okId2).get().bodyText() == null
            recordingEmailSender.sent.count { it.recipientEmail() == okRecipient1 } == 1
            recordingEmailSender.sent.count { it.recipientEmail() == okRecipient2 } == 1
            recordingEmailSender.sent.every { it.recipientEmail() != failRecipient && it.recipientEmail() != expiredRecipient }
        }
    }

    private void makeDueNow(UUID outboxId) {
        OffsetDateTime past = OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1)
        try (var conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement("UPDATE notification_outbox SET next_retry_at = ? WHERE id = ?")) {
            stmt.setObject(1, past)
            stmt.setObject(2, outboxId)
            stmt.executeUpdate()
        }
    }

    static class RecordingEmailSender implements EmailSender {
        final List<EmailMessage> sent = new CopyOnWriteArrayList<>()
        final Set<String> failingRecipients = ConcurrentHashMap.newKeySet()
        final AtomicReference<RuntimeException> failure = new AtomicReference<>()
        final AtomicInteger attempts = new AtomicInteger()

        @Override
        void send(EmailMessage message) {
            attempts.incrementAndGet()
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
            attempts.set(0)
        }
    }
}
