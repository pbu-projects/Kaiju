package lol.pbu.kaiju.security

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.location.LocationRepository
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.organization.OrganizationRepository
import lol.pbu.kaiju.organization.VerificationStatus
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectBoundaryRequest
import lol.pbu.kaiju.project.ProjectLocationRequest
import lol.pbu.kaiju.project.ProjectRepository
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.project.ProjectType
import lol.pbu.kaiju.project.UpdateProjectRequest
import lol.pbu.kaiju.region.RegionUserRole
import lol.pbu.kaiju.shared.Coordinates
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.PrecisionModel
import spock.lang.Shared
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset

@MicronautTest(transactional = false)
class WhitehatSecurityAuditSpec extends BaseControllerSpec {

    @Inject
    ProjectRepository projectRepository

    @Inject
    OrganizationRepository organizationRepository

    @Inject
    LocationRepository locationRepository

    @Inject
    PermissionQueryRepository permissionQueryRepository

    @Shared
    GeometryFactory geometryFactory = new GeometryFactory(new PrecisionModel(), 4326)

    def "region director cannot add themselves to another region"() {
        given: "a region director assigned only to Denver County"
        def request = HttpRequest.POST("/region-users", [
                userId  : TestPersonas.DANIEL_COUNTY_DIRECTOR.id.toString(),
                regionId: TestPersonas.EL_PASO_COUNTY_REGION_ID.toString(),
                role    : RegionUserRole.REGION_DIRECTOR.name()
        ]).accept(MediaType.APPLICATION_JSON_TYPE)
        asRegionDirector(request, TestPersonas.DANIEL_COUNTY_DIRECTOR)

        when: "they try to assign themselves as director of El Paso County"
        client.exchange(request, Map)

        then: "access should be denied"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "region director cannot redraw their own border to cover the whole world"() {
        given: "Denver County director sends a globe-sized polygon for Denver County"
        def request = HttpRequest.PUT("/administrative-regions/${TestPersonas.DENVER_COUNTY_REGION_ID}", [
                name       : "Denver County Expanded",
                parentId   : TestPersonas.COLORADO_STATE_REGION_ID.toString(),
                coordinates: [
                        [longitude: -179.0, latitude: -89.0],
                        [longitude: 179.0, latitude: -89.0],
                        [longitude: 179.0, latitude: 89.0],
                        [longitude: -179.0, latitude: 89.0]
                ]
        ]).accept(MediaType.APPLICATION_JSON_TYPE)
        asRegionDirector(request, TestPersonas.DANIEL_COUNTY_DIRECTOR)

        when: "they try to update their own region polygon"
        client.exchange(request, Map)

        then: "access should be denied"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "region director cannot edit a location outside their region"() {
        given: "a location in Boulder outside Denver County"
        def boulderPoint = geometryFactory.createPoint(new Coordinate(-105.2705, 40.0150))
        def location = locationRepository.save(new Location(
                null, "Boulder Hall", "123 Pearl St", "Boulder", "CO", "80302", "US", boulderPoint
        ))
        trackLocation(location.id())

        def request = HttpRequest.PUT("/locations/${location.id()}", [
                name         : "Tampered Location",
                addressLine  : "123 Pearl St",
                city         : "Boulder",
                stateProvince: "CO",
                postalCode   : "80302",
                countryCode  : "US",
                longitude    : -104.9903,
                latitude     : 39.7392
        ]).accept(MediaType.APPLICATION_JSON_TYPE)
        asRegionDirector(request, TestPersonas.DANIEL_COUNTY_DIRECTOR)

        when: "Denver County director tries to move that Boulder location"
        client.exchange(request, Map)

        then: "access should be denied"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    @Unroll
    def "anonymous visitor cannot read #caseLabel project by ID"(String caseLabel, ProjectStatus status, boolean isDeleted) {
        given: "a hidden project"
        def org = organizationRepository.findById(TestPersonas.NATIONAL_RELIEF_NETWORK_ID).orElseThrow()
        def now = OffsetDateTime.now(ZoneOffset.UTC)
        def project = projectRepository.save(new Project(
                null, org, null, "Hidden ${caseLabel} Project",
                "This ${caseLabel} project should never be readable by anonymous visitors.",
                ProjectType.STANDARD, status,
                now, isDeleted ? now : null, null, null, null
        ))
        trackProject(project.id())

        when: "an anonymous visitor requests the project by ID"
        client.exchange(HttpRequest.GET("/projects/${project.id()}").accept(MediaType.APPLICATION_JSON_TYPE), Map)

        then: "access should be denied or hidden"
        def e = thrown(HttpClientResponseException)
        e.status in [HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN, HttpStatus.NOT_FOUND]

        where:
        caseLabel      | status               | isDeleted
        "draft"        | ProjectStatus.DRAFT  | false
        "soft-deleted" | ProjectStatus.ACTIVE | true
    }

    @Unroll
    def "standard user cannot read #logLabel audit logs"(String logLabel, String endpoint) {
        given: "a standard volunteer account"
        def request = asStandardUser(HttpRequest.GET(endpoint).accept(MediaType.APPLICATION_JSON_TYPE))

        when: "they request audit logs"
        client.exchange(request, Map)

        then: "access should be denied"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN

        where:
        logLabel       | endpoint
        "organization" | "/organization-audit-logs"
        "project"      | "/project-audit-logs"
        "region"       | "/administrative-region-audit-logs"
    }

    def "standard user cannot create a project under an organization they do not belong to"() {
        given: "a standard volunteer who is not a member of National Relief Network"
        def request = HttpRequest.POST("/projects", [
                organizationId: TestPersonas.NATIONAL_RELIEF_NETWORK_ID.toString(),
                title         : "Unauthorized Spoofed Project",
                description   : "A volunteer trying to post a project under an unrelated organization.",
                projectType   : ProjectType.STANDARD.name(),
                status        : ProjectStatus.DRAFT.name(),
                boundaries    : [[
                        name       : "Area",
                        coordinates: [
                                [longitude: -105.0, latitude: 39.7],
                                [longitude: -104.9, latitude: 39.7],
                                [longitude: -104.9, latitude: 39.8]
                        ]
                ]]
        ]).accept(MediaType.APPLICATION_JSON_TYPE)
        asStandardUser(request, TestPersonas.VICTOR_VOLUNTEER)

        when: "they submit a project under that organization"
        client.exchange(request, Map)

        then: "access should be denied"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "standard user cannot list organization memberships"() {
        when: "a standard user lists all organization memberships"
        client.exchange(asStandardUser(HttpRequest.GET("/organization-users").accept(MediaType.APPLICATION_JSON_TYPE)), Map)

        then: "access should be denied"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "standard user cannot view private unverified organization by ID"() {
        given: "a private unverified organization"
        def privateOrg = organizationRepository.save(new Organization(
                null, "Private Secret Org", null, null, null,
                false, VerificationStatus.UNVERIFIED, null, null
        ))
        trackOrganization(privateOrg.id())

        when: "a standard user looks up the private organization by ID"
        client.exchange(asStandardUser(HttpRequest.GET("/organizations/${privateOrg.id()}").accept(MediaType.APPLICATION_JSON_TYPE)), Map)

        then: "access should be denied or hidden"
        def e = thrown(HttpClientResponseException)
        e.status in [HttpStatus.FORBIDDEN, HttpStatus.NOT_FOUND]
    }

    def "standard user cannot create new user accounts"() {
        given: "a new user request sent by a standard user"
        def createUserReq = asStandardUser(HttpRequest.POST("/users", [
                email: "spam-account-${UUID.randomUUID()}@example.com".toString()
        ]).accept(MediaType.APPLICATION_JSON_TYPE))

        when: "a standard user tries to create a brand new user account"
        client.exchange(createUserReq, Map)

        then: "access should be denied"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "expired organization verification must not be treated as verified"() {
        given: "an organization whose verification expired yesterday"
        def expiredOrg = organizationRepository.save(new Organization(
                null, "Expired Org", null, null, null,
                true, VerificationStatus.VERIFIED,
                OffsetDateTime.now(ZoneOffset.UTC).minusDays(1),
                null
        ))
        trackOrganization(expiredOrg.id())

        expect: "expired org is not treated as verified by security or search endpoints"
        def searchRes = client.exchange(
                asStandardUser(HttpRequest.GET("/organizations/search-by-name?name=Expired%20Org").accept(MediaType.APPLICATION_JSON_TYPE)),
                Map
        )
        verifyAll {
            !permissionQueryRepository.isOrgVerified(expiredOrg.id())
            !(searchRes.body().content as List).any { it.id == expiredOrg.id().toString() }
        }
    }

    def "expired organization manager cannot keep ACTIVE status when updating boundary"() {
        given: "Denver region, expired verified org linked to Denver, org manager, and ACTIVE project"
        def denverReg = dataBuilder.region()
                .withName("Whitehat Expiry Reg ${UUID.randomUUID().toString().take(5)}")
                .withGeometry(geometryFactory.createPolygon([
                        new Coordinate(-105.1, 39.6),
                        new Coordinate(-104.7, 39.6),
                        new Coordinate(-104.7, 39.8),
                        new Coordinate(-105.1, 39.8),
                        new Coordinate(-105.1, 39.6)
                ] as Coordinate[]))
                .persist()
        def expiredOrg = dataBuilder.organization()
                .withName("Whitehat Expired Org ${UUID.randomUUID().toString().take(5)}")
                .asPublic()
                .verified()
                .withVerificationExpiresAt(OffsetDateTime.now(ZoneOffset.UTC).minusHours(1))
                .persist()
        dataBuilder.linkOrganizationToRegion(expiredOrg, denverReg)
        def manager = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgManager(manager, expiredOrg).persist()
        def loc = dataBuilder.location().withName("WH Loc").withAddress("1 Main", "Denver", "CO", "80202", "US").atPoint(-104.9, 39.7).persist()
        def project = dataBuilder.project()
                .forOrg(expiredOrg)
                .atLocation(loc)
                .withTitle("Expired Active Project")
                .withDescription("Description with at least twenty characters here.")
                .withType(ProjectType.STANDARD)
                .withStatus(ProjectStatus.ACTIVE)
                .persist()

        when: "manager updates the project boundary inside Denver"
        def resp = client.exchange(
                asStandardUser(HttpRequest.PUT(
                        "/projects/${project.id()}",
                        new UpdateProjectRequest(
                                expiredOrg.id(),
                                null,
                                "Expired Boundary Update",
                                "Description with at least twenty characters here.",
                                ProjectType.STANDARD,
                                [new ProjectLocationRequest("WH Loc", "1 Main", "Denver", "CO", "80202", "US", -104.9d, 39.7d)],
                                [new ProjectBoundaryRequest("WH Bnd", [
                                        new Coordinates(-105.0d, 39.65d),
                                        new Coordinates(-104.8d, 39.65d),
                                        new Coordinates(-104.8d, 39.75d),
                                        new Coordinates(-105.0d, 39.65d)
                                ])]
                        )
                ), manager.id().toString()),
                Project
        )
        resp.body().boundaries()?.each { trackBoundary(it.id()) }

        then: "ACTIVE status is demoted to PENDING"
        verifyAll(resp.body()) {
            status() == ProjectStatus.PENDING
            projectRepository.findById(project.id()).orElseThrow().status() == ProjectStatus.PENDING
        }
    }

    @Unroll
    def "attacker cannot smuggle #badStatus initial status on POST /projects"() {
        given: "a verified org and org manager"
        def org = dataBuilder.organization().withName("Smuggle Org ${UUID.randomUUID().toString().take(5)}").asPublic().verified().persist()
        def manager = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgManager(manager, org).persist()

        when: "org manager submits #badStatus on create"
        client.exchange(
                asStandardUser(HttpRequest.POST("/projects", [
                        organizationId: org.id(),
                        title         : "Smuggled Status ${badStatus}".toString(),
                        description   : "Description with at least twenty characters here.",
                        projectType   : ProjectType.STANDARD.name(),
                        status        : badStatus.name(),
                        boundaries    : [[
                                name       : "Area",
                                coordinates: [
                                        [longitude: -105.0, latitude: 39.65],
                                        [longitude: -104.8, latitude: 39.65],
                                        [longitude: -104.8, latitude: 39.75]
                                ]
                        ]]
                ]), manager.id().toString()),
                Project
        )

        then: "400 Bad Request is thrown"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.BAD_REQUEST

        where:
        badStatus << [ProjectStatus.PENDING_UPDATE, ProjectStatus.FLAGGED, ProjectStatus.REJECTED]
    }
}
