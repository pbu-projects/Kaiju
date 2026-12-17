package lol.pbu.kaiju.security

import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.organization.VerificationStatus
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.project.ProjectType
import lol.pbu.kaiju.user.UserRole
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.Point
import org.locationtech.jts.io.WKTReader
import spock.lang.Unroll

import static lol.pbu.kaiju.project.ProjectStatus.ACTIVE
import static lol.pbu.kaiju.project.ProjectStatus.PENDING

@MicronautTest(transactional = false)
class ProjectSecurityMatrixSpec extends BaseControllerSpec {

    @Inject
    AuthorizationService authorizationService

    // Simplified polygon roughly tracing the civic boundary of Denver, Colorado
    static final String DENVER_WKT = "POLYGON((-105.1099 39.7891, -104.7432 39.7912, -104.7528 39.6158, -105.0536 39.6137, -105.1099 39.7891))"
    
    // Coordinates known to be physically inside and outside the Denver polygon
    static final String POINT_INSIDE = "POINT(-104.9903 39.7392)"   // Downtown Denver
    static final String POINT_OUTSIDE = "POINT(-105.2705 40.0150)"  // Boulder, CO

    // Ground truth rules for verification
    static ProjectStatus getGroundTruthExpectedState(String orgStatus, String userRole, String location) {
        if (orgStatus == "VERIFIED" && userRole == "ORG_MANAGER" && location == "INSIDE_BOUNDARY") {
            return ACTIVE
        }
        if (userRole == "REGION_AGENT") {
            return location == "INSIDE_BOUNDARY" ? ACTIVE : null // null means FORBIDDEN
        }
        if (userRole == "STANDARD_USER") {
            return null // Non-member standard user is FORBIDDEN
        }
        return PENDING
    }

    @Unroll
    def "should enforce matrix: Org[#orgStatus] + Role[#userRole] + Location[#location] -> Expect: #expectedApprovalState"() {
        given: "a real civic boundary (Denver) in the administrative_regions table"
        Geometry denverGeom = new WKTReader().read(DENVER_WKT)
        def region = dataBuilder.region()
                .withName("City of Denver")
                .withGeometry(denverGeom)
                .persist()

        and: "the test user, organization, and roles are seeded"
        UserRole mappedUserRole = userRole == "REGION_AGENT" ? UserRole.REGION_AGENT : UserRole.STANDARD_USER
        def user = dataBuilder.user().withRole(mappedUserRole).persist()
        def userId = user.id()

        VerificationStatus mappedOrgStatus = orgStatus == "VERIFIED" ? VerificationStatus.VERIFIED : VerificationStatus.UNVERIFIED
        def org = dataBuilder.organization()
                .withName("Test Org")
                .withVerificationStatus(mappedOrgStatus)
                .persist()
        def orgId = org.id()

        // Link the org to the region so we can test the civic boundary logic
        dataBuilder.linkOrganizationToRegion(org, region)

        if (userRole == "ORG_MANAGER") {
            dataBuilder.organizationUser().asOrgManager(user, org).persist()
        }
        if (userRole == "ORG_MEMBER") {
            dataBuilder.organizationUser().asOrgMember(user, org).persist()
        }
        if (userRole == "REGION_AGENT") {
            dataBuilder.regionUser().asRegionAgent(user, region).persist()
        }

        and: "the target geographic point"
        String targetPointWkt = location == "INSIDE_BOUNDARY" ? POINT_INSIDE : POINT_OUTSIDE
        Geometry geom = new WKTReader().read(targetPointWkt)
        Location dummyLocation = dataBuilder.location()
                .withId(UUID.randomUUID())
                .withGeometry((Point) geom)
                .build()
        Organization dummyOrg = dataBuilder.organization()
                .withId(orgId)
                .withName("Test Org")
                .withVerificationStatus(mappedOrgStatus)
                .build()
        Project dummyProject = dataBuilder.project()
                .withId(UUID.randomUUID())
                .forOrg(dummyOrg)
                .withType(ProjectType.STANDARD)
                .withStatus(PENDING)
                .atLocation(dummyLocation)
                .build()

        when: "the system evaluates the project creation request"
        def actualResult
        HttpStatusException thrownException = null
        try {
            actualResult = authorizationService.evaluateProjectCreationByUser(userId, dummyProject)
        } catch (HttpStatusException e) {
            actualResult = null
            thrownException = e
        }

        then: "the project is placed into the correct state via PostGIS logic"
        verifyAll {
            actualResult == expectedApprovalState
            if (expectedApprovalState == null) {
                thrownException?.status == HttpStatus.FORBIDDEN
            }
        }

        where:
        [orgStatus, userRole, location] << [
                ["VERIFIED", "UNVERIFIED"],
                ["ORG_MANAGER", "ORG_MEMBER", "STANDARD_USER", "REGION_AGENT"],
                ["INSIDE_BOUNDARY", "OUTSIDE_BOUNDARY"]
        ].combinations()
        
        expectedApprovalState = ProjectSecurityMatrixSpec.getGroundTruthExpectedState(orgStatus, userRole, location)
    }
}
