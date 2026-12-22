package lol.pbu.kaiju.notification;

import io.micronaut.data.jdbc.runtime.JdbcOperations;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Singleton
public class NotificationRecipientRepository {

    private static final String VALID_USER_EMAIL_PREDICATE =
            "u.deleted_at IS NULL AND u.email IS NOT NULL AND BTRIM(u.email) <> '' AND BTRIM(u.email) !~ E'[[:space:]\\\\x00-\\\\x1F\\\\x7F]'";

    private static final String FIND_ORGANIZER_AND_SPONSOR_EMAILS_SQL = """
            SELECT DISTINCT BTRIM(email) AS email
            FROM (
                SELECT u.email
                FROM organization_users ou
                JOIN users u ON u.id = ou.user_id
                WHERE ou.organization_id = ?
                  AND ou.role IN ('LEAD_ORG_ADMIN', 'ORG_ADMIN', 'ORG_MANAGER')
                  AND %s
                UNION
                SELECT u.email
                FROM project_users pu
                JOIN users u ON u.id = pu.user_id
                WHERE pu.project_id = ?
                  AND pu.role = 'PROJECT_SPONSOR'
                  AND %s
            ) AS recipients
            ORDER BY email ASC
            """.formatted(VALID_USER_EMAIL_PREDICATE, VALID_USER_EMAIL_PREDICATE);

    private static final String FIND_PROJECT_SPONSOR_EMAILS_SQL = """
            SELECT DISTINCT BTRIM(u.email) AS email
            FROM project_users pu
            JOIN users u ON u.id = pu.user_id
            WHERE pu.project_id = ?
              AND pu.role = 'PROJECT_SPONSOR'
              AND %s
            ORDER BY email ASC
            """.formatted(VALID_USER_EMAIL_PREDICATE);

    private static final String FIND_ORGANIZATION_ADMIN_EMAILS_SQL = """
            SELECT DISTINCT BTRIM(u.email) AS email
            FROM organization_users ou
            JOIN users u ON u.id = ou.user_id
            WHERE ou.organization_id = ?
              AND ou.role IN ('LEAD_ORG_ADMIN', 'ORG_ADMIN', 'ORG_MANAGER')
              AND %s
            ORDER BY email ASC
            """.formatted(VALID_USER_EMAIL_PREDICATE);

    private static final String FIND_PROJECT_VOLUNTEER_EMAILS_SQL = """
            SELECT DISTINCT BTRIM(COALESCE(u.email, ss.guest_email)) AS email
            FROM shift_signups ss
            JOIN shifts s ON s.id = ss.shift_id
            LEFT JOIN shift_slots sl ON sl.id = ss.slot_id
            LEFT JOIN users u ON u.id = ss.user_id
            WHERE s.project_id = ?
              AND ss.status = 'REGISTERED'
              AND COALESCE(sl.end_time, s.end_time) > NOW()
              AND (ss.user_id IS NULL OR u.deleted_at IS NULL)
              AND COALESCE(u.email, ss.guest_email) IS NOT NULL
              AND BTRIM(COALESCE(u.email, ss.guest_email)) <> ''
              AND BTRIM(COALESCE(u.email, ss.guest_email)) !~ E'[[:space:]\\\\x00-\\\\x1F\\\\x7F]'
            ORDER BY email ASC
            """;

    private static final String FIND_REGION_REVIEWER_EMAILS_SQL = """
            SELECT DISTINCT BTRIM(u.email) AS email
            FROM region_users ru
            JOIN users u ON u.id = ru.user_id
            WHERE ru.region_id = ?
              AND ru.role IN ('REGION_AGENT', 'REGION_DIRECTOR')
              AND u.role IN ('REGION_AGENT', 'REGION_DIRECTOR', 'GLOBAL_ADMIN')
              AND %s
            ORDER BY email ASC
            """.formatted(VALID_USER_EMAIL_PREDICATE);

    private static final String FIND_REGION_DIRECTOR_EMAILS_SQL = """
            SELECT DISTINCT BTRIM(u.email) AS email
            FROM region_users ru
            JOIN users u ON u.id = ru.user_id
            WHERE ru.region_id = ?
              AND ru.role = 'REGION_DIRECTOR'
              AND u.role IN ('REGION_DIRECTOR', 'GLOBAL_ADMIN')
              AND %s
            ORDER BY email ASC
            """.formatted(VALID_USER_EMAIL_PREDICATE);

    private static final String FIND_GLOBAL_ADMIN_EMAILS_SQL = """
            SELECT DISTINCT BTRIM(u.email) AS email
            FROM users u
            WHERE u.role = 'GLOBAL_ADMIN'
              AND %s
            ORDER BY email ASC
            """.formatted(VALID_USER_EMAIL_PREDICATE);

    private final JdbcOperations jdbcOperations;

    public NotificationRecipientRepository(JdbcOperations jdbcOperations) {
        this.jdbcOperations = jdbcOperations;
    }

    public List<String> findOrganizerAndSponsorEmails(@Nullable UUID projectId, @Nullable UUID organizationId) {
        if (projectId == null && organizationId == null) {
            return List.of();
        }
        if (projectId == null) {
            return findOrganizationAdminEmails(organizationId);
        }
        if (organizationId == null) {
            return queryEmails(FIND_PROJECT_SPONSOR_EMAILS_SQL, projectId);
        }
        return queryEmails(FIND_ORGANIZER_AND_SPONSOR_EMAILS_SQL, organizationId, projectId);
    }

    public List<String> findOrganizationAdminEmails(@Nullable UUID organizationId) {
        if (organizationId == null) {
            return List.of();
        }
        return queryEmails(FIND_ORGANIZATION_ADMIN_EMAILS_SQL, organizationId);
    }

    public List<String> findProjectVolunteerEmails(@Nullable UUID projectId) {
        if (projectId == null) {
            return List.of();
        }
        return queryEmails(FIND_PROJECT_VOLUNTEER_EMAILS_SQL, projectId);
    }

    public List<String> findRegionReviewerEmails(@Nullable UUID regionId) {
        if (regionId == null) {
            return List.of();
        }
        return queryEmails(FIND_REGION_REVIEWER_EMAILS_SQL, regionId);
    }

    public List<String> findRegionDirectorEmails(@Nullable UUID regionId) {
        if (regionId == null) {
            return List.of();
        }
        return queryEmails(FIND_REGION_DIRECTOR_EMAILS_SQL, regionId);
    }

    public List<String> findGlobalAdminEmails() {
        return queryEmails(FIND_GLOBAL_ADMIN_EMAILS_SQL);
    }

    private List<String> queryEmails(String sql, UUID... params) {
        return jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(sql)) {
                for (int i = 0; i < params.length; i++) {
                    stmt.setObject(i + 1, params[i]);
                }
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
}
