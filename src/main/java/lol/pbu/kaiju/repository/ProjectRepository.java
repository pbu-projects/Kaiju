package lol.pbu.kaiju.repository;

import io.micronaut.core.annotation.Nullable;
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
import lol.pbu.kaiju.domain.Project;
import lol.pbu.kaiju.model.ProjectPageRow;
import lol.pbu.kaiju.model.ProjectSearchCard;
import lol.pbu.kaiju.model.ProjectStatus;
import org.jspecify.annotations.NonNull;
import org.locationtech.jts.geom.Point;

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

    @Query(value = """
                SELECT project_.id AS project_id,
                       project_.project_title,
                       project_.location_id,
                       project_.location_name,
                       project_.next_shift_start,
                       ST_Distance(project_.geom, CAST(:point AS geography)) AS distance_meters,
                       ST_Y(CAST(project_.geom AS geometry)) AS latitude,
                       ST_X(CAST(project_.geom AS geometry)) AS longitude
                FROM (
                    SELECT DISTINCT ON (p.id)
                        p.id AS id,
                        p.title AS project_title,
                        l.id AS location_id,
                        l.name AS location_name,
                        s.start_time AS next_shift_start,
                        l.geom AS geom
                    FROM locations l
                    INNER JOIN project_locations pl ON l.id = pl.location_id
                    INNER JOIN projects p ON pl.project_id = p.id
                    INNER JOIN organizations o ON p.organization_id = o.id
                    INNER JOIN shifts s ON (s.project_id = p.id AND s.location_id = l.id)
                    WHERE p.status = 'ACTIVE'
                      AND p.deleted_at IS NULL
                      AND o.is_public = TRUE
                      AND o.verification_status = 'VERIFIED'
                      AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW())
                      AND s.start_time >= NOW()
                      AND ST_DWithin(l.geom, CAST(:point AS geography), :radiusMeters)
                    ORDER BY p.id, ST_Distance(l.geom, CAST(:point AS geography)) ASC, s.start_time ASC
                ) project_
                ORDER BY ST_Distance(project_.geom, CAST(:point AS geography)) ASC
            """, countQuery = """
                SELECT COUNT(DISTINCT p.id)
                FROM locations l
                INNER JOIN project_locations pl ON l.id = pl.location_id
                INNER JOIN projects p ON pl.project_id = p.id
                INNER JOIN organizations o ON p.organization_id = o.id
                INNER JOIN shifts s ON (s.project_id = p.id AND s.location_id = l.id)
                WHERE p.status = 'ACTIVE'
                  AND p.deleted_at IS NULL
                  AND o.is_public = TRUE
                  AND o.verification_status = 'VERIFIED'
                  AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW())
                  AND s.start_time >= NOW()
                  AND ST_DWithin(l.geom, CAST(:point AS geography), :radiusMeters)
            """)
    Page<ProjectSearchCard> searchByLocation(
            @TypeDef(type = DataType.OBJECT, converter = JtsPointConverter.class) Point point,
            double radiusMeters,
            Pageable pageable
    );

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

    long removeById(@NonNull UUID id);
}
