package lol.pbu.kaiju.repository;

import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.repository.CrudRepository;
import lol.pbu.kaiju.domain.ProjectContribution;
import org.jspecify.annotations.NonNull;

import java.util.UUID;

import static io.micronaut.data.model.query.builder.sql.Dialect.POSTGRES;

@JdbcRepository(dialect = POSTGRES)
public interface ProjectContributionRepository extends CrudRepository<ProjectContribution, UUID> {

    @Query("DELETE FROM project_contributions WHERE project_id = :projectId")
    void deleteByProjectId(@NonNull UUID projectId);
}
