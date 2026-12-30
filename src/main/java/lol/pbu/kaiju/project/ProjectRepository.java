package lol.pbu.kaiju.project;

import io.micronaut.data.annotation.Join;
import io.micronaut.data.annotation.Query;
import io.micronaut.data.annotation.TypeDef;
import io.micronaut.data.annotation.Where;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.DataType;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.data.repository.PageableRepository;
import lol.pbu.kaiju.converter.JtsPointConverter;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.locationtech.jts.geom.Point;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static io.micronaut.data.annotation.Join.Type.LEFT_FETCH;
import static io.micronaut.data.model.query.builder.sql.Dialect.POSTGRES;

@JdbcRepository(dialect = POSTGRES)
public interface ProjectRepository extends PageableRepository<Project, UUID>{

    String PUBLIC_PROJECT_WHERE =
            "@.deleted_at IS NULL AND EXISTS (SELECT 1 FROM organizations o WHERE o.id = @.organization_id "
                    + "AND o.is_public = TRUE AND o.verification_status = 'VERIFIED' "
                    + "AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW()))";

    String PUBLIC_SEARCH_VISIBILITY_WHERE =
            " p.status = 'ACTIVE' "
                    + "AND p.deleted_at IS NULL "
                    + "AND o.is_public = TRUE "
                    + "AND o.verification_status = 'VERIFIED' "
                    + "AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW()) ";

    String SEARCH_FILTERS_WHERE =
            " AND (CAST(:contributionType AS VARCHAR) IS NULL OR EXISTS ("
                    + "SELECT 1 FROM project_contributions pc "
                    + "WHERE pc.project_id = p.id "
                    + "AND pc.contribution_type = CAST(:contributionType AS VARCHAR))) "
                    + "AND (CAST(:minAge AS INTEGER) IS NULL OR p.min_age IS NULL OR p.min_age <= CAST(:minAge AS INTEGER)) "
                    + "AND (CAST(:maxGroupSize AS INTEGER) IS NULL OR p.max_group_size IS NULL OR p.max_group_size >= CAST(:maxGroupSize AS INTEGER)) "
                    + "AND (CAST(:physicalDemand AS VARCHAR) IS NULL OR p.physical_demand = CAST(:physicalDemand AS VARCHAR)) "
                    + "AND (CAST(:keywordPattern AS VARCHAR) IS NULL "
                    + "OR p.title ILIKE CAST(:keywordPattern AS VARCHAR) ESCAPE '\\' "
                    + "OR p.description ILIKE CAST(:keywordPattern AS VARCHAR) ESCAPE '\\' "
                    + "OR o.name ILIKE CAST(:keywordPattern AS VARCHAR) ESCAPE '\\') ";

    String SHIFT_CAPACITY_WHERE =
            " (CAST(:maxGroupSize AS INTEGER) IS NULL "
                    + "OR s.capacity IS NULL "
                    + "OR (s.capacity - COALESCE(("
                    + "SELECT SUM(ss.group_size) "
                    + "FROM shift_signups ss "
                    + "LEFT JOIN users u ON u.id = ss.user_id "
                    + "WHERE ss.shift_id = s.id "
                    + "AND ss.status IN ('REGISTERED', 'ATTENDED') "
                    + "AND (ss.user_id IS NULL OR u.deleted_at IS NULL)"
                    + "), 0)) >= CAST(:maxGroupSize AS INTEGER)) ";

    String SLOT_CAPACITY_WHERE =
            " (CAST(:maxGroupSize AS INTEGER) IS NULL "
                    + "OR sl.capacity IS NULL "
                    + "OR (sl.capacity - COALESCE(("
                    + "SELECT SUM(ss.group_size) "
                    + "FROM shift_signups ss "
                    + "LEFT JOIN users u ON u.id = ss.user_id "
                    + "WHERE ss.slot_id = sl.id "
                    + "AND ss.status IN ('REGISTERED', 'ATTENDED') "
                    + "AND (ss.user_id IS NULL OR u.deleted_at IS NULL)"
                    + "), 0)) >= CAST(:maxGroupSize AS INTEGER)) ";

    String START_DATE_IS_NULL = "AND (CAST(:startDate AS DATE) IS NULL ";

    String END_DATE_IS_NULL = "AND (CAST(:endDate AS DATE) IS NULL ";

    String VALID_TIMEZONES_CTE =
            " WITH valid_timezones AS ("
                    + "SELECT name FROM pg_timezone_names "
                    + "WHERE CAST(:startDate AS DATE) IS NOT NULL OR CAST(:endDate AS DATE) IS NOT NULL"
                    + ") ";

    String LOCATION_SHIFT_MATCH_WHERE =
            " s.end_time >= NOW() "
                    + START_DATE_IS_NULL
                    + "OR s.end_time > (CAST(CAST(:startDate AS DATE) AS TIMESTAMP) AT TIME ZONE COALESCE(vtz.name, 'UTC'))) "
                    + END_DATE_IS_NULL
                    + "OR s.start_time < (CAST((CAST(:endDate AS DATE) + 1) AS TIMESTAMP) AT TIME ZONE COALESCE(vtz.name, 'UTC'))) "
                    + "AND " + SHIFT_CAPACITY_WHERE
                    + "AND (NOT EXISTS (SELECT 1 FROM shift_slots sl0 WHERE sl0.shift_id = s.id) "
                    + "OR EXISTS (SELECT 1 FROM shift_slots sl "
                    + "WHERE sl.shift_id = s.id "
                    + "AND sl.end_time >= NOW() "
                    + START_DATE_IS_NULL
                    + "OR sl.end_time > (CAST(CAST(:startDate AS DATE) AS TIMESTAMP) AT TIME ZONE COALESCE(vtz.name, 'UTC'))) "
                    + END_DATE_IS_NULL
                    + "OR sl.start_time < (CAST((CAST(:endDate AS DATE) + 1) AS TIMESTAMP) AT TIME ZONE COALESCE(vtz.name, 'UTC'))) "
                    + "AND " + SLOT_CAPACITY_WHERE + ")) ";

    String LOCATION_BASE_FROM =
            " FROM locations l "
                    + "INNER JOIN project_locations pl ON l.id = pl.location_id "
                    + "INNER JOIN projects p ON pl.project_id = p.id "
                    + "INNER JOIN organizations o ON p.organization_id = o.id "
                    + "LEFT JOIN valid_timezones vtz ON vtz.name = NULLIF(BTRIM(l.timezone), '') ";

    String LOCATION_BASE_WHERE =
            " WHERE " + PUBLIC_SEARCH_VISIBILITY_WHERE
                    + "AND ST_DWithin(l.geom, CAST(:point AS geography), :radiusMeters) "
                    + SEARCH_FILTERS_WHERE;

    String LOCATION_SHIFT_PREDICATE =
            " s.project_id = p.id AND s.location_id = l.id AND " + LOCATION_SHIFT_MATCH_WHERE;

    String VIRTUAL_SHIFT_MATCH_WHERE =
            " s.project_id = p.id "
                    + "AND s.is_virtual = TRUE "
                    + "AND s.end_time >= NOW() "
                    + START_DATE_IS_NULL
                    + "OR s.end_time > (CAST(CAST(:startDate AS DATE) AS TIMESTAMP) AT TIME ZONE 'UTC')) "
                    + END_DATE_IS_NULL
                    + "OR s.start_time < (CAST((CAST(:endDate AS DATE) + 1) AS TIMESTAMP) AT TIME ZONE 'UTC')) "
                    + "AND " + SHIFT_CAPACITY_WHERE
                    + "AND (NOT EXISTS (SELECT 1 FROM shift_slots sl0 WHERE sl0.shift_id = s.id) "
                    + "OR EXISTS (SELECT 1 FROM shift_slots sl "
                    + "WHERE sl.shift_id = s.id "
                    + "AND sl.end_time >= NOW() "
                    + START_DATE_IS_NULL
                    + "OR sl.end_time > (CAST(CAST(:startDate AS DATE) AS TIMESTAMP) AT TIME ZONE 'UTC')) "
                    + END_DATE_IS_NULL
                    + "OR sl.start_time < (CAST((CAST(:endDate AS DATE) + 1) AS TIMESTAMP) AT TIME ZONE 'UTC')) "
                    + "AND " + SLOT_CAPACITY_WHERE + ")) ";

    String REMOTE_MATCH_WHERE =
            " AND ((CAST(:startDate AS DATE) IS NULL "
                    + "AND CAST(:endDate AS DATE) IS NULL "
                    + "AND EXISTS (SELECT 1 FROM project_contributions pc WHERE pc.project_id = p.id AND pc.contribution_type = 'REMOTE') "
                    + "AND (CAST(:maxGroupSize AS INTEGER) IS NULL "
                    + "OR NOT EXISTS (SELECT 1 FROM shifts s WHERE s.project_id = p.id AND s.is_virtual = TRUE AND s.end_time >= NOW()))) "
                    + "OR EXISTS (SELECT 1 FROM shifts s WHERE " + VIRTUAL_SHIFT_MATCH_WHERE + ")) ";

    @Override
    @Join("organization")
    @Join(value = "managingRegion", type = LEFT_FETCH)
    @Join(value = "locations", type = LEFT_FETCH)
    @Join(value = "boundaries", type = LEFT_FETCH)
    @Join(value = "contributions", type = LEFT_FETCH)
    @NonNull
    Optional<Project> findById(@NonNull UUID id);

    @Join("organization")
    @Join(value = "managingRegion", type = LEFT_FETCH)
    @Join(value = "locations", type = LEFT_FETCH)
    @Join(value = "boundaries", type = LEFT_FETCH)
    @Join(value = "contributions", type = LEFT_FETCH)
    @NonNull
    Optional<Project> findByIdAndDeletedAtIsNull(@NonNull UUID id);

    @Join("organization")
    @Join(value = "managingRegion", type = LEFT_FETCH)
    @Join(value = "locations", type = LEFT_FETCH)
    @Join(value = "boundaries", type = LEFT_FETCH)
    @Join(value = "contributions", type = LEFT_FETCH)
    @NonNull
    Optional<Project> findBySlugIgnoreCaseAndDeletedAtIsNull(@NonNull String slug);

    @NonNull
    @Join("organization")
    CursoredPage<Project> findAll(@NonNull CursoredPageable pageable);

    @NonNull
    @Join("organization")
    CursoredPage<Project> findByDeletedAtIsNull(@NonNull CursoredPageable pageable);

    long countByDeletedAtIsNull();

    @NonNull
    @Where(PUBLIC_PROJECT_WHERE)
    CursoredPage<ProjectPageRow> findByStatus(@NonNull ProjectStatus status, @NonNull CursoredPageable pageable);

    @Join("organization")
    CursoredPage<Project> findByTitleAndDeletedAtIsNull(@Nullable String title, @NonNull CursoredPageable pageable);

    @NonNull
    @Where(PUBLIC_PROJECT_WHERE)
    CursoredPage<ProjectPageRow> findByTitleAndStatus(
            @NonNull String title,
            @NonNull ProjectStatus status,
            @NonNull CursoredPageable pageable
    );

    @NonNull
    @Join("organization")
    @Join(value = "managingRegion", type = LEFT_FETCH)
    @Join(value = "locations", type = LEFT_FETCH)
    @Join(value = "contributions", type = LEFT_FETCH)
    List<Project> findByIdIn(@NonNull Collection<UUID> ids);

    @Query("SELECT EXISTS (SELECT 1 FROM projects WHERE LOWER(slug) = LOWER(:slug) AND deleted_at IS NULL)")
    boolean existsActiveSlug(@NonNull String slug);

    @Query("SELECT EXISTS (SELECT 1 FROM projects WHERE LOWER(slug) = LOWER(:slug) AND deleted_at IS NULL AND id <> :excludeId)")
    boolean existsActiveSlugExcludingId(@NonNull String slug, @NonNull UUID excludeId);

    @Query(value = VALID_TIMEZONES_CTE + """
                SELECT project_.id AS project_id,
                       project_.project_title,
                       project_.slug,
                       project_.image_url,
                       project_.organization_id,
                       project_.organization_name,
                       project_.organization_website_url,
                       project_.organization_logo_url,
                       project_.location_id,
                       project_.location_name,
                       project_.location_city,
                       project_.location_timezone,
                       project_.next_shift_id,
                       project_.next_shift_start,
                       project_.next_shift_end,
                       project_.next_shift_capacity,
                       project_.min_age,
                       project_.max_group_size,
                       project_.physical_demand,
                       project_.distance_meters,
                       ST_Y(CAST(project_.location_geom AS geometry)) AS latitude,
                       ST_X(CAST(project_.location_geom AS geometry)) AS longitude
                FROM (
                    SELECT DISTINCT ON (p.id)
                        p.id AS id,
                        p.title AS project_title,
                        p.slug AS slug,
                        p.image_url AS image_url,
                        p.created_at AS created_at,
                        o.id AS organization_id,
                        o.name AS organization_name,
                        o.website_url AS organization_website_url,
                        o.logo_url AS organization_logo_url,
                        l.id AS location_id,
                        l.name AS location_name,
                        l.city AS location_city,
                        l.timezone AS location_timezone,
                        l.geom AS location_geom,
                        s.id AS next_shift_id,
                        s.start_time AS next_shift_start,
                        s.end_time AS next_shift_end,
                        s.capacity AS next_shift_capacity,
                        p.min_age AS min_age,
                        p.max_group_size AS max_group_size,
                        p.physical_demand AS physical_demand,
                        ST_Distance(l.geom, CAST(:point AS geography)) AS distance_meters
                    """ + LOCATION_BASE_FROM + """
                    INNER JOIN LATERAL (
                        SELECT s.id, s.start_time, s.end_time, s.capacity
                        FROM shifts s
                        WHERE """ + LOCATION_SHIFT_PREDICATE + """
                        ORDER BY s.start_time ASC, s.id ASC
                        LIMIT 1
                    ) s ON TRUE
                    """ + LOCATION_BASE_WHERE + """
                    ORDER BY p.id,
                             CASE WHEN CAST(:sort AS VARCHAR) = 'SOONEST' THEN s.start_time END ASC,
                             distance_meters ASC,
                             s.start_time ASC,
                             s.id ASC
                ) project_
                ORDER BY CASE WHEN CAST(:sort AS VARCHAR) = 'SOONEST' THEN project_.next_shift_start END ASC NULLS LAST,
                         CASE WHEN CAST(:sort AS VARCHAR) = 'NEWEST' THEN project_.created_at END DESC NULLS LAST,
                         CASE WHEN CAST(:sort AS VARCHAR) IN ('NEAREST', 'SOONEST') THEN project_.distance_meters END ASC,
                         project_.id ASC
            """, countQuery = VALID_TIMEZONES_CTE
                    + "SELECT COUNT(DISTINCT p.id) "
                    + LOCATION_BASE_FROM
                    + LOCATION_BASE_WHERE
                    + "AND EXISTS (SELECT 1 FROM shifts s WHERE "
                    + LOCATION_SHIFT_PREDICATE
                    + ")")
    @SuppressWarnings("java:S107")
    Page<ProjectSearchCardRow> searchByLocation(
            @TypeDef(type = DataType.OBJECT, converter = JtsPointConverter.class) Point point,
            double radiusMeters,
            @Nullable ContributionType contributionType,
            @Nullable Integer minAge,
            @Nullable Integer maxGroupSize,
            @Nullable PhysicalDemand physicalDemand,
            @Nullable String keywordPattern,
            @Nullable LocalDate startDate,
            @Nullable LocalDate endDate,
            @NonNull ProjectSearchSort sort,
            Pageable pageable
    );

    @Query(value = """
                SELECT p.id AS project_id,
                       p.title AS project_title,
                       p.slug,
                       p.image_url,
                       o.id AS organization_id,
                       o.name AS organization_name,
                       o.website_url AS organization_website_url,
                       o.logo_url AS organization_logo_url,
                       CAST(NULL AS UUID) AS location_id,
                       CAST(NULL AS VARCHAR) AS location_name,
                       CAST(NULL AS VARCHAR) AS location_city,
                       CAST(NULL AS VARCHAR) AS location_timezone,
                       ns.id AS next_shift_id,
                       ns.start_time AS next_shift_start,
                       ns.end_time AS next_shift_end,
                       ns.capacity AS next_shift_capacity,
                       p.min_age,
                       p.max_group_size,
                       p.physical_demand,
                       CAST(NULL AS DOUBLE PRECISION) AS distance_meters,
                       CAST(NULL AS DOUBLE PRECISION) AS latitude,
                       CAST(NULL AS DOUBLE PRECISION) AS longitude
                FROM projects p
                INNER JOIN organizations o ON p.organization_id = o.id
                LEFT JOIN LATERAL (
                    SELECT s.id, s.start_time, s.end_time, s.capacity
                    FROM shifts s
                    WHERE """ + VIRTUAL_SHIFT_MATCH_WHERE + """
                    ORDER BY s.start_time ASC, s.id ASC
                    LIMIT 1
                ) ns ON TRUE
                WHERE """ + PUBLIC_SEARCH_VISIBILITY_WHERE
                + REMOTE_MATCH_WHERE
                + SEARCH_FILTERS_WHERE + """
                ORDER BY CASE WHEN CAST(:sort AS VARCHAR) = 'SOONEST' THEN ns.start_time END ASC NULLS LAST,
                         p.created_at DESC NULLS LAST,
                         p.id ASC
            """, countQuery = """
                SELECT COUNT(DISTINCT p.id)
                FROM projects p
                INNER JOIN organizations o ON p.organization_id = o.id
                WHERE """ + PUBLIC_SEARCH_VISIBILITY_WHERE
                + REMOTE_MATCH_WHERE
                + SEARCH_FILTERS_WHERE)
    @SuppressWarnings("java:S107")
    Page<ProjectSearchCardRow> searchRemote(
            @Nullable ContributionType contributionType,
            @Nullable Integer minAge,
            @Nullable Integer maxGroupSize,
            @Nullable PhysicalDemand physicalDemand,
            @Nullable String keywordPattern,
            @Nullable LocalDate startDate,
            @Nullable LocalDate endDate,
            @NonNull ProjectSearchSort sort,
            Pageable pageable
    );

    @Query("SELECT id FROM projects WHERE id = :id FOR UPDATE")
    Optional<UUID> lockByIdForUpdate(@NonNull UUID id);

    @Query("SELECT EXISTS (SELECT 1 FROM project_locations WHERE project_id = :projectId)")
    boolean hasAnyProjectLocation(@NonNull UUID projectId);

    @Query("SELECT EXISTS (SELECT 1 FROM project_locations WHERE project_id = :projectId AND location_id = :locationId)")
    boolean hasProjectLocation(@NonNull UUID projectId, @NonNull UUID locationId);

    @Query("DELETE FROM project_locations WHERE project_id = :projectId")
    void deleteProjectLocations(@NonNull UUID projectId);

    @Query("INSERT INTO project_locations (project_id, location_id) VALUES (:projectId, :locationId) ON CONFLICT DO NOTHING")
    void addProjectLocation(@NonNull UUID projectId, @NonNull UUID locationId);

    @Query("DELETE FROM project_boundaries WHERE project_id = :projectId")
    void deleteProjectBoundaries(@NonNull UUID projectId);

    @Query("INSERT INTO project_boundaries (project_id, boundary_id) VALUES (:projectId, :boundaryId) ON CONFLICT DO NOTHING")
    void addProjectBoundary(@NonNull UUID projectId, @NonNull UUID boundaryId);

    @Query("""
            SELECT pl.project_id AS project_id, COUNT(DISTINCT pl.location_id) AS count
            FROM project_locations pl
            WHERE pl.project_id IN (:projectIds)
            GROUP BY pl.project_id
            """)
    List<ProjectLocationCount> countLocationsByProjectIds(@NonNull List<UUID> projectIds);

    @Query("""
            SELECT s.project_id AS project_id, s.location_id AS location_id, COUNT(*) AS count
            FROM shifts s
            WHERE s.project_id IN (:projectIds)
              AND s.end_time >= NOW()
            GROUP BY s.project_id, s.location_id
            """)
    List<ProjectShiftCount> countUpcomingShiftsByProjectIds(@NonNull List<UUID> projectIds);

    long removeById(@NonNull UUID id);
}
