package lol.pbu.kaiju.security;

import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.boundary.Boundary;
import lol.pbu.kaiju.boundary.BoundaryRepository;
import lol.pbu.kaiju.location.Location;
import lol.pbu.kaiju.location.LocationRepository;
import lol.pbu.kaiju.organization.Organization;
import lol.pbu.kaiju.organization.OrganizationType;
import lol.pbu.kaiju.organization.VerificationStatus;
import lol.pbu.kaiju.project.Project;
import lol.pbu.kaiju.project.ProjectStatus;
import lol.pbu.kaiju.shared.SpatialMappingService;
import lol.pbu.kaiju.shift.Shift;
import lol.pbu.kaiju.user.User;
import lol.pbu.kaiju.user.UserRepository;
import lol.pbu.kaiju.user.UserRole;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import static io.micronaut.http.HttpStatus.BAD_REQUEST;
import static io.micronaut.http.HttpStatus.FORBIDDEN;
import static io.micronaut.http.HttpStatus.NOT_FOUND;
import static io.micronaut.http.HttpStatus.UNAUTHORIZED;
import static lol.pbu.kaiju.project.ProjectStatus.ACTIVE;
import static lol.pbu.kaiju.project.ProjectStatus.PENDING;

@Singleton
@Transactional(readOnly = true)
public class AuthorizationService {

    public static final Set<ProjectStatus> ALLOWED_INITIAL_STATUSES = Set.of(
            ProjectStatus.DRAFT,
            ProjectStatus.PENDING,
            ProjectStatus.ACTIVE
    );

    private static final String ACTOR_NOT_FOUND = "Actor user not found";
    private static final String OUTSIDE_LOCATION_REGION_ERROR =
            "Forbidden: Only system admins or region directors for this area may modify this location";
    private static final String OUTSIDE_BOUNDARY_REGION_ERROR =
            "Forbidden: Only system admins or region directors for this area may modify this boundary";

    private final PermissionQueryRepository queryRepository;
    private final UserRepository userRepository;
    private final LocationRepository locationRepository;
    private final BoundaryRepository boundaryRepository;
    private final SpatialMappingService spatialMappingService;

    @Inject
    public AuthorizationService(
            PermissionQueryRepository queryRepository,
            UserRepository userRepository,
            LocationRepository locationRepository,
            BoundaryRepository boundaryRepository,
            SpatialMappingService spatialMappingService
    ) {
        this.queryRepository = queryRepository;
        this.userRepository = userRepository;
        this.locationRepository = locationRepository;
        this.boundaryRepository = boundaryRepository;
        this.spatialMappingService = spatialMappingService;
    }

    public AuthorizationService(
            PermissionQueryRepository queryRepository,
            UserRepository userRepository,
            LocationRepository locationRepository,
            BoundaryRepository boundaryRepository,
            GeometryFactory geometryFactory
    ) {
        this(
                queryRepository,
                userRepository,
                locationRepository,
                boundaryRepository,
                new SpatialMappingService(geometryFactory)
        );
    }

    public record CreationAuthority(
            boolean isGlobalAdmin,
            boolean isRegionalAdmin,
            boolean isOrgMember,
            boolean hasLocations,
            boolean inAssignedRegion
    ) {}

    @NonNull
    public CreationAuthority authorizeProjectCreation(@NonNull User user, @NonNull Project project) {
        return requireCreationAuthority(user, project);
    }

    private CreationAuthority requireCreationAuthority(User user, Project project) {
        UUID userId = user.id();
        boolean hasLocations = project.locations() != null && !project.locations().isEmpty();
        if (user.role().hasPermission(Permission.SYSTEM_ADMIN)) {
            return new CreationAuthority(true, false, false, hasLocations, false);
        }

        UUID organizationId = project.organization() != null ? project.organization().id() : null;
        boolean isOrgMember = organizationId != null && queryRepository.isAnyOrgMember(userId, organizationId);
        boolean isRegionalAdmin = isRegionalAdmin(user);
        boolean inAssignedRegion = isRegionalAdmin && isInAssignedRegion(project, userId, hasLocations);
        boolean isAuthorizedRegionalAdmin = isRegionalAdmin && inAssignedRegion;

        if (!isOrgMember && !isAuthorizedRegionalAdmin) {
            throw new HttpStatusException(FORBIDDEN, "User is not authorized to create a project for this organization");
        }
        return new CreationAuthority(false, isRegionalAdmin, isOrgMember, hasLocations, inAssignedRegion);
    }

    /**
     * Evaluates if a user can create a project at a specific location,
     * and whether it should be ACTIVE or placed in the PENDING queue.
     */
    @NonNull
    public ProjectStatus evaluateProjectCreationByUser(@NonNull UUID userId, @NonNull Project project) {
        return evaluateProjectCreationByUser(requireActor(userId), project);
    }

    @NonNull
    public ProjectStatus evaluateProjectCreationByUser(@NonNull User user, @NonNull Project project) {
        return evaluateProjectCreationByUser(user, project, requireCreationAuthority(user, project));
    }

    public void validateInitialStatus(@Nullable ProjectStatus status) {
        if (status != null && !ALLOWED_INITIAL_STATUSES.contains(status)) {
            throw new HttpStatusException(BAD_REQUEST, "Initial project status must be DRAFT, PENDING, or ACTIVE");
        }
    }

    public boolean isOrgVerified(@NonNull UUID organizationId) {
        return queryRepository.isOrgVerified(organizationId);
    }

    @NonNull
    public ProjectStatus evaluateProjectCreationByUser(
            @NonNull User user,
            @NonNull Project project,
            @NonNull CreationAuthority auth
    ) {
        validateInitialStatus(project.status());
        UUID userId = user.id();
        UUID organizationId = project.organization() != null ? project.organization().id() : null;

        if (project.status() == null || project.status() == ProjectStatus.DRAFT) {
            return ProjectStatus.DRAFT;
        }

        if (organizationId == null || !auth.hasLocations()) {
            return PENDING;
        }

        if (isVerifiedOrgManagerInRegion(userId, organizationId, project)) {
            return ACTIVE;
        }

        if (!auth.isGlobalAdmin() && auth.isRegionalAdmin()) {
            if (auth.inAssignedRegion()) {
                return ACTIVE;
            }
            if (auth.isOrgMember()) {
                return PENDING;
            }
            throw new HttpStatusException(FORBIDDEN, "Region Agents cannot post outside their boundaries without Org membership");
        }

        return PENDING;
    }

    private boolean isInAssignedRegion(Project project, UUID userId, boolean hasLocations) {
        boolean baseInRegion;
        if (hasLocations) {
            baseInRegion = areAllLocationsInAssignedRegion(project, userId);
        } else {
            baseInRegion = project.managingRegion() != null
                    && project.managingRegion().id() != null
                    && queryRepository.isUserInRegion(userId, project.managingRegion().id());
        }
        return baseInRegion && (!hasBoundaries(project) || areAllBoundariesInAssignedRegion(project, userId, false));
    }

    private boolean isVerifiedOrgManagerInRegion(UUID userId, UUID organizationId, Project project) {
        return queryRepository.isOrgVerified(organizationId)
                && queryRepository.isOrgManager(userId, organizationId)
                && areAllLocationsInOrgRegion(project, organizationId)
                && (!hasBoundaries(project) || areAllBoundariesInOrgRegion(project, organizationId));
    }

    public boolean areAllLocationsInOrgRegion(@NonNull Project project, @NonNull UUID organizationId) {
        return buildMultiPointWkb(project)
                .map(wkb -> queryRepository.areAllPointsInOrgRegion(organizationId, wkb))
                .orElse(false);
    }

    public boolean areAllBoundariesInOrgRegion(@NonNull Project project, @NonNull UUID organizationId) {
        return buildMultiPolygonWkb(project)
                .map(wkb -> queryRepository.areAllBoundariesInOrgRegion(organizationId, wkb))
                .orElse(false);
    }

    private boolean areAllLocationsInAssignedRegion(Project project, UUID userId) {
        return buildMultiPointWkb(project)
                .map(wkb -> queryRepository.areAllPointsInAgentAssignedRegion(userId, wkb))
                .orElse(false);
    }

    private boolean areAllBoundariesInAssignedRegion(@NonNull Project project, @NonNull UUID userId, boolean directorOnly) {
        return buildMultiPolygonWkb(project)
                .map(wkb -> directorOnly
                        ? queryRepository.areAllBoundariesInDirectorAssignedRegion(userId, wkb)
                        : queryRepository.areAllBoundariesInAgentAssignedRegion(userId, wkb))
                .orElse(false);
    }

    public boolean areAllLocationsInRegion(@NonNull Project project, @NonNull UUID regionId) {
        return buildMultiPointWkb(project)
                .map(wkb -> queryRepository.areAllPointsInRegion(regionId, wkb))
                .orElse(false);
    }

    public boolean areAllBoundariesInRegion(@NonNull Project project, @NonNull UUID regionId) {
        return buildMultiPolygonWkb(project)
                .map(wkb -> queryRepository.areAllBoundariesInRegion(regionId, wkb))
                .orElse(false);
    }

    private boolean hasBoundaries(@NonNull Project project) {
        return project.boundaries() != null && !project.boundaries().isEmpty();
    }

    private Optional<byte[]> buildMultiPointWkb(@NonNull Project project) {
        List<Location> locations = project.locations();
        if (locations == null || locations.isEmpty()) {
            return Optional.empty();
        }
        return spatialMappingService.buildMultiPointWkb(
                locations.stream()
                        .map(loc -> loc != null ? loc.geom() : null)
                        .toList()
        );
    }

    private Optional<byte[]> buildMultiPolygonWkb(@NonNull Project project) {
        List<Boundary> boundaries = project.boundaries();
        if (boundaries == null || boundaries.isEmpty()) {
            return Optional.empty();
        }
        return spatialMappingService.buildMultiPolygonWkb(
                boundaries.stream()
                        .map(boundary -> boundary != null ? boundary.geom() : null)
                        .toList()
        );
    }

    /**
     * Validates whether a user has authority to assign or reassign the project to a specific managing region.
     */
    public boolean canAssignManagingRegion(@NonNull UUID userId, @NonNull UUID organizationId, @NonNull UUID regionId) {
        return canAssignManagingRegion(requireActor(userId), organizationId, regionId);
    }

    public boolean canAssignManagingRegion(@NonNull User user, @NonNull UUID organizationId, @NonNull UUID regionId) {
        UUID userId = user.id();
        if (user.role().hasPermission(Permission.SYSTEM_ADMIN)) {
            return true;
        }
        boolean hasRegionalPermission = user.role().hasPermission(Permission.PROJECT_REASSIGN)
                || user.role().hasPermission(Permission.REGION_MANAGE)
                || user.role().hasPermission(Permission.PROJECT_APPROVE);
        if (hasRegionalPermission && queryRepository.isUserInRegion(userId, regionId)) {
            return true;
        }
        return queryRepository.isOrgManager(userId, organizationId) && queryRepository.isOrgInRegion(organizationId, regionId);
    }

    /**
     * Checks if a user can modify or delete a project.
     * System admins can modify anywhere, regional admins can modify in their boundary,
     * and org managers or admins can modify their org's projects.
     */
    public boolean canModifyProject(@NonNull UUID userId, @NonNull Project project) {
        return canModifyProject(requireActor(userId), project);
    }

    public boolean canModifyProject(@NonNull User user, @NonNull Project project) {
        if (user.role().hasPermission(Permission.SYSTEM_ADMIN)) {
            return true;
        }
        if (canRegionalAdminModifyProject(user, project.id())) {
            return true;
        }
        if (project.organization() == null || project.organization().id() == null) {
            return false;
        }
        return queryRepository.isOrgManager(user.id(), project.organization().id());
    }

    private boolean canRegionalAdminModifyProject(User user, UUID projectId) {
        if (!user.role().hasPermission(Permission.PROJECT_UPDATE) || !isRegionalAdmin(user)) {
            return false;
        }
        return hasProjectJurisdiction(user, projectId);
    }

    private boolean hasProjectJurisdiction(User user, UUID projectId) {
        if (projectId == null) {
            return false;
        }
        return hasProjectJurisdiction(user, projectId, queryRepository.countProjectLocations(projectId));
    }

    private boolean hasProjectJurisdiction(User user, UUID projectId, long locationCount) {
        if (locationCount == 0) {
            return user.role().hasPermission(Permission.REGION_MANAGE)
                    && queryRepository.isVirtualProjectInDirectorJurisdiction(user.id(), projectId)
                    && queryRepository.hasDirectorJurisdictionOverAllProjectBoundaries(user.id(), projectId);
        }
        return queryRepository.hasJurisdictionOverAllProjectLocations(user.id(), projectId)
                && queryRepository.hasJurisdictionOverAllProjectBoundaries(user.id(), projectId);
    }

    /**
     * Checks that a regional admin who updates project locations stays within their assigned region
     * and does not clear locations unless they hold director-level virtual-project authority.
     */
    public void authorizeProjectLocationUpdate(@NonNull User actor, @NonNull Project candidate) {
        UUID orgId = candidate.organization() != null ? candidate.organization().id() : null;
        authorizeProjectSpatialUpdate(actor, orgId, false, candidate, true, false);
    }

    /**
     * Checks that spatial updates (locations or boundaries) stay within the actor's assigned region.
     * Org managers cannot use their org exemption when reassigning a project across organizations.
     */
    public void authorizeProjectSpatialUpdate(
            @NonNull User actor,
            @Nullable UUID existingOrgId,
            boolean reassigned,
            @NonNull Project candidate,
            boolean locationsSubmitted,
            boolean boundariesSubmitted
    ) {
        if (actor.role().hasPermission(Permission.SYSTEM_ADMIN)) {
            return;
        }
        if (!reassigned && existingOrgId != null && queryRepository.isOrgManager(actor.id(), existingOrgId)) {
            return;
        }
        if (locationsSubmitted) {
            authorizeLocationsSpatialUpdate(actor, candidate);
        }
        boolean isVirtual = candidate.locations() == null || candidate.locations().isEmpty();
        if ((boundariesSubmitted || (locationsSubmitted && isVirtual))
                && hasBoundaries(candidate)
                && !areAllBoundariesInAssignedRegion(candidate, actor.id(), isVirtual)) {
            throw new HttpStatusException(FORBIDDEN, "You do not have geographic jurisdiction over the updated project boundaries");
        }
    }

    private void authorizeLocationsSpatialUpdate(User actor, Project candidate) {
        List<Location> updatedLocations = candidate.locations();
        if (updatedLocations == null || updatedLocations.isEmpty()) {
            if (!hasVirtualProjectJurisdiction(actor, candidate)) {
                throw new HttpStatusException(FORBIDDEN, "You do not have permission to remove all locations from this project");
            }
            return;
        }
        if (!areAllLocationsInAssignedRegion(candidate, actor.id())) {
            throw new HttpStatusException(FORBIDDEN, "You do not have geographic jurisdiction over the updated project locations");
        }
    }

    private boolean hasVirtualProjectJurisdiction(User actor, Project candidate) {
        if (!actor.role().hasPermission(Permission.REGION_MANAGE)) {
            return false;
        }
        if (candidate.managingRegion() != null && candidate.managingRegion().id() != null) {
            return queryRepository.isRegionDirector(actor.id(), candidate.managingRegion().id());
        }
        if (candidate.organization() != null && candidate.organization().id() != null) {
            return queryRepository.isVerifiedOrgInDirectorRegion(actor.id(), candidate.organization().id());
        }
        return false;
    }

    /**
     * Checks if a user can reassign a project to another organization.
     * Only users with PROJECT_REASSIGN permission can reassign a project
     * (system admins anywhere, or regional admins with jurisdiction).
     */
    public boolean canReassignProject(@NonNull UUID userId, @NonNull Project project) {
        return canReassignProject(requireActor(userId), project);
    }

    public boolean canReassignProject(@NonNull User user, @NonNull Project project) {
        if (!user.role().hasPermission(Permission.PROJECT_REASSIGN)) {
            return false;
        }
        if (user.role().hasPermission(Permission.SYSTEM_ADMIN)) {
            return true;
        }
        return hasProjectJurisdiction(user, project.id());
    }

    public boolean canReassignProject(
            @NonNull UUID userId,
            @NonNull Project project,
            @NonNull UUID targetOrganizationId
    ) {
        return canReassignProject(requireActor(userId), project, targetOrganizationId);
    }

    public boolean canReassignProject(
            @NonNull User user,
            @NonNull Project project,
            @NonNull UUID targetOrganizationId
    ) {
        if (!user.role().hasPermission(Permission.PROJECT_REASSIGN)) {
            return false;
        }
        if (user.role().hasPermission(Permission.SYSTEM_ADMIN)) {
            return true;
        }
        if (project.id() == null) {
            return false;
        }
        long locationCount = queryRepository.countProjectLocations(project.id());
        if (!hasProjectJurisdiction(user, project.id(), locationCount)) {
            return false;
        }
        return locationCount == 0
                ? queryRepository.isEligibleReassignmentTargetForRegionDirector(user.id(), targetOrganizationId)
                : queryRepository.isEligibleReassignmentTargetForRegionalReviewer(user.id(), targetOrganizationId);
    }

    /**
     * Checks that a regional admin (or global admin) has authority over the area to approve or reject a project.
     * For physical projects, all project locations and boundaries must sit inside the admin's assigned regions.
     * For virtual projects (no locations), only a region director whose region covers the project's organization
     * or managing region and all project boundaries can approve or reject.
     */
    @NonNull
    public User authorizeRegionalAdminApproval(@NonNull UUID regionalAdminId, @NonNull UUID projectId) {
        User actor = requireActor(regionalAdminId);
        if (actor.role().hasPermission(Permission.SYSTEM_ADMIN)) {
            return actor;
        }
        if (!actor.role().hasPermission(Permission.PROJECT_APPROVE)) {
            throw new HttpStatusException(FORBIDDEN, "You do not have permission to approve or reject projects.");
        }

        long locationCount = queryRepository.countProjectLocations(projectId);
        if (locationCount == 0) {
            if (!actor.role().hasPermission(Permission.REGION_MANAGE)) {
                throw new HttpStatusException(FORBIDDEN, "Region Agents do not have jurisdiction to approve virtual projects.");
            }
            if (queryRepository.isVirtualProjectInDirectorJurisdiction(regionalAdminId, projectId)
                    && queryRepository.hasDirectorJurisdictionOverAllProjectBoundaries(regionalAdminId, projectId)) {
                return actor;
            }
            throw new HttpStatusException(FORBIDDEN, "You do not have geographic jurisdiction to approve this virtual project.");
        }

        boolean hasJurisdiction = queryRepository.hasJurisdictionOverAllProjectLocations(regionalAdminId, projectId)
                && queryRepository.hasJurisdictionOverAllProjectBoundaries(regionalAdminId, projectId);
        if (!hasJurisdiction) {
            throw new HttpStatusException(FORBIDDEN, "You do not have geographic jurisdiction to approve this project.");
        }
        return actor;
    }

    public boolean isSystemAdmin(@Nullable UUID userId) {
        return hasAnyPermission(userId, Permission.SYSTEM_ADMIN);
    }

    public void authorizeSystemAdmin(@NonNull UUID userId) {
        if (!isSystemAdmin(userId)) {
            throw new HttpStatusException(FORBIDDEN, "Forbidden: Only system administrators may perform this action");
        }
    }

    /**
     * Checks if a user can view a project.
     * Active non-deleted projects from public, verified, non-expired organizations are visible to everyone;
     * other projects are visible to system admins, organization members, project sponsors,
     * and regional admins with jurisdiction.
     */
    public boolean canViewProject(@Nullable UUID userId, @NonNull Project project) {
        if (project.deletedAt() != null) {
            return false;
        }
        if (project.status() == ACTIVE && isPubliclyVisible(project.organization())) {
            return true;
        }
        if (userId == null) {
            return false;
        }
        return canViewProjectForActor(requireActor(userId), project);
    }

    public boolean canViewProjectForActor(@Nullable User actor, @NonNull Project project) {
        if (project.deletedAt() != null) {
            return false;
        }
        if (project.status() == ACTIVE && isPubliclyVisible(project.organization())) {
            return true;
        }
        if (actor == null) {
            return false;
        }
        if (actor.role().hasPermission(Permission.SYSTEM_ADMIN)) {
            return true;
        }
        if (project.organization() != null
                && project.organization().id() != null
                && queryRepository.isAnyOrgMember(actor.id(), project.organization().id())) {
            return true;
        }
        if (project.id() != null && queryRepository.isProjectSponsor(actor.id(), project.id())) {
            return true;
        }
        if (!isRegionalAdmin(actor) || project.id() == null) {
            return false;
        }
        long locationCount = queryRepository.countProjectLocations(project.id());
        if (hasProjectJurisdiction(actor, project.id(), locationCount)) {
            return true;
        }
        return locationCount == 0
                && project.managingRegion() != null
                && project.managingRegion().id() != null
                && queryRepository.isUserInRegion(actor.id(), project.managingRegion().id());
    }

    /**
     * Checks if a user can create, update, or delete shifts for a project.
     * Permits system admins, org managers/admins, regional admins with jurisdiction, and project sponsors.
     */
    public boolean canManageShift(@NonNull UUID userId, @NonNull Project project) {
        return canManageShift(requireActor(userId), project);
    }

    public boolean canManageShift(@NonNull User actor, @NonNull Project project) {
        UUID userId = actor.id();
        if (actor.role().hasPermission(Permission.SYSTEM_ADMIN)) {
            return true;
        }
        if (project.organization() != null
                && project.organization().id() != null
                && queryRepository.isOrgManager(userId, project.organization().id())) {
            return true;
        }
        if (isRegionalAdmin(actor) && hasProjectJurisdiction(actor, project.id())) {
            return true;
        }
        return project.id() != null && queryRepository.isProjectSponsor(userId, project.id());
    }

    public void authorizeShiftManagement(@NonNull UUID userId, @NonNull Project project) {
        authorizeShiftManagement(requireActor(userId), project);
    }

    public void authorizeShiftManagement(@NonNull User actor, @NonNull Project project) {
        if (!canManageShift(actor, project)) {
            throw new HttpStatusException(FORBIDDEN, "Forbidden: You do not have permission to manage shifts for this project");
        }
    }

    public boolean canViewShift(@Nullable UUID userId, @NonNull Shift shift) {
        if (shift.project() == null) {
            if (userId != null) {
                requireActor(userId);
            }
            return false;
        }
        return canViewProject(userId, shift.project());
    }

    public boolean canViewShiftForActor(@Nullable User actor, @NonNull Shift shift) {
        if (shift.project() == null) {
            return false;
        }
        return canViewProjectForActor(actor, shift.project());
    }

    public void authorizeShiftView(@Nullable UUID userId, @NonNull Shift shift) {
        if (!canViewShift(userId, shift)) {
            if (userId == null) {
                throw new HttpStatusException(UNAUTHORIZED, ACTOR_NOT_FOUND);
            }
            throw new HttpStatusException(FORBIDDEN, "Forbidden: You do not have permission to view this shift");
        }
    }

    public boolean canViewOrganization(@Nullable UUID userId, @NonNull Organization organization) {
        if (isPubliclyVisible(organization)) {
            return true;
        }
        if (userId == null) {
            return false;
        }
        return canViewOrganizationForActor(requireActor(userId), organization);
    }

    public boolean canViewOrganizationForActor(@Nullable User actor, @NonNull Organization organization) {
        if (isPubliclyVisible(organization)) {
            return true;
        }
        if (actor == null) {
            return false;
        }
        return actor.role().hasPermission(Permission.SYSTEM_ADMIN)
                || (organization.id() != null && queryRepository.isAnyOrgMember(actor.id(), organization.id()));
    }

    public void authorizeOrganizationView(@Nullable UUID actorUserId, @NonNull Organization organization) {
        if (!canViewOrganization(actorUserId, organization)) {
            if (actorUserId == null) {
                throw new HttpStatusException(UNAUTHORIZED, ACTOR_NOT_FOUND);
            }
            throw new HttpStatusException(FORBIDDEN, "Forbidden: You do not have permission to view this organization");
        }
    }

    public void authorizeOrganizationUpdate(@NonNull UUID userId, @NonNull UUID organizationId) {
        User actor = requireActor(userId);
        if (actor.role().hasPermission(Permission.SYSTEM_ADMIN)
                || queryRepository.isOrgManager(userId, organizationId)) {
            return;
        }
        throw new HttpStatusException(FORBIDDEN, "Only global admins or organization managers can update this organization");
    }

    public void authorizeOrganizationAdmin(@NonNull UUID userId, @NonNull UUID organizationId) {
        User actor = requireActor(userId);
        authorizeOrganizationAdmin(actor.id(), actor.role()::hasPermission, organizationId);
    }

    void authorizeOrganizationAdmin(
            @NonNull UUID actorId,
            @NonNull Predicate<Permission> hasPermission,
            @NonNull UUID organizationId
    ) {
        if (hasPermission.test(Permission.SYSTEM_ADMIN) || queryRepository.isOrgAdmin(actorId, organizationId)) {
            return;
        }
        throw new HttpStatusException(
                FORBIDDEN,
                "Forbidden: Only organization admins or system administrators may manage this organization"
        );
    }

    public void authorizeOrganizationUserView(
            @NonNull UUID actorUserId,
            @NonNull UUID targetUserId,
            @NonNull UUID organizationId
    ) {
        User actor = requireActor(actorUserId);
        if (actorUserId.equals(targetUserId)) {
            return;
        }
        authorizeOrganizationAdmin(actor.id(), actor.role()::hasPermission, organizationId);
    }

    public boolean isLeadOrgAdmin(@NonNull UUID userId, @NonNull UUID organizationId) {
        return queryRepository.isLeadOrgAdmin(userId, organizationId);
    }

    public void authorizeLeadOrgAdmin(@NonNull UUID actorUserId, @NonNull UUID organizationId) {
        User actor = requireActor(actorUserId);
        if (actor.role().hasPermission(Permission.SYSTEM_ADMIN)
                || queryRepository.isLeadOrgAdmin(actor.id(), organizationId)) {
            return;
        }
        throw new HttpStatusException(
                FORBIDDEN,
                "Forbidden: Only the lead organization admin or a system administrator may perform this action"
        );
    }

    @NonNull
    public User authorizeOrganizationVerification(@NonNull UUID userId) {
        User actor = requireActor(userId);
        if (!actor.role().hasPermission(Permission.SYSTEM_ADMIN)) {
            throw new HttpStatusException(FORBIDDEN, "Only system admins can change organization verification status");
        }
        return actor;
    }

    @NonNull
    public User authorizeOrganizationVerification(@NonNull UUID actorUserId, @NonNull UUID organizationId) {
        User actor = requireActor(actorUserId);
        if (actor.role().hasPermission(Permission.SYSTEM_ADMIN)) {
            return actor;
        }
        if (!isRegionalAdmin(actor)) {
            throw new HttpStatusException(
                    FORBIDDEN,
                    "Only system admins or regional reviewers can change organization verification status"
            );
        }
        if (!queryRepository.isOrgInRegionalReviewerJurisdiction(actor.id(), organizationId)) {
            throw new HttpStatusException(
                    FORBIDDEN,
                    "You do not have regional jurisdiction to verify this organization"
            );
        }
        return actor;
    }

    public void authorizeRegionDirector(@NonNull UUID userId, @NonNull UUID regionId) {
        authorizeRegionDirector(requireActor(userId), regionId);
    }

    private void authorizeRegionDirector(User actor, UUID regionId) {
        if (actor.role().hasPermission(Permission.SYSTEM_ADMIN)) {
            return;
        }
        if (!actor.role().hasPermission(Permission.REGION_MANAGE)
                || !queryRepository.isRegionDirector(actor.id(), regionId)) {
            throw new HttpStatusException(
                    FORBIDDEN,
                    "Forbidden: Only system admins or region directors of this region may manage region members"
            );
        }
    }

    public void authorizeRegionUserView(
            @NonNull UUID actorUserId,
            @NonNull UUID targetUserId,
            @NonNull UUID regionId
    ) {
        User actor = requireActor(actorUserId);
        if (actorUserId.equals(targetUserId)) {
            return;
        }
        authorizeRegionDirector(actor, regionId);
    }

    public void authorizeLocationCreate(@NonNull UUID userId, @Nullable Point point) {
        if (isSystemAdminForRegionAction(userId, OUTSIDE_LOCATION_REGION_ERROR)) {
            return;
        }
        if (point == null || !locationRepository.isPointInDirectorRegion(userId, point)) {
            throw new HttpStatusException(FORBIDDEN, OUTSIDE_LOCATION_REGION_ERROR);
        }
    }

    public void authorizeLocationUpdate(@NonNull UUID userId, @NonNull UUID locationId, @Nullable Point point) {
        if (isSystemAdminForRegionAction(userId, OUTSIDE_LOCATION_REGION_ERROR)) {
            return;
        }
        if (!locationRepository.isLocationInDirectorRegion(userId, locationId)
                || point == null
                || !locationRepository.isPointInDirectorRegion(userId, point)) {
            throw new HttpStatusException(FORBIDDEN, OUTSIDE_LOCATION_REGION_ERROR);
        }
    }

    public void authorizeLocationDelete(@NonNull UUID userId, @NonNull UUID locationId) {
        if (isSystemAdminForRegionAction(userId, OUTSIDE_LOCATION_REGION_ERROR)) {
            return;
        }
        if (!locationRepository.isLocationInDirectorRegion(userId, locationId)) {
            throw new HttpStatusException(FORBIDDEN, OUTSIDE_LOCATION_REGION_ERROR);
        }
    }

    public void authorizeBoundaryCreate(@NonNull UUID userId, @Nullable Geometry geom) {
        if (isSystemAdminForRegionAction(userId, OUTSIDE_BOUNDARY_REGION_ERROR)) {
            return;
        }
        if (geom == null || !boundaryRepository.isGeometryInDirectorRegion(userId, geom)) {
            throw new HttpStatusException(FORBIDDEN, OUTSIDE_BOUNDARY_REGION_ERROR);
        }
    }

    public void authorizeBoundaryUpdate(@NonNull UUID userId, @NonNull UUID boundaryId, @Nullable Geometry geom) {
        if (isSystemAdminForRegionAction(userId, OUTSIDE_BOUNDARY_REGION_ERROR)) {
            return;
        }
        if (!boundaryRepository.isBoundaryInDirectorRegion(userId, boundaryId)
                || geom == null
                || !boundaryRepository.isGeometryInDirectorRegion(userId, geom)) {
            throw new HttpStatusException(FORBIDDEN, OUTSIDE_BOUNDARY_REGION_ERROR);
        }
    }

    public void authorizeBoundaryDelete(@NonNull UUID userId, @NonNull UUID boundaryId) {
        if (isSystemAdminForRegionAction(userId, OUTSIDE_BOUNDARY_REGION_ERROR)) {
            return;
        }
        if (!boundaryRepository.isBoundaryInDirectorRegion(userId, boundaryId)) {
            throw new HttpStatusException(FORBIDDEN, OUTSIDE_BOUNDARY_REGION_ERROR);
        }
    }

    private boolean isSystemAdminForRegionAction(@NonNull UUID userId, String forbiddenMessage) {
        User actor = requireActor(userId);
        if (actor.role().hasPermission(Permission.SYSTEM_ADMIN)) {
            return true;
        }
        if (!actor.role().hasPermission(Permission.REGION_MANAGE)) {
            throw new HttpStatusException(FORBIDDEN, forbiddenMessage);
        }
        return false;
    }

    public void authorizeSelfOrUserManager(@NonNull UUID actorUserId, @NonNull UUID targetUserId) {
        User actor = requireActor(actorUserId);
        if (actorUserId.equals(targetUserId)
                || actor.role().hasPermission(Permission.SYSTEM_USER_MANAGE)
                || actor.role().hasPermission(Permission.SYSTEM_ADMIN)) {
            return;
        }
        throw new HttpStatusException(FORBIDDEN, "Forbidden: You cannot modify or delete another user's account");
    }

    public void authorizeUserCreation(@NonNull UUID actorUserId, @NonNull UserRole targetRole) {
        User actor = requireActor(actorUserId);
        authorizeUserCreation(actor.role()::hasPermission, targetRole);
    }

    void authorizeUserCreation(@NonNull Predicate<Permission> hasPermission, @NonNull UserRole targetRole) {
        if (targetRole != UserRole.STANDARD_USER) {
            if (!hasPermission.test(Permission.SYSTEM_ADMIN)) {
                throw new HttpStatusException(
                        FORBIDDEN,
                        "Forbidden: Only system administrators can assign elevated user roles"
                );
            }
            return;
        }
        if (!hasPermission.test(Permission.SYSTEM_USER_MANAGE) && !hasPermission.test(Permission.SYSTEM_ADMIN)) {
            throw new HttpStatusException(
                    FORBIDDEN,
                    "Forbidden: Only user managers or system administrators can create users"
            );
        }
    }

    public void authorizeUserManager(@NonNull UUID actorUserId) {
        if (!hasAnyPermission(actorUserId, Permission.SYSTEM_USER_MANAGE, Permission.SYSTEM_ADMIN)) {
            throw new HttpStatusException(
                    FORBIDDEN,
                    "Forbidden: Only user managers or system administrators can manage users"
            );
        }
    }

    @NonNull
    public User requireActor(@NonNull UUID userId) {
        return userRepository.findById(userId)
                .filter(user -> !user.isDeleted())
                .orElseThrow(() -> new HttpStatusException(UNAUTHORIZED, ACTOR_NOT_FOUND));
    }

    @NonNull
    public User requireActiveUser(@NonNull UUID userId) {
        return userRepository.findById(userId)
                .filter(user -> !user.isDeleted())
                .orElseThrow(() -> new HttpStatusException(NOT_FOUND, "User not found"));
    }

    private boolean isRegionalAdmin(User user) {
        return user.role().hasPermission(Permission.PROJECT_APPROVE)
                || user.role().hasPermission(Permission.REGION_MANAGE);
    }

    private boolean hasAnyPermission(@Nullable UUID userId, Permission... permissions) {
        if (userId == null) {
            return false;
        }
        User actor = requireActor(userId);
        return Arrays.stream(permissions).anyMatch(actor.role()::hasPermission);
    }

    public static boolean isPubliclyVisible(@Nullable Organization org) {
        if (org == null) {
            return false;
        }
        boolean notExpired = org.verificationExpiresAt() == null
                || org.verificationExpiresAt().isAfter(OffsetDateTime.now(ZoneOffset.UTC));
        return Boolean.TRUE.equals(org.isPublic())
                && org.organizationType() != OrganizationType.PERSONAL_WORKSPACE
                && org.verificationStatus() == VerificationStatus.VERIFIED
                && notExpired;
    }
}
