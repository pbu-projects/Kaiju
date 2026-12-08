package lol.pbu.kaiju.repository;

import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.repository.CrudRepository;
import lol.pbu.kaiju.domain.ProjectContribution;
import lol.pbu.kaiju.model.ProjectContributionRow;
import org.jspecify.annotations.NonNull;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import static io.micronaut.data.model.query.builder.sql.Dialect.POSTGRES;

@JdbcRepository(dialect = POSTGRES)
public interface ProjectContributionRepository extends CrudRepository<ProjectContribution, UUID> {

    @Query("""
            SELECT pc.id, pc.project_id, pc.contribution_type, pc.availability_unit, pc.title, pc.description
            FROM project_contributions pc
            WHERE pc.project_id IN (:projectIds)
            ORDER BY pc.id ASC
            """)
    List<ProjectContributionRow> findByProjectIdIn(@NonNull Collection<UUID> projectIds);

    @Query("DELETE FROM project_contributions WHERE project_id = :projectId")
    void deleteByProjectId(@NonNull UUID projectId);
}
