package lol.pbu.kaiju.project;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.TransactionDefinition;
import io.micronaut.transaction.TransactionOperations;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.audit.AuditAction;
import lol.pbu.kaiju.audit.AuditService;
import lol.pbu.kaiju.boundary.Boundary;
import lol.pbu.kaiju.boundary.BoundaryService;
import lol.pbu.kaiju.moderation.ModerationAssignment;
import lol.pbu.kaiju.moderation.ModerationService;
import lol.pbu.kaiju.moderation.ModerationTier;
import lol.pbu.kaiju.notification.NotificationService;
import lol.pbu.kaiju.organization.Organization;
import lol.pbu.kaiju.project.ProjectRelationService.PreparedRelations;
import lol.pbu.kaiju.project.ProjectRelationService.SyncedRelations;
import lol.pbu.kaiju.region.AdministrativeRegion;
import lol.pbu.kaiju.security.AuthorizationService.CreationAuthority;
import lol.pbu.kaiju.shared.PublicUrls;
import lol.pbu.kaiju.shared.SpatialMappingService;
import lol.pbu.kaiju.shared.Text;
import lol.pbu.kaiju.user.User;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.locationtech.jts.geom.Point;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

import java.sql.Connection;
import java.sql.SQLException;
import java.text.Normalizer;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

@Singleton
public class DefaultProjectService implements ProjectService {

    private static final String SLUG_ALREADY_IN_USE = "Project slug is already in use";
    private static final String INVALID_IMAGE_URL_MESSAGE = "Project image URL must be a valid public https URL";
    private static final String SQL_STATE_UNIQUE_VIOLATION = PSQLState.UNIQUE_VIOLATION.getState();
    private static final String SLUG_UNIQUE_INDEX = "uq_projects_slug_active";
    private static final int MAX_SLUG_LENGTH = 200;
    private static final int AUTO_SLUG_BASE_MAX_LENGTH = 180;
    private static final int MAX_AUTO_SLUG_ATTEMPTS = 5;
    private static final int RANDOM_SLUG_RETRY_THRESHOLD = 2;
    private static final int MAX_IMAGE_URL_LENGTH = 500;
    private static final int MAX_CANCELLATION_MESSAGE_LENGTH = 2000;

    private final ProjectRepository projectRepository;
    private final ProjectReadService projectReadService;
    private final ProjectRelationService projectRelationService;
    private final ProjectAccessService projectAccessService;
    private final AuditService auditService;
    private final NotificationService notificationService;
    private final ModerationService moderationService;
    private final TransactionOperations<Connection> transactionOperations;

    @SuppressWarnings("java:S107")
    public DefaultProjectService(
            ProjectRepository projectRepository,
            ProjectReadService projectReadService,
            ProjectRelationService projectRelationService,
            ProjectAccessService projectAccessService,
            AuditService auditService,
            NotificationService notificationService,
            ModerationService moderationService,
            TransactionOperations<Connection> transactionOperations
    ) {
        this.projectRepository = projectRepository;
        this.projectReadService = projectReadService;
        this.projectRelationService = projectRelationService;
        this.projectAccessService = projectAccessService;
        this.auditService = auditService;
        this.notificationService = notificationService;
        this.moderationService = moderationService;
        this.transactionOperations = transactionOperations;
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<Project> getProjects(@Nullable String title, @NonNull CursoredPageable pageable) {
        return projectReadService.getProjects(title, pageable);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<Project> getPublicProjects(@NonNull CursoredPageable pageable) {
        return projectReadService.getPublicProjects(pageable);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<Project> getPublicProjects(@Nullable String title, @NonNull CursoredPageable pageable) {
        return projectReadService.getPublicProjects(title, pageable);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<Project> getProjectById(@NonNull UUID id) {
        return projectReadService.getProjectById(id);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<Project> getVisibleProjectById(@NonNull UUID id, @Nullable UUID actorUserId) {
        return projectReadService.getVisibleProjectById(id, actorUserId);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<ProjectLocationsView> getProjectLocations(
            @NonNull UUID id,
            boolean upcomingOnly,
            @Nullable UUID actorUserId
    ) {
        return projectReadService.getProjectLocations(id, upcomingOnly, actorUserId);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<ProjectDetailView> getProjectDetail(
            @NonNull UUID id,
            boolean upcomingOnly,
            @Nullable UUID actorUserId
    ) {
        return projectReadService.getProjectDetail(id, upcomingOnly, actorUserId);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<ProjectDetailView> getProjectDetailBySlug(
            @NonNull String slug,
            boolean upcomingOnly,
            @Nullable UUID actorUserId
    ) {
        return projectReadService.getProjectDetailBySlug(slug, upcomingOnly, actorUserId);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Page<ProjectSearchCard> searchByLocation(
            @NonNull Point point,
            double radiusMeters,
            @Nullable ProjectSearchFilters filters,
            boolean includeCoordinates,
            @NonNull Pageable pageable
    ) {
        return projectReadService.searchByLocation(point, radiusMeters, filters, includeCoordinates, pageable);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Page<ProjectSearchCard> searchRemote(
            @Nullable ProjectSearchFilters filters,
            @NonNull Pageable pageable
    ) {
        return projectReadService.searchRemote(filters, pageable);
    }

    // Kept non-transactional so a SQLState 23505 slug race retries in a fresh transaction (25P02).
    @Override
    @NonNull
    public Project createProject(@NonNull Project project, @NonNull UUID actorUserId) {
        User actor = projectAccessService.requireActor(actorUserId);
        CreationAuthority creationAuthority = projectAccessService.authorizeProjectCreation(actor, project);

        if (project.organization() == null || project.organization().id() == null) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, ProjectAccessService.ORGANIZATION_REQUIRED);
        }
        projectAccessService.validateInitialStatus(project.status());

        String normalizedImageUrl = validateProjectDetails(project);
        Project normalizedProject = project.withImageUrl(normalizedImageUrl);
        String explicitSlug = Text.normalize(project.slug());
        if (explicitSlug != null) {
            String normalizedExplicitSlug = normalizeExplicitSlug(explicitSlug);
            try {
                return transactionOperations.execute(
                        TransactionDefinition.of(TransactionDefinition.Propagation.REQUIRES_NEW),
                        status -> executeCreateAttempt(normalizedProject, actor, creationAuthority, normalizedExplicitSlug, false)
                );
            } catch (RuntimeException ex) {
                if (isSlugUniqueViolation(ex)) {
                    throw new HttpStatusException(HttpStatus.CONFLICT, SLUG_ALREADY_IN_USE);
                }
                throw ex;
            }
        }

        for (int attempt = 0; attempt < MAX_AUTO_SLUG_ATTEMPTS; attempt++) {
            boolean useRandomSuffix = attempt >= RANDOM_SLUG_RETRY_THRESHOLD;
            try {
                return transactionOperations.execute(
                        TransactionDefinition.of(TransactionDefinition.Propagation.REQUIRES_NEW),
                        status -> executeCreateAttempt(normalizedProject, actor, creationAuthority, null, useRandomSuffix)
                );
            } catch (RuntimeException ex) {
                if (!isSlugUniqueViolation(ex)) {
                    throw ex;
                }
            }
        }
        throw new HttpStatusException(HttpStatus.CONFLICT, SLUG_ALREADY_IN_USE);
    }

    private Project executeCreateAttempt(
            Project project,
            User actor,
            CreationAuthority creationAuthority,
            @Nullable String explicitSlug,
            boolean useRandomAutoSuffix
    ) {
        PreparedRelations prepared = projectRelationService.prepareForCreate(project);
        ProjectStatus requestedStatus = project.status() != null ? project.status() : ProjectStatus.DRAFT;

        Organization org = projectAccessService.resolveOrganizationForCreate(project, actor);
        AdministrativeRegion managingRegion = projectAccessService.resolveManagingRegion(project, org.id(), actor);
        String resolvedSlug = resolveSlugForCreate(project.title(), explicitSlug, useRandomAutoSuffix);

        Project candidate = project.withCreationDetails(
                org,
                managingRegion,
                requestedStatus,
                OffsetDateTime.now(ZoneOffset.UTC),
                prepared.locations(),
                prepared.boundaries(),
                resolvedSlug,
                List.of()
        );

        ProjectStatus initialStatus = projectAccessService.evaluateProjectCreationByUser(actor, candidate, creationAuthority);
        Project toSave = candidate.withStatus(initialStatus);
        ModerationAssignment assignment = null;
        if (isPendingStatus(initialStatus)) {
            assignment = moderationService.resolveSubmissionAssignment(
                    org.id(),
                    managingRegion,
                    prepared.locations(),
                    prepared.boundaries(),
                    OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
            );
            toSave = toSave.withModerationState(
                    assignment.managingRegion(),
                    null,
                    assignment.tier(),
                    assignment.escalationDeadlineAt(),
                    null
            );
        }
        Project saved = projectRepository.save(toSave);
        SyncedRelations synced = projectRelationService.syncRelations(saved.id(), project, prepared);
        Project created = saved
                .withLocations(synced.locations())
                .withBoundaries(synced.boundaries())
                .withContributions(synced.contributions());
        auditService.recordProjectAudit(created, actor, AuditAction.CREATED);
        if (assignment != null) {
            queueAssignmentNotifications(created, assignment, false);
        }
        return created;
    }

    @Override
    @Transactional
    @NonNull
    public Project updateProject(@NonNull UUID id, @NonNull Project project, @NonNull UUID actorUserId) {
        User actor = projectAccessService.requireActor(actorUserId);
        projectRepository.lockByIdForUpdate(id);
        Project existing = projectAccessService.requireModifiableProject(
                projectRepository.findById(id).orElse(null),
                actor,
                "You do not have permission to modify this project"
        );
        String normalizedImageUrl = validateProjectDetails(project);
        Project normalizedProject = project.withImageUrl(normalizedImageUrl);

        Organization targetOrg = projectAccessService.resolveTargetOrganization(actor, existing, normalizedProject);
        UUID existingOrgId = existing.organization() != null ? existing.organization().id() : null;
        UUID effectiveOrgId = targetOrg != null ? targetOrg.id() : existingOrgId;
        AdministrativeRegion targetRegion = projectAccessService.resolveTargetRegion(
                actor,
                existing,
                effectiveOrgId,
                normalizedProject
        );
        String resolvedSlug = resolveSlugForUpdate(existing, normalizedProject);

        PreparedRelations prepared = projectRelationService.prepareForUpdate(existing, normalizedProject);

        Project candidate = existing.withUpdatedDetails(
                targetOrg,
                targetRegion,
                normalizedProject,
                normalizedProject.status() != null ? normalizedProject.status() : existing.status(),
                prepared.locations(),
                prepared.boundaries(),
                resolvedSlug,
                prepared.existingContributions()
        );

        boolean reassigned = !Objects.equals(effectiveOrgId, existingOrgId);
        if (normalizedProject.locations() != null || normalizedProject.boundaries() != null) {
            projectAccessService.authorizeProjectSpatialUpdate(
                    actor,
                    existingOrgId,
                    reassigned,
                    candidate,
                    normalizedProject.locations() != null,
                    normalizedProject.boundaries() != null
            );
        }
        UUID requestedRegionId = normalizedProject.managingRegion() != null ? normalizedProject.managingRegion().id() : null;
        if (shouldValidateSpatialBoundsInRegion(existing, requestedRegionId, prepared)) {
            projectAccessService.validateSpatialBoundsInRegion(
                    candidate,
                    targetRegion,
                    !prepared.locations().isEmpty(),
                    !prepared.boundaries().isEmpty()
            );
        }

        ProjectStatus newStatus = projectAccessService.determineUpdatedStatus(
                actor,
                existing,
                candidate,
                normalizedProject.status(),
                prepared.locationsModified(),
                prepared.boundariesModified()
        );

        SyncedRelations synced = projectRelationService.syncRelations(id, normalizedProject, prepared);
        Project baseToSave = candidate
                .withLocations(synced.locations())
                .withBoundaries(synced.boundaries())
                .withContributions(synced.contributions())
                .withStatus(newStatus);
        ModerationUpdatePlan moderationPlan = planModerationUpdate(new ModerationUpdateContext(
                existing,
                candidate,
                baseToSave,
                effectiveOrgId,
                targetRegion,
                requestedRegionId,
                newStatus,
                prepared
        ));

        Project updated;
        try {
            updated = projectRepository.update(moderationPlan.projectToSave())
                    .withLocations(synced.locations())
                    .withBoundaries(synced.boundaries())
                    .withContributions(synced.contributions());
        } catch (RuntimeException ex) {
            if (isSlugUniqueViolation(ex)) {
                throw new HttpStatusException(HttpStatus.CONFLICT, SLUG_ALREADY_IN_USE);
            }
            throw ex;
        }

        auditService.recordProjectAudit(updated, actor, AuditAction.EDITED);
        if (moderationPlan.assignment() != null) {
            queueAssignmentNotifications(updated, moderationPlan.assignment(), moderationPlan.reassigned());
        }
        return updated;
    }

    private @Nullable String validateProjectDetails(Project project) {
        if (project.minAge() != null && project.minAge() < 0) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Minimum age must be at least 0");
        }
        if (project.maxGroupSize() != null && project.maxGroupSize() < 1) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Maximum group size must be at least 1");
        }
        String normalizedImageUrl = PublicUrls.normalizeAndValidate(
                project.imageUrl(),
                MAX_IMAGE_URL_LENGTH,
                INVALID_IMAGE_URL_MESSAGE
        );
        validateProjectBoundaries(project.boundaries());
        projectRelationService.validateContributions(project.contributions());
        return normalizedImageUrl;
    }

    private void validateProjectBoundaries(@Nullable List<Boundary> boundaries) {
        if (boundaries == null) {
            return;
        }
        boundaries.stream()
                .filter(Objects::nonNull)
                .forEach(boundary -> SpatialMappingService.requireValidPolygon(
                        boundary.geom(),
                        BoundaryService.INVALID_GEOMETRY
                ));
    }

    private String resolveSlugForCreate(
            String title,
            @Nullable String explicitSlug,
            boolean useRandomAutoSuffix
    ) {
        if (explicitSlug != null) {
            if (projectRepository.existsActiveSlug(explicitSlug)) {
                throw new HttpStatusException(HttpStatus.CONFLICT, SLUG_ALREADY_IN_USE);
            }
            return explicitSlug;
        }
        String base = slugify(title, AUTO_SLUG_BASE_MAX_LENGTH);
        if (base.isEmpty()) {
            base = "project";
        }
        if (useRandomAutoSuffix) {
            return base + "-" + UUID.randomUUID().toString().substring(0, 8);
        }
        if (!projectRepository.existsActiveSlug(base)) {
            return base;
        }
        final String baseSlug = base;
        return IntStream.rangeClosed(2, 50)
                .mapToObj(suffix -> baseSlug + "-" + suffix)
                .filter(candidate -> !projectRepository.existsActiveSlug(candidate))
                .findFirst()
                .orElseGet(() -> baseSlug + "-" + UUID.randomUUID().toString().substring(0, 8));
    }

    private String resolveSlugForUpdate(Project existing, Project project) {
        String explicitSlug = Text.normalize(project.slug());
        if (explicitSlug == null) {
            return existing.slug();
        }
        String normalized = normalizeExplicitSlug(explicitSlug);
        if (projectRepository.existsActiveSlugExcludingId(normalized, existing.id())) {
            throw new HttpStatusException(HttpStatus.CONFLICT, SLUG_ALREADY_IN_USE);
        }
        return normalized;
    }

    private String normalizeExplicitSlug(String rawSlug) {
        String normalized = slugify(rawSlug, MAX_SLUG_LENGTH);
        if (normalized.isEmpty()) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Project slug must contain letters or numbers");
        }
        return normalized;
    }

    private static boolean isSlugUniqueViolation(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof SQLException sqlException
                    && SQL_STATE_UNIQUE_VIOLATION.equals(sqlException.getSQLState())) {
                if (sqlException instanceof PSQLException psqlException
                        && psqlException.getServerErrorMessage() != null
                        && psqlException.getServerErrorMessage().getConstraint() != null) {
                    return SLUG_UNIQUE_INDEX.equalsIgnoreCase(psqlException.getServerErrorMessage().getConstraint());
                }
                String message = sqlException.getMessage();
                return message != null && message.toLowerCase(Locale.ROOT).contains("slug");
            }
            current = current.getCause();
        }
        return false;
    }

    private static String slugify(@Nullable String raw, int maxLength) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String ascii = Normalizer.normalize(raw.trim(), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT);
        String cleaned = trimHyphens(ascii.replaceAll("[^a-z0-9]+", "-"));
        if (cleaned.length() <= maxLength) {
            return cleaned;
        }
        return trimHyphens(cleaned.substring(0, maxLength));
    }

    private static String trimHyphens(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && value.charAt(start) == '-') {
            start++;
        }
        while (end > start && value.charAt(end - 1) == '-') {
            end--;
        }
        return value.substring(start, end);
    }

    private ModerationUpdatePlan planModerationUpdate(ModerationUpdateContext ctx) {
        OffsetDateTime nowUtc = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        boolean existingPending = isPendingStatus(ctx.existing().status());
        boolean newPending = isPendingStatus(ctx.newStatus());
        UUID existingRegionId = ctx.existing().managingRegion() != null
                ? ctx.existing().managingRegion().id()
                : null;

        if (!existingPending && newPending) {
            ModerationAssignment assignment = moderationService.resolveSubmissionAssignment(
                    ctx.effectiveOrgId(),
                    ctx.targetRegion(),
                    ctx.prepared().locations(),
                    ctx.prepared().boundaries(),
                    nowUtc
            );
            Project withState = ctx.baseToSave().withModerationState(
                    assignment.managingRegion(),
                    null,
                    assignment.tier(),
                    assignment.escalationDeadlineAt(),
                    null
            );
            return new ModerationUpdatePlan(withState, assignment, false);
        }

        if (existingPending && newPending) {
            return planPendingToPendingUpdate(ctx, existingRegionId, nowUtc);
        }

        if (ctx.newStatus() == ProjectStatus.ACTIVE) {
            return new ModerationUpdatePlan(
                    ctx.baseToSave().withModerationState(ctx.targetRegion(), null, null, null, null),
                    null,
                    false
            );
        }
        return new ModerationUpdatePlan(ctx.baseToSave(), null, false);
    }

    private ModerationUpdatePlan planPendingToPendingUpdate(
            ModerationUpdateContext ctx,
            @Nullable UUID existingRegionId,
            OffsetDateTime nowUtc
    ) {
        Project existing = ctx.existing();
        AdministrativeRegion targetRegion = ctx.targetRegion();
        PreparedRelations prepared = ctx.prepared();

        if (shouldReroutePendingUpdate(ctx)) {
            ModerationAssignment assignment = moderationService.resolveSubmissionAssignment(
                    ctx.effectiveOrgId(),
                    null,
                    prepared.locations(),
                    prepared.boundaries(),
                    nowUtc
            );
            UUID newRegionId = assignment.managingRegion() != null ? assignment.managingRegion().id() : null;
            boolean queueOrRegionChanged = !Objects.equals(existingRegionId, newRegionId)
                    || existing.moderationTier() != assignment.tier();
            if (queueOrRegionChanged) {
                Project withState = ctx.baseToSave().withModerationState(
                        assignment.managingRegion(),
                        null,
                        assignment.tier(),
                        assignment.escalationDeadlineAt(),
                        null
                );
                return new ModerationUpdatePlan(withState, assignment, true);
            }
            return new ModerationUpdatePlan(
                    preserveOrInitializeModerationState(ctx.baseToSave(), existing, targetRegion, nowUtc),
                    null,
                    false
            );
        }

        if (ctx.requestedRegionId() != null && !Objects.equals(existingRegionId, ctx.requestedRegionId())) {
            ModerationAssignment assignment = moderationService.resolveSubmissionAssignment(
                    ctx.effectiveOrgId(),
                    targetRegion,
                    prepared.locations(),
                    prepared.boundaries(),
                    nowUtc
            );
            Project withState = ctx.baseToSave().withModerationState(
                    assignment.managingRegion(),
                    null,
                    assignment.tier(),
                    assignment.escalationDeadlineAt(),
                    null
            );
            return new ModerationUpdatePlan(withState, assignment, true);
        }

        return new ModerationUpdatePlan(
                preserveOrInitializeModerationState(ctx.baseToSave(), existing, targetRegion, nowUtc),
                null,
                false
        );
    }

    private static boolean shouldValidateSpatialBoundsInRegion(
            Project existing,
            @Nullable UUID requestedRegionId,
            PreparedRelations prepared
    ) {
        if (requestedRegionId != null) {
            return true;
        }
        return !isPendingStatus(existing.status())
                && (prepared.locationsModified() || prepared.boundariesModified());
    }

    private boolean shouldReroutePendingUpdate(ModerationUpdateContext ctx) {
        if (ctx.requestedRegionId() != null) {
            return false;
        }
        return hasLocationLeftRegion(ctx)
                || hasBoundaryLeftRegion(ctx)
                || hasMovedIntoRegionFromHq(ctx);
    }

    private boolean hasLocationLeftRegion(ModerationUpdateContext ctx) {
        AdministrativeRegion targetRegion = ctx.targetRegion();
        PreparedRelations prepared = ctx.prepared();
        if (targetRegion == null || targetRegion.id() == null || !prepared.locationsModified()) {
            return false;
        }
        return prepared.locations().isEmpty()
                || !projectAccessService.areAllLocationsInRegion(ctx.candidate(), targetRegion.id());
    }

    private boolean hasBoundaryLeftRegion(ModerationUpdateContext ctx) {
        AdministrativeRegion targetRegion = ctx.targetRegion();
        PreparedRelations prepared = ctx.prepared();
        if (targetRegion == null || targetRegion.id() == null
                || !prepared.boundariesModified() || prepared.boundaries().isEmpty()) {
            return false;
        }
        return !projectAccessService.areAllBoundariesInRegion(ctx.candidate(), targetRegion.id());
    }

    private static boolean hasMovedIntoRegionFromHq(ModerationUpdateContext ctx) {
        PreparedRelations prepared = ctx.prepared();
        boolean hasLocations = !prepared.locations().isEmpty();
        boolean hasBoundaries = !prepared.boundaries().isEmpty();
        if ((!prepared.locationsModified() && !prepared.boundariesModified())
                || (!hasLocations && !hasBoundaries)) {
            return false;
        }
        AdministrativeRegion targetRegion = ctx.targetRegion();
        if (targetRegion == null || targetRegion.id() == null) {
            return true;
        }
        if (ctx.existing().moderationTier() != ModerationTier.HQ
                || ctx.existing().escalatedAt() != null) {
            return false;
        }
        return (prepared.locationsModified() && prepared.existingLocations().isEmpty())
                || (prepared.boundariesModified() && !hasLocations && prepared.existingBoundaries().isEmpty());
    }

    private record ModerationUpdateContext(
            Project existing,
            Project candidate,
            Project baseToSave,
            @Nullable UUID effectiveOrgId,
            @Nullable AdministrativeRegion targetRegion,
            @Nullable UUID requestedRegionId,
            ProjectStatus newStatus,
            PreparedRelations prepared
    ) {
    }

    private Project preserveOrInitializeModerationState(
            Project baseToSave,
            Project existing,
            @Nullable AdministrativeRegion targetRegion,
            OffsetDateTime nowUtc
    ) {
        if (existing.moderationTier() != null) {
            return existing.rejectionReason() == null
                    ? baseToSave
                    : baseToSave.withModerationState(
                            targetRegion,
                            null,
                            existing.moderationTier(),
                            existing.escalationDeadlineAt(),
                            existing.escalatedAt()
                    );
        }
        ModerationTier initializedTier = targetRegion != null ? ModerationTier.TIER_1 : ModerationTier.HQ;
        OffsetDateTime initializedDeadline = targetRegion != null
                ? nowUtc.plus(moderationService.tier1Window())
                : null;
        return baseToSave.withModerationState(
                targetRegion,
                null,
                initializedTier,
                initializedDeadline,
                existing.escalatedAt()
        );
    }

    private void queueAssignmentNotifications(
            Project project,
            ModerationAssignment assignment,
            boolean reassigned
    ) {
        if (assignment.tier() == ModerationTier.TIER_1 && assignment.managingRegion() != null) {
            notificationService.queueReviewAssignmentNotices(project, assignment.managingRegion(), reassigned);
        } else if (assignment.tier() == ModerationTier.HQ) {
            notificationService.queueHqReviewAssignmentNotices(project, reassigned);
        }
    }

    private record ModerationUpdatePlan(
            Project projectToSave,
            @Nullable ModerationAssignment assignment,
            boolean reassigned
    ) {
    }

    private static boolean isPendingStatus(@Nullable ProjectStatus status) {
        return status == ProjectStatus.PENDING || status == ProjectStatus.PENDING_UPDATE;
    }

    @Override
    @Transactional
    public void deleteProject(@NonNull UUID id, @NonNull UUID actorUserId) {
        deleteProject(id, actorUserId, null);
    }

    @Override
    @Transactional
    public void deleteProject(
            @NonNull UUID id,
            @NonNull UUID actorUserId,
            @Nullable String cancellationMessage
    ) {
        if (cancellationMessage != null && cancellationMessage.length() > MAX_CANCELLATION_MESSAGE_LENGTH) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Cancellation message must be at most " + MAX_CANCELLATION_MESSAGE_LENGTH + " characters"
            );
        }
        User actor = projectAccessService.requireActor(actorUserId);
        projectRepository.lockByIdForUpdate(id);
        Project existing = projectAccessService.requireModifiableProject(
                projectRepository.findById(id).orElse(null),
                actor,
                "You do not have permission to delete this project"
        );

        Project deleted = projectRepository.update(
                existing.withDeleted(OffsetDateTime.now(ZoneOffset.UTC), actor)
        );

        auditService.recordProjectAudit(deleted, actor, AuditAction.EDITED);
        notificationService.queueProjectCancellationNotices(deleted, cancellationMessage);
    }
}
