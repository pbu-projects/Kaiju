package lol.pbu.kaiju.moderation;

import io.micronaut.data.jdbc.runtime.JdbcOperations;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.notification.EmailTemplateRenderer;
import org.jspecify.annotations.Nullable;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Singleton
class ModerationRepository {

    private static final String ACTIVE_SPECIALIST_EXISTS_SQL = """
            EXISTS (
                SELECT 1 FROM region_users ru
                JOIN users u ON u.id = ru.user_id
                WHERE ru.region_id = %s
                  AND ru.role IN ('REGION_AGENT', 'REGION_DIRECTOR')
                  AND u.deleted_at IS NULL
                  AND u.role IN ('REGION_AGENT', 'REGION_DIRECTOR', 'GLOBAL_ADMIN')
            )""";

    private static final String ACTIVE_DIRECTOR_EXISTS_SQL = """
            EXISTS (
                SELECT 1 FROM region_users ru
                JOIN users u ON u.id = ru.user_id
                WHERE ru.region_id = %s
                  AND ru.role = 'REGION_DIRECTOR'
                  AND u.deleted_at IS NULL
                  AND u.role IN ('REGION_DIRECTOR', 'GLOBAL_ADMIN')
            )""";

    static final String FIND_AUTO_REGION_FOR_LOCATIONS_SQL = """
            WITH input_geom AS (SELECT ST_GeomFromWKB(?, 4326) AS mp)
            SELECT r.id
            FROM administrative_regions r
            CROSS JOIN input_geom ig
            WHERE NOT ST_IsEmpty(ig.mp)
              AND ST_Covers(r.geom, ST_GeometryN(ig.mp, 1)::geography)
              AND NOT EXISTS (
                  SELECT 1 FROM ST_Dump(ig.mp) d
                  WHERE NOT ST_Covers(r.geom, d.geom::geography)
              )
            ORDER BY
                CASE WHEN %s THEN 0 ELSE 1 END ASC,
                r.level DESC NULLS LAST,
                COALESCE(r.area_sq_m, ST_Area(r.geom)) ASC,
                r.id ASC
            LIMIT 1
            """.formatted(ACTIVE_SPECIALIST_EXISTS_SQL.formatted("r.id"));

    static final String FIND_AUTO_REGION_FOR_PHYSICAL_WITH_BOUNDARIES_SQL = """
            WITH input_points AS (SELECT ST_GeomFromWKB(?, 4326) AS mp),
                 input_boundaries AS (SELECT ST_GeomFromWKB(?, 4326) AS mp)
            SELECT r.id
            FROM administrative_regions r
            CROSS JOIN input_points ip
            CROSS JOIN input_boundaries ib
            WHERE NOT ST_IsEmpty(ip.mp)
              AND NOT ST_IsEmpty(ib.mp)
              AND ST_Covers(r.geom, ST_GeometryN(ip.mp, 1)::geography)
              AND NOT EXISTS (
                  SELECT 1 FROM ST_Dump(ip.mp) d
                  WHERE NOT ST_Covers(r.geom, d.geom::geography)
              )
              AND NOT EXISTS (
                  SELECT 1 FROM ST_Dump(ib.mp) b
                  WHERE NOT ST_Covers(r.geom::geometry, b.geom)
              )
            ORDER BY
                CASE WHEN %s THEN 0 ELSE 1 END ASC,
                r.level DESC NULLS LAST,
                COALESCE(r.area_sq_m, ST_Area(r.geom)) ASC,
                r.id ASC
            LIMIT 1
            """.formatted(ACTIVE_SPECIALIST_EXISTS_SQL.formatted("r.id"));

    static final String FIND_AUTO_DIRECTOR_REGION_FOR_VIRTUAL_BOUNDARIES_SQL = """
            WITH input_boundaries AS (SELECT ST_GeomFromWKB(?, 4326) AS mp)
            SELECT r.id
            FROM administrative_regions r
            CROSS JOIN input_boundaries ib
            WHERE NOT ST_IsEmpty(ib.mp)
              AND ST_Intersects(r.geom, ST_GeometryN(ib.mp, 1)::geography)
              AND %s
              AND NOT EXISTS (
                  SELECT 1 FROM ST_Dump(ib.mp) b
                  WHERE NOT ST_Covers(r.geom::geometry, b.geom)
              )
            ORDER BY
                r.level DESC NULLS LAST,
                COALESCE(r.area_sq_m, ST_Area(r.geom)) ASC,
                r.id ASC
            LIMIT 1
            """.formatted(ACTIVE_DIRECTOR_EXISTS_SQL.formatted("r.id"));

    private static final String FIND_AUTO_REGION_FOR_ORG_SQL = """
            SELECT r.id AS region_id,
                   %s AS has_active_director
            FROM organization_regions or_reg
            JOIN administrative_regions r ON r.id = or_reg.region_id
            WHERE or_reg.organization_id = ?
            ORDER BY
                CASE WHEN %s THEN 0 ELSE 1 END ASC,
                r.level DESC NULLS LAST,
                COALESCE(r.area_sq_m, ST_Area(r.geom)) ASC,
                r.id ASC
            LIMIT 1
            """.formatted(
                    ACTIVE_DIRECTOR_EXISTS_SQL.formatted("r.id"),
                    ACTIVE_DIRECTOR_EXISTS_SQL.formatted("r.id")
            );

    private static final String HAS_ACTIVE_DIRECTOR_SQL =
            "SELECT " + ACTIVE_DIRECTOR_EXISTS_SQL.formatted("?");

    private static final String HAS_ACTIVE_SPECIALIST_SQL =
            "SELECT " + ACTIVE_SPECIALIST_EXISTS_SQL.formatted("?");

    private static final String DUE_ESCALATION_FILTER = """
            WHERE deleted_at IS NULL
              AND status IN ('PENDING', 'PENDING_UPDATE')
              AND escalation_deadline_at IS NOT NULL
              AND escalation_deadline_at <= ?
              AND (moderation_tier IS NULL OR moderation_tier <> 'HQ')
            """;

    private static final String FIND_DUE_FIRST_PAGE_SQL = """
            SELECT id, escalation_deadline_at
            FROM projects
            """ + DUE_ESCALATION_FILTER + """
            ORDER BY escalation_deadline_at ASC, id ASC
            LIMIT ?
            """;

    private static final String FIND_DUE_NEXT_PAGE_SQL = """
            SELECT id, escalation_deadline_at
            FROM projects
            """ + DUE_ESCALATION_FILTER + """
              AND (escalation_deadline_at > ? OR (escalation_deadline_at = ? AND id > ?))
            ORDER BY escalation_deadline_at ASC, id ASC
            LIMIT ?
            """;

    private static final String LOCK_DUE_PROJECT_SQL = """
            SELECT id, managing_region_id, moderation_tier, escalation_deadline_at
            FROM projects
            WHERE id = ?
              AND deleted_at IS NULL
              AND status IN ('PENDING', 'PENDING_UPDATE')
              AND escalation_deadline_at IS NOT NULL
              AND escalation_deadline_at <= ?
              AND (moderation_tier IS NULL OR moderation_tier <> 'HQ')
            FOR UPDATE SKIP LOCKED
            """;

    private static final String APPLY_ESCALATION_UPDATE_SQL = """
            UPDATE projects
            SET managing_region_id = ?,
                moderation_tier = ?,
                escalation_deadline_at = ?,
                escalated_at = ?
            WHERE id = ?
              AND deleted_at IS NULL
              AND status IN ('PENDING', 'PENDING_UPDATE')
            """;

    private static final String CANCEL_UPCOMING_SIGNUPS_FOR_PROJECT_SQL = """
            WITH targets AS MATERIALIZED (
                SELECT ss.id
                FROM shift_signups ss
                JOIN shifts s ON s.id = ss.shift_id
                LEFT JOIN shift_slots sl ON sl.id = ss.slot_id
                WHERE s.project_id = ?
                  AND ss.status = 'REGISTERED'
                  AND s.end_time > ?
                  AND (sl.id IS NULL OR sl.end_time > ?)
                ORDER BY ss.shift_id, ss.id
                FOR UPDATE OF ss
            ),
            cancelled AS (
                UPDATE shift_signups ss
                SET status = 'CANCELLED',
                    cancelled_at = ?
                FROM targets t
                WHERE ss.id = t.id
                RETURNING ss.user_id, ss.guest_email
            )
            SELECT DISTINCT BTRIM(COALESCE(u.email, c.guest_email)) AS email
            FROM cancelled c
            LEFT JOIN users u ON u.id = c.user_id
            WHERE (c.user_id IS NULL OR u.deleted_at IS NULL)
              AND COALESCE(u.email, c.guest_email) IS NOT NULL
              AND BTRIM(COALESCE(u.email, c.guest_email)) <> ''
              AND BTRIM(COALESCE(u.email, c.guest_email)) !~ E'[[:space:]\\\\x00-\\\\x1F\\\\x7F]'
            ORDER BY email ASC
            """;

    private static final String ARE_ALL_BOUNDARIES_IN_REGION_SQL = """
            SELECT NOT ST_IsEmpty(ST_GeomFromWKB(?, 4326))
               AND NOT EXISTS (
                SELECT 1 FROM ST_Dump(ST_GeomFromWKB(?, 4326)) d
                WHERE NOT EXISTS (
                    SELECT 1 FROM administrative_regions r
                    WHERE r.id = ?
                      AND ST_Intersects(r.geom, d.geom::geography)
                      AND ST_Covers(r.geom::geometry, d.geom)
                )
            )
            """;

    private final JdbcOperations jdbcOperations;

    ModerationRepository(JdbcOperations jdbcOperations) {
        this.jdbcOperations = jdbcOperations;
    }

    Optional<UUID> findAutoAssignedRegionForPhysicalProject(
            byte @Nullable [] multiPointWkb,
            byte @Nullable [] multiPolygonWkb
    ) {
        if (multiPointWkb == null || multiPointWkb.length == 0) {
            return Optional.empty();
        }
        boolean hasBoundaries = multiPolygonWkb != null && multiPolygonWkb.length > 0;
        String sql = hasBoundaries
                ? FIND_AUTO_REGION_FOR_PHYSICAL_WITH_BOUNDARIES_SQL
                : FIND_AUTO_REGION_FOR_LOCATIONS_SQL;
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(sql)) {
                stmt.setBytes(1, multiPointWkb);
                if (hasBoundaries) {
                    stmt.setBytes(2, multiPolygonWkb);
                }
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() ? Optional.ofNullable(rs.getObject("id", UUID.class)) : Optional.empty();
                }
            }
        });
    }

    Optional<UUID> findAutoAssignedDirectorRegionForVirtualBoundaries(byte @Nullable [] multiPolygonWkb) {
        if (multiPolygonWkb == null || multiPolygonWkb.length == 0) {
            return Optional.empty();
        }
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(FIND_AUTO_DIRECTOR_REGION_FOR_VIRTUAL_BOUNDARIES_SQL)) {
                stmt.setBytes(1, multiPolygonWkb);
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() ? Optional.ofNullable(rs.getObject("id", UUID.class)) : Optional.empty();
                }
            }
        });
    }

    boolean areAllBoundariesCoveredByRegion(@Nullable UUID regionId, byte @Nullable [] multiPolygonWkb) {
        if (regionId == null || multiPolygonWkb == null || multiPolygonWkb.length == 0) {
            return false;
        }
        return Boolean.TRUE.equals(jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(ARE_ALL_BOUNDARIES_IN_REGION_SQL)) {
                stmt.setBytes(1, multiPolygonWkb);
                stmt.setBytes(2, multiPolygonWkb);
                stmt.setObject(3, regionId);
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() && rs.getBoolean(1);
                }
            }
        }));
    }

    Optional<OrgRegionCandidate> findAutoAssignedRegionForOrganization(@Nullable UUID organizationId) {
        if (organizationId == null) {
            return Optional.empty();
        }
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(FIND_AUTO_REGION_FOR_ORG_SQL)) {
                stmt.setObject(1, organizationId);
                try (ResultSet rs = stmt.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                    UUID regionId = rs.getObject("region_id", UUID.class);
                    boolean hasActiveDirector = rs.getBoolean("has_active_director");
                    return regionId != null
                            ? Optional.of(new OrgRegionCandidate(regionId, hasActiveDirector))
                            : Optional.empty();
                }
            }
        });
    }

    boolean hasActiveReviewer(UUID regionId, boolean directorOnly) {
        String sql = directorOnly ? HAS_ACTIVE_DIRECTOR_SQL : HAS_ACTIVE_SPECIALIST_SQL;
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(sql)) {
                stmt.setObject(1, regionId);
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() && rs.getBoolean(1);
                }
            }
        });
    }

    List<DueEscalationCandidate> findDueEscalationCandidates(
            OffsetDateTime now,
            @Nullable OffsetDateTime afterDeadline,
            @Nullable UUID afterProjectId,
            int limit
    ) {
        if (limit <= 0) {
            return List.of();
        }
        if ((afterDeadline == null) != (afterProjectId == null)) {
            throw new IllegalArgumentException("afterDeadline and afterProjectId must both be provided or both be null.");
        }
        OffsetDateTime utcNow = now.withOffsetSameInstant(ZoneOffset.UTC);
        boolean hasCursor = afterDeadline != null;
        String sql = hasCursor ? FIND_DUE_NEXT_PAGE_SQL : FIND_DUE_FIRST_PAGE_SQL;
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(sql)) {
                int idx = 1;
                stmt.setObject(idx++, utcNow);
                if (hasCursor) {
                    OffsetDateTime utcCursor = afterDeadline.withOffsetSameInstant(ZoneOffset.UTC);
                    stmt.setObject(idx++, utcCursor);
                    stmt.setObject(idx++, utcCursor);
                    stmt.setObject(idx++, afterProjectId);
                }
                stmt.setInt(idx, limit);
                try (ResultSet rs = stmt.executeQuery()) {
                    List<DueEscalationCandidate> rows = new ArrayList<>();
                    while (rs.next()) {
                        rows.add(new DueEscalationCandidate(
                                rs.getObject("id", UUID.class),
                                rs.getObject("escalation_deadline_at", OffsetDateTime.class)
                        ));
                    }
                    return rows;
                }
            }
        });
    }

    Optional<LockedEscalationProject> lockDueProjectForEscalation(UUID projectId, OffsetDateTime now) {
        OffsetDateTime utcNow = now.withOffsetSameInstant(ZoneOffset.UTC);
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(LOCK_DUE_PROJECT_SQL)) {
                stmt.setObject(1, projectId);
                stmt.setObject(2, utcNow);
                try (ResultSet rs = stmt.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                    return Optional.of(mapLockedProject(rs));
                }
            }
        });
    }

    int applyEscalationUpdate(
            UUID projectId,
            @Nullable UUID managingRegionId,
            ModerationTier tier,
            @Nullable OffsetDateTime nextDeadline,
            OffsetDateTime escalatedAt
    ) {
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(APPLY_ESCALATION_UPDATE_SQL)) {
                if (managingRegionId != null) {
                    stmt.setObject(1, managingRegionId);
                } else {
                    stmt.setNull(1, Types.OTHER);
                }
                stmt.setString(2, tier.name());
                if (nextDeadline != null) {
                    stmt.setObject(3, nextDeadline.withOffsetSameInstant(ZoneOffset.UTC));
                } else {
                    stmt.setNull(3, Types.TIMESTAMP_WITH_TIMEZONE);
                }
                stmt.setObject(4, escalatedAt.withOffsetSameInstant(ZoneOffset.UTC));
                stmt.setObject(5, projectId);
                return stmt.executeUpdate();
            }
        });
    }

    List<String> cancelUpcomingSignupsForProject(UUID projectId, OffsetDateTime nowUtc) {
        OffsetDateTime utcNow = nowUtc.withOffsetSameInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(CANCEL_UPCOMING_SIGNUPS_FOR_PROJECT_SQL)) {
                stmt.setObject(1, projectId);
                stmt.setObject(2, utcNow);
                stmt.setObject(3, utcNow);
                stmt.setObject(4, utcNow);
                try (ResultSet rs = stmt.executeQuery()) {
                    Map<String, String> uniqueByLower = new LinkedHashMap<>();
                    while (rs.next()) {
                        String raw = rs.getString("email");
                        String sanitized = EmailTemplateRenderer.sanitizeHeaderText(raw);
                        if (raw != null && sanitized != null && sanitized.equals(raw.trim())) {
                            uniqueByLower.putIfAbsent(sanitized.toLowerCase(Locale.ROOT), sanitized);
                        }
                    }
                    return List.copyOf(uniqueByLower.values());
                }
            }
        });
    }

    private static LockedEscalationProject mapLockedProject(ResultSet rs) throws SQLException {
        String tierName = rs.getString("moderation_tier");
        ModerationTier tier = tierName != null ? ModerationTier.valueOf(tierName) : null;
        return new LockedEscalationProject(
                rs.getObject("id", UUID.class),
                rs.getObject("managing_region_id", UUID.class),
                tier,
                rs.getObject("escalation_deadline_at", OffsetDateTime.class)
        );
    }

    record OrgRegionCandidate(UUID regionId, boolean hasActiveDirector) {
    }

    record DueEscalationCandidate(UUID projectId, OffsetDateTime escalationDeadlineAt) {
    }

    record LockedEscalationProject(
            UUID projectId,
            @Nullable UUID managingRegionId,
            @Nullable ModerationTier moderationTier,
            OffsetDateTime escalationDeadlineAt
    ) {
    }
}
