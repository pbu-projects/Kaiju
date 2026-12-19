package lol.pbu.kaiju.organization;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.audit.AuditService;
import lol.pbu.kaiju.notification.NotificationService;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.shared.PublicUrls;
import lol.pbu.kaiju.user.User;
import lol.pbu.kaiju.user.UserRepository;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Singleton
public class DefaultOrganizationService implements OrganizationService {

    private static final String ORGANIZATION_NOT_FOUND = "Organization not found";
    private static final String INVALID_WEBSITE_URL_MESSAGE = "Organization website URL must be a valid public http or https URL";
    private static final String INVALID_LOGO_URL_MESSAGE = "Organization logo URL must be a valid public http or https URL";
    private static final int MAX_WEBSITE_URL_LENGTH = 255;
    private static final int MAX_LOGO_URL_LENGTH = 500;

    private static final Map<VerificationStatus, Set<VerificationStatus>> VALID_STATUS_TRANSITIONS = Map.of(
            VerificationStatus.UNVERIFIED, Set.of(
                    VerificationStatus.PENDING_REVIEW,
                    VerificationStatus.VERIFIED,
                    VerificationStatus.SUSPENDED,
                    VerificationStatus.REVOKED
            ),
            VerificationStatus.PENDING_REVIEW, Set.of(
                    VerificationStatus.UNVERIFIED,
                    VerificationStatus.VERIFIED,
                    VerificationStatus.SUSPENDED,
                    VerificationStatus.REVOKED
            ),
            VerificationStatus.VERIFIED, Set.of(
                    VerificationStatus.PENDING_REVIEW,
                    VerificationStatus.SUSPENDED,
                    VerificationStatus.REVOKED
            ),
            VerificationStatus.SUSPENDED, Set.of(
                    VerificationStatus.PENDING_REVIEW,
                    VerificationStatus.VERIFIED,
                    VerificationStatus.REVOKED
            ),
            VerificationStatus.REVOKED, Set.of()
    );

    private final OrganizationRepository organizationRepository;
    private final UserRepository userRepository;
    private final AuthorizationService authorizationService;
    private final AuditService auditService;
    private final NotificationService notificationService;

    public DefaultOrganizationService(
            OrganizationRepository organizationRepository,
            UserRepository userRepository,
            AuthorizationService authorizationService,
            AuditService auditService,
            NotificationService notificationService
    ) {
        this.organizationRepository = organizationRepository;
        this.userRepository = userRepository;
        this.authorizationService = authorizationService;
        this.auditService = auditService;
        this.notificationService = notificationService;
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

        if (organization.parentId() != null && !organizationRepository.existsById(organization.parentId())) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Parent organization does not exist");
        }

        Organization toSave = organization.withCreationDetails(
                normalizedWebsiteUrl,
                normalizedLogoUrl,
                VerificationStatus.UNVERIFIED,
                organization.locations() != null ? organization.locations() : List.of()
        );
        return organizationRepository.save(toSave);
    }

    @Override
    @Transactional
    @NonNull
    public Organization updateOrganization(@NonNull UUID id, @NonNull Organization organization, @NonNull UUID actorUserId) {
        authorizationService.authorizeOrganizationUpdate(actorUserId, id);

        Organization existing = organizationRepository.findById(id)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, ORGANIZATION_NOT_FOUND));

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

        UUID parentId = organization.parentId();
        if (parentId != null) {
            if (parentId.equals(id)) {
                throw new HttpStatusException(HttpStatus.BAD_REQUEST, "An organization cannot be its own parent");
            }
            if (!organizationRepository.existsById(parentId)) {
                throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Parent organization does not exist");
            }
        }

        Organization toUpdate = existing.withUpdatedDetails(
                organization,
                normalizedWebsiteUrl,
                normalizedLogoUrl,
                parentId
        );
        return organizationRepository.update(toUpdate);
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
    @Transactional
    @NonNull
    public Organization updateVerificationStatus(
            @NonNull UUID id,
            @NonNull VerificationStatus newStatus,
            @Nullable String reason,
            @NonNull UUID actorUserId
    ) {
        User actor = authorizationService.authorizeOrganizationVerification(actorUserId);

        Organization existing = organizationRepository.findById(id)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, ORGANIZATION_NOT_FOUND));

        VerificationStatus currentStatus = existing.verificationStatus() != null
                ? existing.verificationStatus()
                : VerificationStatus.UNVERIFIED;

        Set<VerificationStatus> allowedTargets = VALID_STATUS_TRANSITIONS.getOrDefault(currentStatus, Set.of());
        if (!allowedTargets.contains(newStatus)) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid verification status transition from " + currentStatus + " to " + newStatus
            );
        }

        Organization updated = existing.withVerificationStatus(newStatus);
        Organization saved = organizationRepository.update(updated);
        auditService.recordOrganizationAudit(saved, actor, currentStatus.name(), newStatus.name(), reason);
        notificationService.queueOrgEndorsementNotices(saved, currentStatus, newStatus, reason);
        return saved;
    }
}
