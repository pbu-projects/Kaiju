package lol.pbu.kaiju.fixtures.builder

import lol.pbu.kaiju.boundary.Boundary
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.organization.VerificationStatus
import lol.pbu.kaiju.project.AvailabilityUnit
import lol.pbu.kaiju.project.ContributionType
import lol.pbu.kaiju.project.CreateProjectRequest
import lol.pbu.kaiju.project.PhysicalDemand
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectBoundaryRequest
import lol.pbu.kaiju.project.ProjectContribution
import lol.pbu.kaiju.project.ProjectContributionRequest
import lol.pbu.kaiju.project.ProjectLocationRequest
import lol.pbu.kaiju.project.ProjectRepository
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.project.ProjectType
import lol.pbu.kaiju.project.UpdateProjectRequest
import lol.pbu.kaiju.region.AdministrativeRegion
import lol.pbu.kaiju.shared.Coordinates
import lol.pbu.kaiju.shared.Text
import lol.pbu.kaiju.user.User
import net.datafaker.Faker

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

class ProjectBuilder {

    private final ProjectRepository projectRepository
    private final KaijuDataBuilder dataBuilder
    private final Faker faker

    private UUID id
    private Organization organization
    private UUID organizationId
    private AdministrativeRegion managingRegion
    private UUID managingRegionId
    private String title
    private String description
    private ProjectType projectType = ProjectType.STANDARD
    private ProjectStatus status = ProjectStatus.ACTIVE
    private OffsetDateTime createdAt
    private OffsetDateTime deletedAt
    private User deletedBy
    private final List<Location> locations = []
    private final List<Boundary> boundaries = []
    private String imageUrl
    private String slug
    private Integer minAge
    private Integer maxGroupSize
    private PhysicalDemand physicalDemand
    private String preparationNotes
    private final List<ProjectContribution> contributions = []
    private List<ProjectBoundaryRequest> customRequestBoundaries
    private List<ProjectLocationRequest> customRequestLocations
    private List<ProjectContributionRequest> customRequestContributions
    private boolean explicitNoOrg = false
    private boolean explicitNullLocations = false

    ProjectBuilder(
            ProjectRepository projectRepository,
            KaijuDataBuilder dataBuilder,
            Faker faker
    ) {
        this.projectRepository = projectRepository
        this.dataBuilder = dataBuilder
        this.faker = faker
    }

    ProjectBuilder withId(UUID id) {
        this.id = id
        return this
    }

    ProjectBuilder forOrg(Organization org) {
        this.organization = org
        this.organizationId = org?.id()
        this.explicitNoOrg = false
        return this
    }

    ProjectBuilder forOrg(UUID orgId) {
        this.organizationId = orgId
        this.organization = null
        this.explicitNoOrg = false
        return this
    }

    ProjectBuilder withoutOrg() {
        this.explicitNoOrg = true
        this.organization = null
        this.organizationId = null
        return this
    }

    ProjectBuilder inRegion(AdministrativeRegion region) {
        this.managingRegion = region
        this.managingRegionId = region?.id()
        return this
    }

    ProjectBuilder inRegion(UUID regionId) {
        this.managingRegionId = regionId
        this.managingRegion = null
        return this
    }

    ProjectBuilder withTitle(String title) {
        this.title = title
        return this
    }

    ProjectBuilder withDescription(String description) {
        this.description = description
        return this
    }

    ProjectBuilder withType(ProjectType projectType) {
        this.projectType = projectType
        return this
    }

    ProjectBuilder withStatus(ProjectStatus status) {
        this.status = status
        return this
    }

    ProjectBuilder withCreatedAt(OffsetDateTime createdAt) {
        this.createdAt = createdAt
        return this
    }

    ProjectBuilder deleted(User deletedBy = null, OffsetDateTime deletedAt = OffsetDateTime.now(ZoneOffset.UTC)) {
        this.deletedBy = deletedBy
        this.deletedAt = deletedAt
        return this
    }

    ProjectBuilder atLocation(Location location) {
        if (location != null) {
            this.locations.add(location)
        }
        return this
    }

    ProjectBuilder atLocation(UUID locationId) {
        if (locationId != null) {
            this.locations.add(new Location(locationId, null, null, null, null, null, null, null, null))
        }
        return this
    }

    ProjectBuilder atLocations(List<Location> locs) {
        if (locs != null) {
            this.locations.addAll(locs)
        }
        return this
    }

    ProjectBuilder withNullLocations() {
        this.explicitNullLocations = true
        return this
    }

    ProjectBuilder withBoundary(Boundary boundary) {
        if (boundary != null) {
            this.boundaries.add(boundary)
        }
        return this
    }

    ProjectBuilder withBoundaries(List<Boundary> bounds) {
        if (bounds != null) {
            this.boundaries.addAll(bounds)
        }
        return this
    }

    ProjectBuilder withRequestBoundaries(List<ProjectBoundaryRequest> boundaries) {
        this.customRequestBoundaries = boundaries
        return this
    }

    ProjectBuilder withRequestLocations(List<ProjectLocationRequest> locations) {
        this.customRequestLocations = locations
        return this
    }

    ProjectBuilder withImageUrl(String imageUrl) {
        this.imageUrl = imageUrl
        return this
    }

    ProjectBuilder withSlug(String slug) {
        this.slug = slug
        return this
    }

    ProjectBuilder withMinAge(Integer minAge) {
        this.minAge = minAge
        return this
    }

    ProjectBuilder withMaxGroupSize(Integer maxGroupSize) {
        this.maxGroupSize = maxGroupSize
        return this
    }

    ProjectBuilder withPhysicalDemand(PhysicalDemand physicalDemand) {
        this.physicalDemand = physicalDemand
        return this
    }

    ProjectBuilder withPreparationNotes(String preparationNotes) {
        this.preparationNotes = preparationNotes
        return this
    }

    ProjectBuilder withContribution(
            ContributionType contributionType,
            AvailabilityUnit availabilityUnit = AvailabilityUnit.SPOT,
            String title = null,
            String description = null
    ) {
        if (contributionType != null) {
            this.contributions.add(ProjectContribution.forCreation(contributionType, availabilityUnit, title, description))
        }
        return this
    }

    ProjectBuilder withContributions(List<ProjectContribution> contributions) {
        if (contributions != null) {
            this.contributions.addAll(contributions)
        }
        return this
    }

    ProjectBuilder withRequestContributions(List<ProjectContributionRequest> contributions) {
        this.customRequestContributions = contributions
        return this
    }

    Project build() {
        Organization org = resolveBuildOrganization()
        AdministrativeRegion region = resolveBuildRegion()
        String projectTitle = title ?: defaultTitle()
        String projectDesc = description ?: defaultDescription()
        OffsetDateTime created = createdAt ?: OffsetDateTime.now(ZoneOffset.UTC)

        return new Project(
                id,
                org,
                region,
                projectTitle,
                projectDesc,
                projectType,
                status,
                created,
                deletedAt,
                deletedBy,
                explicitNullLocations ? null : new ArrayList<>(locations),
                new ArrayList<>(boundaries),
                imageUrl,
                slug,
                minAge,
                maxGroupSize,
                physicalDemand,
                preparationNotes,
                new ArrayList<>(contributions)
        )
    }

    Project persist() {
        assert projectRepository != null : "Cannot persist project without a ProjectRepository"
        Organization org = resolvePersistedOrganization()
        AdministrativeRegion region = resolvePersistedRegion()
        String projectTitle = title ?: defaultTitle()
        String projectDesc = description ?: defaultDescription()
        OffsetDateTime created = createdAt ?: OffsetDateTime.now(ZoneOffset.UTC)

        Project toSave = new Project(
                id,
                org,
                region,
                projectTitle,
                projectDesc,
                projectType,
                status,
                created,
                deletedAt,
                deletedBy,
                [],
                [],
                Text.normalize(imageUrl),
                Text.normalize(slug),
                minAge,
                maxGroupSize,
                physicalDemand,
                Text.normalize(preparationNotes),
                []
        )
        Project saved = projectRepository.save(toSave)
        dataBuilder?.trackProject(saved.id())

        if (!locations.isEmpty()) {
            assert dataBuilder != null : "Cannot persist project locations without a KaijuDataBuilder instance"
            locations.forEach { loc ->
                dataBuilder.addProjectLocation(saved.id(), loc.id())
            }
        }

        if (!boundaries.isEmpty()) {
            assert dataBuilder != null : "Cannot persist project boundaries without a KaijuDataBuilder instance"
            boundaries.forEach { b ->
                dataBuilder.addProjectBoundary(saved.id(), b.id())
            }
        }

        List<ProjectContribution> persistedContributions = []
        if (!contributions.isEmpty()) {
            assert dataBuilder != null : "Cannot persist project contributions without a KaijuDataBuilder instance"
            persistedContributions = contributions.collect { c ->
                dataBuilder.addProjectContribution(
                        saved.id(),
                        c.contributionType(),
                        c.availabilityUnit(),
                        c.title(),
                        c.description()
                )
            }
        }

        return new Project(
                saved.id(),
                saved.organization(),
                saved.managingRegion(),
                saved.title(),
                saved.description(),
                saved.projectType(),
                saved.status(),
                saved.createdAt(),
                saved.deletedAt(),
                saved.deletedBy(),
                new ArrayList<>(locations),
                new ArrayList<>(boundaries),
                saved.imageUrl(),
                saved.slug(),
                saved.minAge(),
                saved.maxGroupSize(),
                saved.physicalDemand(),
                saved.preparationNotes(),
                persistedContributions
        )
    }

    CreateProjectRequest asRequest() {
        UUID orgId = organizationId ?: organization?.id()
        if (orgId == null && dataBuilder != null) {
            orgId = dataBuilder.organization().persist().id()
        } else if (orgId == null) {
            orgId = UUID.randomUUID()
        }

        UUID regId = managingRegionId ?: managingRegion?.id()
        String projectTitle = title ?: defaultTitle()
        String projectDesc = description ?: defaultDescription()
        List<ProjectBoundaryRequest> boundaryRequests = customRequestBoundaries ?: defaultRequestBoundaries()
        List<ProjectLocationRequest> locationRequests = customRequestLocations ?: (locations.isEmpty() ? [] : defaultRequestLocations())
        List<ProjectContributionRequest> contributionRequests = resolveRequestContributions()

        return new CreateProjectRequest(
                orgId,
                regId,
                projectTitle,
                projectDesc,
                projectType,
                status,
                locationRequests,
                boundaryRequests,
                imageUrl,
                slug,
                minAge,
                maxGroupSize,
                physicalDemand,
                preparationNotes,
                contributionRequests
        )
    }

    UpdateProjectRequest asUpdateRequest() {
        UUID orgId = organizationId ?: organization?.id()
        UUID regId = managingRegionId ?: managingRegion?.id()
        String projectTitle = title ?: defaultTitle()
        String projectDesc = description ?: defaultDescription()
        List<ProjectBoundaryRequest> boundaryRequests = customRequestBoundaries ?: defaultRequestBoundaries()
        List<ProjectLocationRequest> locationRequests = customRequestLocations ?: (locations.isEmpty() ? [] : defaultRequestLocations())
        List<ProjectContributionRequest> contributionRequests = resolveRequestContributions()

        return new UpdateProjectRequest(
                orgId,
                regId,
                projectTitle,
                projectDesc,
                projectType,
                locationRequests,
                boundaryRequests,
                imageUrl,
                slug,
                minAge,
                maxGroupSize,
                physicalDemand,
                preparationNotes,
                contributionRequests
        )
    }

    private List<ProjectContributionRequest> resolveRequestContributions() {
        if (customRequestContributions != null) {
            return customRequestContributions
        }
        if (contributions.isEmpty()) {
            return null
        }
        return contributions.collect { c ->
            new ProjectContributionRequest(
                    c.contributionType(),
                    c.availabilityUnit(),
                    c.title(),
                    c.description()
            )
        }
    }

    private Organization resolveBuildOrganization() {
        if (explicitNoOrg) {
            return null
        }
        if (organization != null) {
            return organization
        }
        if (organizationId != null) {
            return new Organization(organizationId, "Org ${UUID.randomUUID()}", "https://example.org", null, null, true, VerificationStatus.VERIFIED, null, [])
        }
        UUID newOrgId = UUID.randomUUID()
        return new Organization(newOrgId, defaultOrgName(), "https://example.org", null, null, true, VerificationStatus.VERIFIED, null, [])
    }

    private Organization resolvePersistedOrganization() {
        if (organization != null) {
            return organization
        }
        if (organizationId != null) {
            return new Organization(organizationId, null, null, null, null, true, null, null, [])
        }
        assert dataBuilder != null : "Cannot auto-associate with an organization without a KaijuDataBuilder instance"
        return dataBuilder.organization().persist()
    }

    private AdministrativeRegion resolveBuildRegion() {
        if (managingRegion != null) {
            return managingRegion
        }
        if (managingRegionId != null) {
            return new AdministrativeRegion(managingRegionId, "Region ${UUID.randomUUID()}", null, null)
        }
        return null
    }

    private AdministrativeRegion resolvePersistedRegion() {
        if (managingRegion != null) {
            return managingRegion
        }
        if (managingRegionId != null) {
            return new AdministrativeRegion(managingRegionId, null, null, null)
        }
        return null
    }

    private String defaultTitle() {
        return faker != null ? "Project ${faker.book().title()} ${UUID.randomUUID().toString().substring(0, 8)}" : "Project ${UUID.randomUUID()}"
    }

    private String defaultDescription() {
        return faker != null
                ? "Description for project testing: ${faker.lorem().paragraph()}"
                : "Default project description satisfying the minimum character limit easily."
    }

    private String defaultOrgName() {
        return faker != null ? "Org ${faker.company().name()} ${UUID.randomUUID().toString().substring(0, 8)}" : "Org ${UUID.randomUUID()}"
    }

    private List<ProjectBoundaryRequest> defaultRequestBoundaries() {
        return [
                new ProjectBoundaryRequest(
                        "Default Boundary",
                        [
                                new Coordinates(-105.0, 39.0),
                                new Coordinates(-104.0, 39.0),
                                new Coordinates(-104.0, 40.0),
                                new Coordinates(-105.0, 39.0)
                        ]
                )
        ]
    }

    private List<ProjectLocationRequest> defaultRequestLocations() {
        return locations.stream()
                .map { loc ->
                    new ProjectLocationRequest(
                            loc.name() ?: "Location ${UUID.randomUUID().toString().substring(0, 8)}",
                            loc.addressLine() ?: "123 Main St",
                            loc.city() ?: "Denver",
                            loc.stateProvince() ?: "CO",
                            loc.postalCode() ?: "80202",
                            loc.countryCode() ?: "US",
                            loc.geom() != null ? loc.geom().coordinate.x : -104.9903,
                            loc.geom() != null ? loc.geom().coordinate.y : 39.7392
                    )
                }
                .toList()
    }
}
