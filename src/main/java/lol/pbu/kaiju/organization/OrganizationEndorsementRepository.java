package lol.pbu.kaiju.organization;

import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.repository.CrudRepository;
import org.jspecify.annotations.NonNull;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static io.micronaut.data.model.query.builder.sql.Dialect.POSTGRES;

@JdbcRepository(dialect = POSTGRES)
public interface OrganizationEndorsementRepository extends CrudRepository<OrganizationEndorsement, UUID> {

    Optional<OrganizationEndorsement> findByEndorsingOrganizationIdAndEndorsedOrganizationId(
            @NonNull UUID endorsingOrganizationId,
            @NonNull UUID endorsedOrganizationId
    );

    List<OrganizationEndorsement> findByEndorsedOrganizationIdOrderByCreatedAtDesc(@NonNull UUID endorsedOrganizationId);

    List<OrganizationEndorsement> findByEndorsedOrganizationIdAndStatusOrderByCreatedAtDesc(
            @NonNull UUID endorsedOrganizationId,
            @NonNull OrganizationEndorsementStatus status
    );
}
