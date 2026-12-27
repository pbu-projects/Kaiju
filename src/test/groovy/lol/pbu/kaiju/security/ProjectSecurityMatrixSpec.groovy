package lol.pbu.kaiju.security

import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.boundary.Boundary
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

import java.time.OffsetDateTime
import java.time.ZoneOffset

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

    static final String BOUNDARY_INSIDE = "POLYGON((-105.00 39.75, -104.95 39.75, -104.95 39.70, -105.00 39.70, -105.00 39.75))"
    static final String BOUNDARY_PARTIAL = "POLYGON((-105.20 39.75, -104.95 39.75, -104.95 39.70, -105.20 39.70, -105.20 39.75))"
    static final String BOUNDARY_OUTSIDE = "POLYGON((-105.35 40.05, -105.25 40.05, -105.25 40.00, -105.35 40.00, -105.35 40.05))"

    // Ground truth rules for verification
    static ProjectStatus getGroundTruthExpectedState(
            String orgStatus,
            String userRole,
            String location,
            String boundaryScope
    ) {
        if (userRole == "STANDARD_USER") {
            return null
        }
        boolean spatiallyInside = location == "INSIDE" && boundaryScope == "INSIDE"
        if (userRole == "ORG_MANAGER") {
            return (orgStatus == "VERIFIED" && spatiallyInside) ? ACTIVE : PENDING
        }
        if (userRole == "REGION_AGENT" || userRole == "REGION_DIRECTOR") {
            return spatiallyInside ? ACTIVE : null
        }
        return PENDING
    }

    @Unroll
    def "should enforce matrix: Org[#orgStatus] + Role[#userRole] + Location[#locationScope] + Boundary[#boundaryScope] -> Expect: #expectedApprovalState"() {
        given: "a real civic boundary (Denver) in the administrative_regions table"
        Geometry denverGeom = new WKTReader().read(DENVER_WKT)
        def region = dataBuilder.region()
                .withName("City of Denver")
                .withGeometry(denverGeom)
                .persist()

        and: "the test user, organization, and roles are seeded"
        UserRole mappedUserRole = switch (userRole) {
            case "REGION_AGENT" -> UserRole.REGION_AGENT
            case "REGION_DIRECTOR" -> UserRole.REGION_DIRECTOR
            default -> UserRole.STANDARD_USER
        }
        def user = dataBuilder.user().withRole(mappedUserRole).persist()
        def userId = user.id()

        VerificationStatus mappedOrgStatus = orgStatus == "UNVERIFIED"
                ? VerificationStatus.UNVERIFIED
                : VerificationStatus.VERIFIED
        def orgBuilder = dataBuilder.organization()
                .withName("Test Org")
                .withVerificationStatus(mappedOrgStatus)
        if (orgStatus == "EXPIRED") {
            orgBuilder.withVerificationExpiresAt(OffsetDateTime.now(ZoneOffset.UTC).minusHours(1))
        }
        def org = orgBuilder.persist()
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
        if (userRole == "REGION_DIRECTOR") {
            dataBuilder.regionUser().asRegionDirector(user, region).persist()
        }

        and: "the target geographic point and boundary"
        String targetPointWkt = locationScope == "INSIDE" ? POINT_INSIDE : POINT_OUTSIDE
        Geometry geom = new WKTReader().read(targetPointWkt)
        Location dummyLocation = dataBuilder.location()
                .withId(UUID.randomUUID())
                .withGeometry((Point) geom)
                .build()
        String boundaryWkt = switch (boundaryScope) {
            case "INSIDE" -> BOUNDARY_INSIDE
            case "PARTIAL_OVERHANG" -> BOUNDARY_PARTIAL
            default -> BOUNDARY_OUTSIDE
        }
        Boundary dummyBoundary = dataBuilder.boundary()
                .withId(UUID.randomUUID())
                .withName("Matrix Boundary")
                .withGeometry(new WKTReader().read(boundaryWkt))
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
                .withBoundary(dummyBoundary)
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
        if (expectedApprovalState == null) {
            verifyAll {
                actualResult == null
                thrownException?.status == HttpStatus.FORBIDDEN
            }
        } else {
            verifyAll {
                thrownException == null
                actualResult == expectedApprovalState
            }
        }

        where:
        [orgStatus, userRole, locationScope, boundaryScope] << [
                ["VERIFIED", "UNVERIFIED", "EXPIRED"],
                ["ORG_MANAGER", "ORG_MEMBER", "STANDARD_USER", "REGION_AGENT", "REGION_DIRECTOR"],
                ["INSIDE", "OUTSIDE"],
                ["INSIDE", "PARTIAL_OVERHANG", "OUTSIDE"]
        ].combinations()

        expectedApprovalState = ProjectSecurityMatrixSpec.getGroundTruthExpectedState(
                orgStatus, userRole, locationScope, boundaryScope
        )
    }
}
