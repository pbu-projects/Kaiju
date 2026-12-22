package lol.pbu.kaiju.organization;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrganizationService {

    @NonNull
    CursoredPage<Organization> getOrganizations(@NonNull CursoredPageable pageable);

    @NonNull
    Optional<Organization> getOrganizationById(@NonNull UUID id);

    @NonNull
    Organization createOrganization(@NonNull Organization organization, @NonNull UUID creatorUserId);

    @NonNull
    Organization updateOrganization(@NonNull UUID id, @NonNull Organization organization, @NonNull UUID actorUserId);

    void deleteOrganization(@NonNull UUID id, @NonNull UUID actorUserId);

    @NonNull
    Organization updateVerificationStatus(
            @NonNull UUID id,
            @NonNull VerificationStatus newStatus,
            @Nullable String reason,
            @NonNull UUID actorUserId
    );

    @NonNull
    CursoredPage<OrganizationUser> getOrganizationUsers(@NonNull CursoredPageable pageable);

    @NonNull
    Optional<OrganizationUser> getOrganizationUser(
            @NonNull UUID userId,
            @NonNull UUID organizationId,
            @NonNull UUID actorUserId
    );

    @NonNull
    List<OrganizationUser> getOrganizationMembers(@NonNull UUID organizationId, @NonNull UUID actorUserId);

    @NonNull
    OrganizationUser addOrganizationUser(@NonNull CreateOrganizationUserRequest request, @NonNull UUID actorUserId);

    @NonNull
    OrganizationUser updateOrganizationUser(
            @NonNull UUID userId,
            @NonNull UUID organizationId,
            @NonNull UpdateOrganizationUserRequest request,
            @NonNull UUID actorUserId
    );

    void deleteOrganizationUser(@NonNull UUID userId, @NonNull UUID organizationId, @NonNull UUID actorUserId);

    @NonNull
    OrganizationUser transferLeadOrgAdmin(
            @NonNull UUID organizationId,
            @NonNull UUID newLeadUserId,
            @NonNull UUID actorUserId
    );

    @NonNull
    OrganizationEndorsement requestEndorsement(
            @NonNull UUID endorsedOrgId,
            @NonNull UUID endorsingOrgId,
            @Nullable String message,
            @NonNull UUID actorUserId
    );

    @NonNull
    OrganizationEndorsement decideEndorsement(
            @NonNull UUID endorsingOrgId,
            @NonNull UUID endorsementId,
            @NonNull OrganizationEndorsementStatus newStatus,
            @Nullable String reason,
            @NonNull UUID actorUserId
    );

    @NonNull
    List<OrganizationEndorsement> getEndorsementsForOrganization(
            @NonNull UUID organizationId,
            @NonNull UUID actorUserId
    );
}
