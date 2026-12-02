package lol.pbu.kaiju.repository;

import io.micronaut.data.annotation.Join;
import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.repository.PageableRepository;
import jakarta.validation.Valid;
import lol.pbu.kaiju.domain.Shift;
import lol.pbu.kaiju.model.ProjectStatus;
import org.jspecify.annotations.NonNull;

import java.util.Optional;
import java.util.UUID;

import static io.micronaut.data.annotation.Join.Type.LEFT_FETCH;
import static io.micronaut.data.model.query.builder.sql.Dialect.POSTGRES;

@JdbcRepository(dialect = POSTGRES)
public interface ShiftRepository extends PageableRepository<Shift, UUID> {

    @NonNull
    @Join("project")
    @Join("project.organization")
    @Join(value = "location", type = Join.Type.LEFT_FETCH)
    CursoredPage<Shift> findAll(@NonNull @Valid CursoredPageable pageable);

    @NonNull
    @Join("project")
    @Join("project.organization")
    @Join(value = "location", type = Join.Type.LEFT_FETCH)
    CursoredPage<Shift> findByProjectDeletedAtIsNull(@NonNull @Valid CursoredPageable pageable);

    @NonNull
    @Join("project")
    @Join("project.organization")
    @Join(value = "location", type = Join.Type.LEFT_FETCH)
    CursoredPage<Shift> findByProjectStatusAndProjectDeletedAtIsNull(
            @NonNull ProjectStatus status,
            @NonNull @Valid CursoredPageable pageable
    );

    long countByProjectDeletedAtIsNull();

    long countByProjectStatusAndProjectDeletedAtIsNull(@NonNull ProjectStatus status);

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