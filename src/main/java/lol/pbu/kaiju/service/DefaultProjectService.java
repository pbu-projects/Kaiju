package lol.pbu.kaiju.service;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.Sort;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.domain.AdministrativeRegion;
import lol.pbu.kaiju.domain.Boundary;
import lol.pbu.kaiju.domain.Location;
import lol.pbu.kaiju.domain.Organization;
import lol.pbu.kaiju.domain.Project;
import lol.pbu.kaiju.domain.Shift;
import lol.pbu.kaiju.domain.User;
import lol.pbu.kaiju.model.AuditAction;
import lol.pbu.kaiju.model.LocationScheduleView;
import lol.pbu.kaiju.model.LocationShiftView;
import lol.pbu.kaiju.model.ProjectLocationsView;
import lol.pbu.kaiju.model.ProjectPageRow;
import lol.pbu.kaiju.model.ProjectStatus;
import lol.pbu.kaiju.model.ShiftView;
import lol.pbu.kaiju.repository.AdministrativeRegionRepository;
import lol.pbu.kaiju.repository.BoundaryRepository;
import lol.pbu.kaiju.repository.LocationRepository;
import lol.pbu.kaiju.repository.OrganizationRepository;
import lol.pbu.kaiju.repository.ProjectRepository;
import lol.pbu.kaiju.repository.ShiftRepository;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.security.AuthorizationService.CreationAuthority;
import lol.pbu.kaiju.security.Permission;
import lol.pbu.kaiju.util.LocationTimezones;
import lol.pbu.kaiju.util.PageRequests;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.locationtech.jts.geom.Geometry;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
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
import java.util.function.UnaryOperator;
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

    private final ProjectRepository projectRepository;
    private final AdministrativeRegionRepository administrativeRegionRepository;
    private final OrganizationRepository organizationRepository;
    private final LocationRepository locationRepository;
    private final BoundaryRepository boundaryRepository;
    private final ShiftRepository shiftRepository;
    private final ShiftService shiftService;
    private final AuthorizationService authorizationService;
    private final AuditService auditService;

    public DefaultProjectService(
            ProjectRepository projectRepository,
            AdministrativeRegionRepository administrativeRegionRepository,
            OrganizationRepository organizationRepository,
            LocationRepository locationRepository,
            BoundaryRepository boundaryRepository,
            ShiftRepository shiftRepository,
            ShiftService shiftService,
            AuthorizationService authorizationService,
            AuditService auditService
    ) {
        this.projectRepository = projectRepository;
        this.administrativeRegionRepository = administrativeRegionRepository;
        this.organizationRepository = organizationRepository;
        this.locationRepository = locationRepository;
        this.boundaryRepository = boundaryRepository;
        this.shiftRepository = shiftRepository;
        this.shiftService = shiftService;
        this.authorizationService = authorizationService;
        this.auditService = auditService;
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
        Optional<Project> projectOpt = projectRepository.findByIdAndDeletedAtIsNull(id);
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

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        Sort shiftSort = Sort.of(Sort.Order.asc("startTime"), Sort.Order.asc("id"));
        List<Shift> projectShifts = shiftRepository.findByProjectIdAndProjectDeletedAtIsNull(id, shiftSort)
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

        return Optional.of(new ProjectLocationsView(project.id(), locations, virtualShifts));
    }

    @Override
    @Transactional
    @NonNull
    public Project createProject(@NonNull Project project, @NonNull UUID actorUserId) {
        User actor = authorizationService.requireActor(actorUserId);
        CreationAuthority creationAuthority = authorizationService.authorizeProjectCreation(actor, project);

        if (project.organization() == null || project.organization().id() == null) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, ORGANIZATION_REQUIRED);
        }

        List<Location> domainLocations = project.locations() != null
                ? LocationTimezones.resolveNewLocations(locationRepository, project.locations())
                : List.of();
        List<Boundary> domainBoundaries = project.boundaries() != null ? project.boundaries() : List.of();
        ProjectStatus requestedStatus = project.status() != null ? project.status() : ProjectStatus.DRAFT;

        Organization org = organizationRepository.findById(project.organization().id()).orElse(null);
        if (org == null) {
            if (actor.role().hasPermission(Permission.SYSTEM_ADMIN)) {
                throw new HttpStatusException(HttpStatus.BAD_REQUEST, ORGANIZATION_REQUIRED);
            }
            throw new HttpStatusException(HttpStatus.FORBIDDEN, "User is not authorized to create a project for this organization");
        }

        AdministrativeRegion managingRegion = validateAndResolveManagingRegion(project, org.id(), actor);

        Project candidate = project.withCreationDetails(
                org,
                managingRegion,
                requestedStatus,
                OffsetDateTime.now(ZoneOffset.UTC),
                domainLocations,
                domainBoundaries
        );

        ProjectStatus initialStatus = authorizationService.evaluateProjectCreationByUser(actor, candidate, creationAuthority);
        Project saved = projectRepository.save(candidate.withStatus(initialStatus));
        List<Location> persistedLocations = syncProjectLocations(saved.id(), project.locations(), domainLocations, List.of(), !domainLocations.isEmpty());
        List<Boundary> persistedBoundaries = syncProjectBoundaries(saved.id(), project.boundaries(), domainBoundaries, List.of(), !domainBoundaries.isEmpty());
        Project created = saved.withLocations(persistedLocations).withBoundaries(persistedBoundaries);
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

        Organization targetOrg = resolveTargetOrganization(actor, existing, project);
        UUID existingOrgId = existing.organization() != null ? existing.organization().id() : null;
        UUID effectiveOrgId = targetOrg != null ? targetOrg.id() : existingOrgId;
        AdministrativeRegion targetRegion = resolveTargetRegion(actor, existing, effectiveOrgId, project);

        List<Location> existingLocations = existing.locations() != null ? existing.locations() : List.of();
        List<Boundary> existingBoundaries = existing.boundaries() != null ? existing.boundaries() : List.of();
        List<Location> domainLocations = resolveRequestedLocations(project.locations(), existingLocations);
        List<Boundary> domainBoundaries = resolveRequestedBoundaries(project.boundaries(), existingBoundaries);
        boolean locationsModified = areRelationsChanged(
                project.locations(),
                domainLocations,
                existingLocations,
                DefaultProjectService::samePersistedOrSemanticLocation
        );
        boolean boundariesModified = areRelationsChanged(
                project.boundaries(),
                domainBoundaries,
                existingBoundaries,
                DefaultProjectService::samePersistedOrSemanticBoundary
        );

        Project candidate = existing.withUpdatedDetails(
                targetOrg,
                targetRegion,
                project,
                project.status() != null ? project.status() : existing.status(),
                domainLocations,
                domainBoundaries
        );

        if (project.locations() != null) {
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
                project.status(),
                locationsModified
        );

        List<Location> syncedLocations = syncProjectLocations(
                id,
                project.locations(),
                domainLocations,
                existingLocations,
                locationsModified
        );
        List<Boundary> syncedBoundaries = syncProjectBoundaries(
                id,
                project.boundaries(),
                domainBoundaries,
                existingBoundaries,
                boundariesModified
        );
        Project updated = projectRepository.update(
                candidate.withLocations(syncedLocations).withBoundaries(syncedBoundaries).withStatus(newStatus)
        );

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
}
