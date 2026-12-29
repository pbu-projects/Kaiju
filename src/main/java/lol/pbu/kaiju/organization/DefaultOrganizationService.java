package lol.pbu.kaiju.organization;

import io.micronaut.data.exceptions.DataAccessException;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.security.Permission;
import lol.pbu.kaiju.shared.PublicUrls;
import lol.pbu.kaiju.shared.SqlErrors;
import lol.pbu.kaiju.shared.Text;
import lol.pbu.kaiju.user.User;
import lol.pbu.kaiju.user.UserRepository;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

@Singleton
public class DefaultOrganizationService implements OrganizationService {

    private static final String ORGANIZATION_NOT_FOUND = "Organization not found";
    private static final String PARENT_NOT_FOUND = "Parent organization does not exist";
    private static final String ORGANIZATION_USER_NOT_FOUND = "Organization user not found";
    private static final String LEAD_ORG_ADMIN_EXISTS =
            "Organization already has a lead org admin. Use lead-admin transfer instead";
    private static final String INVALID_WEBSITE_URL_MESSAGE = "Organization website URL must be a valid public https URL";
    private static final String INVALID_LOGO_URL_MESSAGE = "Organization logo URL must be a valid public https URL";
    private static final int MAX_WEBSITE_URL_LENGTH = 255;
    private static final int MAX_LOGO_URL_LENGTH = 500;
    private static final int MAX_SLUG_LENGTH = 120;

    private static final Map<OrganizationEndorsementStatus, Set<OrganizationEndorsementStatus>> VALID_ENDORSEMENT_TRANSITIONS = Map.of(
            OrganizationEndorsementStatus.PENDING, Set.of(
                    OrganizationEndorsementStatus.APPROVED,
                    OrganizationEndorsementStatus.REJECTED
            ),
            OrganizationEndorsementStatus.APPROVED, Set.of(
                    OrganizationEndorsementStatus.REVOKED
            )
    );

    private final OrganizationRepository organizationRepository;
    private final OrganizationUserRepository organizationUserRepository;
    private final OrganizationEndorsementRepository organizationEndorsementRepository;
    private final UserRepository userRepository;
    private final AuthorizationService authorizationService;

    public DefaultOrganizationService(
            OrganizationRepository organizationRepository,
            OrganizationUserRepository organizationUserRepository,
            OrganizationEndorsementRepository organizationEndorsementRepository,
            UserRepository userRepository,
            AuthorizationService authorizationService
    ) {
        this.organizationRepository = organizationRepository;
        this.organizationUserRepository = organizationUserRepository;
        this.organizationEndorsementRepository = organizationEndorsementRepository;
        this.userRepository = userRepository;
        this.authorizationService = authorizationService;
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<Organization> getOrganizations(@NonNull CursoredPageable pageable) {
        return organizationRepository.findAll(pageable);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<Organization> getOrganizationById(@NonNull UUID id) {
        return organizationRepository.findById(id);
    }

    @Override
    @Transactional
    @NonNull
    public Organization createOrganization(@NonNull Organization organization, @NonNull UUID creatorUserId) {
        userRepository.findById(creatorUserId)
                .filter(user -> !user.isDeleted())
                .orElseThrow(() -> new HttpStatusException(HttpStatus.UNAUTHORIZED, "Creator user not found"));

        UUID parentId = organization.parentId();
        if (parentId != null) {
            authorizationService.authorizeOrganizationAdmin(creatorUserId, parentId);
        }

        String normalizedWebsiteUrl = PublicUrls.normalizeAndValidate(
                organization.websiteUrl(),
                MAX_WEBSITE_URL_LENGTH,
                INVALID_WEBSITE_URL_MESSAGE
        );
        String normalizedLogoUrl = PublicUrls.normalizeAndValidate(
                organization.logoUrl(),
                MAX_LOGO_URL_LENGTH,
                INVALID_LOGO_URL_MESSAGE
        );
        String normalizedSlug = normalizeAndValidateSlug(organization.slug());
        if (normalizedSlug != null && organizationRepository.existsBySlugIgnoreCase(normalizedSlug)) {
            throw new HttpStatusException(HttpStatus.CONFLICT, "Organization slug is already in use");
        }

        OrganizationType organizationType = organization.organizationType() != null
                ? organization.organizationType()
                : OrganizationType.PARTNER;
        if (organizationType == OrganizationType.PERSONAL_WORKSPACE && !Boolean.FALSE.equals(organization.isPublic())) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Personal workspaces must be private");
        }

        if (parentId != null && !organizationRepository.existsById(parentId)) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, PARENT_NOT_FOUND);
        }

        Organization toSave = organization.withCreationDetails(
                normalizedWebsiteUrl,
                normalizedLogoUrl,
                VerificationStatus.UNVERIFIED,
                normalizedProfile(normalizedSlug, organization),
                organizationType,
                organization.locations() != null ? organization.locations() : List.of()
        );
        Organization saved = saveOrConflict(
                () -> organizationRepository.save(toSave),
                "An organization with this slug already exists"
        );
        organizationUserRepository.save(new OrganizationUser(
                new OrganizationUserId(creatorUserId, saved.id()),
                OrganizationUserRole.LEAD_ORG_ADMIN
        ));
        return saved;
    }

    @Override
    @Transactional
    @NonNull
    public Organization updateOrganization(@NonNull UUID id, @NonNull Organization organization, @NonNull UUID actorUserId) {
        authorizationService.authorizeOrganizationUpdate(actorUserId, id);

        // Lock the organization tree before loading existing.parentId() so a concurrent reparent
        // cannot let a stale parent ID bypass the parent admin check.
        organizationRepository.lockHierarchy();

        Organization existing = organizationRepository.findById(id)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, ORGANIZATION_NOT_FOUND));

        UUID parentId = organization.parentId();
        validateParentChange(id, existing.parentId(), parentId, actorUserId);

        String normalizedWebsiteUrl = PublicUrls.normalizeAndValidate(
                organization.websiteUrl(),
                MAX_WEBSITE_URL_LENGTH,
                INVALID_WEBSITE_URL_MESSAGE
        );
        String normalizedLogoUrl = PublicUrls.normalizeAndValidate(
                organization.logoUrl(),
                MAX_LOGO_URL_LENGTH,
                INVALID_LOGO_URL_MESSAGE
        );
        String normalizedSlug = normalizeAndValidateSlug(organization.slug());
        if (normalizedSlug != null && organizationRepository.existsBySlugIgnoreCaseAndIdNot(normalizedSlug, id)) {
            throw new HttpStatusException(HttpStatus.CONFLICT, "Organization slug is already in use");
        }

        if (existing.organizationType() == OrganizationType.PERSONAL_WORKSPACE
                && !Boolean.FALSE.equals(organization.isPublic())) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Personal workspaces must be private");
        }

        Organization toUpdate = existing.withUpdatedDetails(
                organization,
                normalizedWebsiteUrl,
                normalizedLogoUrl,
                parentId,
                normalizedProfile(normalizedSlug, organization)
        );
        return saveOrConflict(
                () -> organizationRepository.update(toUpdate),
                "An organization with this slug already exists"
        );
    }

    @Override
    @Transactional
    public void deleteOrganization(@NonNull UUID id, @NonNull UUID actorUserId) {
        authorizationService.authorizeOrganizationAdmin(actorUserId, id);
        long count = organizationRepository.removeById(id);
        if (count == 0) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, ORGANIZATION_NOT_FOUND);
        }
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<OrganizationUser> getOrganizationUsers(@NonNull CursoredPageable pageable) {
        return organizationUserRepository.findAll(pageable);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<OrganizationUser> getOrganizationUser(
            @NonNull UUID userId,
            @NonNull UUID organizationId,
            @NonNull UUID actorUserId
    ) {
        authorizationService.authorizeOrganizationUserView(actorUserId, userId, organizationId);
        return organizationUserRepository.findById(new OrganizationUserId(userId, organizationId));
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public List<OrganizationUser> getOrganizationMembers(@NonNull UUID organizationId, @NonNull UUID actorUserId) {
        authorizationService.authorizeOrganizationAdmin(actorUserId, organizationId);
        if (!organizationRepository.existsById(organizationId)) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, ORGANIZATION_NOT_FOUND);
        }
        return organizationUserRepository.findByIdOrganizationId(organizationId);
    }

    @Override
    @Transactional
    @NonNull
    public OrganizationUser addOrganizationUser(@NonNull CreateOrganizationUserRequest request, @NonNull UUID actorUserId) {
        UUID organizationId = request.organizationId();
        authorizeAndLockOrganizationAdmin(
                actorUserId,
                organizationId,
                request.role() == OrganizationUserRole.LEAD_ORG_ADMIN
        );
        authorizationService.requireActiveUser(request.userId());

        OrganizationUserId id = new OrganizationUserId(request.userId(), organizationId);
        if (organizationUserRepository.existsById(id)) {
            throw new HttpStatusException(HttpStatus.CONFLICT, "User is already a member of this organization");
        }

        OrganizationUserRole roleToAssign = resolveRoleForNewMember(organizationId, request.role(), actorUserId);
        OrganizationUser membership = new OrganizationUser(id, roleToAssign);
        return saveOrConflict(
                () -> organizationUserRepository.save(membership),
                "User is already a member or organization already has a lead org admin"
        );
    }

    @Override
    @Transactional
    @NonNull
    public OrganizationUser updateOrganizationUser(
            @NonNull UUID userId,
            @NonNull UUID organizationId,
            @NonNull UpdateOrganizationUserRequest request,
            @NonNull UUID actorUserId
    ) {
        OrganizationUserRole newRole = request.role();
        authorizeAndLockOrganizationAdmin(
                actorUserId,
                organizationId,
                newRole == OrganizationUserRole.LEAD_ORG_ADMIN
        );
        authorizationService.requireActiveUser(userId);

        OrganizationUserId id = new OrganizationUserId(userId, organizationId);
        OrganizationUser existing = organizationUserRepository.findById(id)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, ORGANIZATION_USER_NOT_FOUND));

        authorizePeerAdminChange(existing, actorUserId, userId, organizationId);
        validateAdminRoleUpdate(organizationId, userId, existing, newRole);

        long updated = saveOrConflict(
                () -> organizationUserRepository.updateRole(userId, organizationId, newRole),
                LEAD_ORG_ADMIN_EXISTS
        );
        if (updated == 0) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, ORGANIZATION_USER_NOT_FOUND);
        }
        return new OrganizationUser(id, newRole);
    }

    @Override
    @Transactional
    public void deleteOrganizationUser(@NonNull UUID userId, @NonNull UUID organizationId, @NonNull UUID actorUserId) {
        authorizeAndLockOrganizationAdmin(actorUserId, organizationId, false);

        OrganizationUserId id = new OrganizationUserId(userId, organizationId);
        OrganizationUser existing = organizationUserRepository.findById(id)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, ORGANIZATION_USER_NOT_FOUND));

        authorizePeerAdminChange(existing, actorUserId, userId, organizationId);

        if (existing.role() == OrganizationUserRole.LEAD_ORG_ADMIN) {
            throw new HttpStatusException(
                    HttpStatus.CONFLICT,
                    "Cannot remove the lead org admin. Transfer lead org admin role first"
            );
        }
        if (existing.role() == OrganizationUserRole.ORG_ADMIN
                && organizationUserRepository.isSoleActiveAdmin(organizationId, userId)) {
            throw new HttpStatusException(
                    HttpStatus.CONFLICT,
                    "Cannot remove the last remaining organization admin"
            );
        }

        long deletedCount = organizationUserRepository.removeById(id);
        if (deletedCount == 0) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, ORGANIZATION_USER_NOT_FOUND);
        }
    }

    @Override
    @Transactional
    @NonNull
    public OrganizationUser transferLeadOrgAdmin(
            @NonNull UUID organizationId,
            @NonNull UUID newLeadUserId,
            @NonNull UUID actorUserId
    ) {
        authorizeAndLockLeadOrgAdmin(actorUserId, organizationId);
        authorizationService.requireActiveUser(newLeadUserId);

        OrganizationUserId targetId = new OrganizationUserId(newLeadUserId, organizationId);
        OrganizationUser target = organizationUserRepository.findById(targetId)
                .orElseThrow(() -> new HttpStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Target user must already be a member of the organization"
                ));

        if (target.role() == OrganizationUserRole.LEAD_ORG_ADMIN) {
            return target;
        }

        // Demote current lead before promoting the new lead so the partial unique index stays valid.
        organizationUserRepository.findFirstByIdOrganizationIdAndRole(organizationId, OrganizationUserRole.LEAD_ORG_ADMIN)
                .ifPresent(currentLead -> organizationUserRepository.updateRole(
                        currentLead.id().userId(),
                        organizationId,
                        OrganizationUserRole.ORG_ADMIN
                ));

        long updated = saveOrConflict(
                () -> organizationUserRepository.updateRole(
                        newLeadUserId,
                        organizationId,
                        OrganizationUserRole.LEAD_ORG_ADMIN
                ),
                "Organization already has a lead org admin"
        );
        if (updated == 0) {
            throw new HttpStatusException(
                    HttpStatus.CONFLICT,
                    "Target member is no longer part of this organization"
            );
        }
        return new OrganizationUser(targetId, OrganizationUserRole.LEAD_ORG_ADMIN);
    }

    @Override
    @Transactional
    @NonNull
    public OrganizationEndorsement requestEndorsement(
            @NonNull UUID endorsedOrgId,
            @NonNull UUID endorsingOrgId,
            @Nullable String message,
            @NonNull UUID actorUserId
    ) {
        authorizationService.authorizeOrganizationAdmin(actorUserId, endorsedOrgId);
        if (endorsedOrgId.equals(endorsingOrgId)) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "An organization cannot endorse itself");
        }

        Organization endorsedOrg = organizationRepository.findById(endorsedOrgId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, ORGANIZATION_NOT_FOUND));
        Organization endorsingOrg = organizationRepository.findById(endorsingOrgId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, "Endorsing organization not found"));

        if (endorsedOrg.organizationType() != OrganizationType.PARTNER
                || endorsingOrg.organizationType() != OrganizationType.PARTNER) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Only partner organizations can participate in endorsements");
        }

        if (!isVerifiedAndActive(endorsingOrg)) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Endorsing organization must be verified and active");
        }

        String normalizedMessage = Text.normalize(message);
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        Optional<OrganizationEndorsement> existingOpt =
                organizationEndorsementRepository.findByEndorsingOrganizationIdAndEndorsedOrganizationId(
                        endorsingOrgId,
                        endorsedOrgId
                );

        if (existingOpt.isPresent()) {
            OrganizationEndorsement existing = existingOpt.get();
            if (existing.status() == OrganizationEndorsementStatus.PENDING
                    || existing.status() == OrganizationEndorsementStatus.APPROVED) {
                throw new HttpStatusException(
                        HttpStatus.CONFLICT,
                        "An active or pending endorsement already exists for these organizations"
                );
            }
            return saveOrConflict(
                    () -> organizationEndorsementRepository.update(existing.reopened(normalizedMessage, actorUserId, now)),
                    "An endorsement already exists for these organizations"
            );
        }

        return saveOrConflict(
                () -> organizationEndorsementRepository.save(OrganizationEndorsement.forRequest(
                        endorsingOrgId,
                        endorsedOrgId,
                        normalizedMessage,
                        actorUserId,
                        now
                )),
                "An endorsement already exists for these organizations"
        );
    }

    @Override
    @Transactional
    @NonNull
    public OrganizationEndorsement decideEndorsement(
            @NonNull UUID endorsingOrgId,
            @NonNull UUID endorsementId,
            @NonNull OrganizationEndorsementStatus newStatus,
            @Nullable String reason,
            @NonNull UUID actorUserId
    ) {
        authorizationService.authorizeOrganizationAdmin(actorUserId, endorsingOrgId);

        OrganizationEndorsement existing = organizationEndorsementRepository.findById(endorsementId)
                .filter(endorsement -> endorsement.endorsingOrganizationId().equals(endorsingOrgId))
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, "Organization endorsement not found"));

        Set<OrganizationEndorsementStatus> allowedTargets =
                VALID_ENDORSEMENT_TRANSITIONS.getOrDefault(existing.status(), Set.of());
        if (!allowedTargets.contains(newStatus)) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid endorsement status transition from " + existing.status() + " to " + newStatus
            );
        }

        if (newStatus == OrganizationEndorsementStatus.APPROVED) {
            Organization endorsingOrg = organizationRepository.findById(endorsingOrgId)
                    .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, ORGANIZATION_NOT_FOUND));
            if (endorsingOrg.organizationType() != OrganizationType.PARTNER || !isVerifiedAndActive(endorsingOrg)) {
                throw new HttpStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Endorsing organization must be verified and active"
                );
            }
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        return organizationEndorsementRepository.update(
                existing.decided(newStatus, Text.normalize(reason), actorUserId, now)
        );
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public List<OrganizationEndorsement> getEndorsementsForOrganization(
            @NonNull UUID organizationId,
            @NonNull UUID actorUserId
    ) {
        User actor = authorizationService.requireActor(actorUserId);
        Organization organization = organizationRepository.findById(organizationId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, ORGANIZATION_NOT_FOUND));

        boolean isPrivilegedViewer = actor.role().hasPermission(Permission.SYSTEM_ADMIN)
                || organizationUserRepository.existsById(new OrganizationUserId(actorUserId, organizationId));
        if (isPrivilegedViewer) {
            return organizationEndorsementRepository.findByEndorsedOrganizationIdOrderByCreatedAtDesc(organizationId);
        }
        if (AuthorizationService.isPubliclyVisible(organization)) {
            return organizationEndorsementRepository.findByEndorsedOrganizationIdAndStatusOrderByCreatedAtDesc(
                    organizationId,
                    OrganizationEndorsementStatus.APPROVED
            );
        }
        throw new HttpStatusException(HttpStatus.NOT_FOUND, ORGANIZATION_NOT_FOUND);
    }

    private void authorizeAndLockOrganizationAdmin(
            UUID actorUserId,
            UUID organizationId,
            boolean requireLeadOrgAdmin
    ) {
        authorizeOrganizationUserMutation(actorUserId, organizationId, requireLeadOrgAdmin);
        lockOrganizationOrThrow(organizationId);
        // Re-check under the row lock so concurrent role changes cannot outlive the pre-lock check.
        authorizeOrganizationUserMutation(actorUserId, organizationId, requireLeadOrgAdmin);
    }

    private void authorizeOrganizationUserMutation(
            UUID actorUserId,
            UUID organizationId,
            boolean requireLeadOrgAdmin
    ) {
        if (requireLeadOrgAdmin) {
            authorizationService.authorizeLeadOrgAdmin(actorUserId, organizationId);
        } else {
            authorizationService.authorizeOrganizationAdmin(actorUserId, organizationId);
        }
    }

    private void authorizeAndLockLeadOrgAdmin(UUID actorUserId, UUID organizationId) {
        authorizationService.authorizeLeadOrgAdmin(actorUserId, organizationId);
        lockOrganizationOrThrow(organizationId);
        // Re-check under the row lock so concurrent ownership transfers fail once the actor loses lead role.
        authorizationService.authorizeLeadOrgAdmin(actorUserId, organizationId);
    }

    private void lockOrganizationOrThrow(UUID organizationId) {
        organizationRepository.lockByIdForUpdate(organizationId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, ORGANIZATION_NOT_FOUND));
    }

    private OrganizationUserRole resolveRoleForNewMember(
            UUID organizationId,
            OrganizationUserRole requestedRole,
            UUID actorUserId
    ) {
        if (!requestedRole.isAdmin()) {
            return requestedRole;
        }
        boolean hasLeadAdmin = organizationUserRepository.existsByIdOrganizationIdAndRole(
                organizationId,
                OrganizationUserRole.LEAD_ORG_ADMIN
        );
        if (requestedRole == OrganizationUserRole.LEAD_ORG_ADMIN) {
            if (hasLeadAdmin) {
                throw new HttpStatusException(HttpStatus.CONFLICT, LEAD_ORG_ADMIN_EXISTS);
            }
            return OrganizationUserRole.LEAD_ORG_ADMIN;
        }
        if (!hasLeadAdmin && authorizationService.isSystemAdmin(actorUserId)) {
            return OrganizationUserRole.LEAD_ORG_ADMIN;
        }
        return OrganizationUserRole.ORG_ADMIN;
    }

    private void authorizePeerAdminChange(
            OrganizationUser existing,
            UUID actorUserId,
            UUID targetUserId,
            UUID organizationId
    ) {
        if (existing.role().isAdmin() && !actorUserId.equals(targetUserId)) {
            authorizationService.authorizeLeadOrgAdmin(actorUserId, organizationId);
        }
    }

    private void validateAdminRoleUpdate(
            UUID organizationId,
            UUID userId,
            OrganizationUser existing,
            OrganizationUserRole newRole
    ) {
        if (existing.role() == OrganizationUserRole.LEAD_ORG_ADMIN && newRole != OrganizationUserRole.LEAD_ORG_ADMIN) {
            throw new HttpStatusException(
                    HttpStatus.CONFLICT,
                    "Cannot demote the lead org admin. Transfer lead org admin role first"
            );
        }
        if (existing.role() == OrganizationUserRole.ORG_ADMIN
                && !newRole.isAdmin()
                && organizationUserRepository.isSoleActiveAdmin(organizationId, userId)) {
            throw new HttpStatusException(
                    HttpStatus.CONFLICT,
                    "Cannot demote the last remaining organization admin"
            );
        }
        if (newRole == OrganizationUserRole.LEAD_ORG_ADMIN && existing.role() != OrganizationUserRole.LEAD_ORG_ADMIN) {
            Optional<OrganizationUser> currentLead = organizationUserRepository.findFirstByIdOrganizationIdAndRole(
                    organizationId,
                    OrganizationUserRole.LEAD_ORG_ADMIN
            );
            if (currentLead.isPresent() && !currentLead.get().id().userId().equals(userId)) {
                throw new HttpStatusException(HttpStatus.CONFLICT, LEAD_ORG_ADMIN_EXISTS);
            }
        }
    }

    private void validateParentChange(
            UUID organizationId,
            @Nullable UUID currentParentId,
            @Nullable UUID newParentId,
            UUID actorUserId
    ) {
        if (newParentId == null) {
            return;
        }
        if (newParentId.equals(organizationId)) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "An organization cannot be its own parent");
        }
        if (newParentId.equals(currentParentId)) {
            return;
        }
        authorizationService.authorizeOrganizationAdmin(actorUserId, newParentId);
        if (!organizationRepository.existsById(newParentId)) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, PARENT_NOT_FOUND);
        }
        if (organizationRepository.isAncestor(organizationId, newParentId)) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "An organization cannot be moved under one of its descendants"
            );
        }
    }

    @Nullable
    private String normalizeAndValidateSlug(@Nullable String rawSlug) {
        String normalized = Text.normalize(rawSlug);
        if (normalized == null) {
            return null;
        }
        String lowercased = normalized.toLowerCase(Locale.ROOT);
        if (lowercased.length() > MAX_SLUG_LENGTH || !isValidSlug(lowercased)) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Organization slug must contain only lowercase letters, numbers, and single hyphens"
            );
        }
        return lowercased;
    }

    private static boolean isValidSlug(String slug) {
        return !slug.isEmpty()
                && !slug.startsWith("-")
                && !slug.endsWith("-")
                && !slug.contains("--")
                && slug.chars().allMatch(DefaultOrganizationService::isSlugChar);
    }

    private static boolean isSlugChar(int ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '-';
    }

    private static OrganizationProfile normalizedProfile(@Nullable String normalizedSlug, Organization organization) {
        return new OrganizationProfile(
                normalizedSlug,
                Text.normalize(organization.description()),
                Text.normalize(organization.contactEmail()),
                Text.normalize(organization.contactPhone())
        );
    }

    private <T> T saveOrConflict(Supplier<T> action, String conflictMessage) {
        try {
            return action.get();
        } catch (DataAccessException ex) {
            if (SqlErrors.hasSqlState(ex, "23505")) {
                throw new HttpStatusException(HttpStatus.CONFLICT, conflictMessage);
            }
            throw ex;
        }
    }

    private static boolean isVerifiedAndActive(Organization organization) {
        return organization.verificationStatus() == VerificationStatus.VERIFIED
                && (organization.verificationExpiresAt() == null
                        || organization.verificationExpiresAt().isAfter(OffsetDateTime.now(ZoneOffset.UTC)));
    }
}
