package lol.pbu.kaiju.notification;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.jdbc.runtime.JdbcOperations;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Singleton
public class NotificationOutboxRepository {

    private static final Logger LOG = LoggerFactory.getLogger(NotificationOutboxRepository.class);

    private static final String INSERT_IF_ABSENT_SQL = """
            INSERT INTO notification_outbox (
                event_type,
                signup_id,
                shift_id,
                dedupe_key,
                recipient_email,
                subject,
                body_text,
                body_html,
                next_retry_at
            )
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING
            RETURNING id
            """;

    private static final String CLAIM_BY_ID_SQL = """
            WITH candidate AS (
                SELECT id
                FROM notification_outbox
                WHERE id = ?
                  AND body_text IS NOT NULL
                  AND (
                      (status IN ('PENDING', 'FAILED') AND next_retry_at <= ? AND attempt_count < ?)
                      OR (status = 'PROCESSING' AND locked_until < ? AND attempt_count + 1 < ?)
                  )
                FOR UPDATE SKIP LOCKED
            )
            UPDATE notification_outbox o
            SET status = 'PROCESSING',
                locked_until = ?,
                attempt_count = CASE
                    WHEN o.status = 'PROCESSING' THEN o.attempt_count + 1
                    ELSE o.attempt_count
                END
            FROM candidate
            WHERE o.id = candidate.id
            RETURNING o.id, o.event_type, o.signup_id, o.shift_id, o.dedupe_key, o.recipient_email, o.subject,
                      o.body_text, o.body_html, o.status, o.attempt_count, o.next_retry_at,
                      o.locked_until, o.last_error, o.created_at, o.sent_at
            """;

    private static final String CLAIM_DUE_BATCH_SQL = """
            WITH candidates AS (
                SELECT id
                FROM notification_outbox
                WHERE body_text IS NOT NULL
                  AND (
                      (status IN ('PENDING', 'FAILED') AND next_retry_at <= ? AND attempt_count < ?)
                      OR (status = 'PROCESSING' AND locked_until < ? AND attempt_count + 1 < ?)
                  )
                ORDER BY next_retry_at ASC, created_at ASC, id ASC
                LIMIT ?
                FOR UPDATE SKIP LOCKED
            )
            UPDATE notification_outbox o
            SET status = 'PROCESSING',
                locked_until = ?,
                attempt_count = CASE
                    WHEN o.status = 'PROCESSING' THEN o.attempt_count + 1
                    ELSE o.attempt_count
                END
            FROM candidates
            WHERE o.id = candidates.id
            RETURNING o.id, o.event_type, o.signup_id, o.shift_id, o.dedupe_key, o.recipient_email, o.subject,
                      o.body_text, o.body_html, o.status, o.attempt_count, o.next_retry_at,
                      o.locked_until, o.last_error, o.created_at, o.sent_at
            """;

    private static final String FAIL_EXPIRED_TERMINAL_LEASES_SQL = """
            UPDATE notification_outbox
            SET status = 'FAILED',
                attempt_count = attempt_count + 1,
                next_retry_at = ?,
                locked_until = NULL,
                last_error = 'Processing lease expired at max attempts.',
                body_text = NULL,
                body_html = NULL
            WHERE status = 'PROCESSING'
              AND locked_until < ?
              AND attempt_count + 1 >= ?
            """;

    private static final String MARK_SENT_SQL = """
            UPDATE notification_outbox
            SET status = 'SENT',
                sent_at = ?,
                locked_until = NULL,
                body_text = NULL,
                body_html = NULL,
                last_error = NULL
            WHERE id = ?
              AND status = 'PROCESSING'
              AND locked_until = ?
            """;

    private static final String MARK_FAILED_RETRYABLE_SQL = """
            UPDATE notification_outbox
            SET status = 'FAILED',
                attempt_count = ?,
                next_retry_at = ?,
                locked_until = NULL,
                last_error = ?
            WHERE id = ?
              AND status = 'PROCESSING'
              AND locked_until = ?
            """;

    private static final String MARK_FAILED_TERMINAL_SQL = """
            UPDATE notification_outbox
            SET status = 'FAILED',
                attempt_count = ?,
                next_retry_at = ?,
                locked_until = NULL,
                last_error = ?,
                body_text = NULL,
                body_html = NULL
            WHERE id = ?
              AND status = 'PROCESSING'
              AND locked_until = ?
            """;

    private static final String DELETE_EXPIRED_COMPLETED_SQL = """
            DELETE FROM notification_outbox
            WHERE (status = 'SENT' AND COALESCE(sent_at, created_at) < ?)
               OR (status = 'FAILED' AND (attempt_count >= ? OR body_text IS NULL) AND next_retry_at < ?)
            """;

    private static final String DELETE_EXPIRED_RECOVERY_TOKENS_SQL = """
            DELETE FROM shift_signup_recovery_tokens
            WHERE expires_at <= ?
            """;

    private static final String FIND_BY_ID_SQL = """
            SELECT id, event_type, signup_id, shift_id, dedupe_key, recipient_email, subject,
                   body_text, body_html, status, attempt_count, next_retry_at,
                   locked_until, last_error, created_at, sent_at
            FROM notification_outbox
            WHERE id = ?
            """;

    private static final String FIND_BY_SIGNUP_ID_SQL = """
            SELECT id, event_type, signup_id, shift_id, dedupe_key, recipient_email, subject,
                   body_text, body_html, status, attempt_count, next_retry_at,
                   locked_until, last_error, created_at, sent_at
            FROM notification_outbox
            WHERE signup_id = ?
            ORDER BY created_at ASC, id ASC
            """;

    private static final String ACQUIRE_EMAIL_RESEND_LOCK_SQL =
            "SELECT pg_advisory_xact_lock(hashtextextended('resend:' || LOWER(?), 0))";

    private static final String EXISTS_RECENT_RESEND_FOR_SHIFT_AND_EMAIL_SQL = """
            SELECT EXISTS (
                SELECT 1
                FROM notification_outbox o
                WHERE o.event_type = 'MANAGEMENT_LINK_RESEND'
                  AND o.shift_id = ?
                  AND LOWER(o.recipient_email) = LOWER(?)
                  AND o.created_at >= ?
            )
            """;

    private static final String COUNT_RECENT_RESENDS_FOR_EMAIL_SQL = """
            SELECT COUNT(*)
            FROM notification_outbox
            WHERE event_type = 'MANAGEMENT_LINK_RESEND'
              AND LOWER(recipient_email) = LOWER(?)
              AND created_at >= ?
            """;

    private static final String IS_RESEND_SHIFT_EMAIL_ELIGIBLE_SQL = """
            SELECT EXISTS (
                SELECT 1
                FROM shift_signups ss
                JOIN shifts s ON s.id = ss.shift_id
                JOIN projects p ON p.id = s.project_id
                JOIN organizations o ON o.id = p.organization_id
                LEFT JOIN shift_slots sl ON sl.id = ss.slot_id
                WHERE ss.shift_id = ?
                  AND LOWER(ss.guest_email) = LOWER(?)
                  AND ss.user_id IS NULL
                  AND ss.status = 'REGISTERED'
                  AND p.status = 'ACTIVE'
                  AND p.deleted_at IS NULL
                  AND o.is_public = TRUE
                  AND o.verification_status = 'VERIFIED'
                  AND (o.verification_expires_at IS NULL OR o.verification_expires_at > ?)
                  AND s.end_time > ?
                  AND (ss.slot_id IS NULL OR (sl.end_time IS NOT NULL AND sl.end_time > ?))
            )
            """;

    private static final String IS_BOOKING_CANCELLATION_ELIGIBLE_SQL = """
            SELECT EXISTS (
                SELECT 1
                FROM shift_signups ss
                LEFT JOIN users u ON u.id = ss.user_id
                WHERE ss.id = ?
                  AND (ss.user_id IS NULL OR u.deleted_at IS NULL)
            )
            """;

    private final JdbcOperations jdbcOperations;

    public NotificationOutboxRepository(JdbcOperations jdbcOperations) {
        this.jdbcOperations = jdbcOperations;
    }

    public Optional<UUID> insertIfAbsent(NewNotificationOutbox entry) {
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(INSERT_IF_ABSENT_SQL)) {
                stmt.setString(1, entry.eventType().name());
                setUuidOrNull(stmt, 2, entry.signupId());
                setUuidOrNull(stmt, 3, entry.shiftId());
                setStringOrNull(stmt, 4, entry.dedupeKey());
                stmt.setString(5, entry.message().recipientEmail());
                stmt.setString(6, entry.message().subject());
                setStringOrNull(stmt, 7, entry.message().bodyText());
                setStringOrNull(stmt, 8, entry.message().bodyHtml());
                stmt.setObject(9, toUtc(entry.nextRetryAt()));
                try (ResultSet rs = stmt.executeQuery()) {
                    if (rs.next()) {
                        return Optional.ofNullable(rs.getObject("id", UUID.class));
                    }
                    return Optional.empty();
                }
            }
        });
    }

    public Optional<NotificationOutbox> claimById(
            UUID id,
            OffsetDateTime now,
            OffsetDateTime lockedUntil,
            int maxAttempts
    ) {
        OffsetDateTime utcNow = toUtc(now);
        OffsetDateTime utcLockedUntil = toUtc(lockedUntil);
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(CLAIM_BY_ID_SQL)) {
                stmt.setObject(1, id);
                stmt.setObject(2, utcNow);
                stmt.setInt(3, maxAttempts);
                stmt.setObject(4, utcNow);
                stmt.setInt(5, maxAttempts);
                stmt.setObject(6, utcLockedUntil);
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    public List<NotificationOutbox> claimDueBatch(
            OffsetDateTime now,
            OffsetDateTime lockedUntil,
            int maxAttempts,
            int limit
    ) {
        if (limit <= 0) {
            return List.of();
        }
        OffsetDateTime utcNow = toUtc(now);
        OffsetDateTime utcLockedUntil = toUtc(lockedUntil);
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(CLAIM_DUE_BATCH_SQL)) {
                stmt.setObject(1, utcNow);
                stmt.setInt(2, maxAttempts);
                stmt.setObject(3, utcNow);
                stmt.setInt(4, maxAttempts);
                stmt.setInt(5, limit);
                stmt.setObject(6, utcLockedUntil);
                try (ResultSet rs = stmt.executeQuery()) {
                    List<NotificationOutbox> rows = new ArrayList<>();
                    while (rs.next()) {
                        rows.add(mapRow(rs));
                    }
                    return rows;
                }
            }
        });
    }

    public int failExpiredTerminalLeases(OffsetDateTime now, int maxAttempts) {
        OffsetDateTime utcNow = toUtc(now);
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(FAIL_EXPIRED_TERMINAL_LEASES_SQL)) {
                stmt.setObject(1, utcNow);
                stmt.setObject(2, utcNow);
                stmt.setInt(3, maxAttempts);
                return stmt.executeUpdate();
            }
        });
    }

    public int markSent(UUID id, @Nullable OffsetDateTime expectedLockedUntil, OffsetDateTime sentAt) {
        if (expectedLockedUntil == null) {
            LOG.warn("Skipped markSent for outbox item {} because expectedLockedUntil was null.", id);
            return 0;
        }
        OffsetDateTime utcExpectedLock = toUtc(expectedLockedUntil);
        int updated = jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(MARK_SENT_SQL)) {
                stmt.setObject(1, toUtc(sentAt));
                stmt.setObject(2, id);
                stmt.setObject(3, utcExpectedLock);
                return stmt.executeUpdate();
            }
        });
        if (updated == 0) {
            LOG.warn("Lease fence rejected markSent for outbox item {} (expected locked_until {}).", id, utcExpectedLock);
        }
        return updated;
    }

    public int markFailed(
            UUID id,
            @Nullable OffsetDateTime expectedLockedUntil,
            int attemptCount,
            OffsetDateTime nextRetryAt,
            @Nullable String lastError,
            boolean terminal
    ) {
        if (expectedLockedUntil == null) {
            LOG.warn("Skipped markFailed for outbox item {} because expectedLockedUntil was null.", id);
            return 0;
        }
        OffsetDateTime utcExpectedLock = toUtc(expectedLockedUntil);
        String sql = terminal ? MARK_FAILED_TERMINAL_SQL : MARK_FAILED_RETRYABLE_SQL;
        int updated = jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(sql)) {
                stmt.setInt(1, attemptCount);
                stmt.setObject(2, toUtc(nextRetryAt));
                setStringOrNull(stmt, 3, lastError);
                stmt.setObject(4, id);
                stmt.setObject(5, utcExpectedLock);
                return stmt.executeUpdate();
            }
        });
        if (updated == 0) {
            LOG.warn("Lease fence rejected markFailed for outbox item {} (expected locked_until {}).", id, utcExpectedLock);
        }
        return updated;
    }

    public int deleteExpiredCompleted(OffsetDateTime cutoff, int maxAttempts) {
        OffsetDateTime utcCutoff = toUtc(cutoff);
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(DELETE_EXPIRED_COMPLETED_SQL)) {
                stmt.setObject(1, utcCutoff);
                stmt.setInt(2, maxAttempts);
                stmt.setObject(3, utcCutoff);
                return stmt.executeUpdate();
            }
        });
    }

    public int deleteExpiredRecoveryTokens(OffsetDateTime now) {
        OffsetDateTime utcNow = toUtc(now);
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(DELETE_EXPIRED_RECOVERY_TOKENS_SQL)) {
                stmt.setObject(1, utcNow);
                return stmt.executeUpdate();
            }
        });
    }

    public Optional<NotificationOutbox> findById(UUID id) {
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(FIND_BY_ID_SQL)) {
                stmt.setObject(1, id);
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    public List<NotificationOutbox> findBySignupId(UUID signupId) {
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(FIND_BY_SIGNUP_ID_SQL)) {
                stmt.setObject(1, signupId);
                try (ResultSet rs = stmt.executeQuery()) {
                    List<NotificationOutbox> rows = new ArrayList<>();
                    while (rs.next()) {
                        rows.add(mapRow(rs));
                    }
                    return rows;
                }
            }
        });
    }

    public void acquireEmailResendLock(String normalizedEmail) {
        jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(ACQUIRE_EMAIL_RESEND_LOCK_SQL)) {
                stmt.setString(1, normalizedEmail);
                try (ResultSet rs = stmt.executeQuery()) {
                    rs.next();
                    return null;
                }
            }
        });
    }

    public boolean existsRecentResendForShiftAndEmail(
            UUID shiftId,
            String normalizedEmail,
            OffsetDateTime since
    ) {
        OffsetDateTime utcSince = toUtc(since);
        return Boolean.TRUE.equals(jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(EXISTS_RECENT_RESEND_FOR_SHIFT_AND_EMAIL_SQL)) {
                stmt.setObject(1, shiftId);
                stmt.setString(2, normalizedEmail);
                stmt.setObject(3, utcSince);
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() && rs.getBoolean(1);
                }
            }
        }));
    }

    public int countRecentResendsForEmail(String normalizedEmail, OffsetDateTime since) {
        OffsetDateTime utcSince = toUtc(since);
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(COUNT_RECENT_RESENDS_FOR_EMAIL_SQL)) {
                stmt.setString(1, normalizedEmail);
                stmt.setObject(2, utcSince);
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            }
        });
    }

    public boolean isResendShiftEmailEligible(
            @Nullable UUID shiftId,
            @Nullable String recipientEmail,
            OffsetDateTime now
    ) {
        if (shiftId == null || recipientEmail == null || recipientEmail.isBlank()) {
            return false;
        }
        OffsetDateTime utcNow = toUtc(now);
        return Boolean.TRUE.equals(jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(IS_RESEND_SHIFT_EMAIL_ELIGIBLE_SQL)) {
                stmt.setObject(1, shiftId);
                stmt.setString(2, recipientEmail);
                stmt.setObject(3, utcNow);
                stmt.setObject(4, utcNow);
                stmt.setObject(5, utcNow);
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() && rs.getBoolean(1);
                }
            }
        }));
    }

    public boolean isBookingCancellationEligible(@Nullable UUID signupId) {
        if (signupId == null) {
            return false;
        }
        return Boolean.TRUE.equals(jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(IS_BOOKING_CANCELLATION_ELIGIBLE_SQL)) {
                stmt.setObject(1, signupId);
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() && rs.getBoolean(1);
                }
            }
        }));
    }

    private static NotificationOutbox mapRow(ResultSet rs) throws SQLException {
        return new NotificationOutbox(
                rs.getObject("id", UUID.class),
                NotificationEventType.valueOf(rs.getString("event_type")),
                rs.getObject("signup_id", UUID.class),
                rs.getObject("shift_id", UUID.class),
                rs.getString("dedupe_key"),
                rs.getString("recipient_email"),
                rs.getString("subject"),
                rs.getString("body_text"),
                rs.getString("body_html"),
                NotificationStatus.valueOf(rs.getString("status")),
                rs.getInt("attempt_count"),
                toUtc(rs.getObject("next_retry_at", OffsetDateTime.class)),
                toUtc(rs.getObject("locked_until", OffsetDateTime.class)),
                rs.getString("last_error"),
                toUtc(rs.getObject("created_at", OffsetDateTime.class)),
                toUtc(rs.getObject("sent_at", OffsetDateTime.class))
        );
    }

    @Nullable
    private static OffsetDateTime toUtc(@Nullable OffsetDateTime value) {
        return value != null ? value.withOffsetSameInstant(ZoneOffset.UTC) : null;
    }

    private static void setUuidOrNull(PreparedStatement stmt, int idx, @Nullable UUID value) throws SQLException {
        if (value != null) {
            stmt.setObject(idx, value);
        } else {
            stmt.setNull(idx, Types.OTHER);
        }
    }

    private static void setStringOrNull(PreparedStatement stmt, int idx, @Nullable String value) throws SQLException {
        if (value != null) {
            stmt.setString(idx, value);
        } else {
            stmt.setNull(idx, Types.VARCHAR);
        }
    }
}
