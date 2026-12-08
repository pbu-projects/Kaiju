package lol.pbu.kaiju.service;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.data.model.Sort;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.TransactionDefinition;
import io.micronaut.transaction.TransactionOperations;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.domain.AdministrativeRegion;
import lol.pbu.kaiju.domain.Boundary;
import lol.pbu.kaiju.domain.Location;
import lol.pbu.kaiju.domain.Organization;
import lol.pbu.kaiju.domain.Project;
import lol.pbu.kaiju.domain.ProjectContribution;
import lol.pbu.kaiju.domain.Shift;
import lol.pbu.kaiju.domain.User;
import lol.pbu.kaiju.model.AuditAction;
import lol.pbu.kaiju.model.AvailabilityUnit;
import lol.pbu.kaiju.model.ContributionType;
import lol.pbu.kaiju.model.LocationScheduleView;
import lol.pbu.kaiju.model.LocationShiftView;
import lol.pbu.kaiju.model.OrganizationSummary;
import lol.pbu.kaiju.model.ProjectContributionRow;
import lol.pbu.kaiju.model.ProjectContributionView;
import lol.pbu.kaiju.model.ProjectDetailView;
import lol.pbu.kaiju.model.ProjectLocationsView;
import lol.pbu.kaiju.model.ProjectPageRow;
import lol.pbu.kaiju.model.ProjectSearchCard;
import lol.pbu.kaiju.model.ProjectSearchCardRow;
import lol.pbu.kaiju.model.ProjectSearchFilters;
import lol.pbu.kaiju.model.ProjectStatus;
import lol.pbu.kaiju.model.ShiftView;
import lol.pbu.kaiju.repository.AdministrativeRegionRepository;
import lol.pbu.kaiju.repository.BoundaryRepository;
import lol.pbu.kaiju.repository.LocationRepository;
import lol.pbu.kaiju.repository.OrganizationRepository;
import lol.pbu.kaiju.repository.ProjectContributionRepository;
import lol.pbu.kaiju.repository.ProjectRepository;
import lol.pbu.kaiju.repository.ShiftRepository;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.security.AuthorizationService.CreationAuthority;
import lol.pbu.kaiju.security.Permission;
import lol.pbu.kaiju.util.LocationTimezones;
import lol.pbu.kaiju.util.PageRequests;
import io.micronaut.transaction.annotation.Transactional;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.locationtech.jts.geom.Geometry;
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
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

@Singleton
public class DefaultProjectService implements ProjectService {

    private static final String PROJECT_NOT_FOUND = "Project not found";
    private static final String MANAGING_REGION_NOT_EXIST = "Managing region does not exist";
    private static final String LOCATIONS_NOT_IN_REGION = "Project locations do not fall within the specified managing region";
    private static final String UNAUTHORIZED_ASSIGN_REGION = "You do not have authority to assign this managing region";
    private static final String UNAUTHORIZED_UNASSIGN_REGION = "You do not have authority to unassign this managing region";
    private static final String ORGANIZATION_REQUIRED = "Organization is required";
    private static final String SLUG_ALREADY_IN_USE = "Project slug is already in use";
    private static final String INVALID_IMAGE_URL_MESSAGE = "Project image URL must be a valid public http or https URL";
    private static final String SQL_STATE_UNIQUE_VIOLATION = PSQLState.UNIQUE_VIOLATION.getState();
    private static final String SLUG_UNIQUE_INDEX = "uq_projects_slug_active";
    private static final int MAX_SLUG_LENGTH = 200;
    private static final int AUTO_SLUG_BASE_MAX_LENGTH = 180;
    private static final int MAX_AUTO_SLUG_ATTEMPTS = 5;
    private static final int RANDOM_SLUG_RETRY_THRESHOLD = 2;
    private static final int MAX_IMAGE_URL_LENGTH = 500;
    private static final Pattern DNS_LABEL_PATTERN = Pattern.compile("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$");
    private static final Pattern TLD_PATTERN = Pattern.compile("^(?:[a-z]{2,63}|xn--[a-z0-9-]{2,59})$");

    private final ProjectRepository projectRepository;
    private final AdministrativeRegionRepository administrativeRegionRepository;
    private final OrganizationRepository organizationRepository;
    private final LocationRepository locationRepository;
    private final BoundaryRepository boundaryRepository;
    private final ProjectContributionRepository projectContributionRepository;
    private final ShiftRepository shiftRepository;
    private final ShiftService shiftService;
    private final AuthorizationService authorizationService;
    private final AuditService auditService;
    private final TransactionOperations<Connection> transactionOperations;

    public DefaultProjectService(
            ProjectRepository projectRepository,
            AdministrativeRegionRepository administrativeRegionRepository,
            OrganizationRepository organizationRepository,
            LocationRepository locationRepository,
            BoundaryRepository boundaryRepository,
            ProjectContributionRepository projectContributionRepository,
            ShiftRepository shiftRepository,
            ShiftService shiftService,
            AuthorizationService authorizationService,
            AuditService auditService,
            TransactionOperations<Connection> transactionOperations
    ) {
        this.projectRepository = projectRepository;
        this.administrativeRegionRepository = administrativeRegionRepository;
        this.organizationRepository = organizationRepository;
        this.locationRepository = locationRepository;
        this.boundaryRepository = boundaryRepository;
        this.projectContributionRepository = projectContributionRepository;
        this.shiftRepository = shiftRepository;
        this.shiftService = shiftService;
        this.authorizationService = authorizationService;
        this.auditService = auditService;
        this.transactionOperations = transactionOperations;
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<Project> getProjects(@Nullable String title, @NonNull CursoredPageable pageable) {
        boolean hasTitle = title != null && !title.isBlank();
        return hasTitle
                ? projectRepository.findByTitleAndDeletedAtIsNull(title, pageable)
                : projectRepository.findByDeletedAtIsNull(pageable);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<Project> getPublicProjects(@NonNull CursoredPageable pageable) {
        return getPublicProjects(null, pageable);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<Project> getPublicProjects(@Nullable String title, @NonNull CursoredPageable pageable) {
        boolean hasTitle = title != null && !title.isBlank();
        CursoredPage<ProjectPageRow> page = hasTitle
                ? projectRepository.findByTitleAndStatus(title, ProjectStatus.ACTIVE, pageable)
                : projectRepository.findByStatus(ProjectStatus.ACTIVE, pageable);
        return PageRequests.hydrateCursoredPage(
                page,
                ProjectPageRow::id,
                projectRepository::findByIdIn,
                Project::id
        );
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<Project> getProjectById(@NonNull UUID id) {
        return projectRepository.findByIdAndDeletedAtIsNull(id);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<ProjectLocationsView> getProjectLocations(
            @NonNull UUID id,
            boolean upcomingOnly,
            @Nullable UUID actorUserId
    ) {
        return findVisibleProject(() -> projectRepository.findByIdAndDeletedAtIsNull(id), actorUserId)
                .map(project -> buildProjectLocationsView(project, upcomingOnly));
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<ProjectDetailView> getProjectDetail(
            @NonNull UUID id,
            boolean upcomingOnly,
            @Nullable UUID actorUserId
    ) {
        return findVisibleProject(() -> projectRepository.findByIdAndDeletedAtIsNull(id), actorUserId)
                .map(project -> toProjectDetailView(project, upcomingOnly));
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<ProjectDetailView> getProjectDetailBySlug(
            @NonNull String slug,
            boolean upcomingOnly,
            @Nullable UUID actorUserId
    ) {
        String normalizedSlug = Location.normalizeText(slug);
        if (normalizedSlug == null) {
            return Optional.empty();
        }
        return findVisibleProject(
                () -> projectRepository.findBySlugIgnoreCaseAndDeletedAtIsNull(normalizedSlug),
                actorUserId
        ).map(project -> toProjectDetailView(project, upcomingOnly));
    }

    private Optional<Project> findVisibleProject(
            Supplier<Optional<Project>> projectLookup,
            @Nullable UUID actorUserId
    ) {
        Optional<Project> projectOpt = projectLookup.get();
        if (projectOpt.isEmpty()) {
            return Optional.empty();
        }
        Project project = projectOpt.get();
        if (!authorizationService.canViewProject(actorUserId, project)) {
            if (actorUserId == null) {
                return Optional.empty();
            }
            throw new HttpStatusException(HttpStatus.FORBIDDEN, "You do not have permission to view this project");
        }
        return projectOpt;
    }

    private ProjectDetailView toProjectDetailView(Project project, boolean upcomingOnly) {
        ProjectLocationsView locationsView = buildProjectLocationsView(project, upcomingOnly);
        return ProjectDetailView.from(project, locationsView);
    }

    private ProjectLocationsView buildProjectLocationsView(Project project, boolean upcomingOnly) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        Sort shiftSort = Sort.of(Sort.Order.asc("startTime"), Sort.Order.asc("id"));
        List<Shift> projectShifts = shiftRepository.findByProjectIdAndProjectDeletedAtIsNull(project.id(), shiftSort)
                .stream()
                .filter(shift -> !upcomingOnly || (shift.endTime() != null && !shift.endTime().isBefore(now)))
                .toList();
        List<ShiftView> shiftViews = shiftService.toShiftViews(projectShifts);

        Map<UUID, List<LocationShiftView>> shiftsByLocationId = shiftViews.stream()
                .filter(shift -> !shift.isVirtual() && shift.location() != null && shift.location().id() != null)
                .collect(Collectors.groupingBy(
                        shift -> shift.location().id(),
                        LinkedHashMap::new,
                        Collectors.mapping(LocationShiftView::from, Collectors.toList())
                ));

        List<LocationShiftView> virtualShifts = shiftViews.stream()
                .filter(ShiftView::isVirtual)
                .map(LocationShiftView::from)
                .toList();

        Map<UUID, Location> allLocationsById = Stream.concat(
                        (project.locations() != null ? project.locations() : List.<Location>of()).stream(),
                        shiftViews.stream()
                                .filter(shift -> !shift.isVirtual())
                                .map(ShiftView::location)
                )
                .filter(loc -> loc != null && loc.id() != null)
                .collect(Collectors.toMap(
                        Location::id,
                        Function.identity(),
                        (existing, ignored) -> existing,
                        LinkedHashMap::new
                ));

        List<LocationScheduleView> locations = allLocationsById.values().stream()
                .sorted(Comparator
                        .comparing(Location::name, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                        .thenComparing(Location::id, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(location -> LocationScheduleView.from(
                        location,
                        shiftsByLocationId.getOrDefault(location.id(), List.of())
                ))
                .toList();

        return new ProjectLocationsView(project.id(), locations, virtualShifts);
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
        ProjectSearchFilters effectiveFilters = filters != null
                ? filters
                : new ProjectSearchFilters(null, null, null, null);
        Pageable effectivePageable = PageRequests.normalizePageable(pageable);
        Page<ProjectSearchCardRow> rows = projectRepository.searchByLocation(
                point,
                radiusMeters,
                effectiveFilters.contributionType(),
                effectiveFilters.minAge(),
                effectiveFilters.maxGroupSize(),
                effectiveFilters.physicalDemand(),
                effectivePageable
        );
        return enrichSearchCards(rows, includeCoordinates);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Page<ProjectSearchCard> searchRemote(
            @Nullable ProjectSearchFilters filters,
            @NonNull Pageable pageable
    ) {
        ProjectSearchFilters effectiveFilters = filters != null
                ? filters
                : new ProjectSearchFilters(null, null, null, null);
        Pageable effectivePageable = PageRequests.normalizePageable(pageable);
        Page<ProjectSearchCardRow> rows = projectRepository.searchRemote(
                effectiveFilters.contributionType(),
                effectiveFilters.minAge(),
                effectiveFilters.maxGroupSize(),
                effectiveFilters.physicalDemand(),
                effectivePageable
        );
        return enrichSearchCards(rows, false);
    }

    private Page<ProjectSearchCard> enrichSearchCards(
            Page<ProjectSearchCardRow> rows,
            boolean includeCoordinates
    ) {
        if (rows.isEmpty()) {
            return Page.of(List.of(), rows.getPageable(), rows.hasTotalSize() ? rows.getTotalSize() : null);
        }
        List<ProjectSearchCardRow> content = rows.getContent();
        List<UUID> projectIds = content.stream()
                .map(ProjectSearchCardRow::projectId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        List<UUID> capacityShiftIds = content.stream()
                .filter(row -> row.nextShiftId() != null && row.nextShiftCapacity() != null)
                .map(ProjectSearchCardRow::nextShiftId)
                .distinct()
                .toList();

        Map<UUID, Long> bookedCountsByShiftId = shiftService.getBookedCountsByShiftIds(capacityShiftIds);
        Map<UUID, List<ProjectContributionView>> contributionsByProjectId = fetchContributionsByProjectId(projectIds);

        return rows.map(row -> toProjectSearchCard(
                row,
                bookedCountsByShiftId,
                contributionsByProjectId,
                includeCoordinates
        ));
    }

    private Map<UUID, List<ProjectContributionView>> fetchContributionsByProjectId(List<UUID> projectIds) {
        if (projectIds.isEmpty()) {
            return Map.of();
        }
        List<ProjectContributionRow> contributions = projectContributionRepository.findByProjectIdIn(projectIds);
        if (contributions == null || contributions.isEmpty()) {
            return Map.of();
        }
        return contributions.stream()
                .filter(contribution -> contribution.projectId() != null)
                .collect(Collectors.groupingBy(
                        ProjectContributionRow::projectId,
                        LinkedHashMap::new,
                        Collectors.mapping(ProjectContributionRow::toView, Collectors.toList())
                ));
    }

    private ProjectSearchCard toProjectSearchCard(
            ProjectSearchCardRow row,
            Map<UUID, Long> bookedCountsByShiftId,
            Map<UUID, List<ProjectContributionView>> contributionsByProjectId,
            boolean includeCoordinates
    ) {
        Integer remainingSpots = row.nextShiftId() != null
                ? shiftService.computeRemainingSpots(row.nextShiftCapacity(), row.nextShiftId(), bookedCountsByShiftId)
                : null;
        OrganizationSummary organization = new OrganizationSummary(
                row.organizationId(),
                row.organizationName(),
                row.organizationWebsiteUrl()
        );
        List<ProjectContributionView> contributions = contributionsByProjectId.getOrDefault(row.projectId(), List.of());
        ProjectSearchCard card = new ProjectSearchCard(
                row.projectId(),
                row.projectTitle(),
                row.slug(),
                row.imageUrl(),
                organization,
                row.locationId(),
                row.locationName(),
                row.nextShiftStart(),
                row.nextShiftCapacity(),
                remainingSpots,
                row.minAge(),
                row.maxGroupSize(),
                row.physicalDemand(),
                contributions,
                row.distanceMeters(),
                row.latitude(),
                row.longitude()
        );
        return includeCoordinates ? card : card.withoutCoordinates();
    }

    // Kept non-transactional so a SQLState 23505 slug race retries in a fresh transaction (25P02).
    @Override
    @NonNull
    public Project createProject(@NonNull Project project, @NonNull UUID actorUserId) {
        User actor = authorizationService.requireActor(actorUserId);
        CreationAuthority creationAuthority = authorizationService.authorizeProjectCreation(actor, project);

        if (project.organization() == null || project.organization().id() == null) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, ORGANIZATION_REQUIRED);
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
        List<Location> domainLocations = project.locations() != null
                ? LocationTimezones.resolveNewLocations(locationRepository, project.locations())
                : List.of();
        List<Boundary> domainBoundaries = project.boundaries() != null ? project.boundaries() : List.of();
        List<ProjectContribution> domainContributions = normalizeContributions(project.contributions());
        ProjectStatus requestedStatus = project.status() != null ? project.status() : ProjectStatus.DRAFT;

        Organization org = organizationRepository.findById(project.organization().id()).orElse(null);
        if (org == null) {
            if (actor.role().hasPermission(Permission.SYSTEM_ADMIN)) {
                throw new HttpStatusException(HttpStatus.BAD_REQUEST, ORGANIZATION_REQUIRED);
            }
            throw new HttpStatusException(HttpStatus.FORBIDDEN, "User is not authorized to create a project for this organization");
        }

        AdministrativeRegion managingRegion = validateAndResolveManagingRegion(project, org.id(), actor);
        String resolvedSlug = resolveSlugForCreate(project.title(), explicitSlug, useRandomAutoSuffix);

        Project candidate = project.withCreationDetails(
                org,
                managingRegion,
                requestedStatus,
                OffsetDateTime.now(ZoneOffset.UTC),
                domainLocations,
                domainBoundaries,
                resolvedSlug,
                List.of()
        );

        ProjectStatus initialStatus = authorizationService.evaluateProjectCreationByUser(actor, candidate, creationAuthority);
        Project saved = projectRepository.save(candidate.withStatus(initialStatus));
        List<Location> persistedLocations = syncProjectLocations(saved.id(), project.locations(), domainLocations, List.of(), !domainLocations.isEmpty());
        List<Boundary> persistedBoundaries = syncProjectBoundaries(saved.id(), project.boundaries(), domainBoundaries, List.of(), !domainBoundaries.isEmpty());
        List<ProjectContribution> persistedContributions = syncProjectContributions(
                saved.id(),
                project.contributions(),
                domainContributions,
                List.of(),
                !domainContributions.isEmpty()
        );
        Project created = saved
                .withLocations(persistedLocations)
                .withBoundaries(persistedBoundaries)
                .withContributions(persistedContributions);
        auditService.recordProjectAudit(created, actor, AuditAction.CREATED);
        return created;
    }

    private AdministrativeRegion validateAndResolveManagingRegion(
            Project project, UUID orgId, User actor) {
        if (project.managingRegion() == null) {
            return null;
        }
        UUID regionId = project.managingRegion().id();
        if (regionId == null) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, MANAGING_REGION_NOT_EXIST);
        }
        if (!authorizationService.canAssignManagingRegion(actor, orgId, regionId)) {
            throw new HttpStatusException(HttpStatus.FORBIDDEN, UNAUTHORIZED_ASSIGN_REGION);
        }
        AdministrativeRegion region = administrativeRegionRepository.findById(regionId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.BAD_REQUEST, MANAGING_REGION_NOT_EXIST));
        if (project.locations() != null && !project.locations().isEmpty()
                && !authorizationService.areAllLocationsInRegion(project, regionId)) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, LOCATIONS_NOT_IN_REGION);
        }
        return region;
    }

    @Override
    @Transactional
    @NonNull
    public Project updateProject(@NonNull UUID id, @NonNull Project project, @NonNull UUID actorUserId) {
        User actor = authorizationService.requireActor(actorUserId);
        Project existing = requireModifiableProject(id, actor, "You do not have permission to modify this project");
        String normalizedImageUrl = validateProjectDetails(project);
        Project normalizedProject = project.withImageUrl(normalizedImageUrl);

        Organization targetOrg = resolveTargetOrganization(actor, existing, normalizedProject);
        UUID existingOrgId = existing.organization() != null ? existing.organization().id() : null;
        UUID effectiveOrgId = targetOrg != null ? targetOrg.id() : existingOrgId;
        AdministrativeRegion targetRegion = resolveTargetRegion(actor, existing, effectiveOrgId, normalizedProject);
        String resolvedSlug = resolveSlugForUpdate(existing, normalizedProject);

        List<Location> existingLocations = existing.locations() != null ? existing.locations() : List.of();
        List<Boundary> existingBoundaries = existing.boundaries() != null ? existing.boundaries() : List.of();
        List<ProjectContribution> existingContributions = existing.contributions() != null ? existing.contributions() : List.of();
        List<Location> domainLocations = resolveRequestedLocations(normalizedProject.locations(), existingLocations);
        List<Boundary> domainBoundaries = resolveRequestedBoundaries(normalizedProject.boundaries(), existingBoundaries);
        List<ProjectContribution> domainContributions = normalizedProject.contributions() != null
                ? normalizeContributions(normalizedProject.contributions())
                : existingContributions;
        boolean locationsModified = areRelationsChanged(
                normalizedProject.locations(),
                domainLocations,
                existingLocations,
                DefaultProjectService::samePersistedOrSemanticLocation
        );
        boolean boundariesModified = areRelationsChanged(
                normalizedProject.boundaries(),
                domainBoundaries,
                existingBoundaries,
                DefaultProjectService::samePersistedOrSemanticBoundary
        );
        boolean contributionsModified = areRelationsChanged(
                normalizedProject.contributions(),
                domainContributions,
                existingContributions,
                DefaultProjectService::sameContribution
        );

        Project candidate = existing.withUpdatedDetails(
                targetOrg,
                targetRegion,
                normalizedProject,
                normalizedProject.status() != null ? normalizedProject.status() : existing.status(),
                domainLocations,
                domainBoundaries,
                resolvedSlug,
                existingContributions
        );

        if (normalizedProject.locations() != null) {
            authorizationService.authorizeProjectLocationUpdate(actor, candidate);
        }

        if (targetRegion != null && !domainLocations.isEmpty()
                && !authorizationService.areAllLocationsInRegion(candidate, targetRegion.id())) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, LOCATIONS_NOT_IN_REGION);
        }

        ProjectStatus newStatus = determineUpdatedStatus(
                actor,
                existing,
                candidate,
                normalizedProject.status(),
                locationsModified
        );

        List<Location> syncedLocations = syncProjectLocations(
                id,
                normalizedProject.locations(),
                domainLocations,
                existingLocations,
                locationsModified
        );
        List<Boundary> syncedBoundaries = syncProjectBoundaries(
                id,
                normalizedProject.boundaries(),
                domainBoundaries,
                existingBoundaries,
                boundariesModified
        );
        List<ProjectContribution> syncedContributions = syncProjectContributions(
                id,
                normalizedProject.contributions(),
                domainContributions,
                existingContributions,
                contributionsModified
        );
        Project updated;
        try {
            updated = projectRepository.update(
                    candidate
                            .withLocations(syncedLocations)
                            .withBoundaries(syncedBoundaries)
                            .withContributions(syncedContributions)
                            .withStatus(newStatus)
            ).withContributions(syncedContributions);
        } catch (RuntimeException ex) {
            if (isSlugUniqueViolation(ex)) {
                throw new HttpStatusException(HttpStatus.CONFLICT, SLUG_ALREADY_IN_USE);
            }
            throw ex;
        }

        auditService.recordProjectAudit(updated, actor, AuditAction.EDITED);
        return updated;
    }

    private List<Location> resolveRequestedLocations(
            @Nullable List<Location> requestedLocations,
            List<Location> existingLocations
    ) {
        if (requestedLocations == null) {
            return existingLocations;
        }
        return matchExistingRelations(
                requestedLocations,
                existingLocations,
                Location::id,
                loc -> LocationTimezones.withResolvedTimezone(locationRepository, loc),
                DefaultProjectService::sameSemanticLocation
        );
    }

    private List<Boundary> resolveRequestedBoundaries(
            @Nullable List<Boundary> requestedBoundaries,
            List<Boundary> existingBoundaries
    ) {
        if (requestedBoundaries == null) {
            return existingBoundaries;
        }
        return matchExistingRelations(
                requestedBoundaries,
                existingBoundaries,
                Boundary::id,
                UnaryOperator.identity(),
                DefaultProjectService::sameSemanticBoundary
        );
    }

    private <T> List<T> matchExistingRelations(
            List<T> requested,
            List<T> existing,
            Function<T, UUID> idExtractor,
            UnaryOperator<T> normalizer,
            BiPredicate<T, T> semanticEquals
    ) {
        Set<Integer> usedIndices = new HashSet<>();
        return requested.stream()
                .map(item -> matchOrNormalize(item, existing, usedIndices, idExtractor, normalizer, semanticEquals))
                .toList();
    }

    private <T> T matchOrNormalize(
            T item,
            List<T> existing,
            Set<Integer> usedIndices,
            Function<T, UUID> idExtractor,
            UnaryOperator<T> normalizer,
            BiPredicate<T, T> semanticEquals
    ) {
        if (idExtractor.apply(item) != null) {
            return item;
        }
        T normalized = normalizer.apply(item);
        OptionalInt matchIndex = IntStream.range(0, existing.size())
                .filter(idx -> !usedIndices.contains(idx))
                .filter(idx -> semanticEquals.test(normalized, existing.get(idx)))
                .findFirst();
        if (matchIndex.isPresent()) {
            int idx = matchIndex.getAsInt();
            usedIndices.add(idx);
            return existing.get(idx);
        }
        return normalized;
    }

    private <T> boolean areRelationsChanged(
            @Nullable List<T> requested,
            List<T> resolved,
            List<T> existing,
            BiPredicate<T, T> sameItem
    ) {
        if (requested == null) {
            return false;
        }
        if (resolved.size() != existing.size()) {
            return true;
        }
        Set<Integer> matchedIndices = new HashSet<>();
        return resolved.stream().anyMatch(item -> {
            OptionalInt matchIndex = IntStream.range(0, existing.size())
                    .filter(idx -> !matchedIndices.contains(idx))
                    .filter(idx -> sameItem.test(item, existing.get(idx)))
                    .findFirst();
            if (matchIndex.isEmpty()) {
                return true;
            }
            matchedIndices.add(matchIndex.getAsInt());
            return false;
        });
    }

    private List<Location> syncProjectLocations(
            UUID projectId,
            @Nullable List<Location> requestedLocations,
            List<Location> resolvedLocations,
            List<Location> existingLocations,
            boolean changed
    ) {
        return syncProjectRelations(
                projectId,
                requestedLocations,
                resolvedLocations,
                existingLocations,
                changed,
                new RelationStore<>(
                        Location::id,
                        locationRepository::save,
                        projectRepository::deleteProjectLocations,
                        projectRepository::addProjectLocation
                )
        );
    }

    private List<Boundary> syncProjectBoundaries(
            UUID projectId,
            @Nullable List<Boundary> requestedBoundaries,
            List<Boundary> resolvedBoundaries,
            List<Boundary> existingBoundaries,
            boolean changed
    ) {
        return syncProjectRelations(
                projectId,
                requestedBoundaries,
                resolvedBoundaries,
                existingBoundaries,
                changed,
                new RelationStore<>(
                        Boundary::id,
                        boundaryRepository::save,
                        projectRepository::deleteProjectBoundaries,
                        projectRepository::addProjectBoundary
                )
        );
    }

    private List<ProjectContribution> syncProjectContributions(
            UUID projectId,
            @Nullable List<ProjectContribution> requestedContributions,
            List<ProjectContribution> resolvedContributions,
            List<ProjectContribution> existingContributions,
            boolean changed
    ) {
        if (requestedContributions == null || !changed) {
            return existingContributions;
        }
        if (!existingContributions.isEmpty()) {
            projectContributionRepository.deleteByProjectId(projectId);
        }
        if (resolvedContributions.isEmpty()) {
            return List.of();
        }
        Project owner = Project.forId(projectId);
        return resolvedContributions.stream()
                .map(item -> projectContributionRepository.save(item.withProject(owner)))
                .toList();
    }

    private @Nullable String validateProjectDetails(Project project) {
        if (project.minAge() != null && project.minAge() < 0) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Minimum age must be at least 0");
        }
        if (project.maxGroupSize() != null && project.maxGroupSize() < 1) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Maximum group size must be at least 1");
        }
        String normalizedImageUrl = normalizeAndValidateImageUrl(project.imageUrl());
        validateContributions(project.contributions());
        return normalizedImageUrl;
    }

    private void validateContributions(@Nullable List<ProjectContribution> contributions) {
        if (contributions == null) {
            return;
        }
        Set<ContributionKey> seenKeys = new HashSet<>();
        contributions.forEach(item -> {
            if (item == null || item.contributionType() == null) {
                throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Contribution type is required");
            }
            String normalizedTitle = Location.normalizeText(item.title());
            if (!seenKeys.add(new ContributionKey(item.contributionType(), normalizedTitle))) {
                String titleDetail = normalizedTitle != null ? " and title " + normalizedTitle : "";
                throw new HttpStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Duplicate project contribution for type " + item.contributionType() + titleDetail
                );
            }
        });
    }

    private List<ProjectContribution> normalizeContributions(@Nullable List<ProjectContribution> contributions) {
        if (contributions == null) {
            return List.of();
        }
        return contributions.stream()
                .map(item -> ProjectContribution.forCreation(
                        item.contributionType(),
                        item.availabilityUnit() != null ? item.availabilityUnit() : AvailabilityUnit.SPOT,
                        item.title(),
                        item.description()
                ))
                .toList();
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

    private static boolean sameContribution(ProjectContribution a, ProjectContribution b) {
        return a.contributionType() == b.contributionType()
                && a.availabilityUnit() == b.availabilityUnit()
                && Objects.equals(Location.normalizeText(a.title()), Location.normalizeText(b.title()))
                && Objects.equals(Location.normalizeText(a.description()), Location.normalizeText(b.description()));
    }

    private <T> List<T> syncProjectRelations(
            UUID projectId,
            @Nullable List<T> requested,
            List<T> resolved,
            List<T> existing,
            boolean changed,
            RelationStore<T> store
    ) {
        if (requested == null || !changed) {
            return existing;
        }
        List<T> persisted = resolved.stream()
                .map(item -> store.idExtractor().apply(item) == null ? store.repositorySaver().apply(item) : item)
                .toList();
        if (!existing.isEmpty()) {
            store.deleteAllForProject().accept(projectId);
        }
        persisted.stream()
                .map(store.idExtractor())
                .filter(Objects::nonNull)
                .forEach(relationId -> store.addRelationForProject().accept(projectId, relationId));
        return persisted;
    }

    private static boolean samePersistedOrSemanticLocation(Location a, Location b) {
        if (a.id() != null && b.id() != null) {
            return Objects.equals(a.id(), b.id());
        }
        return sameSemanticLocation(a, b);
    }

    private static boolean sameSemanticLocation(Location a, Location b) {
        return Objects.equals(a.name(), b.name())
                && Objects.equals(a.addressLine(), b.addressLine())
                && Objects.equals(a.city(), b.city())
                && Objects.equals(a.stateProvince(), b.stateProvince())
                && Objects.equals(a.postalCode(), b.postalCode())
                && Objects.equals(a.countryCode(), b.countryCode())
                && sameGeometry(a.geom(), b.geom())
                && Objects.equals(
                        LocationTimezones.normalizeTimezone(a.timezone()),
                        LocationTimezones.normalizeTimezone(b.timezone())
                )
                && Objects.equals(
                        Location.normalizeText(a.accessibilityNotes()),
                        Location.normalizeText(b.accessibilityNotes())
                );
    }

    private static boolean samePersistedOrSemanticBoundary(Boundary a, Boundary b) {
        if (a.id() != null && b.id() != null) {
            return Objects.equals(a.id(), b.id());
        }
        return sameSemanticBoundary(a, b);
    }

    private static boolean sameSemanticBoundary(Boundary a, Boundary b) {
        return Objects.equals(a.name(), b.name()) && sameGeometry(a.geom(), b.geom());
    }

    private static boolean sameGeometry(@Nullable Geometry a, @Nullable Geometry b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return a.equalsExact(b);
    }

    private Organization resolveTargetOrganization(User actor, Project existing, Project project) {
        Organization targetOrg = existing.organization();
        UUID existingOrgId = existing.organization() != null ? existing.organization().id() : null;

        if (project.organization() != null) {
            UUID requestedOrgId = project.organization().id();
            if (!Objects.equals(requestedOrgId, existingOrgId)) {
                if (!authorizationService.canReassignProject(actor, existing)) {
                    throw new HttpStatusException(HttpStatus.FORBIDDEN, "You do not have permission to reassign this project to another organization");
                }
                if (requestedOrgId == null) {
                    throw new HttpStatusException(HttpStatus.NOT_FOUND, "Target organization not found");
                }
                targetOrg = organizationRepository.findById(requestedOrgId)
                        .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, "Target organization not found"));
            }
        }
        return targetOrg;
    }

    private AdministrativeRegion resolveTargetRegion(
            User actor, Project existing, UUID effectiveOrgId, Project project) {
        UUID existingRegionId = existing.managingRegion() != null ? existing.managingRegion().id() : null;
        UUID requestedRegionId = project.managingRegion() != null ? project.managingRegion().id() : null;

        if (Objects.equals(requestedRegionId, existingRegionId)) {
            return existing.managingRegion();
        }
        if (requestedRegionId != null) {
            return assignManagingRegion(actor, effectiveOrgId, requestedRegionId);
        }
        unassignManagingRegion(actor, effectiveOrgId, existingRegionId);
        return null;
    }

    private AdministrativeRegion assignManagingRegion(
            User actor, UUID effectiveOrgId, UUID requestedRegionId) {
        if (effectiveOrgId == null || !authorizationService.canAssignManagingRegion(actor, effectiveOrgId, requestedRegionId)) {
            throw new HttpStatusException(HttpStatus.FORBIDDEN, UNAUTHORIZED_ASSIGN_REGION);
        }
        return administrativeRegionRepository.findById(requestedRegionId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.BAD_REQUEST, MANAGING_REGION_NOT_EXIST));
    }

    private void unassignManagingRegion(User actor, UUID effectiveOrgId, UUID existingRegionId) {
        if (effectiveOrgId == null || !authorizationService.canAssignManagingRegion(actor, effectiveOrgId, existingRegionId)) {
            throw new HttpStatusException(HttpStatus.FORBIDDEN, UNAUTHORIZED_UNASSIGN_REGION);
        }
    }

    private ProjectStatus determineUpdatedStatus(
            User actor,
            Project existing,
            Project transientProject,
            ProjectStatus requestedStatus,
            boolean locationsModified) {
        if (existing.status() == ProjectStatus.DRAFT
                && requestedStatus != null
                && requestedStatus != ProjectStatus.DRAFT) {
            if (requestedStatus != ProjectStatus.PENDING && requestedStatus != ProjectStatus.ACTIVE) {
                throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Draft projects can only be submitted for approval");
            }
            return authorizationService.evaluateProjectCreationByUser(actor, transientProject);
        }

        UUID existingOrgId = existing.organization() != null ? existing.organization().id() : null;
        Organization targetOrg = transientProject.organization();
        boolean reassigned = !Objects.equals(targetOrg != null ? targetOrg.id() : null, existingOrgId);
        if ((locationsModified || reassigned)
                && existing.status() == ProjectStatus.ACTIVE
                && (targetOrg == null || !authorizationService.areAllLocationsInOrgRegion(transientProject, targetOrg.id()))) {
            return ProjectStatus.PENDING;
        }
        return existing.status();
    }

    @Override
    @Transactional
    public void deleteProject(@NonNull UUID id, @NonNull UUID actorUserId) {
        User actor = authorizationService.requireActor(actorUserId);
        Project existing = requireModifiableProject(id, actor, "You do not have permission to delete this project");

        Project deleted = projectRepository.update(
                existing.withDeleted(OffsetDateTime.now(ZoneOffset.UTC), actor)
        );

        auditService.recordProjectAudit(deleted, actor, AuditAction.EDITED);
    }

    private Project requireModifiableProject(UUID id, User actor, String forbiddenMessage) {
        Project existing = projectRepository.findById(id).orElse(null);
        if (existing == null) {
            if (actor.role().hasPermission(Permission.SYSTEM_ADMIN)) {
                throw new HttpStatusException(HttpStatus.NOT_FOUND, PROJECT_NOT_FOUND);
            }
            throw new HttpStatusException(HttpStatus.FORBIDDEN, forbiddenMessage);
        }
        if (!authorizationService.canModifyProject(actor, existing)) {
            throw new HttpStatusException(HttpStatus.FORBIDDEN, forbiddenMessage);
        }
        if (existing.deletedAt() != null) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, PROJECT_NOT_FOUND);
        }
        return existing;
    }

    @Override
    @Transactional
    @NonNull
    public Project approveProject(@NonNull UUID id, @NonNull UUID actorUserId) {
        User actor = authorizationService.authorizeRegionalAdminApproval(actorUserId, id);

        Project existing = projectRepository.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, PROJECT_NOT_FOUND));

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
        User actor = authorizationService.authorizeRegionalAdminApproval(actorUserId, id);

        Project existing = projectRepository.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, PROJECT_NOT_FOUND));

        if (existing.status() == ProjectStatus.DRAFT || existing.status() == ProjectStatus.REJECTED) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Cannot reject a project in " + existing.status() + " status");
        }

        Project rejected = projectRepository.update(existing.withStatus(ProjectStatus.REJECTED));

        auditService.recordProjectAudit(rejected, actor, AuditAction.REJECTED);
        return rejected;
    }

    private record RelationStore<T>(
            Function<T, UUID> idExtractor,
            UnaryOperator<T> repositorySaver,
            Consumer<UUID> deleteAllForProject,
            BiConsumer<UUID, UUID> addRelationForProject
    ) {
    }

    private record ContributionKey(ContributionType contributionType, String title) {
    }
}
