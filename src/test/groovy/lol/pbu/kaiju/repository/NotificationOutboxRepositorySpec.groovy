package lol.pbu.kaiju.repository

import io.micronaut.test.extensions.spock.annotation.MicronautTest
import io.micronaut.transaction.TransactionOperations
import jakarta.inject.Inject
import lol.pbu.kaiju.controller.BaseControllerSpec
import lol.pbu.kaiju.domain.NotificationOutbox
import lol.pbu.kaiju.model.NotificationEventType
import lol.pbu.kaiju.model.NotificationStatus
import lol.pbu.kaiju.notification.EmailMessage

import java.sql.Connection
import java.sql.PreparedStatement
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

@MicronautTest(transactional = false)
class NotificationOutboxRepositorySpec extends BaseControllerSpec {

    @Inject
    NotificationOutboxRepository outboxRepository

    @Inject
    TransactionOperations<Connection> transactionOperations

    private UUID insertTracked(Map opts = [:]) {
        EmailMessage message = new EmailMessage(
                (opts.recipient ?: "volunteer@example.com") as String,
                (opts.subject ?: "Booking confirmed") as String,
                opts.containsKey("bodyText") ? opts.bodyText as String : "Plain body with token=secret-123",
                opts.containsKey("bodyHtml") ? opts.bodyHtml as String : "<p>HTML body with token=secret-123</p>"
        )
        UUID id = outboxRepository.insertIfAbsent(new NewNotificationOutbox(
                (opts.eventType ?: NotificationEventType.BOOKING_CONFIRMED) as NotificationEventType,
                opts.signupId as UUID,
                opts.dedupeKey as String,
                message,
                (opts.nextRetryAt ?: OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)) as OffsetDateTime
        )).orElseThrow()
        dataBuilder.trackNotificationOutbox(id)
        return id
    }

    def "insertIfAbsent deduplicates inside an active transaction without aborting it"() {
        given: "a dedupe key"
        String dedupeKey = "SHIFT_REMINDER:${UUID.randomUUID()}"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)

        when: "inserting the same dedupe key twice in a single transaction"
        Map result = transactionOperations.executeWrite { status ->
            Optional<UUID> first = outboxRepository.insertIfAbsent(new NewNotificationOutbox(
                    NotificationEventType.SHIFT_REMINDER,
                    null,
                    dedupeKey,
                    new EmailMessage("one@example.com", "Reminder", "Body 1", "<p>Body 1</p>"),
                    now
            ))
            first.ifPresent { dataBuilder.trackNotificationOutbox(it) }
            Optional<UUID> second = outboxRepository.insertIfAbsent(new NewNotificationOutbox(
                    NotificationEventType.SHIFT_REMINDER,
                    null,
                    dedupeKey,
                    new EmailMessage("one@example.com", "Reminder", "Body 2", "<p>Body 2</p>"),
                    now
            ))
            Optional<UUID> thirdNullDedupe = outboxRepository.insertIfAbsent(new NewNotificationOutbox(
                    NotificationEventType.BOOKING_CONFIRMED,
                    null,
                    null,
                    new EmailMessage("two@example.com", "Confirmed", "Body 3", "<p>Body 3</p>"),
                    now
            ))
            thirdNullDedupe.ifPresent { dataBuilder.trackNotificationOutbox(it) }
            return [first: first, second: second, third: thirdNullDedupe]
        }

        then: "first succeeds, duplicate returns empty without 25P02 abort, and later inserts in the same TX succeed"
        verifyAll {
            result.first.isPresent()
            result.second.isEmpty()
            result.third.isPresent()
            outboxRepository.findById(result.first.get()).get().bodyText() == "Body 1"
        }
    }

    def "claimById and claimDueBatch enforce lease locking, reclaim expired leases, and respect maxAttempts"() {
        given: "a due pending row, a future failed row, an expired processing row, and a terminal failed row"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
        UUID pendingId = insertTracked(nextRetryAt: now.minusSeconds(10))
        UUID retryableFutureId = insertTracked(nextRetryAt: now.minusSeconds(10))
        UUID expiredLeaseId = insertTracked(nextRetryAt: now.minusMinutes(10))
        UUID terminalId = insertTracked(nextRetryAt: now.minusSeconds(10))

        // Claim and mark retryableFutureId as FAILED with future nextRetryAt
        def claimedFuture = outboxRepository.claimById(retryableFutureId, now, now.plusMinutes(2), 5).get()
        outboxRepository.markFailed(claimedFuture.id(), claimedFuture.lockedUntil(), 1, now.plusMinutes(5), "Transient error", false)

        // Claim expiredLeaseId with an already-expired lease
        outboxRepository.claimById(expiredLeaseId, now.minusMinutes(5), now.minusSeconds(5), 5).get()

        // Claim terminalId and mark terminal at attempt 5
        def claimedTerminal = outboxRepository.claimById(terminalId, now, now.plusMinutes(2), 5).get()
        outboxRepository.markFailed(claimedTerminal.id(), claimedTerminal.lockedUntil(), 5, now.minusSeconds(1), "Permanent bounce", true)

        when: "claiming due batch at now"
        List<NotificationOutbox> batch = outboxRepository.claimDueBatch(now, now.plusMinutes(2), 5, 10)
        Set<UUID> claimedIds = batch*.id().toSet()

        and: "trying to claim pendingId again while its lease is active"
        Optional<NotificationOutbox> duplicateClaim = outboxRepository.claimById(pendingId, now, now.plusMinutes(2), 5)

        then: "only pendingId and expiredLeaseId are claimed, expired lease increments attemptCount, and duplicate claim is blocked"
        NotificationOutbox reclaimedExpired = batch.find { it.id() == expiredLeaseId }
        verifyAll {
            claimedIds.containsAll([pendingId, expiredLeaseId])
            !claimedIds.contains(retryableFutureId)
            !claimedIds.contains(terminalId)
            reclaimedExpired != null
            reclaimedExpired.attemptCount() == 1
            batch.every { it.status() == NotificationStatus.PROCESSING && it.lockedUntil() != null }
            duplicateClaim.isEmpty()
        }
    }

    def "markSent and terminal markFailed scrub email bodies while non-terminal failure preserves them"() {
        given: "two outbox rows containing guest tokens in bodies"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
        UUID sentRowId = insertTracked(nextRetryAt: now)
        UUID failedRowId = insertTracked(nextRetryAt: now)

        when: "claiming sentRowId and marking it sent"
        def claimedSent = outboxRepository.claimById(sentRowId, now, now.plusMinutes(2), 3).get()
        int sentUpdates = outboxRepository.markSent(sentRowId, claimedSent.lockedUntil(), now)
        NotificationOutbox sentRow = outboxRepository.findById(sentRowId).get()

        and: "claiming failedRowId, failing once non-terminally, then failing terminally"
        def claimedFail1 = outboxRepository.claimById(failedRowId, now, now.plusMinutes(2), 2).get()
        outboxRepository.markFailed(failedRowId, claimedFail1.lockedUntil(), 1, now.minusSeconds(1), "Timeout", false)
        NotificationOutbox retryableRow = outboxRepository.findById(failedRowId).get()

        def claimedFail2 = outboxRepository.claimById(failedRowId, now, now.plusMinutes(2), 2).get()
        outboxRepository.markFailed(failedRowId, claimedFail2.lockedUntil(), 2, now, "Rejected", true)
        NotificationOutbox terminalRow = outboxRepository.findById(failedRowId).get()

        then: "bodies are kept for retryable failure and scrubbed on SENT and terminal FAILED"
        verifyAll {
            sentUpdates == 1
            sentRow.status() == NotificationStatus.SENT
            sentRow.sentAt() != null
            sentRow.lockedUntil() == null
            sentRow.bodyText() == null
            sentRow.bodyHtml() == null

            retryableRow.status() == NotificationStatus.FAILED
            retryableRow.attemptCount() == 1
            retryableRow.bodyText() != null
            retryableRow.bodyHtml() != null
            retryableRow.lastError() == "Timeout"

            terminalRow.status() == NotificationStatus.FAILED
            terminalRow.attemptCount() == 2
            terminalRow.bodyText() == null
            terminalRow.bodyHtml() == null
            terminalRow.lastError() == "Rejected"
        }
    }

    def "rejects stale-lease markSent and markFailed updates, null-body claims, and terminal expired leases"() {
        given: "a claimed row whose lease expires and is reclaimed, a null-body row, and an expired max-attempt row"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
        UUID fencedId = insertTracked(nextRetryAt: now.minusMinutes(10))
        UUID nullBodyId = insertTracked(bodyText: null, bodyHtml: null, nextRetryAt: now.minusMinutes(10))
        UUID expiredMaxId = insertTracked(nextRetryAt: now.minusMinutes(10))

        NotificationOutbox staleClaim = outboxRepository.claimById(fencedId, now.minusMinutes(5), now.minusSeconds(10), 5).get()
        NotificationOutbox freshClaim = outboxRepository.claimById(fencedId, now, now.plusMinutes(2), 5).get()

        // Simulate expired lease already at attempt_count = 1 with maxAttempts = 2
        def firstClaimMax = outboxRepository.claimById(expiredMaxId, now.minusMinutes(5), now.minusSeconds(10), 2).get()
        outboxRepository.markFailed(firstClaimMax.id(), firstClaimMax.lockedUntil(), 1, now.minusMinutes(3), "Err", false)
        outboxRepository.claimById(expiredMaxId, now.minusMinutes(3), now.minusSeconds(10), 2).get()

        when: "stale worker tries markSent and markFailed with old lockedUntil"
        int staleSent = outboxRepository.markSent(fencedId, staleClaim.lockedUntil(), now)
        int staleFailed = outboxRepository.markFailed(fencedId, staleClaim.lockedUntil(), 1, now, "Stale error", false)

        and: "attempting to claim null-body row and expired max-attempt row"
        Optional<NotificationOutbox> nullBodyById = outboxRepository.claimById(nullBodyId, now, now.plusMinutes(2), 5)
        Optional<NotificationOutbox> expiredMaxById = outboxRepository.claimById(expiredMaxId, now, now.plusMinutes(2), 2)
        List<NotificationOutbox> batch = outboxRepository.claimDueBatch(now, now.plusMinutes(2), 2, 10)
        int reaped = outboxRepository.failExpiredTerminalLeases(now, 2)

        then: "stale lease updates are rejected, null-body/max-attempt rows are not claimed, and expired terminal row is scrubbed"
        NotificationOutbox fencedRow = outboxRepository.findById(fencedId).get()
        NotificationOutbox reapedRow = outboxRepository.findById(expiredMaxId).get()
        verifyAll {
            staleSent == 0
            staleFailed == 0
            fencedRow.status() == NotificationStatus.PROCESSING
            fencedRow.lockedUntil() == freshClaim.lockedUntil()
            nullBodyById.isEmpty()
            expiredMaxById.isEmpty()
            !batch*.id().contains(nullBodyId)
            !batch*.id().contains(expiredMaxId)
            reaped >= 1
            reapedRow.status() == NotificationStatus.FAILED
            reapedRow.attemptCount() == 2
            reapedRow.bodyText() == null
            reapedRow.bodyHtml() == null
        }
    }

    def "deleteExpiredCompleted removes only old SENT and old terminal FAILED rows"() {
        given: "old/recent SENT rows, old terminal FAILED rows (max attempts and skipped null-body), and an old retryable FAILED row"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
        OffsetDateTime cutoff = now.minusDays(30)

        UUID oldSentId = insertTracked(nextRetryAt: now)
        UUID recentSentId = insertTracked(nextRetryAt: now)
        UUID oldTerminalId = insertTracked(nextRetryAt: now)
        UUID oldSkippedId = insertTracked(eventType: NotificationEventType.SHIFT_REMINDER, nextRetryAt: now)
        UUID oldRetryableId = insertTracked(nextRetryAt: now)

        def cOldSent = outboxRepository.claimById(oldSentId, now, now.plusMinutes(2), 5).get()
        outboxRepository.markSent(oldSentId, cOldSent.lockedUntil(), cutoff.minusDays(1))

        def cRecentSent = outboxRepository.claimById(recentSentId, now, now.plusMinutes(2), 5).get()
        outboxRepository.markSent(recentSentId, cRecentSent.lockedUntil(), now.minusDays(1))

        def cOldTerm = outboxRepository.claimById(oldTerminalId, now, now.plusMinutes(2), 5).get()
        outboxRepository.markFailed(oldTerminalId, cOldTerm.lockedUntil(), 5, cutoff.minusDays(1), "Dead", true)

        def cOldSkipped = outboxRepository.claimById(oldSkippedId, now, now.plusMinutes(2), 5).get()
        outboxRepository.markFailed(oldSkippedId, cOldSkipped.lockedUntil(), 1, cutoff.minusDays(1), "Skipped: ineligible", true)

        def cOldRetry = outboxRepository.claimById(oldRetryableId, now, now.plusMinutes(2), 5).get()
        outboxRepository.markFailed(oldRetryableId, cOldRetry.lockedUntil(), 2, cutoff.minusDays(1), "Retry later", false)

        // Backdate created_at on oldRetryableId to make sure only terminal FAILED rows are pruned
        try (var conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement("UPDATE notification_outbox SET created_at = ? WHERE id = ?")) {
            stmt.setObject(1, cutoff.minusDays(5))
            stmt.setObject(2, oldRetryableId)
            stmt.executeUpdate()
        }

        when: "running retention cleanup"
        int deleted = outboxRepository.deleteExpiredCompleted(cutoff, 5)

        then: "oldSentId, oldTerminalId, and oldSkippedId are deleted while recentSentId and oldRetryableId remain"
        verifyAll {
            deleted >= 3
            outboxRepository.findById(oldSentId).isEmpty()
            outboxRepository.findById(oldTerminalId).isEmpty()
            outboxRepository.findById(oldSkippedId).isEmpty()
            outboxRepository.findById(recentSentId).isPresent()
            outboxRepository.findById(oldRetryableId).isPresent()
        }
    }
}
