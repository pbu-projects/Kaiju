package lol.pbu.kaiju.savedproject;

import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.repository.GenericRepository;
import lol.pbu.kaiju.project.Project;
import lol.pbu.kaiju.project.ProjectRepository;
import lol.pbu.kaiju.project.ProjectSearchCardRow;
import org.jspecify.annotations.NonNull;

import java.util.UUID;

@JdbcRepository(dialect = Dialect.POSTGRES)
public interface SavedProjectRepository extends GenericRepository<Project, UUID> {

    @Query(value = """
                SELECT p.id AS project_id,
                       p.title AS project_title,
                       p.slug,
                       p.image_url,
                       o.id AS organization_id,
                       o.name AS organization_name,
                       o.website_url AS organization_website_url,
                       o.logo_url AS organization_logo_url,
                       COALESCE(nl.id, CASE WHEN ns.id IS NULL THEN fl.id END) AS location_id,
                       COALESCE(nl.name, CASE WHEN ns.id IS NULL THEN fl.name END) AS location_name,
                       COALESCE(nl.city, CASE WHEN ns.id IS NULL THEN fl.city END) AS location_city,
                       COALESCE(nl.timezone, CASE WHEN ns.id IS NULL THEN fl.timezone END) AS location_timezone,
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
                FROM saved_projects sp
                INNER JOIN projects p ON p.id = sp.project_id
                INNER JOIN organizations o ON o.id = p.organization_id
                LEFT JOIN LATERAL (
                    SELECT s.id, s.location_id, s.start_time, s.end_time, s.capacity
                    FROM shifts s
                    WHERE s.project_id = p.id
                      AND s.end_time >= NOW()
                    ORDER BY s.start_time ASC, s.id ASC
                    LIMIT 1
                ) ns ON TRUE
                LEFT JOIN locations nl ON nl.id = ns.location_id
                LEFT JOIN LATERAL (
                    SELECT l.id, l.name, l.city, l.timezone
                    FROM project_locations pl
                    INNER JOIN locations l ON l.id = pl.location_id
                    WHERE pl.project_id = p.id
                    ORDER BY l.name ASC, l.id ASC
                    LIMIT 1
                ) fl ON TRUE
                WHERE sp.user_id = :userId
                  AND """ + ProjectRepository.PUBLIC_SEARCH_VISIBILITY_WHERE + """
                ORDER BY sp.created_at DESC, p.id ASC
            """, countQuery = """
                SELECT COUNT(*)
                FROM saved_projects sp
                INNER JOIN projects p ON p.id = sp.project_id
                INNER JOIN organizations o ON o.id = p.organization_id
                WHERE sp.user_id = :userId
                  AND """ + ProjectRepository.PUBLIC_SEARCH_VISIBILITY_WHERE)
    Page<ProjectSearchCardRow> findSavedProjectCards(@NonNull UUID userId, @NonNull Pageable pageable);

    @Query("""
            WITH visible_project AS (
                SELECT p.id
                FROM projects p
                INNER JOIN organizations o ON o.id = p.organization_id
                WHERE p.id = :projectId
                  AND """ + ProjectRepository.PUBLIC_SEARCH_VISIBILITY_WHERE + """
            ),
            inserted AS (
                INSERT INTO saved_projects (user_id, project_id)
                SELECT :userId, id
                FROM visible_project
                ON CONFLICT (user_id, project_id) DO NOTHING
                RETURNING project_id
            )
            SELECT EXISTS(SELECT 1 FROM visible_project)
            """)
    boolean saveIfVisible(@NonNull UUID userId, @NonNull UUID projectId);

    @Query("DELETE FROM saved_projects WHERE user_id = :userId AND project_id = :projectId")
    void deleteSavedProject(@NonNull UUID userId, @NonNull UUID projectId);
}
