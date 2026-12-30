package lol.pbu.kaiju.moderation;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.TransactionDefinition;
import io.micronaut.transaction.TransactionDefinition.Propagation;
import io.micronaut.transaction.TransactionOperations;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.audit.AuditAction;
import lol.pbu.kaiju.audit.AuditService;
import lol.pbu.kaiju.boundary.Boundary;
import lol.pbu.kaiju.location.Location;
import lol.pbu.kaiju.moderation.ModerationRepository.DueEscalationCandidate;
import lol.pbu.kaiju.moderation.ModerationRepository.LockedEscalationProject;
import lol.pbu.kaiju.moderation.ModerationRepository.OrgRegionCandidate;
import lol.pbu.kaiju.notification.NotificationService;
import lol.pbu.kaiju.organization.Organization;
import lol.pbu.kaiju.organization.OrganizationRepository;
import lol.pbu.kaiju.organization.OrganizationType;
import lol.pbu.kaiju.organization.VerificationStatus;
import lol.pbu.kaiju.project.Project;
import lol.pbu.kaiju.project.ProjectRepository;
import lol.pbu.kaiju.project.ProjectStatus;
import lol.pbu.kaiju.region.AdministrativeRegion;
import lol.pbu.kaiju.region.AdministrativeRegionRepository;
import lol.pbu.kaiju.region.AdministrativeRegionService;
import lol.pbu.kaiju.region.RegionSpecialist;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.shared.SpatialMappingService;
import lol.pbu.kaiju.shared.Text;
import lol.pbu.kaiju.user.User;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.locationtech.jts.geom.Point;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Coordinates project approvals, rejections, organization verification, moderation assignment,
 * SLA escalation, and public regional contact routing.
 */
@Singleton
public class ModerationService {

    private static final Logger LOG = LoggerFactory.getLogger(ModerationService.class);
    private static final int MAX_REJECTION_REASON_LENGTH = 1000;
    private static final int MAX_PARENT_HOPS = 10;
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\u0000-\\u0009\\u000B-\\u001F\\u007F-\\u009F]+");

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

    private final ModerationProperties properties;
    private final ModerationRepository moderationRepository;
    private final ProjectRepository projectRepository;
    private final OrganizationRepository organizationRepository;
    private final AdministrativeRegionRepository administrativeRegionRepository;
    private final AdministrativeRegionService administrativeRegionService;
    private final AuthorizationService authorizationService;
    private final SpatialMappingService spatialMappingService;
    private final AuditService auditService;
    private final NotificationService notificationService;
    private final TransactionOperations<Connection> transactionOperations;

    @SuppressWarnings("java:S107")
    public ModerationService(
            ModerationProperties properties,
            ModerationRepository moderationRepository,
            ProjectRepository projectRepository,
            OrganizationRepository organizationRepository,
            AdministrativeRegionRepository administrativeRegionRepository,
            AdministrativeRegionService administrativeRegionService,
            AuthorizationService authorizationService,
            SpatialMappingService spatialMappingService,
            AuditService auditService,
            NotificationService notificationService,
            TransactionOperations<Connection> transactionOperations
    ) {
        this.properties = properties;
        this.moderationRepository = moderationRepository;
        this.projectRepository = projectRepository;
        this.organizationRepository = organizationRepository;
        this.administrativeRegionRepository = administrativeRegionRepository;
        this.administrativeRegionService = administrativeRegionService;
        this.authorizationService = authorizationService;
        this.spatialMappingService = spatialMappingService;
        this.auditService = auditService;
        this.notificationService = notificationService;
        this.transactionOperations = transactionOperations;
    }

    @NonNull
    public Duration tier1Window() {
        return properties.tier1Window();
    }

    @Transactional
    @NonNull
    public Project approveProject(@NonNull UUID projectId, @NonNull UUID actorUserId) {
        authorizationService.authorizeRegionalAdminApproval(actorUserId, projectId);
        projectRepository.lockByIdForUpdate(projectId);
        User actor = authorizationService.authorizeRegionalAdminApproval(actorUserId, projectId);

        Project existing = projectRepository.findByIdAndDeletedAtIsNull(projectId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, "Project not found"));

        if (existing.status() != ProjectStatus.PENDING && existing.status() != ProjectStatus.PENDING_UPDATE) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Only PENDING or PENDING_UPDATE projects can be approved");
        }

        Project approved = projectRepository.update(existing.withApproved());
        auditService.recordProjectAudit(approved, actor, AuditAction.APPROVED);
        return approved.withoutOrganizationLocations();
    }

    @Transactional
    @NonNull
    public Project rejectProject(
            @NonNull UUID projectId,
            @Nullable String reason,
            @NonNull UUID actorUserId
    ) {
        authorizationService.authorizeRegionalAdminApproval(actorUserId, projectId);
        String normalizedReason = normalizeRejectionReason(reason);
        projectRepository.lockByIdForUpdate(projectId);
        User actor = authorizationService.authorizeRegionalAdminApproval(actorUserId, projectId);

        Project existing = projectRepository.findByIdAndDeletedAtIsNull(projectId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, "Project not found"));

        if (existing.status() == ProjectStatus.DRAFT || existing.status() == ProjectStatus.REJECTED) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Cannot reject a project in " + existing.status() + " status"
            );
        }

        ProjectStatus previousStatus = existing.status();
        Project rejected = projectRepository.update(existing.withRejected(normalizedReason));
        auditService.recordProjectAudit(rejected, actor, AuditAction.REJECTED, normalizedReason);

        OffsetDateTime nowUtc = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        List<String> cancelledVolunteerEmails =
                moderationRepository.cancelUpcomingSignupsForProject(projectId, nowUtc);
        if (previousStatus != ProjectStatus.PENDING || !cancelledVolunteerEmails.isEmpty()) {
            notificationService.queueActiveProjectRejectionNotices(
                    rejected,
                    normalizedReason,
                    cancelledVolunteerEmails
            );
        }
        return rejected.withoutOrganizationLocations();
    }

    @Transactional
    @NonNull
    public Organization updateOrganizationVerificationStatus(
            @NonNull UUID organizationId,
            @NonNull VerificationStatus newStatus,
            @Nullable String reason,
            @NonNull UUID actorUserId
    ) {
        authorizationService.authorizeOrganizationVerification(actorUserId, organizationId);
        String normalizedReason = Text.normalize(reason);
        organizationRepository.lockByIdForUpdate(organizationId);
        User actor = authorizationService.authorizeOrganizationVerification(actorUserId, organizationId);

        Organization existing = organizationRepository.findById(organizationId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, "Organization not found"));

        if (existing.organizationType() == OrganizationType.PERSONAL_WORKSPACE) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Personal workspaces cannot be verified");
        }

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

        Organization saved = organizationRepository.update(existing.withVerificationStatus(newStatus));
        auditService.recordOrganizationAudit(saved, actor, currentStatus.name(), newStatus.name(), normalizedReason);
        notificationService.queueOrgEndorsementNotices(saved, currentStatus, newStatus, normalizedReason);
        return authorizationService.canViewOrganizationForActor(actor, saved)
                ? saved
                : saved.withLocations(null);
    }

    @Transactional(readOnly = true)
    @NonNull
    public ModerationAssignment resolveSubmissionAssignment(
            @Nullable UUID organizationId,
            @Nullable AdministrativeRegion explicitRegion,
            @Nullable List<Location> locations,
            @Nullable List<Boundary> boundaries,
            @NonNull OffsetDateTime nowUtc
    ) {
        if (explicitRegion != null) {
            return new ModerationAssignment(
                    explicitRegion,
                    ModerationTier.TIER_1,
                    nowUtc.plus(properties.tier1Window())
            );
        }

        if (locations != null && !locations.isEmpty()) {
            return resolvePhysicalAssignment(locations, boundaries, nowUtc);
        }

        return resolveVirtualAssignment(organizationId, boundaries, nowUtc);
    }

    private ModerationAssignment resolvePhysicalAssignment(
            List<Location> locations,
            @Nullable List<Boundary> boundaries,
            OffsetDateTime nowUtc
    ) {
        List<Point> points = locations.stream()
                .map(loc -> loc != null ? loc.geom() : null)
                .toList();
        Optional<byte[]> multiPointWkb = spatialMappingService.buildMultiPointWkb(points);
        if (multiPointWkb.isEmpty()) {
            return new ModerationAssignment(null, ModerationTier.HQ, null);
        }
        byte[] boundaryWkb = buildBoundaryWkbOrNull(boundaries);
        if (hasInvalidBoundaryInput(boundaries, boundaryWkb)) {
            return new ModerationAssignment(null, ModerationTier.HQ, null);
        }
        return moderationRepository.findAutoAssignedRegionForPhysicalProject(multiPointWkb.get(), boundaryWkb)
                .flatMap(regionId -> buildTier1Assignment(regionId, nowUtc))
                .orElseGet(() -> new ModerationAssignment(null, ModerationTier.HQ, null));
    }

    private ModerationAssignment resolveVirtualAssignment(
            @Nullable UUID organizationId,
            @Nullable List<Boundary> boundaries,
            OffsetDateTime nowUtc
    ) {
        byte[] boundaryWkb = buildBoundaryWkbOrNull(boundaries);
        if (hasInvalidBoundaryInput(boundaries, boundaryWkb)) {
            return new ModerationAssignment(null, ModerationTier.HQ, null);
        }

        Optional<OrgRegionCandidate> orgCandidate = resolveCoveringOrgCandidate(organizationId, boundaryWkb);
        if (orgCandidate.isPresent() && orgCandidate.get().hasActiveDirector()) {
            Optional<ModerationAssignment> directOrgAssignment =
                    buildTier1Assignment(orgCandidate.get().regionId(), nowUtc);
            if (directOrgAssignment.isPresent()) {
                return directOrgAssignment.get();
            }
        }

        if (boundaryWkb != null) {
            Optional<ModerationAssignment> boundaryDirectorAssignment = moderationRepository
                    .findAutoAssignedDirectorRegionForVirtualBoundaries(boundaryWkb)
                    .flatMap(regionId -> buildTier1Assignment(regionId, nowUtc));
            if (boundaryDirectorAssignment.isPresent()) {
                return boundaryDirectorAssignment.get();
            }
        }

        return orgCandidate
                .map(OrgRegionCandidate::regionId)
                .flatMap(administrativeRegionRepository::findById)
                .map(region -> new ModerationAssignment(region, ModerationTier.HQ, null))
                .orElseGet(() -> new ModerationAssignment(null, ModerationTier.HQ, null));
    }

    private Optional<OrgRegionCandidate> resolveCoveringOrgCandidate(
            @Nullable UUID organizationId,
            byte @Nullable [] boundaryWkb
    ) {
        if (organizationId == null) {
            return Optional.empty();
        }
        Optional<OrgRegionCandidate> candidateOpt =
                moderationRepository.findAutoAssignedRegionForOrganization(organizationId);
        if (candidateOpt.isEmpty()) {
            return Optional.empty();
        }
        OrgRegionCandidate candidate = candidateOpt.get();
        if (boundaryWkb != null
                && !moderationRepository.areAllBoundariesCoveredByRegion(candidate.regionId(), boundaryWkb)) {
            return Optional.empty();
        }
        return Optional.of(candidate);
    }

    private Optional<ModerationAssignment> buildTier1Assignment(UUID regionId, OffsetDateTime nowUtc) {
        return administrativeRegionRepository.findById(regionId)
                .map(region -> new ModerationAssignment(
                        region,
                        ModerationTier.TIER_1,
                        nowUtc.plus(properties.tier1Window())
                ));
    }

    private static boolean hasInvalidBoundaryInput(@Nullable List<Boundary> boundaries, byte @Nullable [] boundaryWkb) {
        return boundaries != null && !boundaries.isEmpty() && boundaryWkb == null;
    }

    private byte @Nullable [] buildBoundaryWkbOrNull(@Nullable List<Boundary> boundaries) {
        if (boundaries == null || boundaries.isEmpty()) {
            return null;
        }
        return spatialMappingService.buildMultiPolygonWkb(
                boundaries.stream()
                        .map(boundary -> boundary != null ? boundary.geom() : null)
                        .toList()
        ).orElse(null);
    }

    public int processDueEscalations() {
        return processDueEscalations(
                OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS),
                properties.escalationBatchSize(),
                properties.escalationMaxBatches()
        );
    }

    public int processDueEscalations(@NonNull OffsetDateTime nowUtc, int batchSize, int maxBatches) {
        if (batchSize <= 0 || maxBatches <= 0) {
            return 0;
        }
        OffsetDateTime utcNow = nowUtc.withOffsetSameInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        OffsetDateTime afterDeadline = null;
        UUID afterProjectId = null;
        int escalatedCount = 0;

        boolean hasMore = true;
        for (int batch = 0; batch < maxBatches && hasMore; batch++) {
            List<DueEscalationCandidate> candidates = moderationRepository.findDueEscalationCandidates(
                    utcNow,
                    afterDeadline,
                    afterProjectId,
                    batchSize
            );
            if (candidates.isEmpty()) {
                break;
            }
            escalatedCount += (int) candidates.stream()
                    .filter(candidate -> escalateCandidateSafely(candidate, utcNow))
                    .count();
            if (candidates.size() < batchSize) {
                hasMore = false;
            } else {
                DueEscalationCandidate last = candidates.getLast();
                afterDeadline = last.escalationDeadlineAt();
                afterProjectId = last.projectId();
            }
        }
        return escalatedCount;
    }

    @Transactional(readOnly = true)
    @NonNull
    public ContactRoute routeContact(@Nullable Double lat, @Nullable Double lon) {
        if ((lat == null) != (lon == null)) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Both lat and lon must be provided together.");
        }
        if (lat == null) {
            return ContactRoute.hq();
        }
        if (!Double.isFinite(lat)
                || !Double.isFinite(lon)
                || lat < -90.0d
                || lat > 90.0d
                || lon < -180.0d
                || lon > 180.0d) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Coordinates out of WGS84 bounds: latitude must be in [-90, 90] and longitude in [-180, 180]."
            );
        }
        List<RegionSpecialist> specialists = administrativeRegionService.findNearestSpecialists(lat, lon, 1);
        if (specialists.isEmpty()) {
            return ContactRoute.hq();
        }
        RegionSpecialist first = specialists.getFirst();
        return ContactRoute.regional(
                first.regionId(),
                first.regionName(),
                first.regionLevel(),
                first.distanceMeters(),
                first.distanceMeters() == 0.0d
        );
    }

    private boolean escalateCandidateSafely(DueEscalationCandidate candidate, OffsetDateTime nowUtc) {
        try {
            return Boolean.TRUE.equals(transactionOperations.execute(
                    TransactionDefinition.of(Propagation.REQUIRES_NEW),
                    status -> escalateSingleProject(candidate.projectId(), nowUtc)
            ));
        } catch (Exception ex) {
            LOG.error("Failed escalating moderation for project {}: {}", candidate.projectId(), ex.getMessage(), ex);
            return false;
        }
    }

    private boolean escalateSingleProject(UUID projectId, OffsetDateTime nowUtc) {
        Optional<LockedEscalationProject> lockedOpt = moderationRepository.lockDueProjectForEscalation(projectId, nowUtc);
        if (lockedOpt.isEmpty()) {
            return false;
        }
        LockedEscalationProject locked = lockedOpt.get();
        Project project = projectRepository.findByIdAndDeletedAtIsNull(projectId).orElse(null);
        if (project == null || (project.status() != ProjectStatus.PENDING && project.status() != ProjectStatus.PENDING_UPDATE)) {
            return false;
        }

        String fromTier = locked.moderationTier() != null ? locked.moderationTier().name() : "UNASSIGNED";
        boolean isVirtual = project.locations() == null || project.locations().isEmpty();
        if (locked.moderationTier() == ModerationTier.TIER_1 || locked.moderationTier() == null) {
            Optional<AdministrativeRegion> nextAncestor = findEscalationTargetRegion(
                    locked.managingRegionId(),
                    project,
                    isVirtual
            );
            if (nextAncestor.isPresent()) {
                AdministrativeRegion ancestor = nextAncestor.get();
                OffsetDateTime nextDeadline = nowUtc.plus(properties.tier2Window());
                int updated = moderationRepository.applyEscalationUpdate(
                        projectId,
                        ancestor.id(),
                        ModerationTier.TIER_2,
                        nextDeadline,
                        nowUtc
                );
                if (updated > 0) {
                    String targetRegionName = Objects.requireNonNullElse(
                            Text.normalize(ancestor.name()),
                            "Assigned Region"
                    );
                    auditService.recordSystemProjectAudit(
                            project,
                            AuditAction.ESCALATED,
                            "Escalated from " + fromTier + " to TIER_2 (" + targetRegionName + ")",
                            nowUtc
                    );
                    String dedupeToken = "ESC:TIER_2:" + ancestor.id() + ":" + nowUtc.toEpochSecond();
                    notificationService.queueReviewAssignmentNotices(project, ancestor, true, dedupeToken);
                    return true;
                }
                return false;
            }
        }

        int updated = moderationRepository.applyEscalationUpdate(
                projectId,
                locked.managingRegionId(),
                ModerationTier.HQ,
                null,
                nowUtc
        );
        if (updated > 0) {
            auditService.recordSystemProjectAudit(
                    project,
                    AuditAction.ESCALATED,
                    "Escalated from " + fromTier + " to HQ",
                    nowUtc
            );
            String dedupeToken = "ESC:HQ:" + nowUtc.toEpochSecond();
            notificationService.queueHqReviewAssignmentNotices(project, true, dedupeToken);
            return true;
        }
        return false;
    }

    private Optional<AdministrativeRegion> findEscalationTargetRegion(
            @Nullable UUID currentRegionId,
            Project project,
            boolean isVirtual
    ) {
        if (currentRegionId == null) {
            return Optional.empty();
        }
        AdministrativeRegion currentRegion = administrativeRegionRepository.findById(currentRegionId).orElse(null);
        if (currentRegion == null) {
            return Optional.empty();
        }
        Set<UUID> visited = new HashSet<>();
        visited.add(currentRegionId);
        Optional<AdministrativeRegion> ancestorOpt =
                nextUnvisitedAncestor(currentRegion.parentRegionId(), visited);

        boolean hasBoundaries = project.boundaries() != null && !project.boundaries().isEmpty();
        for (int depth = 0; depth < MAX_PARENT_HOPS && ancestorOpt.isPresent(); depth++) {
            AdministrativeRegion ancestor = ancestorOpt.get();
            boolean hasReviewer = moderationRepository.hasActiveReviewer(ancestor.id(), isVirtual);
            boolean spatialOk = (isVirtual || authorizationService.areAllLocationsInRegion(project, ancestor.id()))
                    && (!hasBoundaries || authorizationService.areAllBoundariesInRegion(project, ancestor.id()));
            if (hasReviewer && spatialOk) {
                return Optional.of(ancestor);
            }
            ancestorOpt = depth + 1 < MAX_PARENT_HOPS
                    ? nextUnvisitedAncestor(ancestor.parentRegionId(), visited)
                    : Optional.empty();
        }
        return Optional.empty();
    }

    private Optional<AdministrativeRegion> nextUnvisitedAncestor(
            @Nullable UUID candidateId,
            Set<UUID> visited
    ) {
        if (candidateId == null || !visited.add(candidateId)) {
            return Optional.empty();
        }
        return administrativeRegionRepository.findById(candidateId);
    }

    private static String normalizeRejectionReason(@Nullable String rawReason) {
        if (rawReason == null) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Rejection reason is required.");
        }
        String lineNormalized = rawReason
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .replace('\t', ' ');
        String withoutControlChars = CONTROL_CHARS.matcher(lineNormalized).replaceAll("");
        String normalized = Text.normalize(withoutControlChars);
        if (normalized == null || normalized.length() > MAX_REJECTION_REASON_LENGTH) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Rejection reason must be between 1 and " + MAX_REJECTION_REASON_LENGTH + " characters."
            );
        }
        return normalized;
    }
}
