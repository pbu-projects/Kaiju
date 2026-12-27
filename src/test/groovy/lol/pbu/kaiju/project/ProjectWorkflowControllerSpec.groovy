package lol.pbu.kaiju.project

import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.audit.AuditAction
import lol.pbu.kaiju.audit.ProjectAuditLogRepository
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.moderation.ModerationService
import lol.pbu.kaiju.moderation.ModerationTier
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.organization.VerificationStatus
import lol.pbu.kaiju.shared.Coordinates
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRepository
import lol.pbu.kaiju.user.UserRole
import net.datafaker.Faker
import org.locationtech.jts.geom.Coordinate
import spock.lang.Shared
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

import static lol.pbu.kaiju.project.ProjectStatus.ACTIVE
import static lol.pbu.kaiju.project.ProjectStatus.DRAFT
import static lol.pbu.kaiju.project.ProjectStatus.PENDING
import static lol.pbu.kaiju.project.ProjectStatus.PENDING_UPDATE
import static lol.pbu.kaiju.project.ProjectType.STANDARD

@MicronautTest(transactional = false)
class ProjectWorkflowControllerSpec extends BaseControllerSpec {
    @Inject
    ProjectRepository projectRepository

    @Inject
    ProjectController projectController

    @Inject
    ProjectService projectService

    @Inject
    ModerationService moderationService

    @Inject
    UserRepository userRepository

    @Inject
    ProjectAuditLogRepository projectAuditLogRepository

    @Shared
    Faker faker = new Faker()

    @Shared
    String adminId = TestPersonas.SARAH_ADMIN.id.toString()

    private Organization getRandomOrganization() {
        return dataBuilder.organization().persist()
    }

    private List<ProjectBoundaryRequest> defaultBoundaries(String name = "Default Boundary") {
        [
                new ProjectBoundaryRequest(
                        name,
                        [
                                new Coordinates(-105.0, 39.0),
                                new Coordinates(-104.0, 39.0),
                                new Coordinates(-104.0, 40.0),
                                new Coordinates(-105.0, 39.0)
                        ]
                )
        ]
    }

    private List<ProjectBoundaryRequest> boxBoundaries(
            double minLon,
            double minLat,
            double maxLon,
            double maxLat,
            String name = "Region Boundary"
    ) {
        [
                new ProjectBoundaryRequest(
                        name,
                        [
                                new Coordinates(minLon, minLat),
                                new Coordinates(maxLon, minLat),
                                new Coordinates(maxLon, maxLat),
                                new Coordinates(minLon, maxLat),
                                new Coordinates(minLon, minLat)
                        ]
                )
        ]
    }

    private CreateProjectRequest createProjectRequest(
            UUID orgId,
            String title = "Valid Project Title ${faker.number().digits(5)}",
            String description = "Valid Description that has at least 20 chars long.",
            ProjectType projectType = STANDARD,
            ProjectStatus status = DRAFT,
            UUID managingRegionId = null,
            List<ProjectLocationRequest> locations = [],
            List<ProjectBoundaryRequest> boundaries = defaultBoundaries()
    ) {
        dataBuilder.project()
                .forOrg(orgId)
                .inRegion(managingRegionId)
                .withTitle(title)
                .withDescription(description)
                .withType(projectType)
                .withStatus(status)
                .withRequestLocations(locations)
                .withRequestBoundaries(boundaries)
                .asRequest()
    }

    private UpdateProjectRequest updateProjectRequest(
            UUID orgId = null,
            String title = "Updated Project Title ${faker.number().digits(5)}",
            String description = "Updated Description that has at least 20 chars long.",
            ProjectType projectType = STANDARD,
            UUID managingRegionId = null,
            List<ProjectLocationRequest> locations = [],
            List<ProjectBoundaryRequest> boundaries = defaultBoundaries()
    ) {
        dataBuilder.project()
                .forOrg(orgId)
                .inRegion(managingRegionId)
                .withTitle(title)
                .withDescription(description)
                .withType(projectType)
                .withRequestLocations(locations)
                .withRequestBoundaries(boundaries)
                .asUpdateRequest()
    }

    /********** APPROVE Tests **********/

    def "APPROVE | should allow GLOBAL_ADMIN to approve a virtual project"() {
        given: "an organization and a pending virtual project"
        def org = dataBuilder.organization().withName("Approve Org").asPublic().persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Virtual Approve Project")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(PENDING)
                .persist()
        def projId = project.id()

        when: "the GLOBAL_ADMIN approves the project via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${projId}/status", "")), Project)
        Project approved = response.body()

        then: "the project transitions to ACTIVE"
        verifyAll {
            response.status == HttpStatus.OK
            approved.id() == projId
            approved.status() == ACTIVE
        }

        and: "the status is persisted in the database"
        projectRepository.findById(projId).orElse(null)?.status() == ACTIVE
    }

    def "APPROVE | should allow REGION_DIRECTOR to approve a virtual project when org is in their region"() {
        given: "a region, organization in that region, and pending virtual project"
        Coordinate[] regionCoords = [
                new Coordinate(-105.1, 39.7),
                new Coordinate(-104.7, 39.7),
                new Coordinate(-104.7, 39.6),
                new Coordinate(-105.1, 39.6),
                new Coordinate(-105.1, 39.7)
        ]
        def region = dataBuilder.region()
                .withName("Approve Region")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(regionCoords))
                .persist()
        def org = dataBuilder.organization().withName("Director Org").asPublic().verified().persist()
        dataBuilder.linkOrganizationToRegion(org, region)

        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Director Virtual Project")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(PENDING)
                .persist()
        def projId = project.id()

        and: "a REGION_DIRECTOR of that region"
        dataBuilder.regionUser().asRegionDirector(TestPersonas.DANIEL_COUNTY_DIRECTOR, region).persist()

        when: "the REGION_DIRECTOR approves the virtual project via HTTP PUT"
        def response = client.exchange(asRegionDirector(HttpRequest.PUT("/projects/${projId}/status", ""), TestPersonas.DANIEL_COUNTY_DIRECTOR), Project)
        Project approved = response.body()

        then: "the project transitions to ACTIVE"
        verifyAll {
            response.status == HttpStatus.OK
            approved.id() == projId
            approved.status() == ACTIVE
        }
    }

    def "APPROVE | should reject REGION_AGENT approval of virtual project with 403 Forbidden"() {
        given: "an organization and pending virtual project"
        def org = dataBuilder.organization().withName("Agent VOrg").asPublic().persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Agent VProj")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(PENDING)
                .persist()
        def projId = project.id()

        when: "the REGION_AGENT attempts to approve the virtual project via HTTP PUT"
        client.exchange(asRegionAgent(HttpRequest.PUT("/projects/${projId}/status", ""), TestPersonas.CONNIE_COUNTY_AGENT), Project)

        then: "a 403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "APPROVE | should reject approval of non-existent project with 404 Not Found"() {
        when: "approving a non-existent project via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${UUID.randomUUID()}/status", "")), Project)

        then: "a 404 Not Found is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "APPROVE | should reject approval of already ACTIVE project with 400 Bad Request"() {
        given: "an already ACTIVE project"
        def org = dataBuilder.organization().withName("Active Org").asPublic().persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Already Active")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(ACTIVE)
                .persist()
        def projId = project.id()

        when: "attempting to approve an ACTIVE project via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${projId}/status", "")), Project)

        then: "a 400 Bad Request is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST
    }

    def "APPROVE | should allow approving a PENDING_UPDATE project"() {
        given: "a project in PENDING_UPDATE status"
        def org = dataBuilder.organization().withName("PendingUpdate Org").asPublic().persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Pending Update Proj")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(PENDING_UPDATE)
                .persist()
        def projId = project.id()

        when: "approving the PENDING_UPDATE project via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${projId}/status", "")), Project)
        Project approved = response.body()

        then: "the project transitions to ACTIVE"
        verifyAll {
            response.status == HttpStatus.OK
            approved.status() == ACTIVE
        }
    }

    def "APPROVE | should reject approval of soft-deleted project with 404 Not Found"() {
        given: "a soft-deleted pending project"
        def org = dataBuilder.organization().withName("Deleted Org").asPublic().persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Deleted Proj")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(PENDING)
                .deleted()
                .persist()
        def projId = project.id()

        when: "attempting to approve a deleted project via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${projId}/status", "")), Project)

        then: "a 404 Not Found is thrown preventing resurrection"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "APPROVE | should write audit log record on approval"() {
        given: "a pending project and an admin"
        def org = dataBuilder.organization().withName("Audit Org").asPublic().persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Audit Proj")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(PENDING)
                .persist()
        def projId = project.id()

        when: "approving the project via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${projId}/status", "")), Project)

        then: "a project_audit_logs record is written"
        def auditLog = projectAuditLogRepository.findAll(CursoredPageable.from(100, Sort.of(Sort.Order.asc("id")))).content.find { it.project().id() == projId }
        AuditAction auditAction = auditLog?.action()
        UUID auditActorId = auditLog?.actor()?.id()
        verifyAll {
            response.status == HttpStatus.OK
            auditAction == AuditAction.APPROVED
            auditActorId == UUID.fromString(adminId)
        }
    }

    def "APPROVE | should allow REGION_DIRECTOR to approve physical project with locations inside their region"() {
        given: "a region, organization, location inside that region, and physical project"
        Coordinate[] regionCoords = [
                new Coordinate(-105.1, 39.8),
                new Coordinate(-104.7, 39.8),
                new Coordinate(-104.7, 39.6),
                new Coordinate(-105.1, 39.6),
                new Coordinate(-105.1, 39.8)
        ]
        def region = dataBuilder.region()
                .withName("Director Phys Region")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(regionCoords))
                .persist()
        def org = dataBuilder.organization().withName("Phys Org").asPublic().persist()
        def loc = dataBuilder.location()
                .withName("Phys Loc")
                .withAddressLine("St")
                .withCity("Denver")
                .withCountryCode("US")
                .atPoint(-104.9903, 39.7392)
                .persist()

        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Phys Project")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(PENDING)
                .atLocation(loc)
                .persist()
        def projId = project.id()

        and: "a REGION_DIRECTOR assigned to that region"
        dataBuilder.regionUser().asRegionDirector(TestPersonas.DANIEL_COUNTY_DIRECTOR, region).persist()

        when: "the REGION_DIRECTOR approves the physical project via HTTP PUT"
        def response = client.exchange(asRegionDirector(HttpRequest.PUT("/projects/${projId}/status", ""), TestPersonas.DANIEL_COUNTY_DIRECTOR), Project)
        Project approved = response.body()

        then: "the physical project transitions to ACTIVE"
        verifyAll {
            response.status == HttpStatus.OK
            approved.id() == projId
            approved.status() == ACTIVE
        }
    }

    def "APPROVE | should allow REGION_DIRECTOR to approve virtual project assigned via managing_region_id"() {
        given: "a region, verified organization, and virtual project explicitly assigned via managing_region_id"
        Coordinate[] regionCoords = [
                new Coordinate(-105.1, 39.8),
                new Coordinate(-104.7, 39.8),
                new Coordinate(-104.7, 39.6),
                new Coordinate(-105.1, 39.6),
                new Coordinate(-105.1, 39.8)
        ]
        def region = dataBuilder.region()
                .withName("Director Managing Reg")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(regionCoords))
                .persist()
        def org = dataBuilder.organization().withName("Managing Reg Org").asPublic().verified().persist()

        def project = dataBuilder.project()
                .forOrg(org)
                .inRegion(region)
                .withTitle("Virtual Assigned Project")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(PENDING)
                .persist()
        def projId = project.id()

        and: "a REGION_DIRECTOR assigned to that managing region"
        dataBuilder.regionUser().asRegionDirector(TestPersonas.DANIEL_COUNTY_DIRECTOR, region).persist()

        when: "the REGION_DIRECTOR approves the virtual project via HTTP PUT"
        def response = client.exchange(asRegionDirector(HttpRequest.PUT("/projects/${projId}/status", ""), TestPersonas.DANIEL_COUNTY_DIRECTOR), Project)
        Project approved = response.body()

        then: "the project transitions to ACTIVE"
        verifyAll {
            response.status == HttpStatus.OK
            approved.id() == projId
            approved.status() == ACTIVE
        }
    }

    def "APPROVE | should reject approval of DRAFT project with 400 Bad Request"() {
        given: "a project in DRAFT status"
        def org = getRandomOrganization()
        def request = createProjectRequest(org.id(), "Draft Approval Project", "Description with at least twenty characters here.", STANDARD, DRAFT)
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", request)), Project).body())

        when: "attempting to approve the draft project via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${saved.id()}/status", "")), Project)

        then: "a 400 Bad Request is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST
    }

    def "APPROVE | should reject approval when REGION_DIRECTOR lacks geographic jurisdiction over physical locations"() {
        given: "a PENDING project with physical locations in Colorado Springs (outside Denver County)"
        def org = getRandomOrganization()
        def csLoc = dataBuilder.location()
                .withName("CS Loc")
                .withAddressLine("123 Main")
                .withCity("Colo Springs")
                .withCountryCode("US")
                .atPoint(-104.82, 38.83)
                .persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("CS Project")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(PENDING)
                .atLocation(csLoc)
                .persist()
        def projId = project.id()

        when: "the Denver Region Director attempts to approve the project via HTTP PUT"
        client.exchange(asRegionDirector(HttpRequest.PUT("/projects/${projId}/status", ""), TestPersonas.DANIEL_COUNTY_DIRECTOR), Project)

        then: "a 403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "APPROVE | should throw 401 Unauthorized when approving principal does not exist in users table"() {
        given: "a PENDING project"
        def org = getRandomOrganization()
        def request = createProjectRequest(org.id(), "Actor 401 Project", "Description with at least twenty characters here.", STANDARD, PENDING)
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", request)), Project).body())

        when: "calling approveProject directly with a principal UUID that is not in the users table"
        def nonExistentUserId = UUID.randomUUID()
        projectController.approveProject(saved.id(), createPrincipal(nonExistentUserId))

        then: "a 401 Unauthorized is thrown"
        def e = thrown(HttpStatusException)
        verifyAll(e) {
            status == HttpStatus.UNAUTHORIZED
            message == "Actor user not found"
        }
    }

    def "APPROVE | should throw 403 Forbidden before 400 status check when out-of-region director targets DRAFT project"() {
        given: "a DRAFT project in Colorado Springs outside Denver County"
        def org = getRandomOrganization()
        def csLoc = dataBuilder.location()
                .withName("CS Draft Loc")
                .withAddressLine("123 Main")
                .withCity("Colo Springs")
                .withCountryCode("US")
                .atPoint(-104.82, 38.83)
                .persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("CS Draft Project")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(DRAFT)
                .atLocation(csLoc)
                .persist()

        when: "Denver County director tries to approve the out-of-region DRAFT project"
        client.exchange(asRegionDirector(HttpRequest.PUT("/projects/${project.id()}/status", ""), TestPersonas.DANIEL_COUNTY_DIRECTOR), Project)

        then: "403 Forbidden is thrown without leaking project status"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    @Unroll
    def "APPROVE | returns 403 Forbidden when out-of-region director approves #targetCase project"() {
        given: "a non-existent or soft-deleted project outside Denver County"
        def org = getRandomOrganization()
        def csLoc = dataBuilder.location()
                .withName("CS Deleted Loc")
                .withAddressLine("123 Main")
                .withCity("Colo Springs")
                .withCountryCode("US")
                .atPoint(-104.82, 38.83)
                .persist()
        def deletedOutOfRegion = dataBuilder.project()
                .forOrg(org)
                .withTitle("CS Deleted Project")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(PENDING)
                .atLocation(csLoc)
                .deleted()
                .persist()
        def targetId = targetCase == "missing" ? UUID.randomUUID() : deletedOutOfRegion.id()

        when: "Denver County director tries to approve the project via HTTP"
        client.exchange(asRegionDirector(HttpRequest.PUT("/projects/${targetId}/status", ""), TestPersonas.DANIEL_COUNTY_DIRECTOR), Project)

        then: "403 Forbidden is returned"
        def err = thrown(HttpClientResponseException)
        err.status == HttpStatus.FORBIDDEN

        where:
        targetCase << ["missing", "deleted out-of-region"]
    }

    @Unroll
    def "REJECT | returns 403 Forbidden when out-of-region director rejects #targetCase project"() {
        given: "a non-existent or soft-deleted project outside Denver County"
        def org = getRandomOrganization()
        def csLoc = dataBuilder.location()
                .withName("CS Deleted Loc")
                .withAddressLine("123 Main")
                .withCity("Colo Springs")
                .withCountryCode("US")
                .atPoint(-104.82, 38.83)
                .persist()
        def deletedOutOfRegion = dataBuilder.project()
                .forOrg(org)
                .withTitle("CS Deleted Project")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(PENDING)
                .atLocation(csLoc)
                .deleted()
                .persist()
        def targetId = targetCase == "missing" ? UUID.randomUUID() : deletedOutOfRegion.id()

        when: "Denver County director tries to reject the project"
        moderationService.rejectProject(targetId, "Out of region", TestPersonas.DANIEL_COUNTY_DIRECTOR.id)

        then: "403 Forbidden is thrown"
        def err = thrown(HttpStatusException)
        err.status == HttpStatus.FORBIDDEN

        where:
        targetCase << ["missing", "deleted out-of-region"]
    }

    def "APPROVE | throws 401 Unauthorized when approving with a missing actor"() {
        when: "calling approveProject with a missing actor UUID"
        moderationService.approveProject(UUID.randomUUID(), UUID.randomUUID())

        then: "401 Unauthorized is thrown"
        def approveErr = thrown(HttpStatusException)
        approveErr.status == HttpStatus.UNAUTHORIZED
    }

    def "REJECT | throws 401 Unauthorized when rejecting with a missing actor"() {
        when: "calling rejectProject with a missing actor UUID"
        moderationService.rejectProject(UUID.randomUUID(), "Missing actor", UUID.randomUUID())

        then: "401 Unauthorized is thrown"
        def rejectErr = thrown(HttpStatusException)
        rejectErr.status == HttpStatus.UNAUTHORIZED
    }

    /********** MANAGING REGION Tests **********/

    def "SUBMIT | should throw 400 when managingRegion does not exist"() {
        given: "a create project request referencing a non-existent managing region"
        def org = getRandomOrganization()
        def nonExistentRegionId = UUID.randomUUID()
        def request = createProjectRequest(org.id(), "Ghost Project", "Description with at least twenty characters here.", STANDARD, DRAFT, nonExistentRegionId)

        when: "submitting the project via HTTP POST"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", request)), Project)

        then: "a 400 Bad Request is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST
    }

    def "SUBMIT | should throw 400 when project locations do not fall within managingRegion"() {
        given: "a managing region with a defined boundary"
        Coordinate[] regionCoords = [
                new Coordinate(-105.1, 39.8),
                new Coordinate(-104.7, 39.8),
                new Coordinate(-104.7, 39.6),
                new Coordinate(-105.1, 39.6),
                new Coordinate(-105.1, 39.8)
        ]
        def region = dataBuilder.region()
                .withName("Strict Region")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(regionCoords))
                .persist()
        def regId = region.id()

        and: "an organization and a location outside the managing region"
        def org = getRandomOrganization()
        def outLoc = new ProjectLocationRequest(
                "Out Loc",
                "123 St",
                "Boulder",
                null,
                null,
                "US",
                -106.0,
                41.0
        )
        def request = createProjectRequest(org.id(), "Out Project", "Description with at least twenty characters here.", STANDARD, DRAFT, regId, [outLoc])

        when: "submitting the project via HTTP POST"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", request)), Project)

        then: "a 400 Bad Request is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST
    }

    def "SUBMIT | should throw 403 when submitter lacks authority to assign managingRegion"() {
        given: "a managing region"
        Coordinate[] regionCoords = [
                new Coordinate(-105.1, 39.8),
                new Coordinate(-104.7, 39.8),
                new Coordinate(-104.7, 39.6),
                new Coordinate(-105.1, 39.6),
                new Coordinate(-105.1, 39.8)
        ]
        def region = dataBuilder.region()
                .withName("Auth Region")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(regionCoords))
                .persist()
        def regId = region.id()

        and: "an organization"
        def org = getRandomOrganization()

        def request = createProjectRequest(org.id(), "Unauthorized Region Project", "Description with at least twenty characters here.", STANDARD, DRAFT, regId)

        when: "submitting the project via HTTP POST by unauthorized user"
        client.exchange(asVolunteer(HttpRequest.POST("/projects", request)), Project)

        then: "a 403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "SUBMIT | should successfully save virtual project with valid managingRegion"() {
        given: "a valid region and organization where user has authority"
        Coordinate[] regionCoords = [
                new Coordinate(-105.1, 39.7),
                new Coordinate(-104.9, 39.7),
                new Coordinate(-104.9, 39.8),
                new Coordinate(-105.1, 39.8),
                new Coordinate(-105.1, 39.7)
        ]
        def region = dataBuilder.region()
                .withName("Submit Virtual Region")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(regionCoords))
                .persist()
        def regId = region.id()
        def org = getRandomOrganization()
        def request = createProjectRequest(
                org.id(),
                "Virtual Region Proj",
                "Description with at least twenty characters here.",
                STANDARD,
                DRAFT,
                regId,
                [],
                boxBoundaries(-105.05, 39.72, -104.95, 39.78)
        )

        when: "submitting virtual project with global admin via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", request)), Project)
        Project saved = track(response.body())

        then: "project is saved and managingRegion is set"
        verifyAll {
            response.status == HttpStatus.OK
            saved.id() != null
            saved.managingRegion() != null
            saved.managingRegion().id() == regId
        }
    }

    def "UPDATE | should throw 400 when updating project locations outside existing managingRegion"() {
        given: "a managing region and an active project inside it"
        Coordinate[] regionCoords = [
                new Coordinate(-105.1, 39.8),
                new Coordinate(-104.7, 39.8),
                new Coordinate(-104.7, 39.6),
                new Coordinate(-105.1, 39.6),
                new Coordinate(-105.1, 39.8)
        ]
        def region = dataBuilder.region()
                .withName("Update Region")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(regionCoords))
                .persist()
        def regId = region.id()
        def org = getRandomOrganization()

        def inLoc = new ProjectLocationRequest("In Loc", "123 St", "Denver", null, null, "US", -104.9, 39.7)
        def inBounds = boxBoundaries(-105.05, 39.65, -104.75, 39.75)
        def createRequest = createProjectRequest(org.id(), "Initial Project", "Description with at least twenty characters here.", STANDARD, DRAFT, regId, [inLoc], inBounds)
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", createRequest)), Project).body())

        when: "updating the project with locations outside the managing region without modifying managingRegion"
        def outLoc = new ProjectLocationRequest("Out Loc", "123 St", "Boulder", null, null, "US", -106.0, 41.0)
        def updateRequest = updateProjectRequest(org.id(), "Initial Project", "Description with at least twenty characters here.", STANDARD, regId, [outLoc], inBounds)
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${saved.id()}", updateRequest)), Project)

        then: "a 400 Bad Request is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST
    }

    def "UPDATE | should throw 403 when user lacks authority to assign new managingRegion on update"() {
        given: "an organization with an Org Manager and a separate foreign region"
        def org = dataBuilder.organization().withName("Update Region Org").asPublic().verified().persist()
        def orgId = org.id()
        dataBuilder.organizationUser().asOrgManager(TestPersonas.LAURA_LOCAL_MANAGER, org).persist()

        Coordinate[] foreignCoords = [
                new Coordinate(-105.1, 39.7),
                new Coordinate(-104.9, 39.7),
                new Coordinate(-104.9, 39.8),
                new Coordinate(-105.1, 39.8),
                new Coordinate(-105.1, 39.7)
        ]
        def foreignRegion = dataBuilder.region()
                .withName("Foreign Region")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(foreignCoords))
                .persist()
        def foreignRegionId = foreignRegion.id()

        def createRequest = createProjectRequest(orgId, "Unauth Region Proj", "Description with at least twenty characters here.", STANDARD, DRAFT)
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", createRequest)), Project).body())

        when: "the Org Manager attempts to assign a foreign region not linked to their organization via HTTP PUT"
        def updateRequest = updateProjectRequest(orgId, "Unauth Region Proj", "Description with at least twenty characters here.", STANDARD, foreignRegionId)
        client.exchange(asOrgManager(HttpRequest.PUT("/projects/${saved.id()}", updateRequest)), Project)

        then: "a 403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "UPDATE | should throw 403 when unauthorized user attempts to unassign managingRegion"() {
        given: "a project with a managingRegion in Region B under an organization not bound to Region B"
        Coordinate[] regBCoords = [
                new Coordinate(-104.8, 39.7),
                new Coordinate(-104.6, 39.7),
                new Coordinate(-104.6, 39.8),
                new Coordinate(-104.8, 39.8),
                new Coordinate(-104.8, 39.7)
        ]
        def regionB = dataBuilder.region()
                .withName("Region B")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(regBCoords))
                .persist()
        def regBId = regionB.id()

        def org = dataBuilder.organization().withName("Org Unassign Region").asPublic().verified().persist()
        def orgId = org.id()
        dataBuilder.organizationUser().asOrgManager(TestPersonas.LAURA_LOCAL_MANAGER, org).persist()

        def createRequest = createProjectRequest(orgId, "Project with Region B", "Description with at least twenty characters here.", STANDARD, DRAFT, regBId, [], boxBoundaries(-104.75, 39.72, -104.65, 39.78))
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", createRequest)), Project).body())

        when: "the Org Manager attempts to unassign the managingRegion via HTTP PUT"
        def updateRequest = updateProjectRequest(orgId, "Project with Region B", "Description with at least twenty characters here.", STANDARD, null)
        client.exchange(asOrgManager(HttpRequest.PUT("/projects/${saved.id()}", updateRequest)), Project)

        then: "a 403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "UPDATE | should allow authorized Org Manager to unassign managingRegion"() {
        given: "a region and an organization bounded to it with an Org Manager"
        Coordinate[] regionCoords = [
                new Coordinate(-105.1, 39.7),
                new Coordinate(-104.9, 39.7),
                new Coordinate(-104.9, 39.8),
                new Coordinate(-105.1, 39.8),
                new Coordinate(-105.1, 39.7)
        ]
        def region = dataBuilder.region()
                .withName("Region For Unassign")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(regionCoords))
                .persist()
        def regId = region.id()

        def org = dataBuilder.organization().withName("Org For Unassign").asPublic().verified().persist()
        def orgId = org.id()
        dataBuilder.linkOrganizationToRegion(org, region)
        dataBuilder.organizationUser().asOrgManager(TestPersonas.LAURA_LOCAL_MANAGER, org).persist()

        def createRequest = createProjectRequest(orgId, "Project with Region", "Description with at least twenty characters here.", STANDARD, DRAFT, regId, [], boxBoundaries(-105.05, 39.72, -104.95, 39.78))
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", createRequest)), Project).body())

        when: "the Org Manager updates the project setting managingRegion to null via HTTP PUT"
        def updateRequest = updateProjectRequest(orgId, "Project with Region", "Description with at least twenty characters here.", STANDARD, null)
        def response = client.exchange(asOrgManager(HttpRequest.PUT("/projects/${saved.id()}", updateRequest)), Project)
        Project updated = response.body()

        then: "managingRegion is successfully unassigned"
        def dbRow = projectRepository.findById(saved.id()).orElse(null)
        verifyAll {
            response.status == HttpStatus.OK
            updated.managingRegion() == null
            dbRow != null
            dbRow.managingRegion() == null
        }
    }

    def "UPDATE | should demote ACTIVE project to PENDING when reassigned to organization outside geographic bounds"() {
        given: "two regions: Denver and Boulder"
        Coordinate[] denverCoords = [
                new Coordinate(-105.1099, 39.7891),
                new Coordinate(-104.7432, 39.7912),
                new Coordinate(-104.7528, 39.6158),
                new Coordinate(-105.0536, 39.6137),
                new Coordinate(-105.1099, 39.7891)
        ]
        def denverReg = dataBuilder.region()
                .withName("Denver City Reassign")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(denverCoords))
                .persist()

        Coordinate[] boulderCoords = [
                new Coordinate(-105.35, 39.95),
                new Coordinate(-105.15, 39.95),
                new Coordinate(-105.15, 40.10),
                new Coordinate(-105.35, 40.10),
                new Coordinate(-105.35, 39.95)
        ]
        def boulderReg = dataBuilder.region()
                .withName("Boulder City Reassign")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(boulderCoords))
                .persist()

        def orgA = dataBuilder.organization().withName("Denver Reassign Org A").asPublic().verified().persist()
        def orgAId = orgA.id()
        dataBuilder.linkOrganizationToRegion(orgA, denverReg)

        def orgB = dataBuilder.organization().withName("Boulder Reassign Org B").asPublic().verified().persist()
        def orgBId = orgB.id()
        dataBuilder.linkOrganizationToRegion(orgB, boulderReg)

        and: "an ACTIVE project under Denver Org with a location in Denver"
        def denverLoc = new ProjectLocationRequest("Denver Reassign Loc", "16th St", "Denver", "CO", "80202", "US", -104.9, 39.7)
        def createRequest = createProjectRequest(orgAId, "Active Denver Reassign Project", "Description with at least twenty characters here.", STANDARD, ACTIVE, null, [denverLoc])
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", createRequest)), Project).body())
        dataBuilder.updateProjectStatus(saved.id(), ACTIVE)

        when: "a Global Admin reassigns the active Denver project to Boulder Org via HTTP PUT"
        def updateRequest = updateProjectRequest(orgBId, "Active Denver Reassign Project", "Description with at least twenty characters here.", STANDARD, null, [denverLoc])
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${saved.id()}", updateRequest)), Project)
        Project updated = response.body()

        then: "the status is automatically demoted to PENDING for regional review"
        def row = projectRepository.findById(saved.id()).orElse(null)
        verifyAll {
            response.status == HttpStatus.OK
            updated.status() == PENDING
            row != null
            row.status() == PENDING
            row.organization().id() == orgBId
        }
    }

    def "UPDATE | should preserve ACTIVE status when reassigned to organization containing geographic bounds"() {
        given: "a shared regional boundary enclosing Denver"
        Coordinate[] denverCoords = [
                new Coordinate(-105.1099, 39.7891),
                new Coordinate(-104.7432, 39.7912),
                new Coordinate(-104.7528, 39.6158),
                new Coordinate(-105.0536, 39.6137),
                new Coordinate(-105.1099, 39.7891)
        ]
        def region = dataBuilder.region()
                .withName("Shared Denver Region")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(denverCoords))
                .persist()

        def org1 = dataBuilder.organization().withName("Org Alpha Shared").asPublic().verified().persist()
        def org1Id = org1.id()
        dataBuilder.linkOrganizationToRegion(org1, region)

        def org2 = dataBuilder.organization().withName("Org Beta Shared").asPublic().verified().persist()
        def org2Id = org2.id()
        dataBuilder.linkOrganizationToRegion(org2, region)

        and: "an ACTIVE project in Org Alpha"
        def denverLoc = new ProjectLocationRequest("Denver Shared Loc", "16th St", "Denver", "CO", "80202", "US", -104.9, 39.7)
        def denverBounds = boxBoundaries(-105.0, 39.65, -104.8, 39.75)
        def createRequest = createProjectRequest(org1Id, "Active Alpha Shared Proj", "Description with at least twenty characters here.", STANDARD, ACTIVE, null, [denverLoc], denverBounds)
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", createRequest)), Project).body())
        dataBuilder.updateProjectStatus(saved.id(), ACTIVE)

        when: "reassigning to Org Beta which also encloses the location via HTTP PUT"
        def updateRequest = updateProjectRequest(org2Id, "Active Alpha Shared Proj", "Description with at least twenty characters here.", STANDARD, null, [denverLoc], denverBounds)
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${saved.id()}", updateRequest)), Project)
        Project updated = response.body()

        then: "status is preserved as ACTIVE"
        def row = projectRepository.findById(saved.id()).orElse(null)
        verifyAll {
            response.status == HttpStatus.OK
            updated.status() == ACTIVE
            row != null
            row.status() == ACTIVE
            row.organization().id() == org2Id
        }
    }

    def "UPDATE | should reject project update by unaffiliated standard user with 403 Forbidden"() {
        given: "an existing project and an unaffiliated standard user"
        def org = getRandomOrganization()
        def createRequest = createProjectRequest(org.id(), "Protected Project", "Description with at least twenty characters here.")
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", createRequest)), Project).body())

        when: "unaffiliated user attempts to update the project via HTTP PUT"
        def updateRequest = updateProjectRequest(org.id(), "Tampered Title", "Description with at least twenty characters here.")
        client.exchange(asVolunteer(HttpRequest.PUT("/projects/${saved.id()}", updateRequest)), Project)

        then: "a 403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "DELETE | should reject project deletion by unaffiliated user with 403 Forbidden"() {
        given: "an existing project and an unaffiliated standard user"
        def org = getRandomOrganization()
        def createRequest = createProjectRequest(org.id(), "Protected Delete Proj", "Description with at least twenty characters here.")
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", createRequest)), Project).body())

        when: "unaffiliated user attempts to delete the project via HTTP DELETE"
        client.exchange(asVolunteer(HttpRequest.DELETE("/projects/${saved.id()}")))

        then: "a 403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "DELETE | should allow Org Manager to delete project belonging to their organization"() {
        given: "an organization with an Org Manager and a project"
        def org = dataBuilder.organization().withName("Delete Test Org").asPublic().verified().persist()
        def orgId = org.id()
        dataBuilder.organizationUser().asOrgManager(TestPersonas.LAURA_LOCAL_MANAGER, org).persist()

        def createRequest = createProjectRequest(orgId, "Project to Delete", "Description with at least twenty characters here.")
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", createRequest)), Project).body())

        when: "the Org Manager deletes the project via HTTP DELETE"
        def response = client.exchange(asOrgManager(HttpRequest.DELETE("/projects/${saved.id()}")))

        then: "the project is soft-deleted in the database and excluded from active lookups"
        def deleted = projectRepository.findById(saved.id()).orElse(null)
        verifyAll {
            response.status == HttpStatus.OK || response.status == HttpStatus.NO_CONTENT
            deleted != null
            deleted.deletedAt() != null
            projectRepository.findByIdAndDeletedAtIsNull(saved.id()).isEmpty()
        }
    }

    @Unroll
    def "UPDATE & DELETE | returns #expectedStatus when #actorRole sends #method for #targetCase project"() {
        given: "a soft-deleted project and a random missing project ID"
        def org = dataBuilder.organization().withName("Oracle Guard Org").asPublic().verified().persist()
        dataBuilder.organizationUser().asOrgManager(TestPersonas.LAURA_LOCAL_MANAGER, org).persist()
        def deletedProject = dataBuilder.project()
                .forOrg(org)
                .withTitle("Soft Deleted Oracle Project")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(DRAFT)
                .deleted()
                .persist()
        def targetId = targetCase == "missing" ? UUID.randomUUID() : deletedProject.id()
        def updateRequest = updateProjectRequest(org.id(), "Tampered Title", "Description with at least twenty characters here.")
        def rawReq = method == "PUT"
                ? HttpRequest.PUT("/projects/${targetId}", updateRequest)
                : HttpRequest.DELETE("/projects/${targetId}")
        def signedReq = actorRole == "unaffiliated user"
                ? asVolunteer(rawReq)
                : asOrgManager(rawReq, TestPersonas.LAURA_LOCAL_MANAGER)

        when: "sending the #method request"
        if (method == "PUT") {
            client.exchange(signedReq, Project)
        } else {
            client.exchange(signedReq)
        }

        then: "the expected status is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == expectedStatus

        where:
        actorRole           | method   | targetCase     | expectedStatus
        "unaffiliated user" | "PUT"    | "missing"      | HttpStatus.FORBIDDEN
        "unaffiliated user" | "PUT"    | "soft-deleted" | HttpStatus.FORBIDDEN
        "unaffiliated user" | "DELETE" | "missing"      | HttpStatus.FORBIDDEN
        "unaffiliated user" | "DELETE" | "soft-deleted" | HttpStatus.FORBIDDEN
        "owning manager"    | "PUT"    | "soft-deleted" | HttpStatus.NOT_FOUND
        "owning manager"    | "DELETE" | "soft-deleted" | HttpStatus.NOT_FOUND
    }

    private def persistReassignBoxRegion(String name, double minLon, double minLat, double maxLon, double maxLat) {
        Coordinate[] coords = [
                new Coordinate(minLon, minLat),
                new Coordinate(maxLon, minLat),
                new Coordinate(maxLon, maxLat),
                new Coordinate(minLon, maxLat),
                new Coordinate(minLon, minLat)
        ]
        return dataBuilder.region()
                .withName(name)
                .withGeometry(dataBuilder.geometryFactory.createPolygon(coords))
                .persist()
    }

    private Organization persistTargetOrg(String caseName, def inRegion, def outRegion) {
        String suffix = UUID.randomUUID().toString().take(5)
        def builder = dataBuilder.organization().withName("Target ${caseName} ${suffix}")
        switch (caseName) {
            case "VERIFIED_PUBLIC_IN_REGION" -> builder.asPublic().verified()
            case "VERIFIED_PRIVATE_IN_REGION" -> builder.asPrivate().verified()
            case "VERIFIED_OUT_OF_REGION" -> builder.asPublic().verified()
            case "UNVERIFIED_IN_REGION" -> builder.asPublic().unverified()
            case "PENDING_REVIEW_IN_REGION" -> builder.asPublic().withVerificationStatus(VerificationStatus.PENDING_REVIEW)
            case "EXPIRED_IN_REGION" -> builder.asPublic().verified().withVerificationExpiresAt(OffsetDateTime.now(ZoneOffset.UTC).minusHours(1))
            case "SUSPENDED_IN_REGION" -> builder.asPublic().withVerificationStatus(VerificationStatus.SUSPENDED)
            case "REVOKED_IN_REGION" -> builder.asPublic().withVerificationStatus(VerificationStatus.REVOKED)
            case "PERSONAL_WORKSPACE_IN_REGION" -> builder.asPersonalWorkspace().verified()
        }
        Organization org = builder.persist()
        if (caseName == "VERIFIED_OUT_OF_REGION") {
            dataBuilder.linkOrganizationToRegion(org, outRegion)
        } else {
            dataBuilder.linkOrganizationToRegion(org, inRegion)
        }
        return org
    }

    @Unroll
    def "REASSIGN MATRIX | #actorRole reassigning #projectKind to #targetOrgCase returns #expectedHttp"() {
        given: "two regions (in-region and out-of-region), source org, target org, actors, and project"
        def inRegion = persistReassignBoxRegion("Reassign In ${UUID.randomUUID().toString().take(5)}", -105.1, 39.6, -104.7, 39.8)
        def outRegion = persistReassignBoxRegion("Reassign Out ${UUID.randomUUID().toString().take(5)}", -105.5, 40.0, -105.15, 40.2)

        def sourceOrg = dataBuilder.organization()
                .withName("Reassign Source ${UUID.randomUUID().toString().take(5)}")
                .asPublic()
                .verified()
                .persist()
        dataBuilder.linkOrganizationToRegion(sourceOrg, projectKind == "PHYSICAL_OUT_OF_REGION" ? outRegion : inRegion)

        User actor = switch (actorRole) {
            case "GLOBAL_ADMIN" -> dataBuilder.user().asAdmin().persist()
            case "REGION_DIRECTOR" -> {
                def u = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
                dataBuilder.regionUser().asRegionDirector(u, inRegion).persist()
                yield u
            }
            case "REGION_AGENT" -> {
                def u = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
                dataBuilder.regionUser().asRegionAgent(u, inRegion).persist()
                yield u
            }
            case "ORG_MANAGER" -> {
                def u = dataBuilder.user().asStandardUser().persist()
                dataBuilder.organizationUser().asOrgManager(u, sourceOrg).persist()
                yield u
            }
            default -> dataBuilder.user().asStandardUser().persist()
        }

        UUID targetOrgId = targetOrgCase == "NON_EXISTENT"
                ? UUID.randomUUID()
                : persistTargetOrg(targetOrgCase, inRegion, outRegion).id()

        def loc = projectKind == "PHYSICAL_OUT_OF_REGION"
                ? dataBuilder.location().withName("Out Loc").withAddress("1 Main", "Boulder", "CO", "80302", "US").atPoint(-105.27d, 40.05d).persist()
                : dataBuilder.location().withName("In Loc").withAddress("1 Main", "Denver", "CO", "80202", "US").atPoint(-104.9d, 39.7d).persist()
        def bndCoords = projectKind == "PHYSICAL_OUT_OF_REGION"
                ? [new Coordinate(-105.4, 40.02), new Coordinate(-105.2, 40.02), new Coordinate(-105.2, 40.15), new Coordinate(-105.4, 40.02)]
                : [new Coordinate(-105.0, 39.65), new Coordinate(-104.8, 39.65), new Coordinate(-104.8, 39.75), new Coordinate(-105.0, 39.65)]
        def bnd = dataBuilder.boundary()
                .withName("Reassign Bnd")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(bndCoords as Coordinate[]))
                .persist()

        def projBuilder = dataBuilder.project()
                .forOrg(sourceOrg)
                .withTitle("Reassign Matrix Project")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(ACTIVE)
                .withBoundary(bnd)
        if (projectKind != "VIRTUAL_IN_REGION") {
            projBuilder.atLocation(loc)
        }
        Project saved = projBuilder.persist()

        List<ProjectLocationRequest> reqLocs = projectKind == "VIRTUAL_IN_REGION"
                ? []
                : [new ProjectLocationRequest(loc.name(), loc.addressLine(), loc.city(), loc.stateProvince(), loc.postalCode(), loc.countryCode(), loc.geom().x, loc.geom().y)]
        List<ProjectBoundaryRequest> reqBnds = projectKind == "PHYSICAL_OUT_OF_REGION"
                ? boxBoundaries(-105.4, 40.02, -105.2, 40.15)
                : boxBoundaries(-105.0, 39.65, -104.8, 39.75)

        def rawReq = HttpRequest.PUT(
                "/projects/${saved.id()}",
                updateProjectRequest(targetOrgId, "Reassigned Title", "Description with at least twenty characters here.", STANDARD, null, reqLocs, reqBnds)
        )
        def signedReq = switch (actorRole) {
            case "GLOBAL_ADMIN" -> asGlobalAdmin(rawReq, actor.id().toString())
            case "REGION_DIRECTOR" -> asRegionDirector(rawReq, actor.id().toString())
            case "REGION_AGENT" -> asRegionAgent(rawReq, actor.id().toString())
            default -> asStandardUser(rawReq, actor.id().toString())
        }

        when: "reassignment is attempted via HTTP PUT"
        HttpStatus actualStatus = HttpStatus.OK
        Project updated = null
        try {
            def resp = client.exchange(signedReq, Project)
            actualStatus = resp.status
            updated = resp.body()
            updated.locations()?.each { trackLocation(it.id()) }
            updated.boundaries()?.each { trackBoundary(it.id()) }
        } catch (HttpClientResponseException ex) {
            actualStatus = ex.status
        }

        then: "HTTP status and persisted organization/status match expectations"
        Project dbProject = projectRepository.findById(saved.id()).orElseThrow()
        if (expectedHttp == HttpStatus.OK) {
            verifyAll {
                actualStatus == HttpStatus.OK
                updated.organization().id() == targetOrgId
                dbProject.organization().id() == targetOrgId
                updated.status() == expectedProjectStatus
                dbProject.status() == expectedProjectStatus
            }
        } else {
            verifyAll {
                actualStatus == expectedHttp
                dbProject.organization().id() == sourceOrg.id()
                dbProject.status() == ACTIVE
            }
        }

        where:
        [actorRole, projectKind, targetOrgCase] << [
                ["GLOBAL_ADMIN", "REGION_DIRECTOR", "REGION_AGENT", "ORG_MANAGER", "STANDARD_USER"],
                ["PHYSICAL_IN_REGION", "VIRTUAL_IN_REGION", "PHYSICAL_OUT_OF_REGION"],
                [
                        "VERIFIED_PUBLIC_IN_REGION",
                        "VERIFIED_PRIVATE_IN_REGION",
                        "VERIFIED_OUT_OF_REGION",
                        "UNVERIFIED_IN_REGION",
                        "PENDING_REVIEW_IN_REGION",
                        "EXPIRED_IN_REGION",
                        "SUSPENDED_IN_REGION",
                        "REVOKED_IN_REGION",
                        "PERSONAL_WORKSPACE_IN_REGION",
                        "NON_EXISTENT"
                ]
        ].combinations()

        expectedHttp = computeExpectedReassignHttp(actorRole, projectKind, targetOrgCase)
        expectedProjectStatus = computeExpectedReassignProjectStatus(projectKind, targetOrgCase)
    }

    private static HttpStatus computeExpectedReassignHttp(String actorRole, String projectKind, String targetOrgCase) {
        if (actorRole == "GLOBAL_ADMIN") {
            if (targetOrgCase == "NON_EXISTENT") {
                return HttpStatus.NOT_FOUND
            }
            if (targetOrgCase in ["SUSPENDED_IN_REGION", "REVOKED_IN_REGION", "PERSONAL_WORKSPACE_IN_REGION"]) {
                return HttpStatus.BAD_REQUEST
            }
            return HttpStatus.OK
        }
        if (actorRole in ["ORG_MANAGER", "STANDARD_USER"] || projectKind == "PHYSICAL_OUT_OF_REGION") {
            return HttpStatus.FORBIDDEN
        }
        if (actorRole == "REGION_AGENT" && projectKind == "VIRTUAL_IN_REGION") {
            return HttpStatus.FORBIDDEN
        }
        if (targetOrgCase in ["VERIFIED_PUBLIC_IN_REGION", "VERIFIED_PRIVATE_IN_REGION"]) {
            return HttpStatus.OK
        }
        return HttpStatus.FORBIDDEN
    }

    private static ProjectStatus computeExpectedReassignProjectStatus(String projectKind, String targetOrgCase) {
        if (projectKind == "VIRTUAL_IN_REGION") {
            return PENDING
        }
        if (projectKind == "PHYSICAL_IN_REGION" && targetOrgCase in ["VERIFIED_PUBLIC_IN_REGION", "VERIFIED_PRIVATE_IN_REGION"]) {
            return ACTIVE
        }
        if (projectKind == "PHYSICAL_OUT_OF_REGION" && targetOrgCase == "VERIFIED_OUT_OF_REGION") {
            return ACTIVE
        }
        return PENDING
    }

    def "REASSIGN SECURITY | blocks combined reassign-and-move attack, stale downgraded user, and virtual org-location mismatch"() {
        given: "Denver and Tokyo regions, orgA in Denver, orgB in Denver+Tokyo, and orgLocOnly linked only via organization_locations"
        def denverReg = persistReassignBoxRegion("Combo Denver ${UUID.randomUUID().toString().take(5)}", -105.1, 39.6, -104.7, 39.8)
        def tokyoReg = persistReassignBoxRegion("Combo Tokyo ${UUID.randomUUID().toString().take(5)}", 139.6, 35.6, 139.9, 35.8)

        def orgA = dataBuilder.organization().withName("Combo Org A ${UUID.randomUUID().toString().take(5)}").asPublic().verified().persist()
        dataBuilder.linkOrganizationToRegion(orgA, denverReg)

        def orgB = dataBuilder.organization().withName("Combo Org B ${UUID.randomUUID().toString().take(5)}").asPublic().verified().persist()
        dataBuilder.linkOrganizationToRegion(orgB, denverReg)
        dataBuilder.linkOrganizationToRegion(orgB, tokyoReg)

        def orgLocOnly = dataBuilder.organization().withName("Virt LocOnly Org ${UUID.randomUUID().toString().take(5)}").asPublic().verified().persist()
        def locInDenver = dataBuilder.location().withName("Org Loc Denver").withAddress("1 Main", "Denver", "CO", "80202", "US").atPoint(-104.9d, 39.7d).persist()
        dataBuilder.linkOrganizationToLocation(orgLocOnly, locInDenver)

        User comboAgent = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        dataBuilder.regionUser().asRegionAgent(comboAgent, denverReg).persist()
        dataBuilder.organizationUser().asOrgManager(comboAgent, orgB).persist()

        User downgradedDirector = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
        dataBuilder.regionUser().asRegionDirector(downgradedDirector, denverReg).persist()
        userRepository.update(downgradedDirector.withRole(UserRole.REGION_AGENT))

        User activeDirector = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
        dataBuilder.regionUser().asRegionDirector(activeDirector, denverReg).persist()

        def physDenver = dataBuilder.project()
                .forOrg(orgA)
                .atLocation(locInDenver)
                .withTitle("Denver Physical To Hijack")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(ACTIVE)
                .persist()
        def virtDenver = dataBuilder.project()
                .forOrg(orgA)
                .withTitle("Denver Virtual Project")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(PENDING)
                .persist()

        when: "Denver agent who also manages orgB tries to reassign orgA project to orgB and move it to Tokyo"
        def tokyoLoc = [new ProjectLocationRequest("Tokyo Site", "1 Shibuya", "Tokyo", null, null, "JP", 139.7d, 35.7d)]
        def tokyoBnd = boxBoundaries(139.65, 35.65, 139.85, 35.75)
        client.exchange(
                asRegionAgent(HttpRequest.PUT(
                        "/projects/${physDenver.id()}",
                        updateProjectRequest(orgB.id(), "Hijacked To Tokyo", "Description with at least twenty characters here.", STANDARD, null, tokyoLoc, tokyoBnd)
                ), comboAgent.id().toString()),
                Project
        )

        then: "403 Forbidden is thrown and project remains unchanged in orgA"
        def comboEx = thrown(HttpClientResponseException)
        verifyAll {
            comboEx.status == HttpStatus.FORBIDDEN
            projectRepository.findById(physDenver.id()).orElseThrow().organization().id() == orgA.id()
        }

        when: "downgraded director with stale REGION_DIRECTOR row in region_users tries to reassign virtual project"
        client.exchange(
                asRegionDirector(HttpRequest.PUT(
                        "/projects/${virtDenver.id()}",
                        updateProjectRequest(orgB.id(), "Stale Director Reassign", "Description with at least twenty characters here.", STANDARD, null, [], boxBoundaries(-105.0, 39.65, -104.8, 39.75))
                ), downgradedDirector.id().toString()),
                Project
        )

        then: "403 Forbidden is thrown and virtual project remains in orgA"
        def staleEx = thrown(HttpClientResponseException)
        verifyAll {
            staleEx.status == HttpStatus.FORBIDDEN
            projectRepository.findById(virtDenver.id()).orElseThrow().organization().id() == orgA.id()
        }

        when: "active director tries to reassign virtual project to org with only organization_locations in Denver"
        client.exchange(
                asRegionDirector(HttpRequest.PUT(
                        "/projects/${virtDenver.id()}",
                        updateProjectRequest(orgLocOnly.id(), "LocOnly Virtual Reassign", "Description with at least twenty characters here.", STANDARD, null, [], boxBoundaries(-105.0, 39.65, -104.8, 39.75))
                ), activeDirector.id().toString()),
                Project
        )

        then: "403 Forbidden is thrown and virtual project remains in orgA"
        def virtEx = thrown(HttpClientResponseException)
        verifyAll {
            virtEx.status == HttpStatus.FORBIDDEN
            projectRepository.findById(virtDenver.id()).orElseThrow().organization().id() == orgA.id()
        }

        when: "active director reassigns PENDING virtual project to verified orgB linked via organization_regions"
        def okResp = client.exchange(
                asRegionDirector(HttpRequest.PUT(
                        "/projects/${virtDenver.id()}",
                        updateProjectRequest(orgB.id(), "Valid Virtual Reassign", "Description with at least twenty characters here.", STANDARD, null, [], boxBoundaries(-105.0, 39.65, -104.8, 39.75))
                ), activeDirector.id().toString()),
                Project
        )
        okResp.body().boundaries()?.each { trackBoundary(it.id()) }

        then: "reassignment succeeds, preserves PENDING status, and routes to active director in Denver"
        verifyAll(okResp.body()) {
            organization().id() == orgB.id()
            status() == PENDING
            managingRegion()?.id() == denverReg.id()
            moderationTier() == ModerationTier.TIER_1
        }
    }

    @Unroll
    def "BOUNDARY JURISDICTION | #actorRole + #boundaryScope + #actionKind -> #expectedHttp"() {
        given: "Denver region, verified org, location in Denver, and project with #boundaryScope boundary"
        def denverReg = persistReassignBoxRegion("BndJuris Denver ${UUID.randomUUID().toString().take(5)}", -105.1, 39.6, -104.7, 39.8)
        def org = dataBuilder.organization()
                .withName("BndJuris Org ${UUID.randomUUID().toString().take(5)}")
                .asPublic()
                .verified()
                .persist()
        dataBuilder.linkOrganizationToRegion(org, denverReg)
        def loc = dataBuilder.location()
                .withName("Denver Site")
                .withAddress("1 Main", "Denver", "CO", "80202", "US")
                .atPoint(-104.9d, 39.7d)
                .persist()

        Coordinate[] bndCoords = switch (boundaryScope) {
            case "IN_REGION" -> [new Coordinate(-105.0, 39.65), new Coordinate(-104.8, 39.65), new Coordinate(-104.8, 39.75), new Coordinate(-105.0, 39.65)]
            case "PARTIAL_OVERHANG" -> [new Coordinate(-105.2, 39.65), new Coordinate(-104.8, 39.65), new Coordinate(-104.8, 39.75), new Coordinate(-105.2, 39.65)]
            default -> [new Coordinate(-105.5, 40.0), new Coordinate(-105.2, 40.0), new Coordinate(-105.2, 40.1), new Coordinate(-105.5, 40.0)]
        }
        def bnd = dataBuilder.boundary()
                .withName("Juris Boundary")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(bndCoords))
                .persist()
        def saved = dataBuilder.project()
                .forOrg(org)
                .atLocation(loc)
                .withBoundary(bnd)
                .withTitle("Juris Boundary Project")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(PENDING)
                .persist()

        User actor = switch (actorRole) {
            case "GLOBAL_ADMIN" -> dataBuilder.user().asAdmin().persist()
            case "REGION_DIRECTOR" -> {
                def u = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
                dataBuilder.regionUser().asRegionDirector(u, denverReg).persist()
                yield u
            }
            default -> {
                def u = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
                dataBuilder.regionUser().asRegionAgent(u, denverReg).persist()
                yield u
            }
        }

        def locReq = [new ProjectLocationRequest("Denver Site", "1 Main", "Denver", "CO", "80202", "US", -104.9d, 39.7d)]
        def bndReq = switch (boundaryScope) {
            case "IN_REGION" -> boxBoundaries(-105.0, 39.65, -104.8, 39.75)
            case "PARTIAL_OVERHANG" -> boxBoundaries(-105.2, 39.65, -104.8, 39.75)
            default -> boxBoundaries(-105.5, 40.0, -105.2, 40.1)
        }

        def rawReq = switch (actionKind) {
            case "UPDATE" -> HttpRequest.PUT(
                    "/projects/${saved.id()}",
                    updateProjectRequest(org.id(), "Edited Juris Title", "Description with at least twenty characters here.", STANDARD, null, locReq, bndReq)
            )
            case "APPROVE" -> HttpRequest.PUT("/projects/${saved.id()}/status", "")
            case "REJECT" -> HttpRequest.POST("/projects/${saved.id()}/reject", new RejectProjectRequest("Boundary outside jurisdiction"))
            default -> HttpRequest.DELETE("/projects/${saved.id()}")
        }
        def signedReq = switch (actorRole) {
            case "GLOBAL_ADMIN" -> asGlobalAdmin(rawReq, actor.id().toString())
            case "REGION_DIRECTOR" -> asRegionDirector(rawReq, actor.id().toString())
            default -> asRegionAgent(rawReq, actor.id().toString())
        }

        when: "executing #actionKind as #actorRole"
        HttpStatus actualStatus = HttpStatus.OK
        try {
            if (actionKind == "DELETE") {
                actualStatus = client.exchange(signedReq).status
            } else {
                def resp = client.exchange(signedReq, Project)
                actualStatus = resp.status
                resp.body()?.boundaries()?.each { trackBoundary(it.id()) }
            }
        } catch (HttpClientResponseException ex) {
            actualStatus = ex.status
        }

        then: "HTTP status and persisted project state match expectations"
        Project reloaded = projectRepository.findById(saved.id()).orElseThrow()
        if (expectedHttp == HttpStatus.FORBIDDEN) {
            verifyAll {
                actualStatus == HttpStatus.FORBIDDEN
                reloaded.deletedAt() == null
                reloaded.status() == PENDING
                reloaded.title() == "Juris Boundary Project"
            }
        } else {
            ProjectStatus expectedStatus = switch (actionKind) {
                case "APPROVE" -> ACTIVE
                case "REJECT" -> ProjectStatus.REJECTED
                default -> PENDING
            }
            String expectedTitle = actionKind == "UPDATE" ? "Edited Juris Title" : "Juris Boundary Project"
            boolean expectDeleted = actionKind == "DELETE"
            verifyAll {
                actualStatus == HttpStatus.OK
                (reloaded.deletedAt() != null) == expectDeleted
                reloaded.status() == expectedStatus
                reloaded.title() == expectedTitle
            }
        }

        where:
        [actorRole, boundaryScope, actionKind] << [
                ["REGION_AGENT", "REGION_DIRECTOR", "GLOBAL_ADMIN"],
                ["IN_REGION", "PARTIAL_OVERHANG", "OUT_OF_REGION"],
                ["UPDATE", "APPROVE", "REJECT", "DELETE"]
        ].combinations()

        expectedHttp = (actorRole == "GLOBAL_ADMIN" || boundaryScope == "IN_REGION")
                ? HttpStatus.OK
                : HttpStatus.FORBIDDEN
    }

    @Unroll
    def "MANAGING REGION | #method rejects #boundaryCase boundary outside explicit managingRegion with 400 Bad Request"() {
        given: "a Denver region, verified org, and existing project for PUT"
        def denverReg = persistReassignBoxRegion("Explicit Bnd Denver ${UUID.randomUUID().toString().take(5)}", -105.1, 39.6, -104.7, 39.8)
        def org = dataBuilder.organization()
                .withName("Explicit Bnd Org ${UUID.randomUUID().toString().take(5)}")
                .asPublic()
                .verified()
                .persist()
        dataBuilder.linkOrganizationToRegion(org, denverReg)
        def inBnd = boxBoundaries(-105.0, 39.65, -104.8, 39.75)
        Project existing = method == "PUT"
                ? track(client.exchange(
                        asGlobalAdmin(HttpRequest.POST("/projects", createProjectRequest(org.id(), "Valid Base", "Description with at least twenty characters here.", STANDARD, DRAFT, denverReg.id(), [], inBnd))),
                        Project
                ).body())
                : null

        def badBnd = boundaryCase == "partial overhang"
                ? boxBoundaries(-105.2, 39.65, -104.8, 39.75)
                : boxBoundaries(-105.5, 40.0, -105.2, 40.1)

        when: "submitting #method with #boundaryCase boundary and explicit managingRegionId"
        if (method == "POST") {
            client.exchange(
                    asGlobalAdmin(HttpRequest.POST("/projects", createProjectRequest(org.id(), "Bad Managing Region Bnd", "Description with at least twenty characters here.", STANDARD, DRAFT, denverReg.id(), [], badBnd))),
                    Project
            )
        } else {
            client.exchange(
                    asGlobalAdmin(HttpRequest.PUT("/projects/${existing.id()}", updateProjectRequest(org.id(), "Bad Managing Region Bnd", "Description with at least twenty characters here.", STANDARD, denverReg.id(), [], badBnd))),
                    Project
            )
        }

        then: "400 Bad Request is thrown"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.BAD_REQUEST

        where:
        [method, boundaryCase] << [
                ["POST", "PUT"],
                ["partial overhang", "completely outside"]
        ].combinations()
    }
}
