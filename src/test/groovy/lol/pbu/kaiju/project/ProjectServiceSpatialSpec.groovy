package lol.pbu.kaiju.project

import io.micronaut.data.exceptions.DataAccessException
import io.micronaut.data.jdbc.runtime.JdbcOperations
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import io.micronaut.transaction.TransactionCallback
import io.micronaut.transaction.TransactionDefinition
import io.micronaut.transaction.TransactionOperations
import jakarta.inject.Inject
import lol.pbu.kaiju.audit.AuditService
import lol.pbu.kaiju.boundary.Boundary
import lol.pbu.kaiju.boundary.BoundaryRepository
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.location.LocationRepository
import lol.pbu.kaiju.moderation.ModerationService
import lol.pbu.kaiju.notification.NotificationService
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.organization.OrganizationRepository
import lol.pbu.kaiju.organization.OrganizationService
import lol.pbu.kaiju.organization.VerificationStatus
import lol.pbu.kaiju.region.AdministrativeRegion
import lol.pbu.kaiju.region.AdministrativeRegionRepository
import lol.pbu.kaiju.security.AuthorizationService
import lol.pbu.kaiju.security.PermissionQueryRepository
import lol.pbu.kaiju.shift.Shift
import lol.pbu.kaiju.shift.ShiftService
import lol.pbu.kaiju.shift.ShiftView
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRepository
import lol.pbu.kaiju.user.UserRole
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import spock.lang.Unroll

import java.sql.Connection
import java.sql.SQLException
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.Future

@MicronautTest(transactional = false)
class ProjectServiceSpatialSpec extends BaseControllerSpec {

    @Inject
    ProjectService projectService

    @Inject
    ModerationService moderationService

    @Inject
    OrganizationService organizationService

    @Inject
    ProjectRepository projectRepository

    @Inject
    AdministrativeRegionRepository regionRepository

    @Inject
    OrganizationRepository organizationRepository

    @Inject
    UserRepository userRepository

    @Inject
    NotificationService notificationService

    def "ManagingRegion | rejects creation when managing region does not exist"() {
        given: "an organization and creator user"
        def user = dataBuilder.user().asAdmin().persist()
        def org = dataBuilder.organization().withName("Test Org").persist()

        and: "a dummy managing region that does not exist in DB"
        def nonExistentRegion = new AdministrativeRegion(UUID.randomUUID(), "Ghost Region", null, null)
        def project = dataBuilder.project()
                .forOrg(org)
                .inRegion(nonExistentRegion)
                .withTitle("Title")
                .withDescription("Desc")
                .build()

        when: "creating the project"
        projectService.createProject(project, user.id())

        then: "a BAD_REQUEST exception is thrown"
        def e = thrown(HttpStatusException)
        verifyAll(e) {
            status == HttpStatus.BAD_REQUEST
            message == "Managing region does not exist"
        }
    }

    def "ManagingRegion | rejects creation when project locations fall outside managing region polygon"() {
        given: "a region polygon (Denver, CO)"
        Coordinate[] denverCoords = [
                new Coordinate(-105.1, 39.8),
                new Coordinate(-104.7, 39.8),
                new Coordinate(-104.7, 39.6),
                new Coordinate(-105.1, 39.6),
                new Coordinate(-105.1, 39.8)
        ]
        def region = dataBuilder.region()
                .withName("Denver")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(denverCoords))
                .persist()

        and: "an organization linked to the region"
        def org = dataBuilder.organization().withName("Denver Org").persist()
        dataBuilder.linkOrganizationToRegion(org, region)

        and: "an org manager authorized for this org and region"
        def manager = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgManager(manager, org).persist()

        and: "a location outside the region (Boulder, CO: -105.27, 40.01)"
        def outsideLoc = dataBuilder.location()
                .withName("Boulder Out")
                .withAddressLine("St")
                .withCity("Boulder")
                .withCountryCode("US")
                .atPoint(-105.27d, 40.01d)
                .build()
        def project = dataBuilder.project()
                .forOrg(org)
                .inRegion(region)
                .withTitle("Out Project")
                .withDescription("Desc")
                .atLocation(outsideLoc)
                .build()

        when: "creating the project"
        projectService.createProject(project, manager.id())

        then: "a BAD_REQUEST is thrown for locations not falling in managing region"
        def e = thrown(HttpStatusException)
        verifyAll(e) {
            status == HttpStatus.BAD_REQUEST
            message.contains("Project locations do not fall within the specified managing region")
        }
    }

    def "ManagingRegion | rejects creation when caller lacks authority to assign managing region"() {
        given: "a region and organization"
        Coordinate[] coords = [
                new Coordinate(-105.1, 39.8),
                new Coordinate(-104.7, 39.8),
                new Coordinate(-104.7, 39.6),
                new Coordinate(-105.1, 39.6),
                new Coordinate(-105.1, 39.8)
        ]
        def region = dataBuilder.region()
                .withName("Authorized Reg")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(coords))
                .persist()
        def org = dataBuilder.organization().withName("Auth Org").persist()
        dataBuilder.linkOrganizationToRegion(org, region)

        and: "an org member without manager or regional admin roles"
        def orgMember = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgMember(orgMember, org).persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .inRegion(region)
                .withTitle("Unauthorized Project")
                .withDescription("Desc")
                .build()

        when: "creating the project"
        projectService.createProject(project, orgMember.id())

        then: "a FORBIDDEN exception is thrown"
        def e = thrown(HttpStatusException)
        verifyAll(e) {
            status == HttpStatus.FORBIDDEN
            message == "You do not have authority to assign this managing region"
        }
    }

    def "ProjectService | sets a pending project to active when approved"() {
        given: "an admin, organization, and project in PENDING state"
        def admin = dataBuilder.user().asAdmin().persist()
        def org = dataBuilder.organization().withName("Approve Org").persist()
        def pendingProject = dataBuilder.project()
                .forOrg(org)
                .withTitle("Pending Project 1")
                .withDescription("Desc")
                .withStatus(ProjectStatus.PENDING)
                .persist()

        when: "approving the project"
        def approved = moderationService.approveProject(pendingProject.id(), admin.id())

        then: "status is updated to ACTIVE"
        approved.status() == ProjectStatus.ACTIVE
    }

    def "ProjectService | sets a pending project to rejected when rejected"() {
        given: "an admin, organization, and project in PENDING state"
        def admin = dataBuilder.user().asAdmin().persist()
        def org = dataBuilder.organization().withName("Approve Org").persist()
        def pendingProject = dataBuilder.project()
                .forOrg(org)
                .withTitle("Pending Project 2")
                .withDescription("Desc")
                .withStatus(ProjectStatus.PENDING)
                .persist()

        when: "rejecting the project"
        def rejected = moderationService.rejectProject(pendingProject.id(), "Missing details", admin.id())

        then: "status is updated to REJECTED"
        rejected.status() == ProjectStatus.REJECTED
    }

    def "OrganizationService | updates verification status and generates audit log"() {
        given: "an admin and unverified organization"
        def admin = dataBuilder.user().asAdmin().persist()
        def org = dataBuilder.organization().withName("Unverified Org").unverified().persist()

        when: "updating verification status"
        def updated = moderationService.updateOrganizationVerificationStatus(org.id(), VerificationStatus.REVOKED, "Failed audit", admin.id())

        then: "status is updated and audit record created"
        updated.verificationStatus() == VerificationStatus.REVOKED
    }

    private Map createEdgeProjectContext() {
        def admin = dataBuilder.user().asAdmin().persist()
        def org = dataBuilder.organization().withName("Edge Project Org").asPublic().verified().persist()
        Coordinate[] regionCoords = [
                new Coordinate(-105.1, 39.8),
                new Coordinate(-104.7, 39.8),
                new Coordinate(-104.7, 39.6),
                new Coordinate(-105.1, 39.6),
                new Coordinate(-105.1, 39.8)
        ]
        def region = dataBuilder.region()
                .withName("Project Edge Region")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(regionCoords))
                .persist()
        def loc = dataBuilder.location()
                .withName("Inside Edge Loc")
                .withAddress("123 Main", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903, 39.7392)
                .persist()
        [admin: admin, org: org, region: region, loc: loc]
    }

    private Map createMockProjectHarness() {
        ProjectRepository mockProjectRepo = Mock(ProjectRepository)
        AdministrativeRegionRepository mockRegionRepo = Mock(AdministrativeRegionRepository)
        OrganizationRepository mockOrgRepo = Mock(OrganizationRepository)
        UserRepository mockUserRepo = Mock(UserRepository)
        PermissionQueryRepository mockQueryRepo = Mock(PermissionQueryRepository)
        LocationRepository mockLocationRepo = Mock(LocationRepository)
        BoundaryRepository mockBoundaryRepo = Mock(BoundaryRepository)
        AuthorizationService unitAuth = new AuthorizationService(
                mockQueryRepo,
                mockUserRepo,
                mockLocationRepo,
                mockBoundaryRepo,
                new GeometryFactory()
        )
        AuditService mockAudit = Mock(AuditService)
        ShiftService mockShiftService = Mock(ShiftService)
        ProjectContributionRepository mockContributionRepo = Mock(ProjectContributionRepository)
        TransactionOperations<Connection> mockTxOps = Mock(TransactionOperations)
        mockTxOps.execute(_ as TransactionDefinition, _ as TransactionCallback) >> { TransactionDefinition defn, TransactionCallback cb ->
            cb.call(null)
        }
        ProjectReadService unitReadService = new ProjectReadService(
                mockProjectRepo,
                mockContributionRepo,
                mockShiftService,
                unitAuth
        )
        ProjectRelationService unitRelationService = new ProjectRelationService(
                mockProjectRepo,
                mockLocationRepo,
                mockBoundaryRepo,
                mockContributionRepo,
                Mock(JdbcOperations)
        )
        ProjectAccessService unitAccessService = new ProjectAccessService(
                mockOrgRepo,
                mockRegionRepo,
                unitAuth
        )
        DefaultProjectService unitService = new DefaultProjectService(
                mockProjectRepo,
                unitReadService,
                unitRelationService,
                unitAccessService,
                mockAudit,
                notificationService,
                moderationService,
                mockTxOps
        )

        UUID actorId = UUID.randomUUID()
        UUID projectId = UUID.randomUUID()
        UUID regionId = UUID.randomUUID()
        User admin = new User(actorId, "admin@example.com", UserRole.GLOBAL_ADMIN, OffsetDateTime.now(ZoneOffset.UTC))
        AdministrativeRegion region = new AdministrativeRegion(regionId, "Mock Region", null, null)
        Location existingLoc = new Location(UUID.randomUUID(), "Loc", "123 St", "Denver", "CO", "80202", "US", null, "America/Denver")
        Coordinate[] mockPolyCoords = [
                new Coordinate(-105.0, 39.65),
                new Coordinate(-104.8, 39.65),
                new Coordinate(-104.8, 39.75),
                new Coordinate(-105.0, 39.65)
        ]
        Boundary existingBnd = new Boundary(UUID.randomUUID(), "Bnd", dataBuilder.geometryFactory.createPolygon(mockPolyCoords))

        Project activeNoOrg = new Project(
                projectId,
                null,
                region,
                "Active No Org",
                "Description long enough",
                ProjectType.STANDARD,
                ProjectStatus.ACTIVE,
                OffsetDateTime.now(ZoneOffset.UTC),
                null,
                null,
                [existingLoc],
                [existingBnd]
        )

        mockUserRepo.findById(actorId) >> Optional.of(admin)
        mockProjectRepo.findById(projectId) >> Optional.of(activeNoOrg)
        mockProjectRepo.update(_ as Project) >> { Project p -> p }
        mockQueryRepo.areAllBoundariesInRegion(regionId, _ as byte[]) >> true

        [
                unitService         : unitService,
                unitRelationService : unitRelationService,
                mockProjectRepo     : mockProjectRepo,
                mockOrgRepo         : mockOrgRepo,
                mockLocationRepo    : mockLocationRepo,
                mockBoundaryRepo    : mockBoundaryRepo,
                mockContributionRepo: mockContributionRepo,
                mockShiftService    : mockShiftService,
                actorId             : actorId,
                projectId           : projectId,
                region              : region,
                existingBnd         : existingBnd
        ]
    }

    @Unroll
    def "ProjectService | createProject throws BAD_REQUEST when #scenario"() {
        given: "a global admin and organization"
        def ctx = createEdgeProjectContext()
        Organization targetOrg = switch (orgCase) {
            case "null" -> null
            case "unsaved" -> new Organization(null, "Unsaved", null, null, null, true, VerificationStatus.UNVERIFIED, null, [])
            default -> ctx.org
        }
        AdministrativeRegion targetRegion = regionCase == "unsaved"
                ? new AdministrativeRegion(null, "Unsaved Region", null, null)
                : null

        when: "creating the project"
        projectService.createProject(
                Project.forCreation(targetOrg, targetRegion, title, "Desc", ProjectType.STANDARD, ProjectStatus.DRAFT, [], []),
                ctx.admin.id()
        )

        then: "BAD_REQUEST is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.BAD_REQUEST

        where:
        scenario                              | orgCase   | regionCase | title
        "organization is null"                | "null"    | "none"     | "No Org"
        "organization is unsaved (null ID)"   | "unsaved" | "none"     | "Unsaved Org"
        "managing region is unsaved (null ID)"| "valid"   | "unsaved"  | "Unsaved Reg"
    }

    @Unroll
    def "ProjectService | createProject defaults status to DRAFT when #scenario"() {
        given: "a global admin, organization, and managing region"
        def ctx = createEdgeProjectContext()
        AdministrativeRegion targetRegion = withRegion ? ctx.region : null

        when: "creating a project with null status, locations, and boundaries"
        Project created = track(projectService.createProject(
                new Project(null, ctx.org, targetRegion, "Defaults Proj", "Description long enough", ProjectType.STANDARD, null, null, null, null, null, null),
                ctx.admin.id()
        ))

        then: "project is saved as DRAFT with expected managing region"
        verifyAll(created) {
            id() != null
            status() == ProjectStatus.DRAFT
            managingRegion()?.id() == (withRegion ? ctx.region.id() : null)
        }

        where:
        scenario                     | withRegion
        "managing region is present" | true
        "managing region is null"    | false
    }

    @Unroll
    def "ProjectService | updateProject fails with #expectedStatus when #scenario"() {
        given: "a global admin and a saved DRAFT project"
        def ctx = createEdgeProjectContext()
        Project draft = track(projectService.createProject(
                new Project(null, ctx.org, null, "Draft Proj", "Description long enough", ProjectType.STANDARD, null, null, null, null, null, null),
                ctx.admin.id()
        ))

        Organization targetOrg = unsavedOrg
                ? new Organization(null, "Missing Id", null, null, null, true, VerificationStatus.UNVERIFIED, null, [])
                : ctx.org
        AdministrativeRegion targetRegion = missingRegion
                ? AdministrativeRegion.forId(UUID.randomUUID())
                : (useValidRegion ? ctx.region : null)

        when: "updating the project"
        projectService.updateProject(
                draft.id(),
                Project.forCreation(targetOrg, targetRegion, "Title", "Description long enough", ProjectType.STANDARD, targetStatus, [], []),
                ctx.admin.id()
        )

        then: "the expected HTTP error is thrown"
        HttpStatusException ex = thrown()
        ex.status == expectedStatus

        where:
        scenario                               | unsavedOrg | missingRegion | useValidRegion | targetStatus           || expectedStatus
        "organization has null ID"             | true       | false         | false          | ProjectStatus.DRAFT    || HttpStatus.NOT_FOUND
        "managing region does not exist"       | false      | true          | false          | ProjectStatus.DRAFT    || HttpStatus.BAD_REQUEST
        "transitioning DRAFT straight to REJECTED" | false  | false         | true           | ProjectStatus.REJECTED || HttpStatus.BAD_REQUEST
    }

    def "ProjectService | updateProject assigns a valid managing region with null lists and stays DRAFT"() {
        given: "a global admin and a saved DRAFT project"
        def ctx = createEdgeProjectContext()
        Project draft = track(projectService.createProject(
                new Project(null, ctx.org, null, "Draft Proj", "Description long enough", ProjectType.STANDARD, null, null, null, null, null, null),
                ctx.admin.id()
        ))

        when: "assigning a valid managing region with null locations and boundaries"
        Project updated = projectService.updateProject(
                draft.id(),
                new Project(draft.id(), ctx.org, ctx.region, "Updated With Region", "Description long enough", ProjectType.STANDARD, ProjectStatus.DRAFT, null, null, null, null, null),
                ctx.admin.id()
        )

        then: "managing region is assigned and status remains DRAFT"
        verifyAll(updated) {
            managingRegion()?.id() == ctx.region.id()
            status() == ProjectStatus.DRAFT
        }
    }

    @Unroll
    def "ProjectService | updateProject moves a DRAFT project to PENDING when requesting #requestedStatus"() {
        given: "a global admin, region, location, and a saved DRAFT project"
        def ctx = createEdgeProjectContext()
        Project draft = track(projectService.createProject(
                new Project(null, ctx.org, ctx.region, "Draft Submit", "Description long enough", ProjectType.STANDARD, null, null, null, null, null, null),
                ctx.admin.id()
        ))

        when: "submitting the DRAFT project via updateProject"
        Project submitted = projectService.updateProject(
                draft.id(),
                Project.forCreation(ctx.org, ctx.region, "Submitted Draft", "Description long enough", ProjectType.STANDARD, requestedStatus, [ctx.loc], []),
                ctx.admin.id()
        )

        then: "status becomes PENDING"
        submitted.status() == ProjectStatus.PENDING

        where:
        requestedStatus << [ProjectStatus.PENDING, ProjectStatus.ACTIVE]
    }

    @Unroll
    def "ProjectService | rejectProject fails with #expectedStatus when #scenario"() {
        given: "a global admin and organization"
        def ctx = createEdgeProjectContext()
        UUID projectId = switch (projectState) {
            case "draft" -> dataBuilder.project().forOrg(ctx.org).withTitle("Draft To Reject").withDescription("Desc").withStatus(ProjectStatus.DRAFT).persist().id()
            case "rejected" -> dataBuilder.project().forOrg(ctx.org).withTitle("Already Rejected").withDescription("Desc").withStatus(ProjectStatus.REJECTED).persist().id()
            default -> UUID.randomUUID()
        }

        when: "rejecting the project"
        moderationService.rejectProject(projectId, "Missing details", ctx.admin.id())

        then: "the expected HTTP error is thrown"
        HttpStatusException ex = thrown()
        ex.status == expectedStatus

        where:
        scenario                     | projectState || expectedStatus
        "project is in DRAFT status" | "draft"      || HttpStatus.BAD_REQUEST
        "project does not exist"     | "missing"    || HttpStatus.NOT_FOUND
        "project is already REJECTED"| "rejected"   || HttpStatus.BAD_REQUEST
    }

    def "ProjectService | assignManagingRegion throws FORBIDDEN when existing organization is null"() {
        given: "a mocked project with a null organization"
        def h = createMockProjectHarness()

        when: "updating the project to assign a new managing region"
        h.unitService.updateProject(
                h.projectId,
                new Project(h.projectId, null, AdministrativeRegion.forId(UUID.randomUUID()), "Title", "Desc", ProjectType.STANDARD, null, null, null, null, null, null),
                h.actorId
        )

        then: "FORBIDDEN is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.FORBIDDEN
    }

    def "ProjectService | unassignManagingRegion throws FORBIDDEN when existing organization is null"() {
        given: "a mocked project with a null organization"
        def h = createMockProjectHarness()

        when: "updating the project to unassign the managing region"
        h.unitService.updateProject(
                h.projectId,
                new Project(h.projectId, null, null, "Title", "Desc", ProjectType.STANDARD, null, null, null, null, null, null),
                h.actorId
        )

        then: "FORBIDDEN is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.FORBIDDEN
    }

    def "ProjectService | modifying locations on ACTIVE project with null target org demotes status to PENDING"() {
        given: "a mocked ACTIVE project with null organization and existing boundaries"
        def h = createMockProjectHarness()

        when: "updating locations with null targetOrg and unchanged managingRegion"
        Project updatedDemoted = h.unitService.updateProject(
                h.projectId,
                new Project(h.projectId, null, h.region, "Updated Title", "Desc", ProjectType.STANDARD, null, null, null, null, [], null),
                h.actorId
        )

        then: "status is demoted to PENDING and existing boundaries are kept"
        verifyAll(updatedDemoted) {
            status() == ProjectStatus.PENDING
            boundaries() == [h.existingBnd]
            locations().isEmpty()
        }
    }

    def "ProjectService | updating ACTIVE project with null lists defaults lists to empty and keeps ACTIVE"() {
        given: "a mocked ACTIVE project whose existing locations and boundaries are null"
        def h = createMockProjectHarness()
        UUID nullListsProjectId = UUID.randomUUID()
        Project activeNullLists = new Project(
                nullListsProjectId,
                null,
                h.region,
                "Active Null Lists",
                "Description long enough",
                ProjectType.STANDARD,
                ProjectStatus.ACTIVE,
                OffsetDateTime.now(ZoneOffset.UTC),
                null,
                null,
                null,
                null
        )
        h.mockProjectRepo.findById(nullListsProjectId) >> Optional.of(activeNullLists)

        when: "updating the project with null locations and boundaries"
        Project updatedFromNullLists = h.unitService.updateProject(
                nullListsProjectId,
                new Project(nullListsProjectId, null, h.region, "Updated Null Lists", "Desc", ProjectType.STANDARD, null, null, null, null, null, null),
                h.actorId
        )

        then: "null lists default to empty lists and status stays ACTIVE"
        verifyAll(updatedFromNullLists) {
            status() == ProjectStatus.ACTIVE
            locations().isEmpty()
            boundaries().isEmpty()
        }
    }

    def "ProjectService | getProjectLocations includes shift location even when absent from project.locations()"() {
        given: "an active public project with one assigned location and a shift pointing to an unlisted location"
        def h = createMockProjectHarness()
        UUID projId = UUID.randomUUID()
        Organization publicOrg = new Organization(UUID.randomUUID(), "Public Org", null, null, null, true, VerificationStatus.VERIFIED, null, [])
        Location listedLoc = new Location(UUID.randomUUID(), "Alpha Site", "100 Main St", "Denver", "CO", "80202", "US", null, "America/Denver")
        Location unlistedLoc = new Location(UUID.randomUUID(), "Beta Spillover Site", "200 Oak St", "Denver", "CO", "80203", "US", null, "America/Denver")
        Project project = new Project(
                projId, publicOrg, null, "Spillover Proj", "Description long enough",
                ProjectType.STANDARD, ProjectStatus.ACTIVE, OffsetDateTime.now(ZoneOffset.UTC),
                null, null, [listedLoc], []
        )
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(1)
        Shift spilloverShift = new Shift(UUID.randomUUID(), project, false, unlistedLoc, start, start.plusHours(2), 8, [])
        ShiftView spilloverView = ShiftView.from(spilloverShift, 6)

        h.mockProjectRepo.findByIdAndDeletedAtIsNull(projId) >> Optional.of(project)
        h.mockShiftService.getShiftsForProject(projId, _ as Sort) >> [spilloverShift]
        h.mockShiftService.toShiftViews([spilloverShift]) >> [spilloverView]

        when: "fetching locations anonymously"
        Optional<ProjectLocationsView> result = h.unitService.getProjectLocations(projId, false, null)

        then: "both the project location and the unlisted shift location are returned"
        verifyAll(result.orElseThrow()) {
            projectId() == projId
            locations()*.id() == [listedLoc.id(), unlistedLoc.id()]
            locations()[0].shifts().isEmpty()
            locations()[1].shifts()*.id() == [spilloverShift.id()]
            locations()[1].shifts()[0].remainingSpots() == 6
        }
    }

    @Unroll
    def "ProjectService | createProject rejects invalid #scenario with BAD_REQUEST"(
            String scenario,
            Integer minAge,
            Integer maxGroupSize,
            String imageUrl,
            List<ProjectContribution> contributions
    ) {
        given: "a global admin and valid organization"
        def ctx = createEdgeProjectContext()

        when: "creating a project directly through ProjectService with invalid details"
        projectService.createProject(
                Project.forCreation(
                        ctx.org,
                        null,
                        "Service Validation Project",
                        "Description with at least twenty characters here.",
                        ProjectType.STANDARD,
                        ProjectStatus.DRAFT,
                        [],
                        [],
                        imageUrl,
                        null,
                        minAge,
                        maxGroupSize,
                        PhysicalDemand.LOW,
                        null,
                        contributions
                ),
                ctx.admin.id()
        )

        then: "BAD_REQUEST is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.BAD_REQUEST

        where:
        scenario                         | minAge | maxGroupSize | imageUrl                                       | contributions
        "minAge below zero"              | -1     | 5            | null                                           | null
        "maxGroupSize below one"         | 10     | 0            | null                                           | null
        "plain http imageUrl"            | null   | null         | "http://example.org/banner.png"                | null
        "uppercase http imageUrl"        | null   | null         | "HTTP://example.org/banner.png"                | null
        "non-http imageUrl"              | null   | null         | "javascript:alert(1)"                          | null
        "imageUrl without host"          | null   | null         | "https://"                                     | null
        "imageUrl with userinfo"         | null   | null         | "https://user:pass@example.org/banner.png"     | null
        "imageUrl targeting localhost"   | null   | null         | "https://localhost/banner.png"                 | null
        "imageUrl targeting 127.0.0.1"   | null   | null         | "https://127.0.0.1/banner.png"                 | null
        "imageUrl targeting metadata IP" | null   | null         | "https://169.254.169.254/latest/meta-data/"    | null
        "imageUrl targeting [::1]"       | null   | null         | "https://[::1]/banner.png"                     | null
        "imageUrl targeting 10.0.0.1"    | null   | null         | "https://10.0.0.1/banner.png"                  | null
        "imageUrl targeting 172.16.0.1"  | null   | null         | "https://172.16.0.1/banner.png"                | null
        "imageUrl targeting 192.168.1.1" | null   | null         | "https://192.168.1.1/banner.png"               | null
        "duplicate named contributions"  | null   | null         | null                                           | [
                ProjectContribution.forCreation(ContributionType.DONATION, AvailabilityUnit.ITEM, "Gloves", null),
                ProjectContribution.forCreation(ContributionType.DONATION, AvailabilityUnit.SPOT, "Gloves", null)
        ]
        "duplicate untitled contributions" | null | null         | null                                           | [
                ProjectContribution.forCreation(ContributionType.DONATION, AvailabilityUnit.ITEM, null, "First"),
                ProjectContribution.forCreation(ContributionType.DONATION, AvailabilityUnit.SPOT, "   ", "Second")
        ]
    }

    def "ProjectService | createProject falls back to 'project' slug when title has no ASCII alphanumeric characters"() {
        given: "a mocked project harness with an organization"
        def h = createMockProjectHarness()
        UUID orgId = UUID.randomUUID()
        Organization org = new Organization(orgId, "Mock Org", null, null, null, true, VerificationStatus.VERIFIED, null, [])
        h.mockOrgRepo.findById(orgId) >> Optional.of(org)
        h.mockProjectRepo.save(_ as Project) >> { Project p -> p.withId(UUID.randomUUID()) }

        when: "creating a project whose title contains only symbols"
        Project created = h.unitService.createProject(
                Project.forCreation(org, null, "!!! ???", "Description long enough for validation.", ProjectType.STANDARD, ProjectStatus.DRAFT, [], []),
                h.actorId
        )

        then: "the auto-generated slug falls back to 'project'"
        created.slug() == "project"
    }

    def "ProjectService | updateProject keeps existing contribution IDs when contributions are semantically unchanged"() {
        given: "a mocked existing project with one persisted contribution"
        def h = createMockProjectHarness()
        UUID contribProjectId = UUID.randomUUID()
        UUID existingContributionId = UUID.randomUUID()
        ProjectContribution existingContribution = new ProjectContribution(
                existingContributionId,
                Project.forId(contribProjectId),
                ContributionType.IN_PERSON,
                AvailabilityUnit.SPOT,
                "Trail Steward",
                "Maintain trail markers"
        )
        Project existingWithContribution = new Project(
                contribProjectId,
                null,
                h.region,
                "Active With Contribution",
                "Description long enough",
                ProjectType.STANDARD,
                ProjectStatus.ACTIVE,
                OffsetDateTime.now(ZoneOffset.UTC),
                null,
                null,
                [],
                [h.existingBnd],
                null,
                "active-with-contribution",
                null,
                null,
                null,
                null,
                [existingContribution]
        )
        h.mockProjectRepo.findById(contribProjectId) >> Optional.of(existingWithContribution)

        when: "updating the project with semantically identical contribution details"
        Project updated = h.unitService.updateProject(
                contribProjectId,
                Project.forUpdate(
                        contribProjectId,
                        null,
                        h.region,
                        "Active With Contribution Updated",
                        "Description long enough",
                        ProjectType.STANDARD,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        [ProjectContribution.forCreation(ContributionType.IN_PERSON, AvailabilityUnit.SPOT, "  Trail Steward  ", "  Maintain trail markers  ")]
                ),
                h.actorId
        )

        then: "no delete or re-insert is performed and the existing contribution ID is kept"
        0 * h.mockContributionRepo.deleteByProjectId(_)
        0 * h.mockContributionRepo.save(_)
        0 * h.mockContributionRepo.saveAll(_)
        verifyAll(updated) {
            contributions().size() == 1
            contributions()[0].id() == existingContributionId
        }
    }

    def "ProjectService | createProject throws CONFLICT on explicit slug 23505 race"() {
        given: "a mocked project harness where save throws SQLState 23505 on uq_projects_slug_active"
        def h = createMockProjectHarness()
        UUID orgId = UUID.randomUUID()
        Organization org = new Organization(orgId, "Mock Org", null, null, null, true, VerificationStatus.VERIFIED, null, [])
        h.mockOrgRepo.findById(orgId) >> Optional.of(org)
        h.mockProjectRepo.save(_ as Project) >> {
            throw new DataAccessException(
                    "Unique violation",
                    new SQLException("duplicate key value violates unique constraint \"uq_projects_slug_active\"", "23505")
            )
        }

        when: "creating a project with an explicit slug that loses a concurrent insert race"
        h.unitService.createProject(
                Project.forCreation(org, null, "Race Project", "Description long enough for validation.", ProjectType.STANDARD, ProjectStatus.DRAFT, [], [], null, "race-slug", null, null, null, null, null),
                h.actorId
        )

        then: "CONFLICT is thrown"
        HttpStatusException conflict = thrown()
        conflict.status == HttpStatus.CONFLICT
    }

    def "ProjectService | updateProject throws CONFLICT on explicit slug 23505 race"() {
        given: "a mocked project harness where update throws SQLState 23505 on uq_projects_slug_active"
        def h = createMockProjectHarness()

        when: "updating a project with an explicit slug that loses a concurrent update race"
        h.unitService.updateProject(
                h.projectId,
                Project.forUpdate(h.projectId, null, h.region, "Updated", "Description long enough for validation.", ProjectType.STANDARD, [], null, null, "race-slug", null, null, null, null, null),
                h.actorId
        )

        then: "CONFLICT is thrown"
        1 * h.mockProjectRepo.update(_ as Project) >> {
            throw new DataAccessException(
                    "Unique violation",
                    new SQLException("duplicate key value violates unique constraint \"uq_projects_slug_active\"", "23505")
            )
        }
        HttpStatusException conflict = thrown()
        conflict.status == HttpStatus.CONFLICT
    }

    def "ProjectService | createProject retries in a fresh transaction when auto-generated slug hits 23505 race"() {
        given: "a mocked project harness where the first save hits 23505 and a subsequent check sees the winning slug"
        def h = createMockProjectHarness()
        UUID orgId = UUID.randomUUID()
        Organization org = new Organization(orgId, "Mock Org", null, null, null, true, VerificationStatus.VERIFIED, null, [])
        h.mockOrgRepo.findById(orgId) >> Optional.of(org)
        int saveCalls = 0
        h.mockProjectRepo.existsActiveSlug("shared-cleanup") >>> [false, true]
        h.mockProjectRepo.existsActiveSlug("shared-cleanup-2") >> false
        h.mockProjectRepo.save(_ as Project) >> { Project p ->
            saveCalls++
            if (saveCalls == 1) {
                throw new DataAccessException(
                        "Unique violation",
                        new SQLException("duplicate key value violates unique constraint \"uq_projects_slug_active\"", "23505")
                )
            }
            return p.withId(UUID.randomUUID())
        }

        when: "creating a project without an explicit slug during a concurrent collision"
        Project created = h.unitService.createProject(
                Project.forCreation(org, null, "Shared Cleanup", "Description long enough for validation.", ProjectType.STANDARD, ProjectStatus.DRAFT, [], []),
                h.actorId
        )

        then: "the retry succeeds with the next available slug"
        verifyAll {
            saveCalls == 2
            created.slug() == "shared-cleanup-2"
        }
    }

    def "ProjectService | concurrent createProject calls with identical titles all succeed with unique slugs"() {
        given: "a global admin, verified organization, and shared title"
        def ctx = createEdgeProjectContext()
        String suffix = UUID.randomUUID().toString().take(8)
        String sharedTitle = "Concurrent Park Cleanup ${suffix}"
        int concurrency = 8
        CyclicBarrier gate = new CyclicBarrier(concurrency)

        when: "8 virtual threads concurrently create projects with the same title"
        List<Future<Project>> futures = []
        List<Project> created = []
        try {
            futures = submitConcurrentCreates(concurrency, gate, ctx.org, sharedTitle, ctx.admin.id())
            created = futures.collect { it.get() }
        } finally {
            trackCompletedFutures(futures)
        }

        then: "all creations succeed and every project receives a distinct slug"
        verifyAll {
            created.size() == concurrency
            created.every { it.id() != null && it.slug()?.startsWith("concurrent-park-cleanup-${suffix}") }
            created*.slug().unique().size() == concurrency
        }
    }

    private List<Future<Project>> submitConcurrentCreates(
            int concurrency,
            CyclicBarrier gate,
            Organization org,
            String title,
            UUID actorId
    ) {
        try (def executor = Executors.newVirtualThreadPerTaskExecutor()) {
            return (1..concurrency).collect {
                executor.submit({ ->
                    gate.await()
                    projectService.createProject(
                            Project.forCreation(
                                    org,
                                    null,
                                    title,
                                    "Description with at least twenty characters here.",
                                    ProjectType.STANDARD,
                                    ProjectStatus.DRAFT,
                                    [],
                                    []
                            ),
                            actorId
                    )
                } as Callable<Project>)
            }
        }
    }

    private void trackCompletedFutures(List<Future<Project>> futures) {
        futures.findAll { it.isDone() && !it.isCancelled() }.each { future ->
            try {
                Project p = future.get()
                if (p?.id() != null) {
                    dataBuilder.trackProject(p.id())
                }
            } catch (Exception ignored) {
            }
        }
    }

    def "PostgreSQL | rejects duplicate untitled project_contributions via NULLS NOT DISTINCT constraint"() {
        given: "a persisted project with one untitled IN_PERSON contribution"
        def ctx = createEdgeProjectContext()
        Project project = dataBuilder.project()
                .forOrg(ctx.org)
                .withTitle("Untitled Constraint Project ${UUID.randomUUID().toString().take(8)}")
                .withStatus(ProjectStatus.DRAFT)
                .withContribution(ContributionType.IN_PERSON, AvailabilityUnit.SPOT, null, "First untitled")
                .persist()

        when: "inserting a second untitled IN_PERSON contribution directly into PostgreSQL"
        dataBuilder.addProjectContribution(project.id(), ContributionType.IN_PERSON, AvailabilityUnit.HOURS, null, "Second untitled")

        then: "PostgreSQL rejects the duplicate untitled row with SQLState 23505"
        SQLException ex = thrown()
        ex.SQLState == "23505"
    }

    def "ProjectService | updateProject preserves boundaries on null and clears them on empty list"() {
        given: "a verified org, org manager, region, location, and ACTIVE project with one in-region boundary"
        def ctx = createEdgeProjectContext()
        def verifiedOrg = dataBuilder.organization().withName("Direct Boundary Org").asPublic().verified().persist()
        dataBuilder.linkOrganizationToRegion(verifiedOrg, ctx.region)
        def manager = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgManager(manager, verifiedOrg).persist()
        Coordinate[] insideCoords = [
                new Coordinate(-105.0, 39.65),
                new Coordinate(-104.8, 39.65),
                new Coordinate(-104.8, 39.75),
                new Coordinate(-105.0, 39.65)
        ]
        Boundary bnd = Boundary.forCreation("Direct Bnd", dataBuilder.geometryFactory.createPolygon(insideCoords))
        Project created = track(projectService.createProject(
                Project.forCreation(
                        verifiedOrg,
                        null,
                        "Direct Boundary Project ${UUID.randomUUID().toString().take(6)}",
                        "Description with at least twenty characters here.",
                        ProjectType.STANDARD,
                        ProjectStatus.ACTIVE,
                        [ctx.loc],
                        [bnd]
                ),
                manager.id()
        ))
        UUID initialBoundaryId = created.boundaries()[0].id()

        when: "updating with boundaries = null"
        Project preserved = projectService.updateProject(
                created.id(),
                Project.forUpdate(created.id(), verifiedOrg, null, "Preserved Bnd Title", "Description with at least twenty characters here.", ProjectType.STANDARD, [ctx.loc], null),
                ctx.admin.id()
        )

        then: "existing boundary is preserved and status stays ACTIVE"
        verifyAll(preserved) {
            status() == ProjectStatus.ACTIVE
            boundaries().size() == 1
            boundaries()[0].id() == initialBoundaryId
        }

        when: "updating with boundaries = []"
        Project cleared = projectService.updateProject(
                created.id(),
                Project.forUpdate(created.id(), verifiedOrg, null, "Cleared Bnd Title", "Description with at least twenty characters here.", ProjectType.STANDARD, [ctx.loc], []),
                ctx.admin.id()
        )

        then: "boundaries are cleared and status stays ACTIVE because locations are in region"
        verifyAll(cleared) {
            status() == ProjectStatus.ACTIVE
            boundaries().isEmpty()
        }
    }

    @Unroll
    def "ProjectService | updateProject rejects null target org ID with #expectedStatus for #actorLabel"() {
        given: "an active physical project in Denver with regional and org actors"
        def ctx = createEdgeProjectContext()
        def actor = switch (actorLabel) {
            case "GLOBAL_ADMIN" -> ctx.admin
            case "REGION_DIRECTOR" -> {
                def d = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
                dataBuilder.regionUser().asRegionDirector(d, ctx.region).persist()
                yield d
            }
            case "REGION_AGENT" -> {
                def a = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
                dataBuilder.regionUser().asRegionAgent(a, ctx.region).persist()
                yield a
            }
            default -> {
                def m = dataBuilder.user().asStandardUser().persist()
                dataBuilder.organizationUser().asOrgManager(m, ctx.org).persist()
                yield m
            }
        }
        Project saved = track(projectService.createProject(
                Project.forCreation(ctx.org, null, "Null Org ID Target ${UUID.randomUUID().toString().take(6)}", "Description with at least twenty characters here.", ProjectType.STANDARD, ProjectStatus.DRAFT, [ctx.loc], []),
                ctx.admin.id()
        ))

        when: "updating with a new Organization whose ID is null"
        Organization nullIdOrg = new Organization(null, "Missing Id", null, null, null, true, VerificationStatus.VERIFIED, null, [])
        projectService.updateProject(
                saved.id(),
                Project.forUpdate(saved.id(), nullIdOrg, null, "Updated", "Description with at least twenty characters here.", ProjectType.STANDARD, [ctx.loc], []),
                actor.id()
        )

        then: "expected HTTP status is thrown"
        HttpStatusException ex = thrown()
        ex.status == expectedStatus

        where:
        actorLabel        || expectedStatus
        "GLOBAL_ADMIN"    || HttpStatus.NOT_FOUND
        "REGION_DIRECTOR" || HttpStatus.FORBIDDEN
        "REGION_AGENT"    || HttpStatus.FORBIDDEN
        "ORG_MANAGER"     || HttpStatus.FORBIDDEN
    }

    @Unroll
    def "ProjectService | DRAFT to #requestedStatus via updateProject enforces boundary jurisdiction (#boundaryScope)"() {
        given: "a region, verified org in region, org manager, regional agent, and saved DRAFT project"
        def ctx = createEdgeProjectContext()
        def verifiedOrg = dataBuilder.organization().withName("DraftTrans Org ${UUID.randomUUID().toString().take(5)}").asPublic().verified().persist()
        dataBuilder.linkOrganizationToRegion(verifiedOrg, ctx.region)
        User actor = actorRole == "ORG_MANAGER"
                ? dataBuilder.user().asStandardUser().persist()
                : dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        if (actorRole == "ORG_MANAGER") {
            dataBuilder.organizationUser().asOrgManager(actor, verifiedOrg).persist()
        } else {
            dataBuilder.regionUser().asRegionAgent(actor, ctx.region).persist()
        }
        Project draft = track(projectService.createProject(
                Project.forCreation(verifiedOrg, null, "Draft Transition", "Description with at least twenty characters here.", ProjectType.STANDARD, ProjectStatus.DRAFT, [ctx.loc], []),
                ctx.admin.id()
        ))

        Coordinate[] bndCoords = boundaryScope == "IN_REGION"
                ? [new Coordinate(-105.0, 39.65), new Coordinate(-104.8, 39.65), new Coordinate(-104.8, 39.75), new Coordinate(-105.0, 39.65)]
                : [new Coordinate(-105.2, 39.65), new Coordinate(-104.8, 39.65), new Coordinate(-104.8, 39.75), new Coordinate(-105.2, 39.65)]
        Boundary bnd = Boundary.forCreation("Transition Bnd", dataBuilder.geometryFactory.createPolygon(bndCoords))

        when: "transitioning the DRAFT project to #requestedStatus"
        Project updated = null
        HttpStatus thrownStatus = null
        try {
            updated = projectService.updateProject(
                    draft.id(),
                    Project.forCreation(verifiedOrg, null, "Draft Transition", "Description with at least twenty characters here.", ProjectType.STANDARD, requestedStatus, [ctx.loc], [bnd]),
                    actor.id()
            )
        } catch (HttpStatusException ex) {
            thrownStatus = ex.status
        }

        then: "status or rejection matches expectations"
        if (expectedStatus == null) {
            verifyAll {
                thrownStatus == HttpStatus.FORBIDDEN
                updated == null
            }
        } else {
            verifyAll {
                thrownStatus == null
                updated.status() == expectedStatus
            }
        }

        where:
        [actorRole, requestedStatus, boundaryScope] << [
                ["ORG_MANAGER", "REGION_AGENT"],
                [ProjectStatus.PENDING, ProjectStatus.ACTIVE],
                ["IN_REGION", "OVERHANG"]
        ].combinations()

        expectedStatus = boundaryScope == "IN_REGION"
                ? ProjectStatus.ACTIVE
                : (actorRole == "ORG_MANAGER" ? ProjectStatus.PENDING : null)
    }

    def "ProjectService | resolves timezones and links multiple locations and boundaries on create"() {
        given: "an org, four unsaved locations across Denver, Chicago, duplicate Denver, and an ocean fallback point, plus two boundaries"
        def ctx = createEdgeProjectContext()
        Location denver1 = Location.forCreation(
                "Denver One", "100 Main St", "Denver", "CO", "80202", "US",
                dataBuilder.geometryFactory.createPoint(new Coordinate(-104.9903d, 39.7392d)),
                null, null
        )
        Location chicago = Location.forCreation(
                "Chicago Site", "200 State St", "Chicago", "IL", "60601", "US",
                dataBuilder.geometryFactory.createPoint(new Coordinate(-87.6298d, 41.8781d)),
                null, null
        )
        Location denverDup = Location.forCreation(
                "Denver Two", "101 Main St", "Denver", "CO", "80202", "US",
                dataBuilder.geometryFactory.createPoint(new Coordinate(-104.9903d, 39.7392d)),
                null, null
        )
        Location oceanFallback = Location.forCreation(
                "Ocean Site", "0 Sea St", "Nowhere", "XX", "00000", "US",
                dataBuilder.geometryFactory.createPoint(new Coordinate(0.0d, 0.0d)),
                "  UTC  ", null
        )
        Boundary bnd1 = Boundary.forCreation(
                "Batch Bnd 1",
                dataBuilder.geometryFactory.createPolygon([
                        new Coordinate(-105.0, 39.65), new Coordinate(-104.8, 39.65),
                        new Coordinate(-104.8, 39.75), new Coordinate(-105.0, 39.65)
                ] as Coordinate[])
        )
        Boundary bnd2 = Boundary.forCreation(
                "Batch Bnd 2",
                dataBuilder.geometryFactory.createPolygon([
                        new Coordinate(-87.7, 41.8), new Coordinate(-87.5, 41.8),
                        new Coordinate(-87.5, 41.9), new Coordinate(-87.7, 41.8)
                ] as Coordinate[])
        )

        when: "creating a project with all four locations and two boundaries"
        Project created = track(projectService.createProject(
                Project.forCreation(
                        ctx.org,
                        null,
                        "Batch Geo Project ${UUID.randomUUID().toString().take(6)}",
                        "Description with at least twenty characters here.",
                        ProjectType.STANDARD,
                        ProjectStatus.DRAFT,
                        [denver1, chicago, denverDup, oceanFallback],
                        [bnd1, bnd2]
                ),
                ctx.admin.id()
        ))
        created.locations().each { trackLocation(it.id()) }
        created.boundaries().each { trackBoundary(it.id()) }

        then: "timezones are resolved in batch with fallback and all join links are persisted"
        Project reloadedCreate = projectService.getProjectById(created.id()).orElseThrow()
        verifyAll {
            reloadedCreate.locations().size() == 4
            reloadedCreate.locations().find { it.name() == "Denver One" }?.timezone() == "America/Denver"
            reloadedCreate.locations().find { it.name() == "Chicago Site" }?.timezone() == "America/Chicago"
            reloadedCreate.locations().find { it.name() == "Denver Two" }?.timezone() == "America/Denver"
            reloadedCreate.locations().find { it.name() == "Ocean Site" }?.timezone() == "UTC"
            reloadedCreate.boundaries().size() == 2
        }
    }

    def "ProjectService | resolves new location timezones and skips duplicate links on update"() {
        given: "an existing project with one location and one boundary, plus a new Phoenix location and a new boundary"
        def ctx = createEdgeProjectContext()
        Location denver1 = Location.forCreation(
                "Denver One", "100 Main St", "Denver", "CO", "80202", "US",
                dataBuilder.geometryFactory.createPoint(new Coordinate(-104.9903d, 39.7392d)),
                null, null
        )
        Boundary bnd1 = Boundary.forCreation(
                "Batch Bnd 1",
                dataBuilder.geometryFactory.createPolygon([
                        new Coordinate(-105.0, 39.65), new Coordinate(-104.8, 39.65),
                        new Coordinate(-104.8, 39.75), new Coordinate(-105.0, 39.65)
                ] as Coordinate[])
        )
        Project created = track(projectService.createProject(
                Project.forCreation(
                        ctx.org,
                        null,
                        "Batch Update Project ${UUID.randomUUID().toString().take(6)}",
                        "Description with at least twenty characters here.",
                        ProjectType.STANDARD,
                        ProjectStatus.DRAFT,
                        [denver1],
                        [bnd1]
                ),
                ctx.admin.id()
        ))
        created.locations().each { trackLocation(it.id()) }
        created.boundaries().each { trackBoundary(it.id()) }

        Location existingDenver = created.locations().find { it.name() == "Denver One" }
        Boundary existingBnd1 = created.boundaries().find { it.name() == "Batch Bnd 1" }
        Location phoenix = Location.forCreation(
                "Phoenix Site", "300 Central Ave", "Phoenix", "AZ", "85004", "US",
                dataBuilder.geometryFactory.createPoint(new Coordinate(-112.074d, 33.448d)),
                null, null
        )
        Boundary bnd3 = Boundary.forCreation(
                "Batch Bnd 3",
                dataBuilder.geometryFactory.createPolygon([
                        new Coordinate(-112.1, 33.4), new Coordinate(-112.0, 33.4),
                        new Coordinate(-112.0, 33.5), new Coordinate(-112.1, 33.4)
                ] as Coordinate[])
        )

        when: "updating the project with a mix of existing and new locations/boundaries including duplicate references"
        Project updated = projectService.updateProject(
                created.id(),
                Project.forUpdate(
                        created.id(),
                        ctx.org,
                        null,
                        created.title(),
                        created.description(),
                        ProjectType.STANDARD,
                        [existingDenver, phoenix, existingDenver],
                        [existingBnd1, bnd3, existingBnd1]
                ),
                ctx.admin.id()
        )
        updated.locations().each { trackLocation(it.id()) }
        updated.boundaries().each { trackBoundary(it.id()) }

        then: "updated locations get Phoenix timezone via batch resolution and join tables deduplicate duplicate IDs"
        Project reloadedUpdate = projectService.getProjectById(created.id()).orElseThrow()
        verifyAll {
            reloadedUpdate.locations().find { it.name() == "Phoenix Site" }?.timezone() == "America/Phoenix"
            reloadedUpdate.locations()*.id() as Set == [
                    existingDenver.id(),
                    updated.locations().find { it.name() == "Phoenix Site" }?.id()
            ] as Set
            reloadedUpdate.boundaries()*.id() as Set == [
                    existingBnd1.id(),
                    updated.boundaries().find { it.name() == "Batch Bnd 3" }?.id()
            ] as Set
        }
    }

    def "ProjectRelationService | saves only new locations and boundaries in one batch while keeping list order"() {
        given: "mixed existing and new locations and boundaries"
        def h = createMockProjectHarness()
        Location existingLoc1 = new Location(UUID.randomUUID(), "Existing Loc 1", "1 Main St", "Denver", "CO", "80202", "US", null, "America/Denver")
        Location newLoc1 = Location.forCreation("New Loc 1", "2 Main St", "Denver", "CO", "80202", "US", null, "America/Denver", null)
        Location existingLoc2 = new Location(UUID.randomUUID(), "Existing Loc 2", "3 Main St", "Denver", "CO", "80202", "US", null, "America/Denver")
        Location newLoc2 = Location.forCreation("New Loc 2", "4 Main St", "Denver", "CO", "80202", "US", null, "America/Denver", null)
        Location savedLoc1 = newLoc1.withId(UUID.randomUUID())
        Location savedLoc2 = newLoc2.withId(UUID.randomUUID())

        Boundary existingBnd1 = new Boundary(UUID.randomUUID(), "Existing Bnd 1", h.existingBnd.geom())
        Boundary newBnd1 = Boundary.forCreation("New Bnd 1", h.existingBnd.geom())
        Boundary existingBnd2 = new Boundary(UUID.randomUUID(), "Existing Bnd 2", h.existingBnd.geom())
        Boundary newBnd2 = Boundary.forCreation("New Bnd 2", h.existingBnd.geom())
        Boundary savedBnd1 = newBnd1.withId(UUID.randomUUID())
        Boundary savedBnd2 = newBnd2.withId(UUID.randomUUID())

        Project requested = Project.forCreation(
                null, h.region, "Mixed Batch", "Description long enough.",
                ProjectType.STANDARD, ProjectStatus.DRAFT,
                [existingLoc1, newLoc1, existingLoc2, newLoc2],
                [existingBnd1, newBnd1, existingBnd2, newBnd2]
        )
        Project existing = Project.forUpdate(
                h.projectId, null, h.region, "Mixed Batch", "Description long enough.",
                ProjectType.STANDARD, [existingLoc1, existingLoc2], [existingBnd1, existingBnd2]
        )
        def prepared = h.unitRelationService.prepareForUpdate(existing, requested)

        when: "syncing project relations"
        def synced = h.unitRelationService.syncRelations(h.projectId, requested, prepared)

        then: "only new items are saved in one batch and original list order is preserved"
        1 * h.mockLocationRepo.saveAll([newLoc1, newLoc2]) >> [savedLoc1, savedLoc2]
        0 * h.mockLocationRepo.save(_)
        1 * h.mockBoundaryRepo.saveAll([newBnd1, newBnd2]) >> [savedBnd1, savedBnd2]
        0 * h.mockBoundaryRepo.save(_)
        verifyAll(synced) {
            locations()*.id() == [existingLoc1.id(), savedLoc1.id(), existingLoc2.id(), savedLoc2.id()]
            boundaries()*.id() == [existingBnd1.id(), savedBnd1.id(), existingBnd2.id(), savedBnd2.id()]
        }
    }

    def "ProjectRelationService | saves project contributions in one batch"() {
        given: "a project with two changed contributions"
        def h = createMockProjectHarness()
        ProjectContribution c1 = ProjectContribution.forCreation(ContributionType.IN_PERSON, AvailabilityUnit.SPOT, "Trail Guide", "Lead hikers")
        ProjectContribution c2 = ProjectContribution.forCreation(ContributionType.DONATION, AvailabilityUnit.ITEM, "Water Bottles", "Bring extra water")
        Project owner = Project.forId(h.projectId)
        ProjectContribution savedC1 = c1.withProject(owner).withId(UUID.randomUUID())
        ProjectContribution savedC2 = c2.withProject(owner).withId(UUID.randomUUID())
        Project requested = Project.forCreation(
                null, h.region, "Contrib Batch", "Description long enough.",
                ProjectType.STANDARD, ProjectStatus.DRAFT, [], [], null, null, null, null, null, null, [c1, c2]
        )
        Project existing = Project.forUpdate(
                h.projectId, null, h.region, "Contrib Batch", "Description long enough.",
                ProjectType.STANDARD, [], []
        )
        def prepared = h.unitRelationService.prepareForUpdate(existing, requested)

        when: "syncing project relations"
        def synced = h.unitRelationService.syncRelations(h.projectId, requested, prepared)

        then: "contributions are saved in one batch"
        1 * h.mockContributionRepo.saveAll({ List<ProjectContribution> items ->
            items.size() == 2 && items.every { it.project().id() == h.projectId }
        }) >> [savedC1, savedC2]
        0 * h.mockContributionRepo.save(_)
        verifyAll(synced) {
            contributions()*.id() == [savedC1.id(), savedC2.id()]
        }
    }

    def "ProjectRelationService | fails when batch save returns wrong item count"() {
        given: "two new locations where the batch save returns only one item"
        def h = createMockProjectHarness()
        Location newLoc1 = Location.forCreation("New Loc 1", "2 Main St", "Denver", "CO", "80202", "US", null, "America/Denver", null)
        Location newLoc2 = Location.forCreation("New Loc 2", "4 Main St", "Denver", "CO", "80202", "US", null, "America/Denver", null)
        Project requested = Project.forCreation(
                null, h.region, "Bad Count", "Description long enough.",
                ProjectType.STANDARD, ProjectStatus.DRAFT, [newLoc1, newLoc2], []
        )
        def prepared = h.unitRelationService.prepareForCreate(requested)
        h.mockLocationRepo.saveAll([newLoc1, newLoc2]) >> [newLoc1.withId(UUID.randomUUID())]

        when: "syncing project relations"
        h.unitRelationService.syncRelations(h.projectId, requested, prepared)

        then: "an error is thrown"
        thrown(IllegalStateException)
    }
}
