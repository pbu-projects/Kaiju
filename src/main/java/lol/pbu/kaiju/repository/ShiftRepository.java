package lol.pbu.kaiju.repository;

import io.micronaut.data.annotation.Join;
import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.Sort;
import io.micronaut.data.repository.PageableRepository;
import jakarta.validation.Valid;
import lol.pbu.kaiju.domain.Shift;
import lol.pbu.kaiju.model.ProjectStatus;
import lol.pbu.kaiju.model.ShiftSignupCount;
import lol.pbu.kaiju.model.ShiftTagRow;
import lol.pbu.kaiju.model.VerificationStatus;
import org.jspecify.annotations.NonNull;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static io.micronaut.data.annotation.Join.Type.LEFT_FETCH;
import static io.micronaut.data.model.query.builder.sql.Dialect.POSTGRES;

@JdbcRepository(dialect = POSTGRES)
public interface ShiftRepository extends PageableRepository<Shift, UUID> {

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
    @Join("project")
    @Join("project.organization")
    @Join(value = "location", type = LEFT_FETCH)
    CursoredPage<Shift> findByProjectStatusAndProjectDeletedAtIsNullAndProjectOrganizationIsPublicTrueAndProjectOrganizationVerificationStatusNotIn(
            @NonNull ProjectStatus status,
            @NonNull List<VerificationStatus> excludedStatuses,
            @NonNull @Valid CursoredPageable pageable
    );

    @NonNull
    @Join("project")
    @Join("project.organization")
    @Join(value = "location", type = LEFT_FETCH)
    CursoredPage<Shift> findByProjectIdAndProjectStatusAndProjectDeletedAtIsNullAndProjectOrganizationIsPublicTrueAndProjectOrganizationVerificationStatusNotIn(
            @NonNull UUID projectId,
            @NonNull ProjectStatus status,
            @NonNull List<VerificationStatus> excludedStatuses,
            @NonNull @Valid CursoredPageable pageable
    );

    @Query("""
            SELECT ss.shift_id, COUNT(*) AS count
            FROM shift_signups ss
            INNER JOIN users u ON u.id = ss.user_id
            WHERE ss.shift_id IN (:shiftIds)
              AND ss.status IN ('REGISTERED', 'ATTENDED')
              AND u.deleted_at IS NULL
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

    long countByProjectStatusAndProjectDeletedAtIsNullAndProjectOrganizationIsPublicTrueAndProjectOrganizationVerificationStatusNotIn(
            @NonNull ProjectStatus status,
            @NonNull List<VerificationStatus> excludedStatuses
    );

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

    @Query("DELETE FROM shift_tags WHERE shift_id = :shiftId")
    void deleteShiftTags(@NonNull UUID shiftId);

    @Query("INSERT INTO shift_tags (shift_id, tag_id) VALUES (:shiftId, :tagId) ON CONFLICT DO NOTHING")
    void addShiftTag(@NonNull UUID shiftId, @NonNull UUID tagId);

    long removeById(@NonNull UUID id);
}