package lol.pbu.kaiju.notification;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.jdbc.runtime.JdbcOperations;
import jakarta.inject.Singleton;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Singleton
public class ShiftReminderRepository {

    private static final String AND_PREFIX = "  AND ";

    private static final String SELECT_PREFIX_SQL = """
            SELECT ss.id AS signup_id,
                   BTRIM(COALESCE(u.email, ss.guest_email)) AS recipient_email,
                   CASE WHEN ss.user_id IS NULL THEN ss.guest_name ELSE NULL END AS guest_name,
                   ss.group_size,
                   p.title AS project_title,
                   p.preparation_notes,
                   o.name AS organization_name,
                   o.website_url AS organization_website_url,
            """;

    private static final String SELECT_SUFFIX_SQL = """
                   (s.is_virtual OR l.id IS NULL) AS virtual_shift,
                   l.name AS location_name,
                   l.address_line,
                   l.city,
                   l.state_province,
                   l.postal_code,
                   l.country_code,
                   CASE WHEN s.is_virtual THEN COALESCE(s.timezone, 'UTC') ELSE l.timezone END AS timezone,
                   l.accessibility_notes
            """;

    private static final String COMMON_TAIL_JOINS_SQL = """
            JOIN projects p ON p.id = s.project_id
            JOIN organizations o ON o.id = p.organization_id
            LEFT JOIN users u ON u.id = ss.user_id
            LEFT JOIN locations l ON l.id = s.location_id
            """;

    private static final String COMMON_ELIGIBILITY_FILTERS_SQL = """
              AND ss.status = 'REGISTERED'
              AND p.status = 'ACTIVE'
              AND p.deleted_at IS NULL
              AND o.is_public = TRUE
              AND o.verification_status = 'VERIFIED'
              AND (o.verification_expires_at IS NULL OR o.verification_expires_at > ?)
              AND (ss.user_id IS NULL OR u.deleted_at IS NULL)
              AND COALESCE(u.email, ss.guest_email) ~ E'[^[:space:]\\\\x00-\\\\x1F\\\\x7F]'
            """;

    private static final String FIND_DUE_REMINDERS_FIRST_PAGE_SQL = buildDueRemindersSql(false);
    private static final String FIND_DUE_REMINDERS_NEXT_PAGE_SQL = buildDueRemindersSql(true);

    private static final String FIND_ELIGIBLE_REMINDER_SQL = SELECT_PREFIX_SQL + """
                   sl.title AS slot_title,
                   COALESCE(sl.start_time, s.start_time) AS start_time,
                   COALESCE(sl.end_time, s.end_time) AS end_time,
            """ + SELECT_SUFFIX_SQL + """
            FROM shift_signups ss
            JOIN shifts s ON s.id = ss.shift_id
            LEFT JOIN shift_slots sl ON sl.id = ss.slot_id
            """ + COMMON_TAIL_JOINS_SQL + """
            WHERE ss.id = ?
            """ + COMMON_ELIGIBILITY_FILTERS_SQL + """
              AND COALESCE(sl.start_time, s.start_time) > ?
              AND COALESCE(sl.start_time, s.start_time) <= ?
            """;

    private final JdbcOperations jdbcOperations;

    public ShiftReminderRepository(JdbcOperations jdbcOperations) {
        this.jdbcOperations = jdbcOperations;
    }

    public List<UpcomingShiftReminder> findDueReminders(OffsetDateTime now, OffsetDateTime windowEnd, int limit) {
        return findDueReminders(now, windowEnd, Duration.ZERO, null, null, limit);
    }

    public List<UpcomingShiftReminder> findDueReminders(
            OffsetDateTime now,
            OffsetDateTime windowEnd,
            Duration minBookingLeadTime,
            int limit
    ) {
        return findDueReminders(now, windowEnd, minBookingLeadTime, null, null, limit);
    }

    public List<UpcomingShiftReminder> findDueReminders(
            OffsetDateTime now,
            OffsetDateTime windowEnd,
            @Nullable OffsetDateTime afterStartTime,
            @Nullable UUID afterSignupId,
            int limit
    ) {
        return findDueReminders(now, windowEnd, Duration.ZERO, afterStartTime, afterSignupId, limit);
    }

    public List<UpcomingShiftReminder> findDueReminders(
            OffsetDateTime now,
            OffsetDateTime windowEnd,
            Duration minBookingLeadTime,
            @Nullable OffsetDateTime afterStartTime,
            @Nullable UUID afterSignupId,
            int limit
    ) {
        Objects.requireNonNull(now, "Current timestamp is required.");
        Objects.requireNonNull(windowEnd, "Reminder window end is required.");
        Objects.requireNonNull(minBookingLeadTime, "Minimum booking lead time is required.");
        if (minBookingLeadTime.isNegative()) {
            throw new IllegalArgumentException("minBookingLeadTime must not be negative.");
        }
        if ((afterStartTime == null) != (afterSignupId == null)) {
            throw new IllegalArgumentException("afterStartTime and afterSignupId must both be provided or both be null.");
        }
        if (limit <= 0 || !windowEnd.isAfter(now)) {
            return List.of();
        }
        OffsetDateTime utcNow = toUtc(now);
        OffsetDateTime utcWindowEnd = toUtc(windowEnd);
        OffsetDateTime utcAfterStartTime = toUtc(afterStartTime);
        double minLeadSeconds = minBookingLeadTime.toMillis() / 1000.0d;
        boolean hasCursor = utcAfterStartTime != null;
        String sql = hasCursor ? FIND_DUE_REMINDERS_NEXT_PAGE_SQL : FIND_DUE_REMINDERS_FIRST_PAGE_SQL;

        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(sql)) {
                int idx = 1;
                idx = bindDueBranchParams(stmt, idx, utcNow, utcWindowEnd, minLeadSeconds, utcAfterStartTime);
                idx = bindDueBranchParams(stmt, idx, utcNow, utcWindowEnd, minLeadSeconds, utcAfterStartTime);
                if (hasCursor) {
                    stmt.setObject(idx++, utcAfterStartTime);
                    stmt.setObject(idx++, utcAfterStartTime);
                    stmt.setObject(idx++, afterSignupId);
                }
                stmt.setInt(idx, limit);
                try (ResultSet rs = stmt.executeQuery()) {
                    List<UpcomingShiftReminder> rows = new ArrayList<>();
                    while (rs.next()) {
                        rows.add(mapRow(rs));
                    }
                    return rows;
                }
            }
        });
    }

    public Optional<UpcomingShiftReminder> findEligibleReminder(
            @Nullable UUID signupId,
            OffsetDateTime now,
            OffsetDateTime windowEnd
    ) {
        if (signupId == null) {
            return Optional.empty();
        }
        Objects.requireNonNull(now, "Current timestamp is required.");
        Objects.requireNonNull(windowEnd, "Reminder window end is required.");
        if (!windowEnd.isAfter(now)) {
            return Optional.empty();
        }
        OffsetDateTime utcNow = toUtc(now);
        OffsetDateTime utcWindowEnd = toUtc(windowEnd);
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(FIND_ELIGIBLE_REMINDER_SQL)) {
                stmt.setObject(1, signupId);
                stmt.setObject(2, utcNow);
                stmt.setObject(3, utcNow);
                stmt.setObject(4, utcWindowEnd);
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    private static int bindDueBranchParams(
            PreparedStatement stmt,
            int startIdx,
            OffsetDateTime utcNow,
            OffsetDateTime utcWindowEnd,
            double minLeadSeconds,
            @Nullable OffsetDateTime utcAfterStartTime
    ) throws SQLException {
        int idx = startIdx;
        stmt.setObject(idx++, utcNow);
        stmt.setObject(idx++, utcNow);
        stmt.setObject(idx++, utcWindowEnd);
        stmt.setDouble(idx++, minLeadSeconds);
        stmt.setDouble(idx++, minLeadSeconds);
        if (utcAfterStartTime != null) {
            stmt.setObject(idx++, utcAfterStartTime);
        }
        return idx;
    }

    private static String buildDueRemindersSql(boolean withCursor) {
        String outerWhere = withCursor
                ? "WHERE (due.start_time > ? OR (due.start_time = ? AND due.signup_id > ?))\n"
                : "";
        return """
                SELECT *
                FROM (
                """
                + buildDueBranchSql(false, withCursor)
                + "UNION ALL\n"
                + buildDueBranchSql(true, withCursor)
                + """
                ) AS due
                """
                + outerWhere
                + """
                ORDER BY due.start_time ASC, due.signup_id ASC
                LIMIT ?
                """;
    }

    private static String buildDueBranchSql(boolean slotBranch, boolean withCursor) {
        String timeColumn = slotBranch ? "sl.start_time" : "s.start_time";
        String slotColumns = slotBranch
                ? "       sl.title AS slot_title,\n       sl.start_time AS start_time,\n       sl.end_time AS end_time,\n"
                : "       NULL::varchar AS slot_title,\n       s.start_time AS start_time,\n       s.end_time AS end_time,\n";
        String fromAndPrimaryJoin = slotBranch
                ? "FROM shift_signups ss\nJOIN shift_slots sl ON sl.id = ss.slot_id\nJOIN shifts s ON s.id = ss.shift_id\n"
                : "FROM shift_signups ss\nJOIN shifts s ON s.id = ss.shift_id\n";
        String slotPredicate = slotBranch ? "WHERE ss.slot_id IS NOT NULL\n" : "WHERE ss.slot_id IS NULL\n";
        String cursorFloorPredicate = withCursor ? AND_PREFIX + timeColumn + " >= ?\n" : "";
        String notAlreadyQueuedPredicate = """
                  AND NOT EXISTS (
                      SELECT 1
                      FROM notification_outbox no
                      WHERE no.dedupe_key = 'SHIFT_REMINDER:' || ss.id::text || ':' || FLOOR(EXTRACT(EPOCH FROM %s))::bigint::text
                  )
                """.formatted(timeColumn);

        return SELECT_PREFIX_SQL
                + slotColumns
                + SELECT_SUFFIX_SQL
                + fromAndPrimaryJoin
                + COMMON_TAIL_JOINS_SQL
                + slotPredicate
                + COMMON_ELIGIBILITY_FILTERS_SQL
                + AND_PREFIX + timeColumn + " > ?\n"
                + AND_PREFIX + timeColumn + " <= ?\n"
                + AND_PREFIX + "(? <= 0 OR " + timeColumn + " - ss.created_at >= make_interval(secs => ?))\n"
                + cursorFloorPredicate
                + notAlreadyQueuedPredicate;
    }

    private static UpcomingShiftReminder mapRow(ResultSet rs) throws SQLException {
        return new UpcomingShiftReminder(
                rs.getObject("signup_id", UUID.class),
                rs.getString("recipient_email"),
                rs.getString("guest_name"),
                rs.getInt("group_size"),
                rs.getString("project_title"),
                rs.getString("preparation_notes"),
                rs.getString("organization_name"),
                rs.getString("organization_website_url"),
                rs.getString("slot_title"),
                toUtc(rs.getObject("start_time", OffsetDateTime.class)),
                toUtc(rs.getObject("end_time", OffsetDateTime.class)),
                rs.getBoolean("virtual_shift"),
                rs.getString("location_name"),
                rs.getString("address_line"),
                rs.getString("city"),
                rs.getString("state_province"),
                rs.getString("postal_code"),
                rs.getString("country_code"),
                rs.getString("timezone"),
                rs.getString("accessibility_notes")
        );
    }

    @Nullable
    private static OffsetDateTime toUtc(@Nullable OffsetDateTime value) {
        return value != null ? value.withOffsetSameInstant(ZoneOffset.UTC) : null;
    }
}
