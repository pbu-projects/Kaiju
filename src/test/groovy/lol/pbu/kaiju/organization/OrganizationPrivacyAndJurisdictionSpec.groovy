package lol.pbu.kaiju.organization

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.location.UpdateLocationRequest
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectBoundaryRequest
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.project.ProjectType
import lol.pbu.kaiju.project.UpdateProjectRequest
import lol.pbu.kaiju.shared.Coordinates
import lol.pbu.kaiju.shift.CreateShiftRequest
import lol.pbu.kaiju.shift.Shift
import lol.pbu.kaiju.shift.ShiftRepository
import lol.pbu.kaiju.shift.UpdateShiftRequest

import java.time.OffsetDateTime
import java.util.UUID

@MicronautTest(transactional = false)
class OrganizationPrivacyAndJurisdictionSpec extends BaseControllerSpec {

    @Inject
    ShiftRepository shiftRepository

    static final String STATUS_VERIFIED = "VERIFIED"
    static final String STATUS_PENDING = "PENDING"
    static final String COUNTRY_CODE_US = "US"

    static final String DENVER_POINT = "POINT(-104.9903 39.7392)"
    static final String BOULDER_POINT = "POINT(-105.2705 40.0150)"

    static final String PROJECTS_PATH = "/projects"
    static final String SHIFTS_PATH = "/shifts"
    static final String LOCATIONS_PATH = "/locations"
    static final String STATUS_SUBPATH = "/status"

    UUID orgAId
    TestPersonas.Persona userA
    UUID locationAId
    UUID projectAId
    UUID activeProjectAId
    UUID shiftAId

    UUID orgBId
    TestPersonas.Persona userB
    UUID locationBId
    UUID projectBId
    UUID activeProjectBId
    UUID shiftBId

    UUID denverRegionId
    TestPersonas.Persona denverDirector

    def setup() {
        provisionTenantFixtures()
    }

    private void provisionTenantFixtures() {
        denverRegionId = TestPersonas.DENVER_COUNTY_REGION_ID
        denverDirector = TestPersonas.DANIEL_COUNTY_DIRECTOR

        orgAId = TestPersonas.DENVER_METRO_BRANCH_ID
        userA = TestPersonas.LAURA_LOCAL_MANAGER

        userB = TestPersonas.URSULA_UTAH_ADMIN

        // 1. Link Denver Metro Branch to Denver County Region if not already present
        dataBuilder.linkOrganizationToRegion(orgAId, denverRegionId)

        // 2. Organization Alpha (Org A) in Denver
        def locA = dataBuilder.location()
                .withName("Denver Location Alpha")
                .withAddress("1600 California St", "Denver", "CO", "80202", COUNTRY_CODE_US)
                .atPoint(-104.9903, 39.7392)
                .persist()
        locationAId = locA.id()

        dataBuilder.linkOrganizationToLocation(orgAId, locationAId)

        def projectA = dataBuilder.project()
                .forOrg(orgAId)
                .withTitle("Project Alpha Denver")
                .withDescription("Description for Project Alpha Denver with at least twenty characters.")
                .withStatus(ProjectStatus.PENDING)
                .atLocation(locA)
                .persist()
        projectAId = projectA.id()

        def activeProjectA = dataBuilder.project()
                .forOrg(orgAId)
                .withTitle("Active Project Alpha Denver")
                .withDescription("Description for Active Project Alpha Denver with at least twenty characters.")
                .withStatus(ProjectStatus.ACTIVE)
                .atLocation(locA)
                .persist()
        activeProjectAId = activeProjectA.id()

        def startTimeA = OffsetDateTime.now().plusDays(1)
        def endTimeA = startTimeA.plusHours(2)
        def shiftA = dataBuilder.shift()
                .forProject(activeProjectA)
                .asVirtual()
                .withStartTime(startTimeA)
                .withEndTime(endTimeA)
                .persist()
        shiftAId = shiftA.id()

        // 3. Organization Beta (Org B) in Boulder
        def locB = dataBuilder.location()
                .withName("Boulder Location Beta")
                .withAddress("1000 Pearl St", "Boulder", "CO", "80302", COUNTRY_CODE_US)
                .atPoint(-105.2705, 40.0150)
                .persist()
        locationBId = locB.id()

        def orgB = dataBuilder.organization()
                .withName("Organization Beta")
                .asPublic()
                .verified()
                .withLocation(locB)
                .persist()
        orgBId = orgB.id()

        def projectB = dataBuilder.project()
                .forOrg(orgBId)
                .withTitle("Project Beta Boulder")
                .withDescription("Description for Project Beta Boulder with at least twenty characters.")
                .withStatus(ProjectStatus.PENDING)
                .atLocation(locB)
                .persist()
        projectBId = projectB.id()

        def activeProjectB = dataBuilder.project()
                .forOrg(orgBId)
                .withTitle("Active Project Beta Boulder")
                .withDescription("Description for Active Project Beta Boulder with at least twenty characters.")
                .withStatus(ProjectStatus.ACTIVE)
                .atLocation(locB)
                .persist()
        activeProjectBId = activeProjectB.id()

        def startTimeB = OffsetDateTime.now().plusDays(2)
        def endTimeB = startTimeB.plusHours(2)
        def shiftB = dataBuilder.shift()
                .forProject(activeProjectB)
                .asVirtual()
                .withStartTime(startTimeB)
                .withEndTime(endTimeB)
                .persist()
        shiftBId = shiftB.id()
    }

    private UpdateProjectRequest createUpdateProjectRequest(UUID orgId, String title, String description) {
        new UpdateProjectRequest(
                orgId,
                null,
                title,
                description,
                ProjectType.STANDARD,
                [],
                defaultBoundaries()
        )
    }

    private List<ProjectBoundaryRequest> defaultBoundaries() {
        [
                new ProjectBoundaryRequest(
                        "Denver Area Boundary",
                        [
                                new Coordinates(-105.1099, 39.7891),
                                new Coordinates(-104.7432, 39.7912),
                                new Coordinates(-104.7528, 39.6158),
                                new Coordinates(-105.0536, 39.6137),
                                new Coordinates(-105.1099, 39.7891)
                        ]
                )
        ]
    }

    private UpdateLocationRequest createUpdateLocationRequest() {
        new UpdateLocationRequest(
                "Attempted Updated Location",
                "123 Infiltrator St",
                "Boulder",
                "CO",
                "80302",
                COUNTRY_CODE_US,
                -105.2705,
                40.0150
        )
    }

    private CreateShiftRequest createShiftRequest(UUID projectId) {
        def startTime = OffsetDateTime.now().plusDays(3)
        def endTime = startTime.plusHours(2)
        new CreateShiftRequest(
                projectId,
                true,
                null,
                startTime,
                endTime,
                null
        )
    }

    private UpdateShiftRequest createUpdateShiftRequest() {
        def startTime = OffsetDateTime.now().plusDays(4)
        def endTime = startTime.plusHours(3)
        new UpdateShiftRequest(
                true,
                null,
                startTime,
                endTime,
                null
        )
    }

    /********** Horizontal Isolation (IDOR) Mutation Rejections **********/

    def "HORIZONTAL ISOLATION | should reject User A attempting to update Project B with 403 FORBIDDEN"() {
        given: "an update request targeting Project B"
        def request = createUpdateProjectRequest(
                orgBId,
                "Malicious Update Project B Title",
                "Malicious update attempt on Project B description exceeding twenty characters."
        )

        when: "User A attempts to update Project B via HTTP PUT"
        client.exchange(asOrgManager(
                HttpRequest.PUT("${PROJECTS_PATH}/${projectBId}", request),
                userA
        ), Project)

        then: "a 403 FORBIDDEN exception is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "HORIZONTAL ISOLATION | should reject User A attempting to delete Project B with 403 FORBIDDEN"() {
        when: "User A attempts to delete Project B via HTTP DELETE"
        client.exchange(asOrgManager(
                HttpRequest.DELETE("${PROJECTS_PATH}/${projectBId}"),
                userA
        ))

        then: "a 403 FORBIDDEN exception is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "HORIZONTAL ISOLATION | should reject User A attempting to create a shift linked to Project B with 403 FORBIDDEN"() {
        given: "a shift creation request linked to active Project B"
        def request = createShiftRequest(activeProjectBId)

        when: "User A attempts to create a shift for Project B via HTTP POST"
        client.exchange(asOrgManager(
                HttpRequest.POST(SHIFTS_PATH, request),
                userA
        ), Shift)

        then: "a 403 FORBIDDEN exception is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "HORIZONTAL ISOLATION | should reject User A attempting to update Shift B with 403 FORBIDDEN"() {
        given: "a shift update request"
        def request = createUpdateShiftRequest()

        when: "User A attempts to update Shift B via HTTP PUT"
        client.exchange(asOrgManager(
                HttpRequest.PUT("${SHIFTS_PATH}/${shiftBId}", request),
                userA
        ), Shift)

        then: "a 403 FORBIDDEN exception is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "HORIZONTAL ISOLATION | should reject User A attempting to delete Shift B with 403 FORBIDDEN"() {
        when: "User A attempts to delete Shift B via HTTP DELETE"
        client.exchange(asOrgManager(
                HttpRequest.DELETE("${SHIFTS_PATH}/${shiftBId}"),
                userA
        ))

        then: "a 403 FORBIDDEN exception is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "HORIZONTAL ISOLATION | should reject User A attempting to update Location B with 403 FORBIDDEN"() {
        given: "a location update request"
        def request = createUpdateLocationRequest()

        when: "User A attempts to update Location B via HTTP PUT"
        client.exchange(asOrgManager(
                HttpRequest.PUT("${LOCATIONS_PATH}/${locationBId}", request),
                userA
        ))

        then: "a 403 FORBIDDEN exception is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "HORIZONTAL ISOLATION | should reject User A attempting to delete Location B with 403 FORBIDDEN"() {
        when: "User A attempts to delete Location B via HTTP DELETE"
        client.exchange(asOrgManager(
                HttpRequest.DELETE("${LOCATIONS_PATH}/${locationBId}"),
                userA
        ))

        then: "a 403 FORBIDDEN exception is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    /********** Out-of-Region Spatial Approval Rejection **********/

    def "SPATIAL BOUNDARY ISOLATION | should reject Denver Regional Director attempting to approve Boulder Project B with 403 FORBIDDEN"() {
        when: "Denver Regional Director attempts to approve Boulder Project B via HTTP PUT"
        client.exchange(asRegionDirector(
                HttpRequest.PUT("${PROJECTS_PATH}/${projectBId}${STATUS_SUBPATH}", ""),
                denverDirector
        ), Project)

        then: "a 403 FORBIDDEN exception is returned because Project B is outside Denver boundary polygon"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    /********** Contrast / Happy Path Scenarios **********/

    def "HAPPY PATH | should allow User A to successfully update Project A with 200 OK"() {
        given: "a valid update request for Project A"
        def request = createUpdateProjectRequest(
                orgAId,
                "Updated Project Alpha Title",
                "Legitimate update on Project Alpha description exceeding twenty characters."
        )

        when: "User A updates Project A via HTTP PUT"
        def response = client.exchange(asOrgManager(
                HttpRequest.PUT("${PROJECTS_PATH}/${projectAId}", request),
                userA
        ), Project)

        then: "the response is 200 OK and project title is updated"
        verifyAll(response) {
            status == HttpStatus.OK
            body().title() == "Updated Project Alpha Title"
        }
    }

    def "HAPPY PATH | should allow User A to successfully create a shift for Project A with 200 OK"() {
        given: "a valid shift creation request for active Project A"
        def request = createShiftRequest(activeProjectAId)

        when: "User A creates a shift for Project A via HTTP POST"
        def response = client.exchange(asOrgManager(
                HttpRequest.POST(SHIFTS_PATH, request),
                userA
        ), Shift)
        track(response.body())

        then: "the response is 200 OK and shift is persisted"
        verifyAll(response) {
            status == HttpStatus.OK
            body().id() != null
            body().project().id() == activeProjectAId
        }
    }

    def "HAPPY PATH | should allow User A to successfully update Shift A with 200 OK"() {
        given: "a valid shift update request for Shift A"
        def request = createUpdateShiftRequest()

        when: "User A updates Shift A via HTTP PUT"
        def response = client.exchange(asOrgManager(
                HttpRequest.PUT("${SHIFTS_PATH}/${shiftAId}", request),
                userA
        ), Shift)

        then: "the response is 200 OK"
        verifyAll(response) {
            status == HttpStatus.OK
            body().id() == shiftAId
        }
    }

    def "HAPPY PATH | should allow User A to successfully delete Shift A with 200 OK"() {
        when: "User A deletes Shift A via HTTP DELETE"
        def response = client.exchange(asOrgManager(
                HttpRequest.DELETE("${SHIFTS_PATH}/${shiftAId}"),
                userA
        ))

        then: "the response is 200 OK or 204 NO_CONTENT"
        verifyAll {
            response.status == HttpStatus.OK || response.status == HttpStatus.NO_CONTENT
            !shiftRepository.findById(shiftAId).isPresent()
            !shiftRepository.existsById(shiftAId)
        }
    }

    def "HAPPY PATH | should allow Denver Regional Director to approve Denver Project A with 200 OK"() {
        when: "Denver Regional Director approves Denver Project A via HTTP PUT"
        def response = client.exchange(asRegionDirector(
                HttpRequest.PUT("${PROJECTS_PATH}/${projectAId}${STATUS_SUBPATH}", ""),
                denverDirector
        ), Project)

        then: "the response is 200 OK and project status transitions to ACTIVE"
        verifyAll(response) {
            status == HttpStatus.OK
            body().status() == ProjectStatus.ACTIVE
        }
    }
}
