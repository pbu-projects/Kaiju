package lol.pbu.kaiju.audit;

import io.micronaut.data.annotation.Join;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.repository.PageableRepository;
import org.jspecify.annotations.NonNull;

import java.util.Optional;
import java.util.UUID;

import static io.micronaut.data.annotation.Join.Type.LEFT_FETCH;
import static io.micronaut.data.model.query.builder.sql.Dialect.POSTGRES;

@JdbcRepository(dialect = POSTGRES)
public interface ProjectAuditLogRepository extends PageableRepository<ProjectAuditLog, UUID> {

    @NonNull
    @Join("project")
    @Join("project.organization")
    @Join(value = "actor", type = LEFT_FETCH)
    CursoredPage<ProjectAuditLog> findAll(@NonNull CursoredPageable pageable);

    @NonNull
    @Join("project")
    @Join("project.organization")
    @Join(value = "actor", type = LEFT_FETCH)
    Optional<ProjectAuditLog> findById(@NonNull UUID id);

    long removeById(@NonNull UUID id);
}
