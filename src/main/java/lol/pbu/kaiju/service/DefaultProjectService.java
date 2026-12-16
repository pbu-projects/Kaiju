package lol.pbu.kaiju.service;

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
import lol.pbu.kaiju.domain.AdministrativeRegion;
import lol.pbu.kaiju.domain.Location;
import lol.pbu.kaiju.domain.Organization;
import lol.pbu.kaiju.domain.Project;
import lol.pbu.kaiju.domain.User;
import lol.pbu.kaiju.model.AuditAction;
import lol.pbu.kaiju.model.ProjectDetailView;
import lol.pbu.kaiju.model.ProjectLocationsView;
import lol.pbu.kaiju.model.ProjectSearchCard;
import lol.pbu.kaiju.model.ProjectSearchFilters;
import lol.pbu.kaiju.model.ProjectStatus;
import lol.pbu.kaiju.notification.NotificationService;
import lol.pbu.kaiju.repository.ProjectRepository;
import lol.pbu.kaiju.security.AuthorizationService.CreationAuthority;
import lol.pbu.kaiju.service.ProjectRelationService.PreparedRelations;
import lol.pbu.kaiju.service.ProjectRelationService.SyncedRelations;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.locationtech.jts.geom.Point;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

import java.net.InetAddress;
import java.net.URI;
import java.sql.Connection;
import java.sql.SQLException;
import java.text.Normalizer;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

@Singleton
public class DefaultProjectService implements ProjectService {

    private static final String SLUG_ALREADY_IN_USE = "Project slug is already in use";
    private static final String INVALID_IMAGE_URL_MESSAGE = "Project image URL must be a valid public http or https URL";
    private static final String SQL_STATE_UNIQUE_VIOLATION = PSQLState.UNIQUE_VIOLATION.getState();
    private static final String SLUG_UNIQUE_INDEX = "uq_projects_slug_active";
    private static final int MAX_SLUG_LENGTH = 200;
    private static final int AUTO_SLUG_BASE_MAX_LENGTH = 180;
    private static final int MAX_AUTO_SLUG_ATTEMPTS = 5;
    private static final int RANDOM_SLUG_RETRY_THRESHOLD = 2;
    private static final int MAX_IMAGE_URL_LENGTH = 500;
    private static final int MAX_CANCELLATION_MESSAGE_LENGTH = 2000;
    private static final Pattern DNS_LABEL_PATTERN = Pattern.compile("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$");
    private static final Pattern TLD_PATTERN = Pattern.compile("^(?:[a-z]{2,63}|xn--[a-z0-9-]{2,59})$");

    private final ProjectRepository projectRepository;
    private final ProjectReadService projectReadService;
    private final ProjectRelationService projectRelationService;
    private final ProjectAccessService projectAccessService;
    private final AuditService auditService;
    private final NotificationService notificationService;
    private final TransactionOperations<Connection> transactionOperations;

    public DefaultProjectService(
            ProjectRepository projectRepository,
            ProjectReadService projectReadService,
            ProjectRelationService projectRelationService,
            ProjectAccessService projectAccessService,
            AuditService auditService,
            NotificationService notificationService,
            TransactionOperations<Connection> transactionOperations
    ) {
        this.projectRepository = projectRepository;
        this.projectReadService = projectReadService;
        this.projectRelationService = projectRelationService;
        this.projectAccessService = projectAccessService;
        this.auditService = auditService;
        this.notificationService = notificationService;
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

        String normalizedImageUrl = validateProjectDetails(project);
        Project normalizedProject = project.withImageUrl(normalizedImageUrl);
        String explicitSlug = Location.normalizeText(project.slug());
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
        Project saved = projectRepository.save(candidate.withStatus(initialStatus));
        SyncedRelations synced = projectRelationService.syncRelations(saved.id(), project, prepared);
        Project created = saved
                .withLocations(synced.locations())
                .withBoundaries(synced.boundaries())
                .withContributions(synced.contributions());
        auditService.recordProjectAudit(created, actor, AuditAction.CREATED);
        if (created.managingRegion() != null && created.status() == ProjectStatus.PENDING) {
            notificationService.queueReviewAssignmentNotices(created, created.managingRegion(), false);
        }
        return created;
    }

    @Override
    @Transactional
    @NonNull
    public Project updateProject(@NonNull UUID id, @NonNull Project project, @NonNull UUID actorUserId) {
        User actor = projectAccessService.requireActor(actorUserId);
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

        if (normalizedProject.locations() != null) {
            projectAccessService.authorizeProjectLocationUpdate(actor, candidate);
        }
        projectAccessService.validateLocationsInRegion(candidate, targetRegion, !prepared.locations().isEmpty());

        ProjectStatus newStatus = projectAccessService.determineUpdatedStatus(
                actor,
                existing,
                candidate,
                normalizedProject.status(),
                prepared.locationsModified()
        );

        SyncedRelations synced = projectRelationService.syncRelations(id, normalizedProject, prepared);
        Project updated;
        try {
            updated = projectRepository.update(
                    candidate
                            .withLocations(synced.locations())
                            .withBoundaries(synced.boundaries())
                            .withContributions(synced.contributions())
                            .withStatus(newStatus)
            ).withContributions(synced.contributions());
        } catch (RuntimeException ex) {
            if (isSlugUniqueViolation(ex)) {
                throw new HttpStatusException(HttpStatus.CONFLICT, SLUG_ALREADY_IN_USE);
            }
            throw ex;
        }

        auditService.recordProjectAudit(updated, actor, AuditAction.EDITED);
        queueReviewNoticeIfAssigned(existing, updated);
        return updated;
    }

    private @Nullable String validateProjectDetails(Project project) {
        if (project.minAge() != null && project.minAge() < 0) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Minimum age must be at least 0");
        }
        if (project.maxGroupSize() != null && project.maxGroupSize() < 1) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Maximum group size must be at least 1");
        }
        String normalizedImageUrl = normalizeAndValidateImageUrl(project.imageUrl());
        projectRelationService.validateContributions(project.contributions());
        return normalizedImageUrl;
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
        String explicitSlug = Location.normalizeText(project.slug());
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

    private static @Nullable String normalizeAndValidateImageUrl(@Nullable String rawImageUrl) {
        String value = Location.normalizeText(rawImageUrl);
        if (value == null) {
            return null;
        }
        if (value.length() > MAX_IMAGE_URL_LENGTH) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, INVALID_IMAGE_URL_MESSAGE);
        }
        URI parsed;
        try {
            parsed = URI.create(value);
        } catch (IllegalArgumentException _) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, INVALID_IMAGE_URL_MESSAGE);
        }
        String scheme = parsed.getScheme();
        if (scheme == null
                || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))
                || parsed.getRawUserInfo() != null
                || !isAllowedPublicHost(parsed.getHost())) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, INVALID_IMAGE_URL_MESSAGE);
        }
        return scheme.toLowerCase(Locale.ROOT) + value.substring(scheme.length());
    }

    private static boolean isAllowedPublicHost(@Nullable String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String candidate = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
        if (candidate.isEmpty()) {
            return false;
        }
        if (candidate.startsWith("[") && candidate.endsWith("]")) {
            String literal = candidate.substring(1, candidate.length() - 1);
            if (literal.contains("%")) {
                return false;
            }
            try {
                return !isDisallowedIpAddress(InetAddress.ofLiteral(literal));
            } catch (IllegalArgumentException _) {
                return false;
            }
        }
        try {
            return !isDisallowedIpAddress(InetAddress.ofLiteral(candidate));
        } catch (IllegalArgumentException _) {
            // Not an IP literal; validate as a public DNS hostname below.
        }
        String lower = candidate.toLowerCase(Locale.ROOT);
        if ("localhost".equals(lower)
                || lower.endsWith(".localhost")
                || lower.endsWith(".local")
                || lower.endsWith(".internal")) {
            return false;
        }
        String[] labels = lower.split("\\.", -1);
        if (labels.length < 2) {
            return false;
        }
        return Arrays.stream(labels).allMatch(label -> DNS_LABEL_PATTERN.matcher(label).matches())
                && TLD_PATTERN.matcher(labels[labels.length - 1]).matches();
    }

    private static boolean isDisallowedIpAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 16) {
            return (bytes[0] & 0xfe) == 0xfc;
        }
        int first = bytes[0] & 0xff;
        int second = bytes[1] & 0xff;
        return first == 0 || (first == 100 && (second & 0xc0) == 64);
    }

    private void queueReviewNoticeIfAssigned(Project existing, Project updated) {
        if (updated.managingRegion() == null || !isPendingStatus(updated.status())) {
            return;
        }
        UUID existingRegionId = existing.managingRegion() != null ? existing.managingRegion().id() : null;
        UUID updatedRegionId = updated.managingRegion().id();
        boolean regionChanged = !Objects.equals(existingRegionId, updatedRegionId);
        boolean existingPending = isPendingStatus(existing.status());
        boolean reassigned = existingPending && existingRegionId != null && regionChanged;
        if (regionChanged || !existingPending) {
            notificationService.queueReviewAssignmentNotices(updated, updated.managingRegion(), reassigned);
        }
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

    @Override
    @Transactional
    @NonNull
    public Project approveProject(@NonNull UUID id, @NonNull UUID actorUserId) {
        User actor = projectAccessService.authorizeRegionalAdminApproval(actorUserId, id);

        Project existing = projectRepository.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, ProjectAccessService.PROJECT_NOT_FOUND));

        if (existing.status() != ProjectStatus.PENDING && existing.status() != ProjectStatus.PENDING_UPDATE) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Only PENDING or PENDING_UPDATE projects can be approved");
        }

        Project approved = projectRepository.update(existing.withStatus(ProjectStatus.ACTIVE));

        auditService.recordProjectAudit(approved, actor, AuditAction.APPROVED);
        return approved;
    }

    @Override
    @Transactional
    @NonNull
    public Project rejectProject(@NonNull UUID id, @NonNull UUID actorUserId) {
        User actor = projectAccessService.authorizeRegionalAdminApproval(actorUserId, id);

        Project existing = projectRepository.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, ProjectAccessService.PROJECT_NOT_FOUND));

        if (existing.status() == ProjectStatus.DRAFT || existing.status() == ProjectStatus.REJECTED) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Cannot reject a project in " + existing.status() + " status");
        }

        Project rejected = projectRepository.update(existing.withStatus(ProjectStatus.REJECTED));

        auditService.recordProjectAudit(rejected, actor, AuditAction.REJECTED);
        return rejected;
    }
}
