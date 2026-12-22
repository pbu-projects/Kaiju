package lol.pbu.kaiju.project;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.organization.Organization;
import lol.pbu.kaiju.organization.OrganizationRepository;
import lol.pbu.kaiju.region.AdministrativeRegion;
import lol.pbu.kaiju.region.AdministrativeRegionRepository;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.security.AuthorizationService.CreationAuthority;
import lol.pbu.kaiju.security.Permission;
import lol.pbu.kaiju.user.User;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

@Singleton
@Transactional(readOnly = true)
public class ProjectAccessService {

    static final String PROJECT_NOT_FOUND = "Project not found";
    private static final String MANAGING_REGION_NOT_EXIST = "Managing region does not exist";
    private static final String LOCATIONS_NOT_IN_REGION = "Project locations do not fall within the specified managing region";
    private static final String UNAUTHORIZED_ASSIGN_REGION = "You do not have authority to assign this managing region";
    private static final String UNAUTHORIZED_UNASSIGN_REGION = "You do not have authority to unassign this managing region";
    static final String ORGANIZATION_REQUIRED = "Organization is required";

    private final OrganizationRepository organizationRepository;
    private final AdministrativeRegionRepository administrativeRegionRepository;
    private final AuthorizationService authorizationService;

    public ProjectAccessService(
            OrganizationRepository organizationRepository,
            AdministrativeRegionRepository administrativeRegionRepository,
            AuthorizationService authorizationService
    ) {
        this.organizationRepository = organizationRepository;
        this.administrativeRegionRepository = administrativeRegionRepository;
        this.authorizationService = authorizationService;
    }

    @NonNull
    public User requireActor(@NonNull UUID actorUserId) {
        return authorizationService.requireActor(actorUserId);
    }

    @NonNull
    public CreationAuthority authorizeProjectCreation(@NonNull User actor, @NonNull Project project) {
        return authorizationService.authorizeProjectCreation(actor, project);
    }

    @NonNull
    public Organization resolveOrganizationForCreate(@NonNull Project project, @NonNull User actor) {
        if (project.organization() == null || project.organization().id() == null) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, ORGANIZATION_REQUIRED);
        }
        Organization org = organizationRepository.findById(project.organization().id()).orElse(null);
        if (org == null) {
            if (actor.role().hasPermission(Permission.SYSTEM_ADMIN)) {
                throw new HttpStatusException(HttpStatus.BAD_REQUEST, ORGANIZATION_REQUIRED);
            }
            throw new HttpStatusException(HttpStatus.FORBIDDEN, "User is not authorized to create a project for this organization");
        }
        return org;
    }

    @Nullable
    public AdministrativeRegion resolveManagingRegion(
            @NonNull Project project,
            @NonNull UUID orgId,
            @NonNull User actor
    ) {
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

    @NonNull
    public ProjectStatus evaluateProjectCreationByUser(
            @NonNull User actor,
            @NonNull Project candidate,
            @NonNull CreationAuthority creationAuthority
    ) {
        return authorizationService.evaluateProjectCreationByUser(actor, candidate, creationAuthority);
    }

    @NonNull
    public Project requireModifiableProject(
            @Nullable Project existing,
            @NonNull User actor,
            @NonNull String forbiddenMessage
    ) {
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

    @Nullable
    public Organization resolveTargetOrganization(
            @NonNull User actor,
            @NonNull Project existing,
            @NonNull Project project
    ) {
        Organization targetOrg = existing.organization();
        UUID existingOrgId = existing.organization() != null ? existing.organization().id() : null;

        if (project.organization() != null) {
            UUID requestedOrgId = project.organization().id();
            if (!Objects.equals(requestedOrgId, existingOrgId)) {
                if (!authorizationService.canReassignProject(actor, existing)) {
                    throw new HttpStatusException(
                            HttpStatus.FORBIDDEN,
                            "You do not have permission to reassign this project to another organization"
                    );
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

    @Nullable
    public AdministrativeRegion resolveTargetRegion(
            @NonNull User actor,
            @NonNull Project existing,
            @Nullable UUID effectiveOrgId,
            @NonNull Project project
    ) {
        UUID existingRegionId = existing.managingRegion() != null ? existing.managingRegion().id() : null;
        UUID requestedRegionId = project.managingRegion() != null ? project.managingRegion().id() : null;

        if (Objects.equals(requestedRegionId, existingRegionId)) {
            return existing.managingRegion();
        }
        if (requestedRegionId != null) {
            return assignManagingRegion(actor, effectiveOrgId, requestedRegionId);
        }
        if (existing.status() == ProjectStatus.PENDING || existing.status() == ProjectStatus.PENDING_UPDATE) {
            return existing.managingRegion();
        }
        unassignManagingRegion(actor, effectiveOrgId, existingRegionId);
        return null;
    }

    private AdministrativeRegion assignManagingRegion(
            User actor,
            @Nullable UUID effectiveOrgId,
            UUID requestedRegionId
    ) {
        if (effectiveOrgId == null || !authorizationService.canAssignManagingRegion(actor, effectiveOrgId, requestedRegionId)) {
            throw new HttpStatusException(HttpStatus.FORBIDDEN, UNAUTHORIZED_ASSIGN_REGION);
        }
        return administrativeRegionRepository.findById(requestedRegionId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.BAD_REQUEST, MANAGING_REGION_NOT_EXIST));
    }

    private void unassignManagingRegion(
            User actor,
            @Nullable UUID effectiveOrgId,
            @NonNull UUID existingRegionId
    ) {
        if (effectiveOrgId == null || !authorizationService.canAssignManagingRegion(actor, effectiveOrgId, existingRegionId)) {
            throw new HttpStatusException(HttpStatus.FORBIDDEN, UNAUTHORIZED_UNASSIGN_REGION);
        }
    }

    public void authorizeProjectLocationUpdate(@NonNull User actor, @NonNull Project candidate) {
        authorizationService.authorizeProjectLocationUpdate(actor, candidate);
    }

    public boolean areAllLocationsInRegion(@NonNull Project candidate, @NonNull UUID regionId) {
        return authorizationService.areAllLocationsInRegion(candidate, regionId);
    }

    public void validateLocationsInRegion(
            @NonNull Project candidate,
            @Nullable AdministrativeRegion targetRegion,
            boolean hasLocations
    ) {
        if (targetRegion != null && targetRegion.id() != null && hasLocations
                && !authorizationService.areAllLocationsInRegion(candidate, targetRegion.id())) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, LOCATIONS_NOT_IN_REGION);
        }
    }

    @NonNull
    public ProjectStatus determineUpdatedStatus(
            @NonNull User actor,
            @NonNull Project existing,
            @NonNull Project transientProject,
            @Nullable ProjectStatus requestedStatus,
            boolean locationsModified
    ) {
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
                && (targetOrg == null || targetOrg.id() == null || !authorizationService.areAllLocationsInOrgRegion(transientProject, targetOrg.id()))) {
            return ProjectStatus.PENDING;
        }
        return existing.status();
    }
}
