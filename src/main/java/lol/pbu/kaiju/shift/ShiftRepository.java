package lol.pbu.kaiju.shift;

import io.micronaut.data.annotation.Join;
import io.micronaut.data.annotation.Query;
import io.micronaut.data.annotation.Where;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.Sort;
import io.micronaut.data.repository.PageableRepository;
import jakarta.validation.Valid;
import org.jspecify.annotations.NonNull;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static io.micronaut.data.annotation.Join.Type.LEFT_FETCH;
import static io.micronaut.data.model.query.builder.sql.Dialect.POSTGRES;

@JdbcRepository(dialect = POSTGRES)
public interface ShiftRepository extends PageableRepository<Shift, UUID> {

    String PUBLIC_ACTIVE_SHIFT_WHERE =
            "EXISTS (SELECT 1 FROM projects p INNER JOIN organizations o ON o.id = p.organization_id "
                    + "WHERE p.id = @.project_id AND p.status = 'ACTIVE' AND p.deleted_at IS NULL "
                    + "AND o.is_public = TRUE AND o.verification_status = 'VERIFIED' "
                    + "AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW()))";

    @NonNull
    @Join("project")
    @Join("project.organization")
    @Join(value = "location", type = LEFT_FETCH)
    CursoredPage<Shift> findAll(@NonNull @Valid CursoredPageable pageable);

    @NonNull
    @Join("project")
    @Join("project.organization")
    @Join(value = "location", type = LEFT_FETCH)
    CursoredPage<Shift> findByProjectDeletedAtIsNull(@NonNull @Valid CursoredPageable pageable);

    @NonNull
    @Join("project")
    @Join("project.organization")
    @Join(value = "location", type = LEFT_FETCH)
    CursoredPage<Shift> findByProjectIdAndProjectDeletedAtIsNull(
            @NonNull UUID projectId,
            @NonNull @Valid CursoredPageable pageable
    );

    @NonNull
    @Join("project")
    @Join("project.organization")
    @Join(value = "location", type = LEFT_FETCH)
    List<Shift> findByProjectIdAndProjectDeletedAtIsNull(@NonNull UUID projectId, @NonNull Sort sort);

    @NonNull
    @Where(PUBLIC_ACTIVE_SHIFT_WHERE)
    CursoredPage<ShiftPageRow> findByIdIsNotNull(@NonNull @Valid CursoredPageable pageable);

    @NonNull
    @Where(PUBLIC_ACTIVE_SHIFT_WHERE)
    CursoredPage<ShiftPageRow> findByProjectId(
            @NonNull UUID projectId,
            @NonNull @Valid CursoredPageable pageable
    );

    @NonNull
    @Join("project")
    @Join("project.organization")
    @Join(value = "location", type = LEFT_FETCH)
    List<Shift> findByIdIn(@NonNull Collection<UUID> ids);

    @Query("""
            SELECT ss.shift_id, COALESCE(SUM(ss.group_size), 0) AS count
            FROM shift_signups ss
            LEFT JOIN users u ON u.id = ss.user_id
            WHERE ss.shift_id IN (:shiftIds)
              AND ss.status IN ('REGISTERED', 'ATTENDED')
              AND (ss.user_id IS NULL OR u.deleted_at IS NULL)
            GROUP BY ss.shift_id
            """)
    List<ShiftSignupCount> countActiveSignupsByShiftIds(@NonNull List<UUID> shiftIds);

    @Query("""
            SELECT st.shift_id AS shift_id, t.id AS tag_id, t.name AS tag_name
            FROM shift_tags st
            INNER JOIN tags t ON t.id = st.tag_id
            WHERE st.shift_id IN (:shiftIds)
            ORDER BY t.name ASC
            """)
    List<ShiftTagRow> findTagsByShiftIds(@NonNull List<UUID> shiftIds);

    long countByProjectDeletedAtIsNull();

    @Where(PUBLIC_ACTIVE_SHIFT_WHERE)
    long countByIdIsNotNull();

    @NonNull
    @Join("project")
    @Join("project.organization")
    @Join(value = "location", type = LEFT_FETCH)
    @Join(value = "tags", type = LEFT_FETCH)
    Optional<Shift> findById(@NonNull UUID id);

    @NonNull
    @Join("project")
    @Join("project.organization")
    @Join(value = "location", type = LEFT_FETCH)
    @Join(value = "tags", type = LEFT_FETCH)
    Optional<Shift> findByIdAndProjectDeletedAtIsNull(@NonNull UUID id);

    @Query("SELECT p.id FROM shifts s JOIN projects p ON p.id = s.project_id WHERE s.id = :shiftId FOR SHARE OF p")
    Optional<UUID> lockProjectForShareByShiftId(@NonNull UUID shiftId);

    @Query("SELECT CAST(pg_advisory_xact_lock(hashtextextended('shift:' || CAST(:id AS TEXT), 0)) AS TEXT)")
    String lockShiftById(@NonNull UUID id);

    default List<UUID> lockShiftsByIds(@NonNull List<UUID> ids) {
        List<UUID> sortedIds = ids.stream()
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .toList();
        sortedIds.forEach(this::lockShiftById);
        return sortedIds;
    }

    @Query("DELETE FROM shift_tags WHERE shift_id = :shiftId")
    void deleteShiftTags(@NonNull UUID shiftId);

    @Query("INSERT INTO shift_tags (shift_id, tag_id) VALUES (:shiftId, :tagId) ON CONFLICT DO NOTHING")
    void addShiftTag(@NonNull UUID shiftId, @NonNull UUID tagId);

    long removeById(@NonNull UUID id);
}
