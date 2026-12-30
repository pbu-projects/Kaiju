package lol.pbu.kaiju.project

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.http.uri.UriBuilder
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.user.User
import net.datafaker.Faker
import spock.lang.Shared
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

import static lol.pbu.kaiju.project.ProjectStatus.ACTIVE
import static lol.pbu.kaiju.project.ProjectStatus.DRAFT
import static lol.pbu.kaiju.project.ProjectType.STANDARD

@MicronautTest(transactional = false)
class ProjectVisibilityControllerSpec extends BaseControllerSpec {
    @Inject
    ProjectController projectController

    @Inject
    ProjectRepository projectRepository

    @Shared
    Faker faker = new Faker()

    private Organization getRandomOrganization() {
        return dataBuilder.organization().persist()
    }

    /********** Security Anonymous Discovery Tests **********/

    def "Security | allows anonymous visitors to list public projects"() {
        given: "a persisted active project"
        def org = getRandomOrganization()
        dataBuilder.project()
                .forOrg(org)
                .withTitle("Public Discovery Project")
                .withDescription("Public project description with at least twenty characters.")
                .withType(STANDARD)
                .withStatus(ACTIVE)
                .persist()

        when: "an anonymous visitor requests projects list"
        def listResponse = client.exchange(HttpRequest.GET("/projects"), Map)

        then: "200 OK is returned"
        listResponse.status == HttpStatus.OK
    }

    def "Security | allows anonymous visitors to view public project details"() {
        given: "a persisted active project"
        def org = getRandomOrganization()
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Public Discovery Project")
                .withDescription("Public project description with at least twenty characters.")
                .withType(STANDARD)
                .withStatus(ACTIVE)
                .persist()

        when: "an anonymous visitor requests project details by ID"
        def detailResponse = client.exchange(HttpRequest.GET("/projects/${project.id()}"), Project)

        then: "200 OK and matching project details are returned"
        verifyAll {
            detailResponse.status == HttpStatus.OK
            detailResponse.body() != null
            detailResponse.body()?.id() == project.id()
        }
    }

    def "Security | allows anonymous visitors to search public projects by location"() {
        when: "an anonymous visitor searches projects by location"
        def searchResponse = client.exchange(HttpRequest.GET("/projects/search-by-location?longitude=-104.99&latitude=39.73&radiusMeters=50000"), Map)

        then: "200 OK is returned"
        searchResponse.status == HttpStatus.OK
    }

    private Map persistVisibilityProjects() {
        def org = dataBuilder.organization().withName("Visibility Filter Org").asPublic().verified().persist()
        dataBuilder.organizationUser().asOrgManager(TestPersonas.LAURA_LOCAL_MANAGER, org).persist()
        def uniqueActiveTitle = "Active Filter ${faker.number().digits(6)}"
        def activeProject = dataBuilder.project()
                .forOrg(org)
                .withTitle(uniqueActiveTitle)
                .withDescription("Active project description with at least twenty chars.")
                .withType(STANDARD)
                .withStatus(ACTIVE)
                .persist()
        def draftProject = dataBuilder.project()
                .forOrg(org)
                .withTitle("AAA Draft Hidden ${faker.number().digits(6)}")
                .withDescription("Draft project description with at least twenty chars.")
                .withType(STANDARD)
                .withStatus(DRAFT)
                .persist()
        return [activeProject: activeProject, draftProject: draftProject, uniqueActiveTitle: uniqueActiveTitle]
    }

    def "READ | blank title filter falls back to public active list for anonymous visitor"() {
        given: "an active project and a draft project"
        def fixtures = persistVisibilityProjects()
        def blankUri = UriBuilder.of("/projects").queryParam("title", "   ").queryParam("size", 200).build().toString()

        when: "anonymous user queries /projects with a blank title"
        def response = client.exchange(HttpRequest.GET(blankUri), Map)

        then: "active project is included in the unfiltered public list"
        verifyAll {
            response.status == HttpStatus.OK
            (response.body().content as List).any { it.id == fixtures.activeProject.id().toString() }
        }
    }

    def "READ | blank title filter includes draft projects for global admin"() {
        given: "an active project and a draft project"
        def fixtures = persistVisibilityProjects()
        def blankUri = UriBuilder.of("/projects").queryParam("title", "   ").queryParam("size", 200).build().toString()

        when: "global admin queries /projects with a blank title"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET(blankUri)), Map)

        then: "draft project is included for global admin"
        verifyAll {
            response.status == HttpStatus.OK
            (response.body().content as List).any { it.id == fixtures.draftProject.id().toString() }
        }
    }

    def "READ | exact active title filter returns matching active project for anonymous visitor"() {
        given: "an active project and a draft project"
        def fixtures = persistVisibilityProjects()
        def titleUri = UriBuilder.of("/projects").queryParam("title", fixtures.uniqueActiveTitle).build().toString()

        when: "anonymous user queries /projects with the exact active title"
        def response = client.exchange(HttpRequest.GET(titleUri), Map)

        then: "only the matching active project is returned"
        verifyAll {
            response.status == HttpStatus.OK
            (response.body().content as List).collect { it.id } == [fixtures.activeProject.id().toString()]
        }
    }

    def "READ | public project list omits region shapes"() {
        given: "an active public project with a managing region that has a polygon"
        def org = dataBuilder.organization()
                .withName("Region Geom Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
                .persist()
        def region = dataBuilder.region()
                .withName("Public List Region ${UUID.randomUUID().toString().take(8)}")
                .persist()
        String uniqueTitle = "Public List Geom Check ${UUID.randomUUID().toString().take(8)}"
        def project = dataBuilder.project()
                .forOrg(org)
                .inRegion(region)
                .withTitle(uniqueTitle)
                .withDescription("Public project description with at least twenty characters.")
                .withStatus(ACTIVE)
                .persist()
        String titleUri = UriBuilder.of("/projects").queryParam("title", uniqueTitle).build().toString()

        when: "an anonymous visitor fetches the public project list"
        def response = client.exchange(HttpRequest.GET(titleUri), Map)

        then: "the project is returned without loading managingRegion polygon geometry"
        List<Map> items = response.body().content as List<Map>
        Map returned = items.find { it.id == project.id().toString() }
        verifyAll {
            response.status == HttpStatus.OK
            returned != null
            returned.id == project.id().toString()
            returned.managingRegion == null
            projectRepository.findById(project.id()).orElseThrow().managingRegion()?.id() == region.id()
        }
    }

    def "READ | owning org manager can view non-active draft project by id"() {
        given: "a draft project owned by the manager's organization"
        def fixtures = persistVisibilityProjects()

        when: "owning org manager views the draft project"
        def response = client.exchange(asOrgManager(HttpRequest.GET("/projects/${fixtures.draftProject.id()}")), Project)

        then: "200 OK and the draft project are returned"
        verifyAll {
            response.status == HttpStatus.OK
            response.body().id() == fixtures.draftProject.id()
        }
    }

    @Unroll
    def "READ | #callerLabel receives #expectedStatus when requesting draft project by id"() {
        given: "a draft project"
        def fixtures = persistVisibilityProjects()
        def request = HttpRequest.GET("/projects/${fixtures.draftProject.id()}")
        def signedRequest = asVolunteerCaller ? asVolunteer(request) : request

        when: "#callerLabel requests the draft project by ID"
        client.exchange(signedRequest, Project)

        then: "#expectedStatus is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == expectedStatus

        where:
        callerLabel              | asVolunteerCaller | expectedStatus
        "anonymous visitor"      | false             | HttpStatus.NOT_FOUND
        "unaffiliated volunteer" | true              | HttpStatus.NOT_FOUND
    }

    @Unroll
    def "LIST | #orgMode org active project is hidden from anonymous and standard users on GET /projects"(String orgMode) {
        given: "an active project under a #orgMode organization with an alphabetically first unique title"
        def org = persistRestrictedOrg(orgMode)
        String uniqueTitle = "000Restricted Proj ${orgMode} ${UUID.randomUUID().toString().take(8)}"
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle(uniqueTitle)
                .withDescription("Project belonging to a restricted organization for list visibility tests.")
                .withStatus(ACTIVE)
                .persist()
        String titleUri = UriBuilder.of("/projects").queryParam("title", uniqueTitle).build().toString()
        String listUri = "/projects?size=100&sort=title,asc"

        when: "anonymous and standard user list projects via HTTP with title filter and sorted page"
        def anonTitleResp = client.exchange(HttpRequest.GET(titleUri), Map)
        def userTitleResp = client.exchange(asVolunteer(HttpRequest.GET(titleUri), TestPersonas.VICTOR_VOLUNTEER), Map)
        def anonListResp = client.exchange(HttpRequest.GET(listUri), Map)
        def userListResp = client.exchange(asVolunteer(HttpRequest.GET(listUri), TestPersonas.VICTOR_VOLUNTEER), Map)

        then: "the project is excluded from all HTTP list responses"
        verifyAll {
            anonTitleResp.status == HttpStatus.OK
            (anonTitleResp.body().content as List).isEmpty()
            userTitleResp.status == HttpStatus.OK
            (userTitleResp.body().content as List).isEmpty()
            anonListResp.status == HttpStatus.OK
            !((anonListResp.body().content as List)*.id.collect { it.toString() }).contains(project.id().toString())
            userListResp.status == HttpStatus.OK
            !((userListResp.body().content as List)*.id.collect { it.toString() }).contains(project.id().toString())
        }

        where:
        orgMode << RESTRICTED_ORG_MODES
    }

    @Unroll
    def "READ | #orgMode org active project returns 404 for anonymous and standard user on GET /projects/{id}"(String orgMode) {
        given: "an active project under a #orgMode organization"
        def org = persistRestrictedOrg(orgMode)
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Restricted Detail ${orgMode} ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Project belonging to a restricted organization for detail visibility tests.")
                .withStatus(ACTIVE)
                .persist()

        when: "an anonymous visitor requests GET /projects/{id}"
        client.exchange(HttpRequest.GET("/projects/${project.id()}"), Project)

        then: "404 NOT_FOUND is returned"
        def anonEx = thrown(HttpClientResponseException)
        anonEx.status == HttpStatus.NOT_FOUND

        when: "an unrelated standard user requests GET /projects/{id}"
        client.exchange(asVolunteer(HttpRequest.GET("/projects/${project.id()}"), TestPersonas.VICTOR_VOLUNTEER), Project)

        then: "404 NOT_FOUND is returned"
        def userEx = thrown(HttpClientResponseException)
        userEx.status == HttpStatus.NOT_FOUND

        where:
        orgMode << RESTRICTED_ORG_MODES
    }

    @Unroll
    def "LIST | GET /projects accepts allowed sort field #sortParam for anonymous users"(String sortParam) {
        given: "a public verified organization with an active project"
        def org = dataBuilder.organization()
                .withName("Sortable Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
                .persist()
        dataBuilder.project()
                .forOrg(org)
                .withTitle("Sortable Proj ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Active project used to verify allowed sort fields on GET /projects.")
                .withStatus(ACTIVE)
                .persist()

        when: "an anonymous caller requests GET /projects with an allowed sort parameter"
        def response = client.exchange(HttpRequest.GET("/projects?size=10&sort=${sortParam}"), Map)

        then: "200 OK is returned"
        verifyAll {
            response.status == HttpStatus.OK
            response.body().content instanceof List
        }

        where:
        sortParam << ["title,asc", "createdAt,desc", "description,asc", "status,asc", "projectType,asc", "id,asc"]
    }

    @Unroll
    def "LIST | GET /projects rejects unsupported sort field #sortField with 400 Bad Request for non-admin callers"(String sortField) {
        when: "an anonymous caller requests GET /projects with an unsupported sort field"
        client.exchange(HttpRequest.GET("/projects?sort=${sortField},asc"), Map)

        then: "400 BAD_REQUEST is returned"
        def anonEx = thrown(HttpClientResponseException)
        anonEx.status == HttpStatus.BAD_REQUEST

        when: "a standard user requests GET /projects with an unsupported sort field"
        client.exchange(asVolunteer(HttpRequest.GET("/projects?sort=${sortField},asc"), TestPersonas.VICTOR_VOLUNTEER), Map)

        then: "400 BAD_REQUEST is returned"
        def userEx = thrown(HttpClientResponseException)
        userEx.status == HttpStatus.BAD_REQUEST

        where:
        sortField << ["organization.name", "managingRegion.name", "unknownField"]
    }

    @Unroll
    def "READ | #viewerRole can view active project under #orgMode org on GET /projects/{id}"(String orgMode, String viewerRole) {
        given: "an active project under a #orgMode organization in a region with authorized viewers"
        def ctx = persistRestrictedProjectWithViewers(orgMode)
        def request = asViewerRole("/projects/${ctx.project.id()}", viewerRole, ctx)

        when: "the authorized caller requests GET /projects/{id}"
        def response = client.exchange(request, Project)

        then: "200 OK is returned with the project"
        verifyAll(response.body()) {
            response.status == HttpStatus.OK
            id() == ctx.project.id()
        }

        where:
        [orgMode, viewerRole] << [
                ["private", "UNVERIFIED", "expired"],
                ["orgMember", "sponsor", "regionalAdmin", "globalAdmin"]
        ].combinations()
    }

    @Unroll
    def "READ | #callerKey gets 404 with uniform body for hidden or missing project (#projectState)"() {
        given: "a missing project baseline and a target project in state #projectState"
        UUID missingId = UUID.randomUUID()
        String missingBody = fetchNotFoundBody(
                requestForVisibilityCaller("/projects/${missingId}", callerKey),
                String,
                [(missingId.toString()): "<ID>"]
        )
        UUID projectId = projectState == "NON_EXISTENT"
                ? UUID.randomUUID()
                : persistProjectForVisibilityState(projectState).id()

        when: "the caller requests GET /projects/{id}"
        client.exchange(requestForVisibilityCaller("/projects/${projectId}", callerKey), Project)

        then: "404 Not Found is returned with the same body as a missing project"
        def ex = thrown(HttpClientResponseException)
        verifyAll {
            ex.status == HttpStatus.NOT_FOUND
            normalizeErrorBody(ex.response.getBody(String).orElse(""), [(projectId.toString()): "<ID>"]) == missingBody
        }

        where:
        [projectState, callerKey] << [
                [
                        "DRAFT", "PENDING", "PENDING_UPDATE", "FLAGGED", "REJECTED",
                        "SOFT_DELETED", "NON_EXISTENT", "RESTRICTED_ORG_PRIVATE",
                        "RESTRICTED_ORG_UNVERIFIED", "RESTRICTED_ORG_EXPIRED", "PERSONAL_WORKSPACE"
                ],
                ["anonymous", "VICTOR_VOLUNTEER", "URSULA_UTAH_ADMIN", "ETHAN_SIBLING_DIRECTOR"]
        ].combinations()
    }

    @Unroll
    def "READ | allows #authorizedRole to view a draft project under a private org"() {
        given: "a private draft project in a covering region and a viewer with #authorizedRole"
        def ctx = persistPrivateDraftProjectWithLocation()
        Project project = ctx.project as Project
        def authedReq = requestForAuthorizedProjectRole("/projects/${project.id()}", authorizedRole, ctx)

        when: "requesting GET /projects/{id}"
        def response = client.exchange(authedReq, Project)

        then: "200 OK is returned"
        verifyAll {
            response.status == HttpStatus.OK
            response.body().id() == project.id()
        }

        where:
        authorizedRole << [
                "GLOBAL_ADMIN", "ORG_ADMIN", "ORG_MANAGER", "ORG_MEMBER",
                "PROJECT_SPONSOR", "COVERING_REGION_DIRECTOR", "COVERING_REGION_AGENT"
        ]
    }

    @Unroll
    def "READ | soft-deleted user receives 401 UNAUTHORIZED uniformly for #projectScenario project"() {
        given: "a soft-deleted user and a target project ID"
        User deletedUser = dataBuilder.user().asStandardUser().withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC)).persist()
        UUID targetId = switch (projectScenario) {
            case "activePublic" -> dataBuilder.project().forOrg(dataBuilder.organization().asPublic().verified().persist()).withStatus(ACTIVE).persist().id()
            case "draftHidden" -> dataBuilder.project().forOrg(TestPersonas.DENVER_METRO_BRANCH_ID).withStatus(DRAFT).persist().id()
            default -> UUID.randomUUID()
        }

        when: "the soft-deleted user calls ProjectController.getProject directly"
        projectController.getProject(targetId, createPrincipal(deletedUser.id()))

        then: "401 Unauthorized is returned"
        def ex = thrown(HttpStatusException)
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        projectScenario << ["activePublic", "draftHidden", "missing"]
    }
}
