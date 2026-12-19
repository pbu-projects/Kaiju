package lol.pbu.kaiju.plan;

import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.repository.GenericRepository;
import lol.pbu.kaiju.signup.ShiftSignup;
import org.jspecify.annotations.NonNull;

import java.util.UUID;

@JdbcRepository(dialect = Dialect.POSTGRES)
public interface PersonalPlanRepository extends GenericRepository<ShiftSignup, UUID> {

    String PLAN_SELECT_FROM = """
            SELECT ss.id AS id,
                   ss.status AS status,
                   ss.group_size AS group_size,
                   ss.created_at AS created_at,
                   ss.cancelled_at AS cancelled_at,
                   p.id AS project_id,
                   p.title AS project_title,
                   p.slug AS project_slug,
                   p.image_url AS project_image_url,
                   p.status AS project_status,
                   o.id AS organization_id,
                   o.name AS organization_name,
                   s.id AS shift_id,
                   s.start_time AS shift_start_time,
                   s.end_time AS shift_end_time,
                   s.is_virtual AS is_virtual,
                   sl.id AS slot_id,
                   sl.title AS slot_title,
                   sl.start_time AS slot_start_time,
                   sl.end_time AS slot_end_time,
                   loc.id AS location_id,
                   loc.name AS venue_name,
                   loc.address_line AS venue_address_line,
                   loc.city AS venue_city,
                   loc.state_province AS venue_state_province,
                   loc.postal_code AS venue_postal_code,
                   loc.country_code AS venue_country_code,
                   loc.timezone AS venue_timezone,
                   CASE WHEN s.is_virtual THEN COALESCE(s.timezone, 'UTC') ELSE loc.timezone END AS timezone,
                   loc.accessibility_notes AS accessibility_notes,
                   p.preparation_notes AS preparation_notes
            FROM shift_signups ss
            INNER JOIN shifts s ON s.id = ss.shift_id
            INNER JOIN projects p ON p.id = s.project_id
            INNER JOIN organizations o ON o.id = p.organization_id
            LEFT JOIN shift_slots sl ON sl.id = ss.slot_id
            LEFT JOIN locations loc ON loc.id = s.location_id
            WHERE ss.user_id = :userId
              AND p.deleted_at IS NULL
            """;

    String PLAN_COUNT_BASE = """
            SELECT COUNT(*)
            FROM shift_signups ss
            INNER JOIN shifts s ON s.id = ss.shift_id
            INNER JOIN projects p ON p.id = s.project_id
            """;

    String UPCOMING_FILTER = """
              AND ss.status = 'REGISTERED'
              AND s.end_time > NOW()
              AND (sl.id IS NULL OR sl.end_time > NOW())
            """;

    String PAST_FILTER = """
              AND (
                  ss.status <> 'REGISTERED'
                  OR s.end_time <= NOW()
                  OR (sl.id IS NOT NULL AND sl.end_time <= NOW())
              )
            """;

    @Query(value = PLAN_SELECT_FROM + UPCOMING_FILTER + """
            ORDER BY COALESCE(sl.start_time, s.start_time) ASC, ss.id ASC
            """, countQuery = PLAN_COUNT_BASE + """
            LEFT JOIN shift_slots sl ON sl.id = ss.slot_id
            WHERE ss.user_id = :userId
              AND p.deleted_at IS NULL
            """ + UPCOMING_FILTER)
    Page<PersonalPlanView> findUpcomingPlans(@NonNull UUID userId, @NonNull Pageable pageable);

    @Query(value = PLAN_SELECT_FROM + PAST_FILTER + """
            ORDER BY COALESCE(sl.start_time, s.start_time) DESC, ss.created_at DESC, ss.id ASC
            """, countQuery = PLAN_COUNT_BASE + """
            LEFT JOIN shift_slots sl ON sl.id = ss.slot_id
            WHERE ss.user_id = :userId
              AND p.deleted_at IS NULL
            """ + PAST_FILTER)
    Page<PersonalPlanView> findPastPlans(@NonNull UUID userId, @NonNull Pageable pageable);

    @Query(value = PLAN_SELECT_FROM + """
            ORDER BY COALESCE(sl.start_time, s.start_time) DESC, ss.created_at DESC, ss.id ASC
            """, countQuery = PLAN_COUNT_BASE + """
            WHERE ss.user_id = :userId
              AND p.deleted_at IS NULL
            """)
    Page<PersonalPlanView> findAllPlans(@NonNull UUID userId, @NonNull Pageable pageable);
}
