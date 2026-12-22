package lol.pbu.kaiju.project;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Delete;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.Put;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lol.pbu.kaiju.boundary.Boundary;
import lol.pbu.kaiju.location.Location;
import lol.pbu.kaiju.moderation.ModerationService;
import lol.pbu.kaiju.organization.Organization;
import lol.pbu.kaiju.region.AdministrativeRegion;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.shared.PageRequests;
import lol.pbu.kaiju.shared.SpatialMappingService;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.locationtech.jts.geom.Point;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static io.micronaut.security.rules.SecurityRule.IS_ANONYMOUS;
import static io.micronaut.security.rules.SecurityRule.IS_AUTHENTICATED;
import static lol.pbu.kaiju.security.Permission.PROJECT_APPROVE_CLAIM;

@ExecuteOn(TaskExecutors.VIRTUAL)
@Secured(IS_AUTHENTICATED)
@Controller("/projects")
public class ProjectController {

    public static final String DEFAULT_SORT_FIELD = "title";
    public static final Set<String> ALLOWED_SORT_FIELDS = Set.of(
            "id", DEFAULT_SORT_FIELD, "description", "projectType", "status", "createdAt"
    );

    private final ProjectService projectService;
    private final SpatialMappingService spatialMappingService;
    private final AuthorizationService authorizationService;
    private final ModerationService moderationService;

    public ProjectController(
            ProjectService projectService,
            SpatialMappingService spatialMappingService,
            AuthorizationService authorizationService,
            ModerationService moderationService
    ) {
        this.projectService = projectService;
        this.spatialMappingService = spatialMappingService;
        this.authorizationService = authorizationService;
        this.moderationService = moderationService;
    }

    @Secured(IS_ANONYMOUS)
    @Get
    public CursoredPage<Project> getProjects(
            @Nullable String title,
            @Nullable @Valid CursoredPageable pageable,
            @Nullable Principal principal
    ) {
        CursoredPageable resolved = PageRequests.resolvePageable(pageable, DEFAULT_SORT_FIELD, ALLOWED_SORT_FIELDS);
        UUID userId = principal != null ? UUID.fromString(principal.getName()) : null;
        if (authorizationService.isSystemAdmin(userId)) {
            return projectService.getProjects(title, resolved);
        }
        return projectService.getPublicProjects(title, resolved);
    }

    @Secured(IS_ANONYMOUS)
    @Get("/{id}")
    public Optional<Project> getProject(@PathVariable UUID id, @Nullable Principal principal) {
        Optional<Project> projectOpt = projectService.getProjectById(id);
        if (projectOpt.isEmpty()) {
            return Optional.empty();
        }
        Project project = projectOpt.get();
        UUID userId = principal != null ? UUID.fromString(principal.getName()) : null;
        if (!authorizationService.canViewProject(userId, project)) {
            if (userId == null) {
                return Optional.empty();
            }
            throw new HttpStatusException(HttpStatus.FORBIDDEN, "You do not have permission to view this project");
        }
        return projectOpt;
    }

    /**
     * Returns location details grouped with their schedules for a project.
     *
     * @param id           the project ID
     * @param upcomingOnly when true, includes only shifts that have not yet ended (endTime >= now)
     * @param principal    optional caller identity
     * @return location details and schedules for the project, or empty if not found or hidden
     */
    @Secured(IS_ANONYMOUS)
    @Get("/{id}/locations")
    public Optional<ProjectLocationsView> getProjectLocations(
            @PathVariable UUID id,
            @QueryValue(defaultValue = "false") boolean upcomingOnly,
            @Nullable Principal principal
    ) {
        UUID userId = principal != null ? UUID.fromString(principal.getName()) : null;
        return projectService.getProjectLocations(id, upcomingOnly, userId);
    }

    /**
     * Returns the full project detail view by ID, including organization summary,
     * contributions, locations, and schedules.
     *
     * @param id           the project ID
     * @param upcomingOnly when true, includes only shifts that have not yet ended (endTime >= now)
     * @param principal    optional caller identity
     * @return the project detail view, or empty if not found or hidden
     */
    @Secured(IS_ANONYMOUS)
    @Get("/{id}/detail")
    public Optional<ProjectDetailView> getProjectDetail(
            @PathVariable UUID id,
            @QueryValue(defaultValue = "false") boolean upcomingOnly,
            @Nullable Principal principal
    ) {
        UUID userId = principal != null ? UUID.fromString(principal.getName()) : null;
        return projectService.getProjectDetail(id, upcomingOnly, userId);
    }

    /**
     * Returns the full project detail view by case-insensitive slug.
     *
     * @param slug         the project slug
     * @param upcomingOnly when true, includes only shifts that have not yet ended (endTime >= now)
     * @param principal    optional caller identity
     * @return the project detail view, or empty if not found or hidden
     */
    @Secured(IS_ANONYMOUS)
    @Get("/slug/{slug}")
    public Optional<ProjectDetailView> getProjectDetailBySlug(
            @PathVariable String slug,
            @QueryValue(defaultValue = "false") boolean upcomingOnly,
            @Nullable Principal principal
    ) {
        UUID userId = principal != null ? UUID.fromString(principal.getName()) : null;
        return projectService.getProjectDetailBySlug(slug, upcomingOnly, userId);
    }

    @Post
    public Project addProject(@Valid @Body CreateProjectRequest request, Principal principal) {
        Organization org = request.organizationId() != null
                ? Organization.forId(request.organizationId())
                : null;
        AdministrativeRegion managingRegion = request.managingRegionId() != null
                ? AdministrativeRegion.forId(request.managingRegionId())
                : null;

        List<Location> domainLocations = mapLocations(request.locations());
        List<Boundary> domainBoundaries = mapBoundaries(request.boundaries());
        List<ProjectContribution> domainContributions = mapContributions(request.contributions());

        Project transientProject = Project.forCreation(
                org,
                managingRegion,
                request.title(),
                request.description(),
                request.projectType(),
                request.status(),
                domainLocations,
                domainBoundaries,
                request.imageUrl(),
                request.slug(),
                request.minAge(),
                request.maxGroupSize(),
                request.physicalDemand(),
                request.preparationNotes(),
                domainContributions
        );

        UUID submitterId = UUID.fromString(principal.getName());
        return projectService.createProject(transientProject, submitterId);
    }

    /**
     * Updates an existing project by its ID after validating that it exists.
     */
    @Put("/{id}")
    public Project updateProject(@PathVariable UUID id, @Valid @Body UpdateProjectRequest request, Principal principal) {
        Organization org = request.organizationId() != null
                ? Organization.forId(request.organizationId())
                : null;
        AdministrativeRegion managingRegion = request.managingRegionId() != null
                ? AdministrativeRegion.forId(request.managingRegionId())
                : null;

        List<Location> domainLocations = mapLocations(request.locations());
        List<Boundary> domainBoundaries = mapBoundaries(request.boundaries());
        List<ProjectContribution> domainContributions = mapContributions(request.contributions());

        Project transientProject = Project.forUpdate(
                id,
                org,
                managingRegion,
                request.title(),
                request.description(),
                request.projectType(),
                domainLocations,
                domainBoundaries,
                request.imageUrl(),
                request.slug(),
                request.minAge(),
                request.maxGroupSize(),
                request.physicalDemand(),
                request.preparationNotes(),
                domainContributions
        );

        UUID userId = UUID.fromString(principal.getName());
        return projectService.updateProject(id, transientProject, userId);
    }

    /**
     * Deletes a project by its ID after validating that it exists.
     */
    @Delete("/{id}")
    public void deleteProject(
            @PathVariable UUID id,
            @Nullable @Size(max = 2000) @QueryValue String message,
            Principal principal
    ) {
        UUID userId = UUID.fromString(principal.getName());
        projectService.deleteProject(id, userId, message);
    }

    /**
     * Searches active projects by their closest or soonest matching location within a given radius.
     * Each project is returned once, using its closest matching location in range (or the venue with
     * the soonest matching shift when {@code sort=SOONEST}).
     *
     * @param longitude          the longitude of the search center
     * @param latitude           the latitude of the search center
     * @param radiusMeters       the search radius in meters
     * @param contributionType   optional contribution type filter
     * @param minAge             optional volunteer age matching projects with minAge at or below value or unset
     * @param maxGroupSize       optional group size matching project limits at or above value and remaining shift/slot capacity
     * @param physicalDemand     optional physical demand filter
     * @param keyword            optional keyword matching project title, description, or organization name
     * @param startDate          optional inclusive start date in the venue's local timezone (falls back to UTC when blank or invalid)
     * @param endDate            optional inclusive end date in the venue's local timezone (falls back to UTC when blank or invalid)
     * @param sort               optional sort order ({@code NEAREST}, {@code SOONEST}, or {@code NEWEST}; defaults to {@code NEAREST})
     * @param includeCoordinates whether to include location coordinates on each result
     * @param page               zero-based page index (defaults to 0)
     * @param size               page size (defaults to 20, capped at 100)
     * @return a page of project search cards
     */
    @Secured(IS_ANONYMOUS)
    @Get("/search-by-location")
    public Page<ProjectSearchCard> searchByLocation(
            @QueryValue @Min(-180) @Max(180) double longitude,
            @QueryValue @Min(-90) @Max(90) double latitude,
            @QueryValue @Positive @Max(500000) double radiusMeters,
            @QueryValue @Nullable ContributionType contributionType,
            @QueryValue @Nullable @Min(0) Integer minAge,
            @QueryValue @Nullable @Min(1) Integer maxGroupSize,
            @QueryValue @Nullable PhysicalDemand physicalDemand,
            @QueryValue @Nullable @Size(max = ProjectSearchFilters.MAX_KEYWORD_LENGTH) String keyword,
            @QueryValue @Nullable LocalDate startDate,
            @QueryValue @Nullable LocalDate endDate,
            @QueryValue @Nullable ProjectSearchSort sort,
            @QueryValue(defaultValue = "false") boolean includeCoordinates,
            @QueryValue(defaultValue = "0") @Min(0) int page,
            @QueryValue(defaultValue = "20") @Min(1) int size
    ) {
        Point point = spatialMappingService.toPoint(longitude, latitude);
        return projectService.searchByLocation(
                point,
                radiusMeters,
                new ProjectSearchFilters(
                        contributionType,
                        minAge,
                        maxGroupSize,
                        physicalDemand,
                        keyword,
                        startDate,
                        endDate,
                        sort
                ),
                includeCoordinates,
                Pageable.from(page, size)
        );
    }

    /**
     * Searches active remote or virtual projects from publicly visible verified organizations.
     *
     * @param contributionType optional contribution type filter
     * @param minAge           optional volunteer age matching projects with minAge at or below value or unset
     * @param maxGroupSize     optional group size matching project limits at or above value and remaining virtual shift/slot capacity
     * @param physicalDemand   optional physical demand filter
     * @param keyword          optional keyword matching project title, description, or organization name
     * @param startDate        optional inclusive start date in UTC for matching virtual shifts
     * @param endDate          optional inclusive end date in UTC for matching virtual shifts
     * @param sort             optional sort order ({@code SOONEST} or {@code NEWEST}; defaults to {@code SOONEST})
     * @param page             zero-based page index (defaults to 0)
     * @param size             page size (defaults to 20, capped at 100)
     * @return a page of remote project search cards
     */
    @Secured(IS_ANONYMOUS)
    @Get("/remote")
    public Page<ProjectSearchCard> searchRemote(
            @QueryValue @Nullable ContributionType contributionType,
            @QueryValue @Nullable @Min(0) Integer minAge,
            @QueryValue @Nullable @Min(1) Integer maxGroupSize,
            @QueryValue @Nullable PhysicalDemand physicalDemand,
            @QueryValue @Nullable @Size(max = ProjectSearchFilters.MAX_KEYWORD_LENGTH) String keyword,
            @QueryValue @Nullable LocalDate startDate,
            @QueryValue @Nullable LocalDate endDate,
            @QueryValue @Nullable ProjectSearchSort sort,
            @QueryValue(defaultValue = "0") @Min(0) int page,
            @QueryValue(defaultValue = "20") @Min(1) int size
    ) {
        return projectService.searchRemote(
                new ProjectSearchFilters(
                        contributionType,
                        minAge,
                        maxGroupSize,
                        physicalDemand,
                        keyword,
                        startDate,
                        endDate,
                        sort
                ),
                Pageable.from(page, size)
        );
    }

    /**
     * Endpoint for Regional Admins to approve a pending project.
     * The service layer enforces that the Regional Admin actually has geographic jurisdiction.
     */
    @Put("/{id}/status")
    @Secured(PROJECT_APPROVE_CLAIM)
    @NonNull
    public Project approveProject(@PathVariable @NonNull UUID id, @NonNull Principal principal) {
        UUID regionalAdminId = UUID.fromString(principal.getName());
        return moderationService.approveProject(id, regionalAdminId);
    }

    /**
     * Endpoint for Regional Admins to reject a project with a required reason.
     */
    @Post("/{id}/reject")
    @Secured(PROJECT_APPROVE_CLAIM)
    @NonNull
    public Project rejectProject(
            @PathVariable @NonNull UUID id,
            @Valid @Body @NonNull RejectProjectRequest request,
            @NonNull Principal principal
    ) {
        UUID regionalAdminId = UUID.fromString(principal.getName());
        return moderationService.rejectProject(id, request.reason(), regionalAdminId);
    }

    @Nullable
    private List<Location> mapLocations(@Nullable List<ProjectLocationRequest> locations) {
        if (locations == null) {
            return null;
        }
        return locations.stream()
                .map(loc -> {
                    if (loc == null) {
                        throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Project location must not be null");
                    }
                    return Location.forCreation(
                            loc.name(),
                            loc.addressLine(),
                            loc.city(),
                            loc.stateProvince(),
                            loc.postalCode(),
                            loc.countryCode(),
                            spatialMappingService.toPoint(loc.longitude(), loc.latitude()),
                            loc.timezone(),
                            loc.accessibilityNotes()
                    );
                })
                .toList();
    }

    @Nullable
    private List<Boundary> mapBoundaries(@Nullable List<ProjectBoundaryRequest> boundaries) {
        if (boundaries == null) {
            return null;
        }
        return boundaries.stream()
                .map(bnd -> {
                    if (bnd == null) {
                        throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Project boundary must not be null");
                    }
                    return Boundary.forCreation(
                            bnd.name(),
                            spatialMappingService.toPolygon(bnd.coordinates())
                    );
                })
                .toList();
    }

    @Nullable
    private List<ProjectContribution> mapContributions(@Nullable List<ProjectContributionRequest> contributions) {
        if (contributions == null) {
            return null;
        }
        return contributions.stream()
                .map(item -> item == null ? null : ProjectContribution.forCreation(
                        item.contributionType(),
                        item.availabilityUnit(),
                        item.title(),
                        item.description()
                ))
                .toList();
    }
}
