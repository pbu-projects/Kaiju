package lol.pbu.kaiju.controller

import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.http.uri.UriBuilder
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.domain.Organization
import lol.pbu.kaiju.domain.Project
import lol.pbu.kaiju.dto.Coordinates
import lol.pbu.kaiju.dto.CreateProjectRequest
import lol.pbu.kaiju.dto.ProjectBoundaryRequest
import lol.pbu.kaiju.dto.ProjectContributionRequest
import lol.pbu.kaiju.dto.ProjectLocationRequest
import lol.pbu.kaiju.dto.UpdateProjectRequest
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.model.AuditAction
import lol.pbu.kaiju.model.AvailabilityUnit
import lol.pbu.kaiju.model.ContributionType
import lol.pbu.kaiju.model.PhysicalDemand
import lol.pbu.kaiju.model.ProjectDetailView
import lol.pbu.kaiju.model.ProjectLocationsView
import lol.pbu.kaiju.model.ProjectStatus
import lol.pbu.kaiju.model.ProjectType
import lol.pbu.kaiju.repository.AdministrativeRegionRepository
import lol.pbu.kaiju.repository.BoundaryRepository
import lol.pbu.kaiju.repository.LocationRepository
import lol.pbu.kaiju.repository.OrganizationRepository
import lol.pbu.kaiju.repository.ProjectAuditLogRepository
import lol.pbu.kaiju.repository.ProjectRepository
import lol.pbu.kaiju.repository.UserRepository
import lol.pbu.kaiju.service.ProjectService
import lol.pbu.kaiju.service.SpatialMappingService
import net.datafaker.Faker
import org.locationtech.jts.geom.Coordinate
import spock.lang.Shared
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

import static lol.pbu.kaiju.model.ProjectStatus.ACTIVE
import static lol.pbu.kaiju.model.ProjectStatus.DRAFT
import static lol.pbu.kaiju.model.ProjectStatus.PENDING
import static lol.pbu.kaiju.model.ProjectStatus.PENDING_UPDATE
import static lol.pbu.kaiju.model.ProjectType.STANDARD

@MicronautTest(transactional = false)
class ProjectControllerSpec extends BaseControllerSpec {

    @Inject
    ProjectRepository projectRepository

    @Inject
    ProjectController projectController

    @Inject
    ProjectService projectService

    @Inject
    OrganizationRepository organizationRepository

    @Inject
    UserRepository userRepository

    @Inject
    ProjectAuditLogRepository projectAuditLogRepository

    @Inject
    AdministrativeRegionRepository administrativeRegionRepository

    @Inject
    LocationRepository locationRepository

    @Inject
    BoundaryRepository boundaryRepository

    @Inject
    SpatialMappingService spatialMappingService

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

    /********** CREATE Tests **********/

    def "CREATE | should successfully save a valid project"() {
        given: "a valid create project request"
        def org = getRandomOrganization()
        def request = createProjectRequest(org.id(), "Test Project ${faker.company().name()}", "Test Description with plenty of words to exceed twenty characters limit.", STANDARD, DRAFT)

        when: "the project is added via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", request)), Project)
        Project saved = track(response.body())

        then: "the project is persisted with 200 OK and a generated ID"
        verifyAll {
            response.status == HttpStatus.OK
            saved.id() != null
            saved.title() == request.title()
            saved.description() == request.description()
            saved.projectType() == request.projectType()
            saved.status() == DRAFT
        }

        and: "it can be retrieved from the database"
        def result = projectRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            result != null
            id() == saved.id()
            title() == request.title()
            description() == request.description()
        }
    }

    def "CREATE | persists child locations and boundaries with server-generated IDs and ignores client-supplied IDs"() {
        given: "a project create payload including client-supplied child location and boundary IDs"
        def org = getRandomOrganization()
        UUID clientSuppliedLocId = UUID.randomUUID()
        UUID clientSuppliedBndId = UUID.randomUUID()
        Map payload = [
                organizationId: org.id(),
                title         : "Mass Assignment Project",
                description   : "Description for mass assignment immunity test exceeding 20 chars.",
                projectType   : "STANDARD",
                status        : "DRAFT",
                locations     : [[
                        id         : clientSuppliedLocId,
                        name       : "Mass Assign Loc",
                        addressLine: "123 St",
                        city       : "Denver",
                        stateProvince: "CO",
                        postalCode : "80202",
                        countryCode: "US",
                        longitude  : -104.9903,
                        latitude   : 39.7392
                ]],
                boundaries    : [[
                        id         : clientSuppliedBndId,
                        name       : "Mass Assign Bnd",
                        coordinates: [
                                [longitude: -105.0, latitude: 39.0],
                                [longitude: -104.0, latitude: 39.0],
                                [longitude: -104.0, latitude: 40.0],
                                [longitude: -105.0, latitude: 39.0]
                        ]
                ]]
        ]

        when: "submitting the project via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", payload)), Project)
        Project saved = track(response.body())

        then: "the project, location, and boundary are persisted with server-generated IDs"
        def fetched = client.exchange(asGlobalAdmin(HttpRequest.GET("/projects/${saved.id()}")), Project).body()
        def dbProject = projectRepository.findById(saved.id()).orElse(null)
        verifyAll {
            response.status == HttpStatus.OK
            saved.id() != null
            saved.locations()?.size() == 1
            saved.locations()[0].id() != null
            saved.locations()[0].id() != clientSuppliedLocId
            saved.locations()[0].name() == "Mass Assign Loc"
            saved.boundaries()?.size() == 1
            saved.boundaries()[0].id() != null
            saved.boundaries()[0].id() != clientSuppliedBndId
            saved.boundaries()[0].name() == "Mass Assign Bnd"
            fetched.locations()?.size() == 1
            fetched.locations()[0].id() == saved.locations()[0].id()
            fetched.boundaries()?.size() == 1
            fetched.boundaries()[0].id() == saved.boundaries()[0].id()
            dbProject != null
            dbProject.locations()?.size() == 1
            dbProject.locations()[0].id() == saved.locations()[0].id()
            dbProject.boundaries()?.size() == 1
            dbProject.boundaries()[0].id() == saved.boundaries()[0].id()
        }
    }

    def "CREATE | persists multiple locations and boundaries without duplication on GET /projects/{id}"() {
        given: "a project create request with two locations and two boundaries"
        def org = getRandomOrganization()
        def loc1 = new ProjectLocationRequest("Loc One", "100 Main St", "Denver", "CO", "80202", "US", -104.9903d, 39.7392d)
        def loc2 = new ProjectLocationRequest("Loc Two", "200 Oak St", "Denver", "CO", "80203", "US", -104.9850d, 39.7435d)
        def bnd1 = new ProjectBoundaryRequest("Bnd One", [
                new Coordinates(-105.0, 39.0),
                new Coordinates(-104.0, 39.0),
                new Coordinates(-104.0, 40.0),
                new Coordinates(-105.0, 39.0)
        ])
        def bnd2 = new ProjectBoundaryRequest("Bnd Two", [
                new Coordinates(-105.2, 39.5),
                new Coordinates(-104.8, 39.5),
                new Coordinates(-104.8, 39.9),
                new Coordinates(-105.2, 39.5)
        ])
        def request = createProjectRequest(
                org.id(),
                "Multi Child Project ${faker.number().digits(5)}",
                "Description with at least twenty characters here.",
                STANDARD,
                DRAFT,
                null,
                [loc1, loc2],
                [bnd1, bnd2]
        )

        when: "creating the project and reading it back via GET /projects/{id}"
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", request)), Project).body())
        Project fetched = client.exchange(asGlobalAdmin(HttpRequest.GET("/projects/${saved.id()}")), Project).body()
        Project dbProject = projectRepository.findById(saved.id()).orElse(null)

        then: "exactly two locations and two boundaries are persisted and returned without cartesian duplicates"
        verifyAll {
            saved.locations()*.name().toSet() == ["Loc One", "Loc Two"].toSet()
            saved.boundaries()*.name().toSet() == ["Bnd One", "Bnd Two"].toSet()
            fetched.locations().size() == 2
            fetched.locations()*.name().toSet() == ["Loc One", "Loc Two"].toSet()
            fetched.boundaries().size() == 2
            fetched.boundaries()*.name().toSet() == ["Bnd One", "Bnd Two"].toSet()
            dbProject != null
            dbProject.locations().size() == 2
            dbProject.boundaries().size() == 2
        }
    }

    def "CREATE | resolves timezone from spatial boundaries for inline project locations"() {
        given: "a project create request with an inline location inside Denver boundaries"
        def org = getRandomOrganization()
        def denverLoc = new ProjectLocationRequest(
                "Denver Inline Loc",
                "1600 Stout St",
                "Denver",
                "CO",
                "80202",
                "US",
                -104.9903d,
                39.7392d
        )
        def request = createProjectRequest(org.id(), "Denver Inline Timezone Project", "Description with at least twenty characters here.", STANDARD, DRAFT, null, [denverLoc])

        when: "submitting the project via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", request)), Project)
        Project saved = track(response.body())

        then: "the inline location is persisted with the PostGIS boundary timezone"
        def fetched = client.exchange(asGlobalAdmin(HttpRequest.GET("/projects/${saved.id()}")), Project).body()
        def dbProject = projectRepository.findById(saved.id()).orElse(null)
        verifyAll {
            response.status == HttpStatus.OK
            saved.locations()?.size() == 1
            saved.locations()[0].id() != null
            saved.locations()[0].timezone() == "America/Denver"
            fetched.locations()?.size() == 1
            fetched.locations()[0].timezone() == "America/Denver"
            dbProject != null
            dbProject.locations()?.size() == 1
            dbProject.locations()[0].timezone() == "America/Denver"
        }
    }

    @Unroll
    def "CREATE | inline project location #scenario resolves timezone to #expectedTimezone"() {
        given: "a project create request with an inline location"
        def org = getRandomOrganization()
        def locRequest = new ProjectLocationRequest(
                "Inline Loc ${faker.number().digits(5)}",
                "10 Main St",
                city,
                state,
                postalCode,
                countryCode,
                longitude,
                latitude,
                requestedTimezone
        )
        def request = createProjectRequest(org.id(), "Inline TZ ${faker.number().digits(5)}", "Description with at least twenty characters here.", STANDARD, DRAFT, null, [locRequest])

        when: "submitting the project via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", request)), Project)
        Project saved = track(response.body())

        then: "the expected timezone is persisted and returned"
        def fetched = client.exchange(asGlobalAdmin(HttpRequest.GET("/projects/${saved.id()}")), Project).body()
        verifyAll {
            response.status == HttpStatus.OK
            saved.locations()?.size() == 1
            saved.locations()[0].id() != null
            saved.locations()[0].timezone() == expectedTimezone
            fetched.locations()?.size() == 1
            fetched.locations()[0].timezone() == expectedTimezone
        }

        where:
        scenario                                      | city     | state | postalCode | countryCode | longitude  | latitude | requestedTimezone || expectedTimezone
        "outside boundaries without fallback"         | "London" | null  | "SW1A 2AA" | "GB"        | -0.1276d   | 51.5072d | null              || null
        "outside boundaries with blank fallback"      | "London" | null  | "SW1A 2AA" | "GB"        | -0.1276d   | 51.5072d | "   "             || null
        "outside boundaries with explicit fallback"   | "London" | null  | "SW1A 2AA" | "GB"        | -0.1276d   | 51.5072d | "Europe/London"   || "Europe/London"
        "inside boundary overrides explicit fallback" | "Denver" | "CO"  | "80202"    | "US"        | -104.9903d | 39.7392d | "America/Chicago" || "America/Denver"
        "inside boundary normalizes blank fallback"   | "Denver" | "CO"  | "80202"    | "US"        | -104.9903d | 39.7392d | "   "             || "America/Denver"
    }

    def "CREATE | should fail when boundaries list is empty (Issue #41)"() {
        given: "a request with empty boundaries"
        def org = getRandomOrganization()
        def request = new CreateProjectRequest(
                org.id(),
                null,
                "Empty Boundaries Project",
                "Description with at least twenty characters here.",
                STANDARD,
                DRAFT,
                [],
                []
        )

        when: "submitting via HTTP POST"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", request)), Project)

        then: "a 400 Bad Request is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST
    }

    def "CREATE | should fail when description is less than 20 characters (Issue #42)"() {
        given: "a request with description under 20 characters"
        def org = getRandomOrganization()
        def request = new CreateProjectRequest(
                org.id(),
                null,
                "Short Desc Proj",
                "Too short!",
                STANDARD,
                DRAFT,
                [],
                defaultBoundaries()
        )

        when: "submitting via HTTP POST"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", request)), Project)

        then: "a 400 Bad Request is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST
    }

    @Unroll
    def "CREATE | should fail to save project with invalid payload: #testCase"(String testCase, Map payload) {
        when: "submitting invalid project data via HTTP POST"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", payload)), Project)

        then: "a 400 Bad Request exception is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        testCase                 | payload
        "Null Organization ID"   | [organizationId: null, title: "Valid Title", description: "At least 20 chars in description", projectType: "STANDARD", boundaries: [[name: "B", coordinates: [[longitude: -105.0, latitude: 39.0], [longitude: -104.0, latitude: 39.0], [longitude: -104.0, latitude: 40.0], [longitude: -105.0, latitude: 39.0]]]]]
        "Null Title"             | [organizationId: UUID.randomUUID(), title: null, description: "At least 20 chars in description", projectType: "STANDARD", boundaries: [[name: "B", coordinates: [[longitude: -105.0, latitude: 39.0], [longitude: -104.0, latitude: 39.0], [longitude: -104.0, latitude: 40.0], [longitude: -105.0, latitude: 39.0]]]]]
        "Blank Title"            | [organizationId: UUID.randomUUID(), title: "   ", description: "At least 20 chars in description", projectType: "STANDARD", boundaries: [[name: "B", coordinates: [[longitude: -105.0, latitude: 39.0], [longitude: -104.0, latitude: 39.0], [longitude: -104.0, latitude: 40.0], [longitude: -105.0, latitude: 39.0]]]]]
        "Title Too Long"         | [organizationId: UUID.randomUUID(), title: "A" * 256, description: "At least 20 chars in description", projectType: "STANDARD", boundaries: [[name: "B", coordinates: [[longitude: -105.0, latitude: 39.0], [longitude: -104.0, latitude: 39.0], [longitude: -104.0, latitude: 40.0], [longitude: -105.0, latitude: 39.0]]]]]
        "Null Description"       | [organizationId: UUID.randomUUID(), title: "Valid Title", description: null, projectType: "STANDARD", boundaries: [[name: "B", coordinates: [[longitude: -105.0, latitude: 39.0], [longitude: -104.0, latitude: 39.0], [longitude: -104.0, latitude: 40.0], [longitude: -105.0, latitude: 39.0]]]]]
        "Description Too Short"  | [organizationId: UUID.randomUUID(), title: "Valid Title", description: "Short", projectType: "STANDARD", boundaries: [[name: "B", coordinates: [[longitude: -105.0, latitude: 39.0], [longitude: -104.0, latitude: 39.0], [longitude: -104.0, latitude: 40.0], [longitude: -105.0, latitude: 39.0]]]]]
        "Null Project Type"      | [organizationId: UUID.randomUUID(), title: "Valid Title", description: "At least 20 chars in description", projectType: null, boundaries: [[name: "B", coordinates: [[longitude: -105.0, latitude: 39.0], [longitude: -104.0, latitude: 39.0], [longitude: -104.0, latitude: 40.0], [longitude: -105.0, latitude: 39.0]]]]]
        "Null Boundaries"        | [organizationId: UUID.randomUUID(), title: "Valid Title", description: "At least 20 chars in description", projectType: "STANDARD", boundaries: null]
        "Empty Boundaries"       | [organizationId: UUID.randomUUID(), title: "Valid Title", description: "At least 20 chars in description", projectType: "STANDARD", boundaries: []]
    }

    def "CREATE | should throw 400 when organization does not exist"() {
        given: "a create request with non-existent organization ID"
        def nonExistentOrgId = UUID.randomUUID()
        def request = createProjectRequest(nonExistentOrgId, "Orphan Project")

        when: "submitting via HTTP POST"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", request)), Project)

        then: "a 400 Bad Request is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST
    }

    def "CREATE | should return 403 Forbidden for standard user with non-existent organizationId (no existence oracle)"() {
        given: "a create request with non-existent organization ID"
        def request = createProjectRequest(UUID.randomUUID(), "Outsider Orphan Project")

        when: "an unprivileged standard user submits via HTTP POST"
        client.exchange(asVolunteer(HttpRequest.POST("/projects", request), TestPersonas.VICTOR_VOLUNTEER), Project)

        then: "a 403 Forbidden is returned instead of 400"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "CREATE | should block a county helper who tries to start a project for a missing group"() {
        given: "a project request in Denver for a group that does not exist"
        def denverLoc = new ProjectLocationRequest(
                "Denver Loc",
                "123 Main St",
                "Denver",
                "CO",
                "80202",
                "US",
                -104.9903,
                39.7392
        )
        def request = createProjectRequest(
                UUID.randomUUID(),
                "Regional Orphan Project",
                "Description with at least twenty characters here.",
                STANDARD,
                PENDING,
                null,
                [denverLoc]
        )

        when: "the Denver county helper submits via HTTP POST"
        client.exchange(asRegionAgent(HttpRequest.POST("/projects", request), TestPersonas.CONNIE_COUNTY_AGENT), Project)

        then: "the request is blocked with 403 Forbidden"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    /********** READ Tests **********/

    def "READ | should retrieve an existing project by ID"() {
        given: "an existing project created via HTTP"
        def org = getRandomOrganization()
        def request = createProjectRequest(org.id(), "Test Project Read")
        Project created = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", request)), Project).body())
        UUID id = created.id()

        when: "the project is requested by its ID via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/projects/${id}")), Project)
        Project result = response.body()

        then: "the correct project is returned"
        verifyAll {
            response.status == HttpStatus.OK
            result != null
            result.id() == id
            result.title() == "Test Project Read"
        }
    }

    def "READ | should return 404 for a non-existent project ID"() {
        when: "a non-existent project is requested via HTTP GET"
        client.exchange(asGlobalAdmin(HttpRequest.GET("/projects/${UUID.randomUUID()}")), Project)

        then: "a 404 Not Found exception is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "READ | should retrieve projects by title"() {
        given: "an existing project in the database"
        def org = getRandomOrganization()
        def targetTitle = "Searchable Title ${faker.number().digits(5)}"
        def request = createProjectRequest(org.id(), targetTitle)
        track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", request)), Project).body())

        when: "projects are searched by this title via HTTP GET"
        def uri = UriBuilder.of("/projects").queryParam("title", targetTitle).build().toString()
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET(uri)), Map)

        then: "the search returns a page containing the project"
        def content = response.body().content as List
        verifyAll {
            response.status == HttpStatus.OK
            content != null
            content.any { it.title == targetTitle }
        }
    }

    /********** UPDATE Tests **********/

    def "UPDATE | should successfully update an existing project"() {
        given: "an existing project"
        def org = getRandomOrganization()
        def createRequest = createProjectRequest(org.id(), "Original Project Title", "Original Description with plenty of words to exceed 20 characters.", STANDARD, DRAFT)
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", createRequest)), Project).body())
        UUID id = saved.id()

        def newTitle = "Updated ${faker.book().title()}"
        def newDescription = "Updated Description with plenty of words to exceed twenty characters limit."
        def updateRequest = updateProjectRequest(org.id(), newTitle, newDescription, STANDARD)

        when: "the project is updated via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${id}", updateRequest)), Project)
        Project updated = response.body()

        then: "the returned project contains updated data while status remains DRAFT"
        verifyAll {
            response.status == HttpStatus.OK
            updated.id() == id
            updated.title() == newTitle
            updated.description() == newDescription
            updated.status() == DRAFT
        }

        and: "the changes are persisted in the database"
        def dbResult = projectRepository.findById(id).orElse(null)
        verifyAll(dbResult) {
            dbResult != null
            title() == newTitle
            description() == newDescription
            status() == DRAFT
        }
    }

    def "UPDATE | should fail to update a non-existent project"() {
        given: "a random non-existent ID and an update request"
        def nonExistentId = UUID.randomUUID()
        def org = getRandomOrganization()
        def updateRequest = updateProjectRequest(org.id(), "New Title", "New Description exceeding twenty chars length.")

        when: "an update is attempted via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${nonExistentId}", updateRequest)), Project)

        then: "a 404 Not Found exception is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "UPDATE | should fail when boundaries list is empty (Issue #41)"() {
        given: "an existing project"
        def org = getRandomOrganization()
        def createRequest = createProjectRequest(org.id(), "Project Before Empty Boundary Update")
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", createRequest)), Project).body())

        and: "an update request with empty boundaries"
        def updateRequest = new UpdateProjectRequest(
                org.id(),
                null,
                "Updated Title With Empty Boundaries",
                "Description with at least twenty characters here.",
                STANDARD,
                [],
                []
        )

        when: "updating via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${saved.id()}", updateRequest)), Project)

        then: "a 400 Bad Request is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST
    }

    def "UPDATE | should fail when description is less than 20 characters (Issue #42)"() {
        given: "an existing project"
        def org = getRandomOrganization()
        def createRequest = createProjectRequest(org.id(), "Project Before Short Desc Update")
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", createRequest)), Project).body())

        and: "an update request with description under 20 characters"
        def updateRequest = new UpdateProjectRequest(
                org.id(),
                null,
                "Valid Updated Title",
                "Too short!",
                STANDARD,
                [],
                defaultBoundaries()
        )

        when: "updating via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${saved.id()}", updateRequest)), Project)

        then: "a 400 Bad Request is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST
    }

    def "UPDATE | should reject reassignment to another organization when user is ORG_MANAGER"() {
        given: "two organizations Org A and Org B"
        def orgAId = TestPersonas.DENVER_METRO_BRANCH_ID
        def orgBId = TestPersonas.UTAH_STATE_CHAPTER_ID

        and: "a project belonging to Org A"
        def project = dataBuilder.project()
                .forOrg(orgAId)
                .withTitle("Project in Org A")
                .withDescription("Description of project in Org A that is long enough.")
                .withType(STANDARD)
                .withStatus(DRAFT)
                .persist()
        def projectId = project.id()

        and: "an update request attempting to reassign the project to Org B"
        def updateRequest = updateProjectRequest(orgBId, "Hijacked Title", "Hijacked Description that is at least twenty chars long.")

        when: "the Org Manager attempts to reassign the project to Org B via HTTP PUT"
        client.exchange(asOrgManager(HttpRequest.PUT("/projects/${projectId}", updateRequest)), Project)

        then: "the request is rejected with 403 Forbidden"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN

        and: "the project in the database remains assigned to Org A"
        def projectInDb = projectRepository.findById(projectId).orElse(null)
        verifyAll(projectInDb) {
            projectInDb != null
            organization().id() == orgAId
            title() == 'Project in Org A'
        }
    }

    def "UPDATE | should allow legitimate update by Org Manager preserving existing organization"() {
        given: "an organization Org A"
        def orgAId = TestPersonas.DENVER_METRO_BRANCH_ID

        and: "a project belonging to Org A"
        def project = dataBuilder.project()
                .forOrg(orgAId)
                .withTitle("Initial Title")
                .withDescription("Initial Description that is at least twenty chars long.")
                .withType(STANDARD)
                .withStatus(DRAFT)
                .persist()
        def projectId = project.id()

        and: "an update payload preserving Org A with updated title and description"
        def updateRequest = updateProjectRequest(orgAId, "Legit Updated Title", "Legit Updated Description that is at least twenty chars long.")

        when: "the Org Manager updates the project via HTTP PUT"
        def response = client.exchange(asOrgManager(HttpRequest.PUT("/projects/${projectId}", updateRequest)), Project)
        Project updated = response.body()

        then: "the update succeeds"
        verifyAll {
            response.status == HttpStatus.OK
            updated.id() == projectId
            updated.title() == "Legit Updated Title"
        }

        and: "the database reflects the updated fields while organization remains Org A"
        def projectInDb2 = projectRepository.findById(projectId).orElse(null)
        verifyAll(projectInDb2) {
            projectInDb2 != null
            organization().id() == orgAId
            title() == "Legit Updated Title"
        }
    }

    def "UPDATE | should allow project reassignment to another organization when user is GLOBAL_ADMIN"() {
        given: "two organizations Org A and Org B"
        def orgA = dataBuilder.organization().withName("Org A").asPublic().persist()
        def orgB = dataBuilder.organization().withName("Org B").asPublic().persist()
        def orgBId = orgB.id()

        and: "a project belonging to Org A"
        def project = dataBuilder.project()
                .forOrg(orgA)
                .withTitle("Original Title")
                .withDescription("Original Description that is at least twenty chars long.")
                .withType(STANDARD)
                .withStatus(DRAFT)
                .persist()
        def projectId = project.id()

        and: "an update request reassigning the project to Org B"
        def updateRequest = updateProjectRequest(orgBId, "Admin Updated Title", "Admin Updated Description that is at least twenty chars long.")

        when: "the Global Admin reassigns the project to Org B via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${projectId}", updateRequest)), Project)
        Project updated = response.body()

        then: "the update succeeds"
        verifyAll {
            response.status == HttpStatus.OK
            updated.id() == projectId
            updated.title() == "Admin Updated Title"
        }

        and: "the project is reassigned to Org B in the database"
        def projectInDb3 = projectRepository.findById(projectId).orElse(null)
        verifyAll(projectInDb3) {
            projectInDb3 != null
            organization().id() == orgBId
            title() == "Admin Updated Title"
        }
    }

    def "UPDATE | should reject project reassignment even when user is manager of destination org"() {
        given: "two organizations Org A and Org B"
        def orgA = dataBuilder.organization().withName("Org A").asPublic().persist()
        def orgB = dataBuilder.organization().withName("Org B").asPublic().persist()
        def orgBId = orgB.id()

        and: "a user who is an ORG_MANAGER of both Org A and Org B"
        dataBuilder.organizationUser().asOrgManager(TestPersonas.LAURA_LOCAL_MANAGER, orgA).persist()
        dataBuilder.organizationUser().asOrgManager(TestPersonas.LAURA_LOCAL_MANAGER, orgB).persist()

        and: "a project belonging to Org A"
        def project = dataBuilder.project()
                .forOrg(orgA)
                .withTitle("Dual Mgr Project")
                .withDescription("Dual Mgr Description that is at least twenty chars long.")
                .withType(STANDARD)
                .withStatus(DRAFT)
                .persist()
        def projectId = project.id()

        and: "an update request reassigning the project to Org B"
        def updateRequest = updateProjectRequest(orgBId, "Reassigned by Dual Manager", "Desc with plenty of characters to pass validation.")

        when: "the dual manager attempts to reassign the project to Org B via HTTP PUT"
        client.exchange(asOrgManager(HttpRequest.PUT("/projects/${projectId}", updateRequest)), Project)

        then: "the update is rejected with 403 Forbidden"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN

        and: "the project remains assigned to Org A in the database"
        def projectInDb4 = projectRepository.findById(projectId).orElse(null)
        verifyAll(projectInDb4) {
            projectInDb4 != null
            organization().id() == orgA.id()
        }
    }

    def "UPDATE | should throw 404 Not Found when privileged user reassigns project to non-existent organization"() {
        given: "an organization Org A"
        def orgA = dataBuilder.organization().withName("Org A").asPublic().persist()
        def orgAId = orgA.id()

        and: "a project belonging to Org A"
        def project = dataBuilder.project()
                .forOrg(orgA)
                .withTitle("Project to Reassign")
                .withDescription("Description of project to reassign at least 20 chars.")
                .withType(STANDARD)
                .withStatus(DRAFT)
                .persist()
        def projectId = project.id()

        and: "an update request with a non-existent destination organization"
        def nonExistentOrgId = UUID.randomUUID()
        def updateRequest = updateProjectRequest(nonExistentOrgId, "Ghost Org Project", "Description with plenty of characters to pass validation.")

        when: "the Global Admin reassigns the project to non-existent organization via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${projectId}", updateRequest)), Project)

        then: "a 404 Not Found exception is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND

        and: "the project in DB remains assigned to Org A"
        def projectInDb5 = projectRepository.findById(projectId).orElse(null)
        verifyAll(projectInDb5) {
            projectInDb5 != null
            organization().id() == orgAId
        }
    }

    def "UPDATE | should demote ACTIVE project status to PENDING when location is updated outside boundary"() {
        given: "a region and an organization bounded to it"
        Coordinate[] denverCoords = [
                new Coordinate(-105.1099, 39.7891),
                new Coordinate(-104.7432, 39.7912),
                new Coordinate(-104.7528, 39.6158),
                new Coordinate(-105.0536, 39.6137),
                new Coordinate(-105.1099, 39.7891)
        ]
        def region = dataBuilder.region()
                .withName("City of Denver")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(denverCoords))
                .persist()

        def org = dataBuilder.organization().withName("Denver Org").asPublic().verified().persist()
        def orgId = org.id()
        dataBuilder.linkOrganizationToRegion(org, region)

        and: "an Org Manager for the organization"
        dataBuilder.organizationUser().asOrgManager(TestPersonas.LAURA_LOCAL_MANAGER, org).persist()

        and: "an ACTIVE project belonging to the organization"
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Active Denver Project")
                .withDescription("Description of active Denver project at least 20 chars.")
                .withType(STANDARD)
                .withStatus(ACTIVE)
                .persist()
        def projectId = project.id()

        and: "an update request with a location outside the region (Boulder)"
        def outsideLoc = new ProjectLocationRequest(
                "Boulder Loc",
                "123 Pearl St",
                "Boulder",
                "CO",
                "80302",
                "US",
                -105.2705,
                40.0150
        )
        def updateRequest = updateProjectRequest(orgId, "Updated Active Project", "Updated Description with plenty of words to exceed twenty chars.", STANDARD, null, [outsideLoc])

        when: "the Org Manager updates the project with outside locations via HTTP PUT"
        def response = client.exchange(asOrgManager(HttpRequest.PUT("/projects/${projectId}", updateRequest)), Project)
        Project updated = response.body()

        then: "the project status is demoted to PENDING for regional review"
        verifyAll {
            response.status == HttpStatus.OK
            updated.status() == PENDING
        }

        and: "the status in database is PENDING"
        def projectInDb6 = projectRepository.findById(projectId).orElse(null)
        verifyAll(projectInDb6) {
            projectInDb6 != null
            status() == PENDING
            title() == "Updated Active Project"
        }
    }

    /********** DELETE Tests **********/

    def "DELETE | should remove an existing project"() {
        given: "a new project created via HTTP"
        def org = getRandomOrganization()
        def request = createProjectRequest(org.id(), "Temporary Project to Delete")
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", request)), Project).body())
        UUID id = saved.id()

        when: "the project is deleted via HTTP DELETE"
        def response = client.exchange(asGlobalAdmin(HttpRequest.DELETE("/projects/${id}")))

        then: "the project is soft-deleted in the database and excluded from active lookups"
        def deleted = projectRepository.findById(id).orElse(null)
        verifyAll {
            response.status == HttpStatus.OK || response.status == HttpStatus.NO_CONTENT
            deleted != null
            deleted.deletedAt() != null
            projectRepository.findByIdAndDeletedAtIsNull(id).isEmpty()
        }
    }

    def "DELETE | should fail to delete a non-existent project"() {
        given: "a random non-existent ID"
        def nonExistentId = UUID.randomUUID()

        when: "a delete is attempted via HTTP DELETE"
        client.exchange(asGlobalAdmin(HttpRequest.DELETE("/projects/${nonExistentId}")))

        then: "a 404 Not Found exception is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    /********** SEARCH BY LOCATION Tests **********/

    private List<Map> createSearchProjects(Map shared = [:], List<Map> specs) {
        Organization org = (shared.org ?: dataBuilder.organization()
                .withName("Search Org ${faker.number().digits(5)}")
                .withWebsiteUrl("https://search-org.example.org")
                .asPublic()
                .verified()
                .persist()) as Organization
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC)
        specs.collect { Map spec ->
            def builder = dataBuilder.project()
                    .forOrg((spec.org ?: org) as Organization)
                    .withTitle((spec.title ?: "Project ${faker.number().digits(5)}") as String)
                    .withDescription("Description with at least twenty characters here.")
                    .withType(STANDARD)
                    .withStatus((spec.status ?: ACTIVE) as ProjectStatus)
                    .withImageUrl(spec.imageUrl as String)
                    .withSlug(spec.slug as String)
                    .withMinAge(spec.minAge as Integer)
                    .withMaxGroupSize(spec.maxGroupSize as Integer)
                    .withPhysicalDemand(spec.physicalDemand as PhysicalDemand)
            if (spec.deleted) {
                builder.deleted()
            }
            (spec.contributions as List<Map> ?: []).each { Map contrib ->
                builder.withContribution(
                        contrib.type as ContributionType,
                        (contrib.unit ?: AvailabilityUnit.SPOT) as AvailabilityUnit,
                        contrib.title as String,
                        contrib.description as String
                )
            }
            Project project = builder.persist()
            List sites = spec.sites ?: []
            List locations = sites.collect { Map site ->
                def loc = dataBuilder.location()
                        .withName((site.name ?: "Site") as String)
                        .atPoint(site.lon as double, site.lat as double)
                        .persist()
                dataBuilder.addProjectLocation(project, loc)
                boolean activeShift = site.active != null ? site.active : true
                OffsetDateTime start = activeShift ? now.plusDays(1) : now.minusDays(1)
                OffsetDateTime end = activeShift ? now.plusDays(1).plusHours(2) : now.minusHours(22)
                def shiftBuilder = dataBuilder.shift()
                        .forProject(project)
                        .atLocation(loc)
                        .withTimes(start, end)
                if (site.containsKey("capacity")) {
                    shiftBuilder.withCapacity(site.capacity as Integer)
                }
                def shift = shiftBuilder.persist()
                (site.signups as List<Map> ?: []).each { Map signup ->
                    def user = dataBuilder.user().asStandardUser().persist()
                    if (signup.deletedUser) {
                        dataBuilder.trackUser(user.id())
                        userRepository.softDeleteById(user.id(), now.minusHours(1))
                    }
                    dataBuilder.addShiftSignup(shift.id(), user.id(), (signup.status ?: "REGISTERED") as String)
                }
                loc
            }
            (spec.virtualShifts as List<Map> ?: []).each { Map vs ->
                boolean activeShift = vs.active != null ? vs.active : true
                OffsetDateTime start = activeShift ? now.plusDays((vs.plusDays ?: 1) as long) : now.minusDays(1)
                OffsetDateTime end = start.plusHours(2)
                def shiftBuilder = dataBuilder.shift()
                        .forProject(project)
                        .asVirtual()
                        .withTimes(start, end)
                if (vs.containsKey("capacity")) {
                    shiftBuilder.withCapacity(vs.capacity as Integer)
                }
                def shift = shiftBuilder.persist()
                (vs.signups as List<Map> ?: []).each { Map signup ->
                    def user = dataBuilder.user().asStandardUser().persist()
                    dataBuilder.addShiftSignup(shift.id(), user.id(), (signup.status ?: "REGISTERED") as String)
                }
            }
            [project: project, org: (spec.org ?: org), locations: locations, sites: sites]
        }
    }

    private static UriBuilder appendSearchFilters(UriBuilder builder, Map params) {
        if (params.page != null) {
            builder.queryParam("page", params.page)
        }
        if (params.contributionType != null) {
            builder.queryParam("contributionType", params.contributionType)
        }
        if (params.minAge != null) {
            builder.queryParam("minAge", params.minAge)
        }
        if (params.maxGroupSize != null) {
            builder.queryParam("maxGroupSize", params.maxGroupSize)
        }
        if (params.physicalDemand != null) {
            builder.queryParam("physicalDemand", params.physicalDemand)
        }
        if (params.sort != null) {
            builder.queryParam("sort", params.sort)
        }
        return builder
    }

    private def searchProjectsByLocation(Map params = [:]) {
        def builder = UriBuilder.of("/projects/search-by-location")
                .queryParam("longitude", params.lon != null ? params.lon : -104.9903d)
                .queryParam("latitude", params.lat != null ? params.lat : 39.7392d)
                .queryParam("radiusMeters", params.radiusMeters != null ? params.radiusMeters : 20000.0d)
                .queryParam("size", params.size != null ? params.size : 100)
        if (params.includeCoordinates != null) {
            builder.queryParam("includeCoordinates", params.includeCoordinates)
        }
        appendSearchFilters(builder, params)
        def request = HttpRequest.GET(builder.build().toString())
        client.exchange(params.asAdmin ? asGlobalAdmin(request) : request, Map)
    }

    private def searchRemoteProjects(Map params = [:]) {
        def builder = UriBuilder.of("/projects/remote")
                .queryParam("size", params.size != null ? params.size : 100)
        appendSearchFilters(builder, params)
        def request = HttpRequest.GET(builder.build().toString())
        client.exchange(params.asAdmin ? asGlobalAdmin(request) : request, Map)
    }

    @Unroll
    def "SEARCH BY LOCATION | returns closest projects sorted by distance when includeCoordinates is #label"() {
        given: "an org with active projects at known distances and one out-of-range project"
        def (projA, projMid, projB, projE, projC, projD) = createSearchProjects([
                [title: "Project A", sites: [
                        [name: "Location A1", lon: -104.9903d, lat: 39.7392d],
                        [name: "Location A2", lon: -104.9903d, lat: 39.8292d],
                        [name: "Location A3", lon: -104.9903d, lat: 40.1892d]
                ]],
                [title: "Project Mid", sites: [
                        [name: "Location Mid", lon: -104.9803d, lat: 39.7492d]
                ]],
                [title: "Project B", sites: [
                        [name: "Location B1", lon: -104.9903d, lat: 39.7572d]
                ]],
                [title: "Project E", sites: [
                        [name: "Location E1", lon: -104.9903d, lat: 39.8472d]
                ]],
                [title: "Project C", sites: [
                        [name: "Location C1", lon: -104.9903d, lat: 39.8742d]
                ]],
                [title: "Project D", sites: [
                        [name: "Location D1", lon: -104.9903d, lat: 40.1892d]
                ]]
        ])

        List expectedEntries = [projA, projMid, projB, projE, projC]
        Set seededProjectIds = (expectedEntries + [projD]).collect { it.project.id().toString() } as Set

        when: "searching projects within 20km of Project A's closest location"
        def response = searchProjectsByLocation(includeCoordinates: includeCoordinates)
        List testResults = (response.body().content as List).findAll { (it.projectId as String) in seededProjectIds }
        boolean expectCoords = Boolean.TRUE.equals(includeCoordinates)

        then: "in-range projects return once sorted by distance with expected coordinate fields"
        verifyAll {
            response.status == HttpStatus.OK
            testResults.size() == expectedEntries.size()
            testResults.collect { it.projectId as String } == expectedEntries.collect { it.project.id().toString() }
            testResults.every { (it.distanceMeters as double) >= 0.0d }
            Math.abs((testResults[0].distanceMeters as double) - 0.0d) < 0.01d
            (testResults[1].distanceMeters as double) > 1300.0d && (testResults[1].distanceMeters as double) < 1500.0d
            (testResults[2].distanceMeters as double) > 1900.0d && (testResults[2].distanceMeters as double) < 2100.0d
            (0..<testResults.size() - 1).every { i ->
                (testResults[i].distanceMeters as double) < (testResults[i + 1].distanceMeters as double)
            }
            [testResults, expectedEntries].transpose().every { card, expected ->
                card.locationId == expected.locations[0].id().toString()
            }
            testResults.every { card ->
                card.containsKey("latitude") == expectCoords &&
                        card.containsKey("longitude") == expectCoords
            }
            !expectCoords || [testResults, expectedEntries].transpose().every { card, expected ->
                Math.abs((card.latitude as double) - (expected.sites[0].lat as double)) < 1e-6d &&
                        Math.abs((card.longitude as double) - (expected.sites[0].lon as double)) < 1e-6d
            }
        }

        where:
        label     | includeCoordinates
        "omitted" | null
        "false"   | false
        "true"    | true
    }

    @Unroll
    def "SEARCH BY LOCATION | filters by project status #status and active shift state #shiftActive"() {
        given: "an org with Project A in the tested status and Project B active"
        def (projA, projB) = createSearchProjects([
                [title: "Project A", status: ProjectStatus.valueOf(status), sites: [
                        [name: "Location A1", lon: -104.9903d, lat: 39.7572d, active: shiftActive],
                        [name: "Location A2", lon: -104.9903d, lat: 39.8292d, active: true]
                ]],
                [title: "Project B", sites: [
                        [name: "Location B1", lon: -104.9903d, lat: 39.7842d]
                ]]
        ])
        Set seededProjectIds = [projA.project.id().toString(), projB.project.id().toString()] as Set

        when: "searching projects by location via HTTP GET"
        def response = searchProjectsByLocation(asAdmin: true)
        List testResults = (response.body().content as List).findAll { (it.projectId as String) in seededProjectIds }
        List<String> expectedIds = expectedOrderNames.collect { name ->
            (name == 'A' ? projA : projB).project.id().toString()
        }

        then: "the result matches expected order and presence based on project status and shift validity"
        verifyAll {
            response.status == HttpStatus.OK
            testResults.collect { it.projectId as String } == expectedIds
        }

        where:
        status     | shiftActive | expectedOrderNames
        'ACTIVE'   | true        | ['A', 'B']
        'ACTIVE'   | false       | ['B', 'A']
        'DRAFT'    | true        | ['B']
        'PENDING'  | true        | ['B']
        'FLAGGED'  | true        | ['B']
        'REJECTED' | true        | ['B']
    }

    @Unroll
    def "SEARCH | should reject invalid coordinates: lon=#lon, lat=#lat, rad=#rad"(double lon, double lat, double rad) {
        when: "searching projects by location with invalid coordinates or radius via HTTP GET"
        searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: rad, asAdmin: true)

        then: "a 400 Bad Request exception is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        lon    | lat   | rad
        -190.0 | 0.0   | 1000.0
        195.0  | 0.0   | 1000.0
        0.0    | -95.0 | 1000.0
        0.0    | 95.0  | 1000.0
        0.0    | 0.0   | -1.0
        0.0    | 0.0   | 600000.0
    }

    def "SEARCH BY LOCATION | should return empty page when no projects exist within search radius"() {
        when: "searching in the middle of the Atlantic Ocean where zero projects exist via HTTP GET"
        def response = searchProjectsByLocation(lon: 0.0d, lat: 0.0d, radiusMeters: 1000.0d, asAdmin: true)

        then: "an empty Page is returned"
        def content = response.body().content as List
        verifyAll {
            response.status == HttpStatus.OK
            content.isEmpty()
        }
    }

    @Unroll
    def "SEARCH BY LOCATION | filters by #scenario"(
            String scenario,
            Map filterParams,
            List<String> expectedKeys
    ) {
        given: "four active projects at an isolated coordinate with distinct constraints and contributions"
        double lon = -107.8123d
        double lat = 37.9375d
        def (familyFriendly, youthExact, heavyGroup, unrestricted) = createSearchProjects([
                [
                        title         : "Family Friendly",
                        minAge        : 8,
                        maxGroupSize  : 10,
                        physicalDemand: PhysicalDemand.LOW,
                        contributions : [
                                [type: ContributionType.IN_PERSON, title: "Greeter"],
                                [type: ContributionType.DONATION, unit: AvailabilityUnit.ITEM, title: "Blankets"]
                        ],
                        sites         : [[name: "Site 1", lon: lon, lat: lat]]
                ],
                [
                        title         : "Youth Exact",
                        minAge        : 16,
                        maxGroupSize  : 4,
                        physicalDemand: PhysicalDemand.MODERATE,
                        contributions : [
                                [type: ContributionType.SKILL_BASED, unit: AvailabilityUnit.HOURS, title: "Tutor"]
                        ],
                        sites         : [[name: "Site 2", lon: lon, lat: lat + 0.001d]]
                ],
                [
                        title         : "Heavy Group",
                        minAge        : 18,
                        maxGroupSize  : 12,
                        physicalDemand: PhysicalDemand.HIGH,
                        contributions : [
                                [type: ContributionType.GROUP_PROJECT, title: "Trail Crew"]
                        ],
                        sites         : [[name: "Site 3", lon: lon, lat: lat + 0.002d]]
                ],
                [
                        title         : "Unrestricted",
                        minAge        : null,
                        maxGroupSize  : null,
                        physicalDemand: null,
                        contributions : [
                                [type: ContributionType.EVENT_SUPPORT, title: "Check-in"]
                        ],
                        sites         : [[name: "Site 4", lon: lon, lat: lat + 0.003d]]
                ]
        ])
        Map byKey = [
                familyFriendly: familyFriendly.project.id().toString(),
                youthExact    : youthExact.project.id().toString(),
                heavyGroup    : heavyGroup.project.id().toString(),
                unrestricted  : unrestricted.project.id().toString()
        ]
        Set seededIds = byKey.values() as Set

        when: "searching with #scenario"
        def response = searchProjectsByLocation([lon: lon, lat: lat, radiusMeters: 2000.0d] + filterParams)
        List matching = (response.body().content as List).findAll { (it.projectId as String) in seededIds }

        then: "only the expected projects match"
        verifyAll {
            response.status == HttpStatus.OK
            matching.collect { it.projectId as String } == expectedKeys.collect { byKey[it] }
        }

        where:
        scenario                                | filterParams                                                                                                                    | expectedKeys
        "contributionType IN_PERSON"            | [contributionType: "IN_PERSON"]                                                                                                 | ["familyFriendly"]
        "contributionType DONATION"             | [contributionType: "DONATION"]                                                                                                  | ["familyFriendly"]
        "contributionType SKILL_BASED"          | [contributionType: "SKILL_BASED"]                                                                                               | ["youthExact"]
        "contributionType GROUP_PROJECT"        | [contributionType: "GROUP_PROJECT"]                                                                                             | ["heavyGroup"]
        "minAge exact boundary 16"              | [minAge: 16]                                                                                                                    | ["familyFriendly", "youthExact", "unrestricted"]
        "minAge below 16 (15)"                  | [minAge: 15]                                                                                                                    | ["familyFriendly", "unrestricted"]
        "minAge below all limits (7)"           | [minAge: 7]                                                                                                                     | ["unrestricted"]
        "maxGroupSize exact boundary 4"         | [maxGroupSize: 4]                                                                                                               | ["familyFriendly", "youthExact", "heavyGroup", "unrestricted"]
        "maxGroupSize above 4 (5)"              | [maxGroupSize: 5]                                                                                                               | ["familyFriendly", "heavyGroup", "unrestricted"]
        "maxGroupSize above 10 (11)"            | [maxGroupSize: 11]                                                                                                              | ["heavyGroup", "unrestricted"]
        "physicalDemand LOW"                    | [physicalDemand: "LOW"]                                                                                                         | ["familyFriendly"]
        "physicalDemand MODERATE"               | [physicalDemand: "MODERATE"]                                                                                                    | ["youthExact"]
        "combined filters matching one project" | [contributionType: "IN_PERSON", minAge: 12, maxGroupSize: 6, physicalDemand: "LOW"]                                             | ["familyFriendly"]
        "combined filters matching none"        | [contributionType: "IN_PERSON", minAge: 12, maxGroupSize: 6, physicalDemand: "HIGH"]                                            | []
    }

    def "SEARCH BY LOCATION | projects with multiple contributions appear once with accurate totalSize and totalPages"() {
        given: "three active projects with multiple contributions at an isolated coordinate"
        double lon = -107.6098d
        double lat = 37.9080d
        def (p1, p2, p3) = createSearchProjects([
                [
                        title        : "Multi Contrib 1",
                        contributions: [
                                [type: ContributionType.IN_PERSON, title: "Shift Lead"],
                                [type: ContributionType.DONATION, unit: AvailabilityUnit.ITEM, title: "Tools"],
                                [type: ContributionType.GROUP_PROJECT, title: "Team Build"]
                        ],
                        sites        : [[name: "MC Site 1", lon: lon, lat: lat]]
                ],
                [
                        title        : "Multi Contrib 2",
                        contributions: [
                                [type: ContributionType.IN_PERSON, title: "Helper"],
                                [type: ContributionType.SKILL_BASED, unit: AvailabilityUnit.HOURS, title: "Design"]
                        ],
                        sites        : [[name: "MC Site 2", lon: lon, lat: lat + 0.001d]]
                ],
                [
                        title        : "Multi Contrib 3",
                        contributions: [
                                [type: ContributionType.IN_PERSON, title: "Packer"]
                        ],
                        sites        : [[name: "MC Site 3", lon: lon, lat: lat + 0.002d]]
                ]
        ])

        when: "paging through matching results with size 2"
        def page0 = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 2000.0d, contributionType: "IN_PERSON", size: 2, page: 0)
        def page1 = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 2000.0d, contributionType: "IN_PERSON", size: 2, page: 1)
        Page servicePage0 = projectService.searchByLocation(
                spatialMappingService.toPoint(lon, lat),
                2000.0d,
                ContributionType.IN_PERSON,
                null,
                null,
                null,
                false,
                Pageable.from(0, 2)
        )

        then: "each project appears once and totalSize and totalPages are exact"
        List page0Cards = page0.body().content as List
        List page1Cards = page1.body().content as List
        List allIds = (page0Cards + page1Cards).collect { it.projectId as String }
        verifyAll {
            page0.status == HttpStatus.OK
            page1.status == HttpStatus.OK
            page0.body().totalSize == 3
            page1.body().totalSize == 3
            servicePage0.totalSize == 3
            servicePage0.totalPages == 2
            page0Cards.size() == 2
            page1Cards.size() == 1
            allIds == [p1.project.id().toString(), p2.project.id().toString(), p3.project.id().toString()]
            (page0Cards[0].contributions as List).size() == 3
            (page0Cards[1].contributions as List).size() == 2
            (page1Cards[0].contributions as List).size() == 1
        }
    }

    @Unroll
    def "SEARCH | rejects invalid filter values on #endpoint for #scenario"(
            String endpoint,
            String scenario,
            Map filterParams
    ) {
        when: "calling #endpoint with invalid #scenario"
        if (endpoint == "/projects/search-by-location") {
            searchProjectsByLocation([lon: -104.9903d, lat: 39.7392d, radiusMeters: 1000.0d] + filterParams)
        } else {
            searchRemoteProjects(filterParams)
        }

        then: "400 Bad Request is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        endpoint                      | scenario                    | filterParams
        "/projects/search-by-location" | "invalid contributionType"  | [contributionType: "NOT_A_TYPE"]
        "/projects/search-by-location" | "invalid physicalDemand"    | [physicalDemand: "EXTREME"]
        "/projects/search-by-location" | "negative minAge"           | [minAge: -1]
        "/projects/search-by-location" | "zero maxGroupSize"         | [maxGroupSize: 0]
        "/projects/search-by-location" | "negative maxGroupSize"     | [maxGroupSize: -2]
        "/projects/remote"             | "invalid contributionType"  | [contributionType: "NOT_A_TYPE"]
        "/projects/remote"             | "invalid physicalDemand"    | [physicalDemand: "EXTREME"]
        "/projects/remote"             | "negative minAge"           | [minAge: -1]
        "/projects/remote"             | "zero maxGroupSize"         | [maxGroupSize: 0]
        "/projects/remote"             | "negative maxGroupSize"     | [maxGroupSize: -2]
    }

    def "SEARCH BY LOCATION | returns enriched card fields including org summary, imageUrl, slug, constraints, contributions, and remainingSpots"() {
        given: "active projects with capacity, signups, unlimited capacity, and contributions"
        double lon = -107.3728d
        double lat = 37.9975d
        String suffix = UUID.randomUUID().toString().take(8)
        def org = dataBuilder.organization()
                .withName("Enriched Org ${suffix}")
                .withWebsiteUrl("https://enriched-${suffix}.example.org")
                .asPublic()
                .verified()
                .persist()
        def (cappedProj, fullProj, unlimitedProj) = createSearchProjects([org: org], [
                [
                        title         : "Capped Enriched ${suffix}",
                        slug          : "capped-enriched-${suffix}",
                        imageUrl      : "https://cdn.example.org/capped-${suffix}.png",
                        minAge        : 14,
                        maxGroupSize  : 8,
                        physicalDemand: PhysicalDemand.MODERATE,
                        contributions : [
                                [type: ContributionType.IN_PERSON, unit: AvailabilityUnit.SPOT, title: "Food Sorter", description: "Sort pantry items"]
                        ],
                        sites         : [[
                                name    : "Capped Hub",
                                lon     : lon,
                                lat     : lat,
                                capacity: 5,
                                signups : [
                                        [status: "REGISTERED"],
                                        [status: "ATTENDED"],
                                        [status: "CANCELLED"],
                                        [status: "REGISTERED", deletedUser: true]
                                ]
                        ]]
                ],
                [
                        title        : "Full Enriched ${suffix}",
                        slug         : "full-enriched-${suffix}",
                        contributions: [],
                        sites        : [[
                                name    : "Full Hub",
                                lon     : lon,
                                lat     : lat + 0.001d,
                                capacity: 1,
                                signups : [
                                        [status: "REGISTERED"],
                                        [status: "ATTENDED"]
                                ]
                        ]]
                ],
                [
                        title: "Unlimited Enriched ${suffix}",
                        slug : "unlimited-enriched-${suffix}",
                        sites: [[
                                name    : "Unlimited Hub",
                                lon     : lon,
                                lat     : lat + 0.002d,
                                capacity: null
                        ]]
                ]
        ])

        when: "searching by location"
        def response = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 2000.0d, includeCoordinates: false)
        List cards = response.body().content as List
        Map cappedCard = cards.find { it.projectId == cappedProj.project.id().toString() }
        Map fullCard = cards.find { it.projectId == fullProj.project.id().toString() }
        Map unlimitedCard = cards.find { it.projectId == unlimitedProj.project.id().toString() }

        then: "all enriched card fields and remainingSpots calculations are accurate"
        verifyAll {
            response.status == HttpStatus.OK
            cappedCard != null
            cappedCard.projectTitle == "Capped Enriched ${suffix}"
            cappedCard.slug == "capped-enriched-${suffix}"
            cappedCard.imageUrl == "https://cdn.example.org/capped-${suffix}.png"
            cappedCard.organization?.id == org.id().toString()
            cappedCard.organization?.name == org.name()
            cappedCard.organization?.websiteUrl == org.websiteUrl()
            cappedCard.locationId == cappedProj.locations[0].id().toString()
            cappedCard.locationName == "Capped Hub"
            cappedCard.nextShiftStart != null
            cappedCard.nextShiftCapacity == 5
            cappedCard.remainingSpots == 3
            cappedCard.minAge == 14
            cappedCard.maxGroupSize == 8
            cappedCard.physicalDemand == "MODERATE"
            (cappedCard.contributions as List).size() == 1
            cappedCard.contributions[0].id != null
            cappedCard.contributions[0].contributionType == "IN_PERSON"
            cappedCard.contributions[0].availabilityUnit == "SPOT"
            cappedCard.contributions[0].title == "Food Sorter"
            cappedCard.contributions[0].description == "Sort pantry items"

            fullCard != null
            fullCard.nextShiftCapacity == 1
            fullCard.remainingSpots == 0
            fullCard.containsKey("contributions")
            (fullCard.contributions as List).isEmpty()

            unlimitedCard != null
            unlimitedCard.nextShiftCapacity == null
            unlimitedCard.remainingSpots == null
        }
    }

    @Unroll
    def "SEARCH | hides non-active, deleted, and restricted-org projects from #endpoint even when matching filters"(String endpoint) {
        given: "one visible active project and hidden projects covering non-active statuses, soft delete, and restricted org states"
        double lon = -107.1234d
        double lat = 37.8123d
        def visibleOrg = dataBuilder.organization().withName("Visible Search Org").asPublic().verified().persist()
        def restrictedOrgs = ["private", "unverified", "pending_review", "suspended", "revoked", "expired"].collectEntries { mode ->
            [(mode): dataBuilder.organization().withName("Restricted ${mode} Org").withRestrictedMode(mode).persist()]
        }
        Map baseAttrs = [
                minAge        : 10,
                maxGroupSize  : 10,
                physicalDemand: PhysicalDemand.LOW,
                contributions : [[type: ContributionType.REMOTE, title: "Remote Helper"]]
        ]
        List specs = [
                baseAttrs + [title: "Visible Project", org: visibleOrg, status: ACTIVE, sites: [[lon: lon, lat: lat]], virtualShifts: [[plusDays: 1]]],
                baseAttrs + [title: "Draft Project", org: visibleOrg, status: DRAFT, sites: [[lon: lon, lat: lat]], virtualShifts: [[plusDays: 1]]],
                baseAttrs + [title: "Pending Project", org: visibleOrg, status: PENDING, sites: [[lon: lon, lat: lat]], virtualShifts: [[plusDays: 1]]],
                baseAttrs + [title: "Flagged Project", org: visibleOrg, status: ProjectStatus.FLAGGED, sites: [[lon: lon, lat: lat]], virtualShifts: [[plusDays: 1]]],
                baseAttrs + [title: "Rejected Project", org: visibleOrg, status: ProjectStatus.REJECTED, sites: [[lon: lon, lat: lat]], virtualShifts: [[plusDays: 1]]],
                baseAttrs + [title: "Deleted Project", org: visibleOrg, status: ACTIVE, deleted: true, sites: [[lon: lon, lat: lat]], virtualShifts: [[plusDays: 1]]]
        ] + restrictedOrgs.collect { mode, restrictedOrg ->
            baseAttrs + [title: "Hidden ${mode} Org Project", org: restrictedOrg, status: ACTIVE, sites: [[lon: lon, lat: lat]], virtualShifts: [[plusDays: 1]]]
        }
        List created = createSearchProjects(specs)
        String visibleId = created[0].project.id().toString()
        Set hiddenIds = created.drop(1).collect { it.project.id().toString() } as Set

        when: "querying #endpoint with matching filters"
        Map filterParams = [
                contributionType: "REMOTE",
                minAge          : 18,
                maxGroupSize    : 2,
                physicalDemand  : "LOW"
        ]
        def response = endpoint == "/projects/search-by-location"
                ? searchProjectsByLocation([lon: lon, lat: lat, radiusMeters: 2000.0d] + filterParams)
                : searchRemoteProjects(filterParams)
        List cards = response.body().content as List
        List returnedIds = cards.collect { it.projectId as String }

        then: "only the visible active project from the public verified org is returned"
        verifyAll {
            response.status == HttpStatus.OK
            returnedIds.contains(visibleId)
            returnedIds.every { !(it in hiddenIds) }
            endpoint != "/projects/search-by-location" || response.body().totalSize == 1
        }

        where:
        endpoint << ["/projects/search-by-location", "/projects/remote"]
    }

    def "READ | public listing search returns enriched fields while hiding non-active and deleted projects"() {
        given: "an active project and non-active or soft-deleted projects sharing the same title"
        String suffix = UUID.randomUUID().toString().take(8)
        String sharedTitle = "Public Enriched Listing ${suffix}"
        def org = dataBuilder.organization().withName("Public Listing Org ${suffix}").asPublic().verified().persist()
        def activeProject = dataBuilder.project()
                .forOrg(org)
                .withTitle(sharedTitle)
                .withDescription("Active project description with at least twenty chars.")
                .withStatus(ACTIVE)
                .withImageUrl("https://cdn.example.org/listing-${suffix}.png")
                .withSlug("listing-${suffix}")
                .withMinAge(12)
                .withMaxGroupSize(6)
                .withPhysicalDemand(PhysicalDemand.LOW)
                .withContribution(ContributionType.DONATION, AvailabilityUnit.ITEM, "Winter Coats", "Clean coats")
                .persist()
        [DRAFT, PENDING, ProjectStatus.FLAGGED, ProjectStatus.REJECTED].each { hiddenStatus ->
            dataBuilder.project()
                    .forOrg(org)
                    .withTitle(sharedTitle)
                    .withDescription("Hidden status project description with at least twenty chars.")
                    .withStatus(hiddenStatus)
                    .persist()
        }
        dataBuilder.project()
                .forOrg(org)
                .withTitle(sharedTitle)
                .withDescription("Soft deleted project description with at least twenty chars.")
                .withStatus(ACTIVE)
                .deleted()
                .persist()

        when: "an anonymous visitor searches GET /projects by title"
        String uri = UriBuilder.of("/projects").queryParam("title", sharedTitle).build().toString()
        def response = client.exchange(HttpRequest.GET(uri), Map)
        List content = response.body().content as List

        then: "only the active non-deleted project is returned with enriched fields"
        verifyAll {
            response.status == HttpStatus.OK
            content.size() == 1
            content[0].id == activeProject.id().toString()
            content[0].imageUrl == "https://cdn.example.org/listing-${suffix}.png"
            content[0].slug == "listing-${suffix}"
            content[0].minAge == 12
            content[0].maxGroupSize == 6
            content[0].physicalDemand == "LOW"
            (content[0].contributions as List).size() == 1
            content[0].contributions[0].contributionType == "DONATION"
            content[0].contributions[0].availabilityUnit == "ITEM"
            content[0].contributions[0].title == "Winter Coats"
        }
    }

    def "SEARCH REMOTE | returns remote and virtual projects without inflating local radius counts and respects filters"() {
        given: "remote-only, virtual-shift, hybrid, expired-virtual, and local-only projects"
        double lon = -107.8801d
        double lat = 37.2753d
        def baselineRemoteTotal = searchRemoteProjects(size: 1).body().totalSize as long
        def (remoteContribOnly, virtualShiftOnly, hybridProj, hybridPhysicalOnly, pastVirtualOnly, localOnly) = createSearchProjects([
                [
                        title         : "Remote Contrib Only",
                        minAge        : 12,
                        maxGroupSize  : 8,
                        physicalDemand: PhysicalDemand.LOW,
                        contributions : [[type: ContributionType.REMOTE, unit: AvailabilityUnit.HOURS, title: "Phone Outreach"]]
                ],
                [
                        title         : "Virtual Shift Only",
                        minAge        : 16,
                        maxGroupSize  : 4,
                        physicalDemand: PhysicalDemand.MODERATE,
                        contributions : [[type: ContributionType.SKILL_BASED, unit: AvailabilityUnit.HOURS, title: "Mentoring"]],
                        virtualShifts : [[plusDays: 2, capacity: 6, signups: [[status: "REGISTERED"]]]]
                ],
                [
                        title         : "Hybrid Project",
                        minAge        : 18,
                        maxGroupSize  : 10,
                        physicalDemand: PhysicalDemand.LOW,
                        contributions : [
                                [type: ContributionType.IN_PERSON, title: "Warehouse"],
                                [type: ContributionType.REMOTE, title: "Dispatch"]
                        ],
                        sites         : [[name: "Durango Site", lon: lon, lat: lat, capacity: 10]],
                        virtualShifts : [[plusDays: 3, capacity: 4]]
                ],
                [
                        title        : "Hybrid Physical Only",
                        contributions: [
                                [type: ContributionType.IN_PERSON, title: "Warehouse"],
                                [type: ContributionType.REMOTE, title: "Dispatch"]
                        ],
                        sites        : [[name: "Durango Physical Only Site", lon: lon, lat: lat + 0.002d, capacity: 12]]
                ],
                [
                        title        : "Past Virtual Only",
                        contributions: [[type: ContributionType.IN_PERSON, title: "Past"]],
                        virtualShifts: [[active: false]]
                ],
                [
                        title         : "Local Physical Only",
                        minAge        : 12,
                        maxGroupSize  : 8,
                        physicalDemand: PhysicalDemand.LOW,
                        contributions : [[type: ContributionType.IN_PERSON, title: "Trail Crew"]],
                        sites         : [[name: "Local Site", lon: lon, lat: lat + 0.001d, capacity: 8]]
                ]
        ])
        Set seededIds = [
                remoteContribOnly,
                virtualShiftOnly,
                hybridProj,
                hybridPhysicalOnly,
                pastVirtualOnly,
                localOnly
        ].collect { it.project.id().toString() } as Set

        when: "querying /projects/remote and /projects/search-by-location"
        def remoteAll = searchRemoteProjects(size: 100)
        def remoteLowFiltered = searchRemoteProjects(contributionType: "REMOTE", minAge: 18, maxGroupSize: 5, physicalDemand: "LOW")
        def remoteVirtualFiltered = searchRemoteProjects(contributionType: "SKILL_BASED", minAge: 16, maxGroupSize: 4, physicalDemand: "MODERATE")
        def localResponse = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 2000.0d)

        List remoteAllSeeded = (remoteAll.body().content as List).findAll { (it.projectId as String) in seededIds }
        Map remoteOnlyCard = remoteAllSeeded.find { it.projectId == remoteContribOnly.project.id().toString() }
        Map virtualCard = remoteAllSeeded.find { it.projectId == virtualShiftOnly.project.id().toString() }
        Map hybridRemoteCard = remoteAllSeeded.find { it.projectId == hybridProj.project.id().toString() }
        Map hybridPhysicalOnlyCard = remoteAllSeeded.find { it.projectId == hybridPhysicalOnly.project.id().toString() }
        List localIds = (localResponse.body().content as List).collect { it.projectId as String }

        then: "remote projects match /projects/remote with enriched fields and never inflate local radius counts"
        verifyAll {
            remoteAll.status == HttpStatus.OK
            remoteAll.body().totalSize == baselineRemoteTotal + 4
            remoteAllSeeded.collect { it.projectId as String } as Set == [
                    remoteContribOnly.project.id().toString(),
                    virtualShiftOnly.project.id().toString(),
                    hybridProj.project.id().toString(),
                    hybridPhysicalOnly.project.id().toString()
            ] as Set

            remoteOnlyCard != null
            remoteOnlyCard.locationId == null
            remoteOnlyCard.locationName == null
            remoteOnlyCard.nextShiftStart == null
            remoteOnlyCard.nextShiftCapacity == null
            remoteOnlyCard.remainingSpots == null
            !remoteOnlyCard.containsKey("distanceMeters")
            !remoteOnlyCard.containsKey("latitude")
            !remoteOnlyCard.containsKey("longitude")

            virtualCard != null
            virtualCard.nextShiftStart != null
            virtualCard.nextShiftCapacity == 6
            virtualCard.remainingSpots == 5

            hybridRemoteCard != null
            hybridRemoteCard.nextShiftCapacity == 4
            hybridRemoteCard.remainingSpots == 4

            hybridPhysicalOnlyCard != null
            hybridPhysicalOnlyCard.locationId == null
            hybridPhysicalOnlyCard.locationName == null
            hybridPhysicalOnlyCard.nextShiftStart == null
            hybridPhysicalOnlyCard.nextShiftCapacity == null
            hybridPhysicalOnlyCard.remainingSpots == null

            (remoteLowFiltered.body().content as List).findAll { (it.projectId as String) in seededIds }
                    .collect { it.projectId as String } as Set == [
                    remoteContribOnly.project.id().toString(),
                    hybridProj.project.id().toString()
            ] as Set
            (remoteVirtualFiltered.body().content as List).findAll { (it.projectId as String) in seededIds }
                    .collect { it.projectId as String } == [virtualShiftOnly.project.id().toString()]

            localResponse.status == HttpStatus.OK
            localResponse.body().totalSize == 3
            localIds == [
                    hybridProj.project.id().toString(),
                    localOnly.project.id().toString(),
                    hybridPhysicalOnly.project.id().toString()
            ]
        }
    }

    @Unroll
    def "SEARCH | #endpoint accepts client sort without crashing and normalizes #caseName pageable"(
            String endpoint,
            String caseName,
            Pageable requestedPageable,
            int expectedSize
    ) {
        given: "an active remote and local project"
        double lon = -104.9903d
        double lat = 39.7392d
        createSearchProjects([
                [
                        title        : "Normalized Search Project",
                        contributions: [[type: ContributionType.REMOTE, title: "Dispatch"]],
                        sites        : [[name: "Denver Site", lon: lon, lat: lat, capacity: 5]],
                        virtualShifts: [[plusDays: 1, capacity: 5]]
                ]
        ])

        when: "querying #endpoint via HTTP with sort=title,asc and oversized size=500"
        def httpResp = endpoint == "/projects/search-by-location"
                ? searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 5000.0d, sort: "title,asc", size: 500)
                : searchRemoteProjects(sort: "title,asc", size: 500)

        and: "calling the service method directly with #caseName pageable"
        Page servicePage = endpoint == "/projects/search-by-location"
                ? projectService.searchByLocation(
                        spatialMappingService.toPoint(lon, lat),
                        5000.0d,
                        null,
                        null,
                        null,
                        null,
                        false,
                        requestedPageable
                )
                : projectService.searchRemote(null, null, null, null, requestedPageable)

        then: "HTTP returns 200 OK with capped size and service normalizes pageable without sort"
        verifyAll {
            httpResp.status == HttpStatus.OK
            httpResp.body().pageable.size == 100
            servicePage.pageable.size == expectedSize
            servicePage.pageable.sort.orderBy.isEmpty()
        }

        where:
        endpoint                      | caseName            | requestedPageable                                             | expectedSize
        "/projects/search-by-location" | "unpaged"           | Pageable.unpaged()                                            | 20
        "/projects/search-by-location" | "oversized sorted"  | Pageable.from(0, 500, Sort.of(Sort.Order.asc("title")))       | 100
        "/projects/remote"             | "unpaged"           | Pageable.unpaged()                                            | 20
        "/projects/remote"             | "oversized sorted"  | Pageable.from(0, 500, Sort.of(Sort.Order.asc("title")))       | 100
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
        projectService.rejectProject(targetId, TestPersonas.DANIEL_COUNTY_DIRECTOR.id)

        then: "403 Forbidden is thrown"
        def err = thrown(HttpStatusException)
        err.status == HttpStatus.FORBIDDEN

        where:
        targetCase << ["missing", "deleted out-of-region"]
    }

    def "APPROVE | throws 401 Unauthorized when approving with a missing actor"() {
        when: "calling approveProject with a missing actor UUID"
        projectService.approveProject(UUID.randomUUID(), UUID.randomUUID())

        then: "401 Unauthorized is thrown"
        def approveErr = thrown(HttpStatusException)
        approveErr.status == HttpStatus.UNAUTHORIZED
    }

    def "REJECT | throws 401 Unauthorized when rejecting with a missing actor"() {
        when: "calling rejectProject with a missing actor UUID"
        projectService.rejectProject(UUID.randomUUID(), UUID.randomUUID())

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
        def request = createProjectRequest(org.id(), "Virtual Region Proj", "Description with at least twenty characters here.", STANDARD, DRAFT, regId)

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
        def createRequest = createProjectRequest(org.id(), "Initial Project", "Description with at least twenty characters here.", STANDARD, DRAFT, regId, [inLoc])
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", createRequest)), Project).body())

        when: "updating the project with locations outside the managing region without modifying managingRegion"
        def outLoc = new ProjectLocationRequest("Out Loc", "123 St", "Boulder", null, null, "US", -106.0, 41.0)
        def updateRequest = updateProjectRequest(org.id(), "Initial Project", "Description with at least twenty characters here.", STANDARD, regId, [outLoc])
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

        def createRequest = createProjectRequest(orgId, "Project with Region B", "Description with at least twenty characters here.", STANDARD, DRAFT, regBId)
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

        def createRequest = createProjectRequest(orgId, "Project with Region", "Description with at least twenty characters here.", STANDARD, DRAFT, regId)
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
        def createRequest = createProjectRequest(org1Id, "Active Alpha Shared Proj", "Description with at least twenty characters here.", STANDARD, ACTIVE, null, [denverLoc])
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", createRequest)), Project).body())
        dataBuilder.updateProjectStatus(saved.id(), ACTIVE)

        when: "reassigning to Org Beta which also encloses the location via HTTP PUT"
        def updateRequest = updateProjectRequest(org2Id, "Active Alpha Shared Proj", "Description with at least twenty characters here.", STANDARD, null, [denverLoc])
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

    /********** LIST / Draining Tests **********/

    def "LIST | should fully drain all projects sequentially using cursors"() {
        setup:
        def org = getRandomOrganization()
        (1..12).each { i ->
            def req = createProjectRequest(org.id(), "Cursor Drain Project ${String.format('%02d', i)}")
            track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", req)), Project).body())
        }
        Set<Project> allProjects = new LinkedHashSet<>()
        int pageSize = 5
        def pageable = CursoredPageable.from(pageSize, Sort.of(Sort.Order.asc("title")))

        def adminPrincipal = createPrincipal(TestPersonas.SARAH_ADMIN.id)

        when: "iterating through pages until no more data remains using projectController.getProjects as global admin"
        while (pageable != null) {
            CursoredPage<Project> page = projectController.getProjects(null, pageable, adminPrincipal)
            allProjects.addAll(page.content)
            pageable = page.hasNext() ? page.nextPageable() : null
        }

        then: "the collected set contains all non-deleted projects from the database"
        def totalCount = projectRepository.countByDeletedAtIsNull()
        verifyAll {
            allProjects.size() == totalCount
            allProjects.size() >= 12
        }
    }

    def "LIST | should support HTTP pagination on GET /projects"() {
        setup:
        def org = getRandomOrganization()
        (1..5).each { i ->
            def req = createProjectRequest(org.id(), "Http Paging Project ${i}")
            track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", req)), Project).body())
        }

        when: "querying projects via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/projects?size=5")), Map)

        then: "the response is 200 OK with content list"
        Map body = response.body()
        verifyAll {
            response.status == HttpStatus.OK
            body.content instanceof List
            body.content.size() >= 5
        }
    }

    /********** Security 401 Negative Tests **********/

    @Unroll
    def "Security | should reject unauthenticated request with 401 UNAUTHORIZED for #method #uri"(String method, String uri) {
        when: "sending unauthenticated request"
        HttpRequest<?> req
        switch (method) {
            case "GET":
                req = HttpRequest.GET(uri)
                break
            case "POST":
                req = HttpRequest.POST(uri, [title: "Test", description: "At least 20 chars in description"])
                break
            case "PUT":
                req = HttpRequest.PUT(uri, [title: "Test", description: "At least 20 chars in description"])
                break
            case "DELETE":
                req = HttpRequest.DELETE(uri)
                break
            default:
                throw new IllegalArgumentException("Unsupported method ${method}")
        }
        client.exchange(req)

        then: "a 401 UNAUTHORIZED exception is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED

        where:
        method   | uri
        "POST"   | "/projects"
        "PUT"    | "/projects/${UUID.randomUUID()}"
        "DELETE" | "/projects/${UUID.randomUUID()}"
        "PUT"    | "/projects/${UUID.randomUUID()}/status"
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
        "unaffiliated volunteer" | true              | HttpStatus.FORBIDDEN
    }

    def "UPDATE | should accept null organizationId and null locations when updating a project"() {
        given: "an existing draft project"
        def org = getRandomOrganization()
        def createRequest = createProjectRequest(org.id(), "Null Org Update Base", "Description with at least twenty characters here.", STANDARD, DRAFT, null, null, defaultBoundaries())
        Project saved = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", createRequest)), Project).body())

        and: "an update request with null organizationId and null locations"
        def updateRequest = new UpdateProjectRequest(
                null,
                null,
                "Updated Without Org Or Locations",
                "Updated description with at least twenty characters.",
                STANDARD,
                null,
                defaultBoundaries()
        )

        when: "updating via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${saved.id()}", updateRequest)), Project)
        Project updated = response.body()

        then: "the existing organization is preserved and title is updated"
        verifyAll {
            response.status == HttpStatus.OK
            updated.id() == saved.id()
            updated.organization().id() == org.id()
            updated.title() == "Updated Without Org Or Locations"
        }
    }

    def "UPDATE | should preserve existing locations and ACTIVE status when updating an ACTIVE physical project with null locations"() {
        given: "a region, verified org in that region, persisted location inside the region, and an ACTIVE physical project"
        Coordinate[] denverCoords = [
                new Coordinate(-105.1099, 39.7891),
                new Coordinate(-104.7432, 39.7912),
                new Coordinate(-104.7528, 39.6158),
                new Coordinate(-105.0536, 39.6137),
                new Coordinate(-105.1099, 39.7891)
        ]
        def region = dataBuilder.region()
                .withName("Null Locations Preserve Region")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(denverCoords))
                .persist()
        def org = dataBuilder.organization().withName("Preserve Loc Org").asPublic().verified().persist()
        dataBuilder.linkOrganizationToRegion(org, region)
        def loc = dataBuilder.location()
                .withName("Preserved Denver Loc")
                .withAddressLine("1600 Stout St")
                .withCity("Denver")
                .withStateProvince("CO")
                .withPostalCode("80202")
                .withCountryCode("US")
                .atPoint(-104.9903, 39.7392)
                .persist()
        def saved = dataBuilder.project()
                .forOrg(org)
                .withTitle("Active Physical Project")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(ACTIVE)
                .atLocation(loc)
                .persist()

        and: "an update request with null locations"
        def updateRequest = new UpdateProjectRequest(
                org.id(),
                null,
                "Updated Active Physical Title",
                "Updated description with at least twenty characters.",
                STANDARD,
                null,
                defaultBoundaries()
        )

        when: "updating via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${saved.id()}", updateRequest)), Project)
        Project updated = response.body()

        then: "existing locations are preserved and status remains ACTIVE"
        response.status == HttpStatus.OK
        verifyAll(updated) {
            status() == ACTIVE
            locations() != null
            locations().size() == 1
            locations()[0].id() == loc.id()
        }

        and: "GET /projects/{id} and database reflect the preserved location"
        def fetched = client.exchange(asGlobalAdmin(HttpRequest.GET("/projects/${saved.id()}")), Project).body()
        def dbProject = projectRepository.findById(saved.id()).orElse(null)
        verifyAll(fetched) {
            status() == ACTIVE
            locations() != null
            locations().size() == 1
            locations()[0].id() == loc.id()
        }
        verifyAll(dbProject) {
            it != null
            status() == ACTIVE
            locations() != null
            locations().size() == 1
            locations()[0].id() == loc.id()
        }
    }

    def "UPDATE | should clear locations and demote ACTIVE physical project to PENDING when locations is empty list"() {
        given: "a region, verified org in that region, persisted location inside the region, and an ACTIVE physical project"
        Coordinate[] denverCoords = [
                new Coordinate(-105.1099, 39.7891),
                new Coordinate(-104.7432, 39.7912),
                new Coordinate(-104.7528, 39.6158),
                new Coordinate(-105.0536, 39.6137),
                new Coordinate(-105.1099, 39.7891)
        ]
        def region = dataBuilder.region()
                .withName("Empty Locations Demote Region")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(denverCoords))
                .persist()
        def org = dataBuilder.organization().withName("Demote Empty Loc Org").asPublic().verified().persist()
        dataBuilder.linkOrganizationToRegion(org, region)
        def loc = dataBuilder.location()
                .withName("Cleared Denver Loc")
                .withAddressLine("1600 Stout St")
                .withCity("Denver")
                .withStateProvince("CO")
                .withPostalCode("80202")
                .withCountryCode("US")
                .atPoint(-104.9903, 39.7392)
                .persist()
        def saved = dataBuilder.project()
                .forOrg(org)
                .withTitle("Active Physical To Clear")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(ACTIVE)
                .atLocation(loc)
                .persist()

        and: "an update request with an explicit empty locations list"
        def updateRequest = new UpdateProjectRequest(
                org.id(),
                null,
                "Updated Active Physical Cleared",
                "Updated description with at least twenty characters.",
                STANDARD,
                [],
                defaultBoundaries()
        )

        when: "updating via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${saved.id()}", updateRequest)), Project)
        Project updated = response.body()

        then: "locations are cleared and status transitions to PENDING"
        response.status == HttpStatus.OK
        verifyAll(updated) {
            status() == PENDING
            locations() != null
            locations().isEmpty()
        }

        and: "GET /projects/{id} and database reflect the cleared locations"
        def fetched = client.exchange(asGlobalAdmin(HttpRequest.GET("/projects/${saved.id()}")), Project).body()
        def dbProject = projectRepository.findById(saved.id()).orElse(null)
        verifyAll(fetched) {
            status() == PENDING
            locations() != null
            locations().isEmpty()
        }
        verifyAll(dbProject) {
            it != null
            status() == PENDING
            locations() != null
            locations().isEmpty()
        }
    }

    def "UPDATE | should persist and replace locations in PostgreSQL when updating a project with new locations"() {
        given: "a region, verified org in that region, persisted initial location, and an ACTIVE physical project"
        Coordinate[] denverCoords = [
                new Coordinate(-105.1099, 39.7891),
                new Coordinate(-104.7432, 39.7912),
                new Coordinate(-104.7528, 39.6158),
                new Coordinate(-105.0536, 39.6137),
                new Coordinate(-105.1099, 39.7891)
        ]
        def region = dataBuilder.region()
                .withName("Replace Locations Region")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(denverCoords))
                .persist()
        def org = dataBuilder.organization().withName("Replace Loc Org").asPublic().verified().persist()
        dataBuilder.linkOrganizationToRegion(org, region)
        def oldLoc = dataBuilder.location()
                .withName("Old Denver Loc")
                .withAddressLine("1600 Stout St")
                .withCity("Denver")
                .withStateProvince("CO")
                .withPostalCode("80202")
                .withCountryCode("US")
                .atPoint(-104.9903, 39.7392)
                .persist()
        def saved = dataBuilder.project()
                .forOrg(org)
                .withTitle("Active Physical To Replace")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(ACTIVE)
                .atLocation(oldLoc)
                .persist()

        and: "an update request with a new in-region location"
        def newLocReq = new ProjectLocationRequest(
                "New Denver Loc",
                "1700 Lincoln St",
                "Denver",
                "CO",
                "80203",
                "US",
                -104.9850,
                39.7435
        )
        def updateRequest = new UpdateProjectRequest(
                org.id(),
                null,
                "Updated With New Location",
                "Updated description with at least twenty characters.",
                STANDARD,
                [newLocReq],
                defaultBoundaries()
        )

        when: "updating via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${saved.id()}", updateRequest)), Project)
        Project updated = response.body()

        then: "the new location is persisted with a generated ID and replaces the old location"
        response.status == HttpStatus.OK
        verifyAll(updated) {
            locations() != null
            locations().size() == 1
            locations()[0].id() != null
            locations()[0].id() != oldLoc.id()
            locations()[0].name() == "New Denver Loc"
        }

        and: "GET /projects/{id} and database reflect only the new location"
        def fetched = client.exchange(asGlobalAdmin(HttpRequest.GET("/projects/${saved.id()}")), Project).body()
        def dbProject = projectRepository.findById(saved.id()).orElse(null)
        verifyAll(fetched) {
            locations() != null
            locations().size() == 1
            locations()[0].id() == updated.locations()[0].id()
            locations()[0].name() == "New Denver Loc"
        }
        verifyAll(dbProject) {
            it != null
            locations() != null
            locations().size() == 1
            locations()[0].id() == updated.locations()[0].id()
            locations()[0].name() == "New Denver Loc"
        }
    }

    @Unroll
    def "UPDATE | inline project location #scenario persists timezone #expectedTimezone"() {
        given: "an active project with an existing Denver location"
        def org = getRandomOrganization()
        def oldLoc = dataBuilder.location()
                .withName("Old TZ Loc")
                .withAddressLine("1600 Stout St")
                .withCity("Denver")
                .withStateProvince("CO")
                .withPostalCode("80202")
                .withCountryCode("US")
                .atPoint(-104.9903, 39.7392)
                .persist()
        def saved = dataBuilder.project()
                .forOrg(org)
                .withTitle("Update Inline TZ Project ${faker.number().digits(5)}")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(ACTIVE)
                .atLocation(oldLoc)
                .persist()

        and: "an update request with a new inline location"
        def newLocReq = new ProjectLocationRequest(
                "Updated Inline Loc",
                "100 Main St",
                city,
                state,
                postalCode,
                countryCode,
                longitude,
                latitude,
                requestedTimezone
        )
        def updateRequest = new UpdateProjectRequest(
                org.id(),
                null,
                "Updated Inline TZ Title",
                "Updated description with at least twenty characters.",
                STANDARD,
                [newLocReq],
                defaultBoundaries()
        )

        when: "updating the project via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${saved.id()}", updateRequest)), Project)
        Project updated = response.body()

        then: "the updated location returns and persists the expected timezone"
        def fetched = client.exchange(asGlobalAdmin(HttpRequest.GET("/projects/${saved.id()}")), Project).body()
        def dbProject = projectRepository.findById(saved.id()).orElse(null)
        verifyAll {
            response.status == HttpStatus.OK
            updated.locations() != null
            updated.locations().size() == 1
            updated.locations()[0].id() != null
            updated.locations()[0].timezone() == expectedTimezone
            fetched.locations().size() == 1
            fetched.locations()[0].timezone() == expectedTimezone
            dbProject != null
            dbProject.locations().size() == 1
            dbProject.locations()[0].timezone() == expectedTimezone
        }

        where:
        scenario                                      | city      | state | postalCode | countryCode | longitude  | latitude | requestedTimezone || expectedTimezone
        "inside Chicago boundary without fallback"    | "Chicago" | "IL"  | "60601"    | "US"        | -87.6298d  | 41.8781d | null              || "America/Chicago"
        "outside boundaries with explicit fallback"   | "London"  | null  | "SW1A 2AA" | "GB"        | -0.1276d   | 51.5072d | "Europe/London"   || "Europe/London"
        "outside boundaries without fallback"         | "London"  | null  | "SW1A 2AA" | "GB"        | -0.1276d   | 51.5072d | null              || null
        "inside Denver boundary overrides fallback"   | "Denver"  | "CO"  | "80202"    | "US"        | -104.9850d | 39.7435d | "America/Chicago" || "America/Denver"
    }

    def "UPDATE | should prevent REGION_AGENT from approving project after clearing locations to empty list"() {
        given: "a region with a REGION_AGENT, verified org, in-region location, and an ACTIVE physical project"
        Coordinate[] denverCoords = [
                new Coordinate(-105.1099, 39.7891),
                new Coordinate(-104.7432, 39.7912),
                new Coordinate(-104.7528, 39.6158),
                new Coordinate(-105.0536, 39.6137),
                new Coordinate(-105.1099, 39.7891)
        ]
        def region = dataBuilder.region()
                .withName("Agent Bypass Guard Region")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(denverCoords))
                .persist()
        dataBuilder.regionUser().asRegionAgent(TestPersonas.CONNIE_COUNTY_AGENT, region).persist()
        def org = dataBuilder.organization().withName("Agent Bypass Guard Org").asPublic().verified().persist()
        dataBuilder.linkOrganizationToRegion(org, region)
        def loc = dataBuilder.location()
                .withName("Cleared Guard Loc")
                .withAddressLine("1600 Stout St")
                .withCity("Denver")
                .withStateProvince("CO")
                .withPostalCode("80202")
                .withCountryCode("US")
                .atPoint(-104.9903, 39.7392)
                .persist()
        def saved = dataBuilder.project()
                .forOrg(org)
                .withTitle("Active Physical Guard")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(ACTIVE)
                .atLocation(loc)
                .persist()

        and: "locations are cleared to [] via PUT, demoting the project to PENDING"
        def clearRequest = new UpdateProjectRequest(
                org.id(),
                null,
                "Cleared Guard Project",
                "Updated description with at least twenty characters.",
                STANDARD,
                [],
                defaultBoundaries()
        )
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${saved.id()}", clearRequest)), Project)

        when: "the REGION_AGENT attempts to approve the now-virtual PENDING project"
        client.exchange(asRegionAgent(HttpRequest.PUT("/projects/${saved.id()}/status", ""), TestPersonas.CONNIE_COUNTY_AGENT), Project)

        then: "403 Forbidden is thrown because project_locations was cleared in PostgreSQL"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.FORBIDDEN
    }

    def "UPDATE | should reject REGION_AGENT moving an ACTIVE project outside their assigned region"() {
        given: "Denver and Boulder regions, a statewide verified org in both, and a Denver REGION_AGENT"
        Coordinate[] denverCoords = [
                new Coordinate(-105.1099, 39.7891),
                new Coordinate(-104.7432, 39.7912),
                new Coordinate(-104.7528, 39.6158),
                new Coordinate(-105.0536, 39.6137),
                new Coordinate(-105.1099, 39.7891)
        ]
        def denverRegion = dataBuilder.region()
                .withName("Denver Agent Move Guard Region")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(denverCoords))
                .persist()
        Coordinate[] boulderCoords = [
                new Coordinate(-105.35, 39.95),
                new Coordinate(-105.15, 39.95),
                new Coordinate(-105.15, 40.10),
                new Coordinate(-105.35, 40.10),
                new Coordinate(-105.35, 39.95)
        ]
        def boulderRegion = dataBuilder.region()
                .withName("Boulder Agent Move Guard Region")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(boulderCoords))
                .persist()
        dataBuilder.regionUser().asRegionAgent(TestPersonas.CONNIE_COUNTY_AGENT, denverRegion).persist()

        def statewideOrg = dataBuilder.organization().withName("Statewide Multi-Region Org").asPublic().verified().persist()
        dataBuilder.linkOrganizationToRegion(statewideOrg, denverRegion)
        dataBuilder.linkOrganizationToRegion(statewideOrg, boulderRegion)

        def denverLoc = dataBuilder.location()
                .withName("Denver In-Region Loc")
                .withAddressLine("1600 Stout St")
                .withCity("Denver")
                .withStateProvince("CO")
                .withPostalCode("80202")
                .withCountryCode("US")
                .atPoint(-104.9903, 39.7392)
                .persist()
        def saved = dataBuilder.project()
                .forOrg(statewideOrg)
                .withTitle("Active Denver Project")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(ACTIVE)
                .atLocation(denverLoc)
                .persist()

        and: "an update request replacing the location with Boulder coordinates outside Denver"
        def boulderLocReq = new ProjectLocationRequest(
                "Boulder Out-of-Region Loc",
                "123 Pearl St",
                "Boulder",
                "CO",
                "80302",
                "US",
                -105.2705,
                40.0150
        )
        def moveRequest = updateProjectRequest(
                statewideOrg.id(),
                "Moved Out of Region",
                "Updated description with at least twenty characters.",
                STANDARD,
                null,
                [boulderLocReq]
        )

        when: "CONNIE_COUNTY_AGENT attempts to move the project out of Denver via HTTP PUT"
        client.exchange(asRegionAgent(HttpRequest.PUT("/projects/${saved.id()}", moveRequest), TestPersonas.CONNIE_COUNTY_AGENT), Project)

        then: "403 Forbidden is thrown and persisted status and location are unchanged"
        def ex = thrown(HttpClientResponseException)
        def dbProject = projectRepository.findById(saved.id()).orElse(null)
        verifyAll {
            ex.status == HttpStatus.FORBIDDEN
            dbProject != null
            dbProject.status() == ACTIVE
            dbProject.title() == "Active Denver Project"
            dbProject.locations().size() == 1
            dbProject.locations()[0].id() == denverLoc.id()
        }
    }

    def "UPDATE | should reject REGION_AGENT clearing locations to empty list on an ACTIVE project"() {
        given: "a Denver region with CONNIE_COUNTY_AGENT, verified org, in-region location, and ACTIVE project"
        Coordinate[] denverCoords = [
                new Coordinate(-105.1099, 39.7891),
                new Coordinate(-104.7432, 39.7912),
                new Coordinate(-104.7528, 39.6158),
                new Coordinate(-105.0536, 39.6137),
                new Coordinate(-105.1099, 39.7891)
        ]
        def denverRegion = dataBuilder.region()
                .withName("Denver Agent Clear Guard Region")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(denverCoords))
                .persist()
        dataBuilder.regionUser().asRegionAgent(TestPersonas.CONNIE_COUNTY_AGENT, denverRegion).persist()

        def org = dataBuilder.organization().withName("Denver Clear Guard Org").asPublic().verified().persist()
        dataBuilder.linkOrganizationToRegion(org, denverRegion)
        def denverLoc = dataBuilder.location()
                .withName("Denver Keep Loc")
                .withAddressLine("1700 Lincoln St")
                .withCity("Denver")
                .withStateProvince("CO")
                .withPostalCode("80203")
                .withCountryCode("US")
                .atPoint(-104.9850, 39.7435)
                .persist()
        def saved = dataBuilder.project()
                .forOrg(org)
                .withTitle("Active Physical To Protect")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(ACTIVE)
                .atLocation(denverLoc)
                .persist()

        and: "an update request clearing locations to []"
        def clearRequest = updateProjectRequest(
                org.id(),
                "Cleared Physical Project",
                "Updated description with at least twenty characters.",
                STANDARD,
                null,
                []
        )

        when: "CONNIE_COUNTY_AGENT attempts to clear locations to [] via HTTP PUT"
        client.exchange(asRegionAgent(HttpRequest.PUT("/projects/${saved.id()}", clearRequest), TestPersonas.CONNIE_COUNTY_AGENT), Project)

        then: "403 Forbidden is thrown and persisted status and location are unchanged"
        def ex = thrown(HttpClientResponseException)
        def dbProject = projectRepository.findById(saved.id()).orElse(null)
        verifyAll {
            ex.status == HttpStatus.FORBIDDEN
            dbProject != null
            dbProject.status() == ACTIVE
            dbProject.title() == "Active Physical To Protect"
            dbProject.locations().size() == 1
            dbProject.locations()[0].id() == denverLoc.id()
        }
    }

    def "UPDATE | should reject REGION_DIRECTOR moving an ACTIVE project outside their assigned region"() {
        given: "Denver and Boulder regions, a statewide verified org in both, and a Denver REGION_DIRECTOR"
        Coordinate[] denverCoords = [
                new Coordinate(-105.1099, 39.7891),
                new Coordinate(-104.7432, 39.7912),
                new Coordinate(-104.7528, 39.6158),
                new Coordinate(-105.0536, 39.6137),
                new Coordinate(-105.1099, 39.7891)
        ]
        def denverRegion = dataBuilder.region()
                .withName("Denver Director Move Guard Region")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(denverCoords))
                .persist()
        Coordinate[] boulderCoords = [
                new Coordinate(-105.35, 39.95),
                new Coordinate(-105.15, 39.95),
                new Coordinate(-105.15, 40.10),
                new Coordinate(-105.35, 40.10),
                new Coordinate(-105.35, 39.95)
        ]
        def boulderRegion = dataBuilder.region()
                .withName("Boulder Director Move Guard Region")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(boulderCoords))
                .persist()
        dataBuilder.regionUser().asRegionDirector(TestPersonas.DIANA_COUNTY_DIRECTOR, denverRegion).persist()

        def statewideOrg = dataBuilder.organization().withName("Director Statewide Multi-Region Org").asPublic().verified().persist()
        dataBuilder.linkOrganizationToRegion(statewideOrg, denverRegion)
        dataBuilder.linkOrganizationToRegion(statewideOrg, boulderRegion)

        def denverLoc = dataBuilder.location()
                .withName("Denver Director Keep Loc")
                .withAddressLine("1600 Stout St")
                .withCity("Denver")
                .withStateProvince("CO")
                .withPostalCode("80202")
                .withCountryCode("US")
                .atPoint(-104.9903, 39.7392)
                .persist()
        def saved = dataBuilder.project()
                .forOrg(statewideOrg)
                .withTitle("Active Director Protected Project")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(ACTIVE)
                .atLocation(denverLoc)
                .persist()

        and: "an update request replacing the location with Boulder coordinates outside Denver"
        def boulderLocReq = new ProjectLocationRequest(
                "Boulder Out-of-Region Loc",
                "123 Pearl St",
                "Boulder",
                "CO",
                "80302",
                "US",
                -105.2705,
                40.0150
        )
        def moveRequest = updateProjectRequest(
                statewideOrg.id(),
                "Director Moved Out of Region",
                "Updated description with at least twenty characters.",
                STANDARD,
                null,
                [boulderLocReq]
        )

        when: "DIANA_COUNTY_DIRECTOR attempts to move the project out of Denver via HTTP PUT"
        client.exchange(asRegionDirector(HttpRequest.PUT("/projects/${saved.id()}", moveRequest), TestPersonas.DIANA_COUNTY_DIRECTOR), Project)

        then: "403 Forbidden is thrown and persisted status and location are unchanged"
        def ex = thrown(HttpClientResponseException)
        def dbProject = projectRepository.findById(saved.id()).orElse(null)
        verifyAll {
            ex.status == HttpStatus.FORBIDDEN
            dbProject != null
            dbProject.status() == ACTIVE
            dbProject.title() == "Active Director Protected Project"
            dbProject.locations().size() == 1
            dbProject.locations()[0].id() == denverLoc.id()
        }
    }

    @Unroll
    def "UPDATE | preserves ACTIVE status and avoids duplicating locations when resending unchanged locations with #tzCase"() {
        given: "an ACTIVE project outside org regional auto-approval with an inline Denver location"
        def org = dataBuilder.organization().withName("Unchanged Loc Org").asPublic().unverified().persist()
        def locReq = new ProjectLocationRequest(
                "Stable Denver Site",
                "1600 Stout St",
                "Denver",
                "CO",
                "80202",
                "US",
                -104.9903d,
                39.7392d
        )
        Project created = track(client.exchange(
                asGlobalAdmin(HttpRequest.POST("/projects", createProjectRequest(
                        org.id(),
                        "Stable Active Project ${faker.number().digits(5)}",
                        "Description with at least twenty characters here.",
                        STANDARD,
                        PENDING,
                        null,
                        [locReq]
                ))),
                Project
        ).body())
        Project approved = client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${created.id()}/status", "")), Project).body()
        assert approved.status() == ACTIVE
        UUID initialLocId = created.locations()[0].id()
        UUID initialBndId = created.boundaries()[0].id()
        long locationCountBefore = locationRepository.count()
        long boundaryCountBefore = boundaryRepository.count()

        and: "an update request resending the identical location and boundary"
        def resendLocReq = new ProjectLocationRequest(
                "Stable Denver Site",
                "1600 Stout St",
                "Denver",
                "CO",
                "80202",
                "US",
                -104.9903d,
                39.7392d,
                submittedTimezone
        )
        def updateRequest = updateProjectRequest(
                org.id(),
                "Updated Title Only ${faker.number().digits(5)}",
                "Updated description with at least twenty characters.",
                STANDARD,
                null,
                [resendLocReq]
        )

        when: "updating the project via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${created.id()}", updateRequest)), Project)
        Project updated = response.body()

        then: "status remains ACTIVE, IDs are reused, and no duplicate location or boundary rows are created"
        def fetched = client.exchange(asGlobalAdmin(HttpRequest.GET("/projects/${created.id()}")), Project).body()
        verifyAll {
            response.status == HttpStatus.OK
            updated.status() == ACTIVE
            updated.locations().size() == 1
            updated.locations()[0].id() == initialLocId
            updated.boundaries().size() == 1
            updated.boundaries()[0].id() == initialBndId
            fetched.status() == ACTIVE
            fetched.locations().size() == 1
            fetched.locations()[0].id() == initialLocId
            fetched.boundaries().size() == 1
            fetched.boundaries()[0].id() == initialBndId
            locationRepository.count() == locationCountBefore
            boundaryRepository.count() == boundaryCountBefore
        }

        where:
        tzCase              | submittedTimezone
        "omitted timezone"  | null
        "blank timezone"    | "   "
        "resolved timezone" | "America/Denver"
    }

    def "UPDATE | reuses location when accessibilityNotes differ only by whitespace and replaces when notes change"() {
        given: "a pending project created with a location having accessibilityNotes"
        def org = dataBuilder.organization().withName("Accessibility Loc Org").asPublic().unverified().persist()
        def initialLoc = new ProjectLocationRequest(
                "Accessible Site",
                "1600 Stout St",
                "Denver",
                "CO",
                "80202",
                "US",
                -104.9903d,
                39.7392d,
                "America/Denver",
                "  Step-free entrance  "
        )
        Project created = track(client.exchange(
                asGlobalAdmin(HttpRequest.POST("/projects", createProjectRequest(
                        org.id(),
                        "Accessibility Notes Project ${faker.number().digits(5)}",
                        "Description with at least twenty characters here.",
                        STANDARD,
                        PENDING,
                        null,
                        [initialLoc]
                ))),
                Project
        ).body())
        UUID initialLocId = created.locations()[0].id()
        long locationCountBefore = locationRepository.count()

        when: "updating the project with whitespace-padded identical accessibilityNotes"
        def paddedLoc = new ProjectLocationRequest(
                "Accessible Site",
                "1600 Stout St",
                "Denver",
                "CO",
                "80202",
                "US",
                -104.9903d,
                39.7392d,
                "America/Denver",
                "Step-free entrance   "
        )
        Project paddedUpdated = client.exchange(
                asGlobalAdmin(HttpRequest.PUT("/projects/${created.id()}", updateProjectRequest(
                        org.id(),
                        "Updated Title ${faker.number().digits(5)}",
                        "Updated description with at least twenty characters.",
                        STANDARD,
                        null,
                        [paddedLoc]
                ))),
                Project
        ).body()

        then: "existing location ID is reused with trimmed accessibilityNotes"
        verifyAll(paddedUpdated) {
            locations().size() == 1
            locations()[0].id() == initialLocId
            locations()[0].accessibilityNotes() == "Step-free entrance"
            locationRepository.count() == locationCountBefore
        }

        when: "updating the project with changed accessibilityNotes"
        def changedLoc = new ProjectLocationRequest(
                "Accessible Site",
                "1600 Stout St",
                "Denver",
                "CO",
                "80202",
                "US",
                -104.9903d,
                39.7392d,
                "America/Denver",
                "Step-free entrance and elevator to 2nd floor"
        )
        Project changedUpdated = client.exchange(
                asGlobalAdmin(HttpRequest.PUT("/projects/${created.id()}", updateProjectRequest(
                        org.id(),
                        "Changed Notes Title ${faker.number().digits(5)}",
                        "Updated description with at least twenty characters.",
                        STANDARD,
                        null,
                        [changedLoc]
                ))),
                Project
        ).body()

        then: "a new location with updated accessibilityNotes is persisted"
        verifyAll(changedUpdated) {
            locations().size() == 1
            locations()[0].id() != initialLocId
            locations()[0].accessibilityNotes() == "Step-free entrance and elevator to 2nd floor"
            locationRepository.findById(locations()[0].id()).orElseThrow().accessibilityNotes() == "Step-free entrance and elevator to 2nd floor"
        }
    }

    def "UPDATE | persists replaced boundaries in PostgreSQL and returns them on GET /projects/{id}"() {
        given: "an existing project created with an initial boundary"
        def org = getRandomOrganization()
        Project created = track(client.exchange(
                asGlobalAdmin(HttpRequest.POST("/projects", createProjectRequest(
                        org.id(),
                        "Boundary Update Project ${faker.number().digits(5)}"
                ))),
                Project
        ).body())
        UUID initialBoundaryId = created.boundaries()[0].id()

        and: "an update request with a new boundary"
        def newBoundary = new ProjectBoundaryRequest(
                "Replaced Boundary",
                [
                        new Coordinates(-105.2, 39.4),
                        new Coordinates(-104.6, 39.4),
                        new Coordinates(-104.6, 39.9),
                        new Coordinates(-105.2, 39.4)
                ]
        )
        def updateRequest = updateProjectRequest(
                org.id(),
                "Updated Boundary Title",
                "Updated description with at least twenty characters.",
                STANDARD,
                null,
                null,
                [newBoundary]
        )

        when: "updating the project via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${created.id()}", updateRequest)), Project)
        Project updated = response.body()

        then: "the new boundary is persisted and returned via GET /projects/{id}"
        def fetched = client.exchange(asGlobalAdmin(HttpRequest.GET("/projects/${created.id()}")), Project).body()
        def dbProject = projectRepository.findById(created.id()).orElse(null)
        verifyAll {
            response.status == HttpStatus.OK
            updated.boundaries().size() == 1
            updated.boundaries()[0].id() != null
            updated.boundaries()[0].id() != initialBoundaryId
            updated.boundaries()[0].name() == "Replaced Boundary"
            fetched.boundaries().size() == 1
            fetched.boundaries()[0].id() == updated.boundaries()[0].id()
            fetched.boundaries()[0].name() == "Replaced Boundary"
            dbProject != null
            dbProject.boundaries().size() == 1
            dbProject.boundaries()[0].id() == updated.boundaries()[0].id()
        }
    }

    /********** Public Locations & Schedules Tests **********/

    def "LOCATIONS | anonymous GET /projects/{id}/locations returns location details grouped with ordered schedules and remaining spots"() {
        given: "an active project at two locations including one unscheduled location with null timezone"
        def eastLocation = dataBuilder.location()
                .withName("East Community Kitchen")
                .withAddress("100 East Colfax Ave", "Denver", "CO", "80203", "US")
                .atPoint(-104.9847d, 39.7401d)
                .withTimezone("America/Denver")
                .withAccessibilityNotes("Step-free rear entrance and ADA restrooms.")
                .persist()
        def westLocation = dataBuilder.location()
                .withName("West Pantry Hub")
                .withAddress("2400 W Alameda Ave", "Denver", "CO", "80223", "US")
                .atPoint(-105.0156d, 39.7114d)
                .withTimezone(null)
                .persist()
        def project = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Multi-Location Food Support ${UUID.randomUUID()}")
                .withDescription("Active project serving two locations with grouped shift schedules.")
                .withStatus(ACTIVE)
                .atLocation(westLocation)
                .atLocation(eastLocation)
                .persist()

        def tag = dataBuilder.tag().withName("location-tag-${UUID.randomUUID().toString().take(8)}").persist()
        OffsetDateTime earlierStart = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2)
        OffsetDateTime laterStart = OffsetDateTime.now(ZoneOffset.UTC).plusDays(4)

        def laterShift = dataBuilder.shift()
                .forProject(project)
                .atLocation(eastLocation)
                .withTimes(laterStart, laterStart.plusHours(3))
                .withCapacity(null)
                .persist()
        def earlierShift = dataBuilder.shift()
                .forProject(project)
                .atLocation(eastLocation)
                .withTimes(earlierStart, earlierStart.plusHours(2))
                .withCapacity(4)
                .withTag(tag)
                .persist()

        def firstSlotId = dataBuilder.addShiftSlot(
                earlierShift.id(),
                earlierStart,
                earlierStart.plusHours(1),
                "First Slot",
                3,
                ContributionType.IN_PERSON
        )
        def secondSlotId = dataBuilder.addShiftSlot(
                earlierShift.id(),
                earlierStart.plusHours(1),
                earlierStart.plusHours(2),
                "Second Slot",
                null,
                ContributionType.IN_PERSON
        )

        dataBuilder.addShiftSignup(earlierShift, dataBuilder.user().asStandardUser().persist(), "REGISTERED", firstSlotId)
        dataBuilder.addShiftSignup(earlierShift, dataBuilder.user().asStandardUser().persist(), "ATTENDED")
        dataBuilder.addShiftSignup(earlierShift, dataBuilder.user().asStandardUser().persist(), "CANCELLED", firstSlotId)
        dataBuilder.addShiftSignup(earlierShift, dataBuilder.user().asStandardUser().persist(), "NO_SHOW")

        when: "an anonymous visitor requests GET /projects/{id}/locations"
        def response = client.exchange(HttpRequest.GET("/projects/${project.id()}/locations"), ProjectLocationsView)
        ProjectLocationsView body = response.body()

        then: "both locations are returned sorted by name with full location info and ordered shift capacities"
        verifyAll(body) {
            response.status == HttpStatus.OK
            projectId() == project.id()
            virtualShifts().isEmpty()
            locations().size() == 2
        }
        verifyAll(body.locations()[0]) {
            id() == eastLocation.id()
            name() == "East Community Kitchen"
            addressLine() == "100 East Colfax Ave"
            city() == "Denver"
            stateProvince() == "CO"
            postalCode() == "80203"
            countryCode() == "US"
            coordinates() != null
            Math.abs(coordinates().longitude() - (-104.9847d)) < 0.0001d
            Math.abs(coordinates().latitude() - 39.7401d) < 0.0001d
            accessibilityNotes() == "Step-free rear entrance and ADA restrooms."
            timezone() == "America/Denver"
            shifts().size() == 2
            shifts()[0].id() == earlierShift.id()
            shifts()[0].capacity() == 4
            shifts()[0].remainingSpots() == 2
            shifts()[0].tags()*.id() == [tag.id()]
            shifts()[0].slots().size() == 2
            shifts()[0].slots()*.id() == [firstSlotId, secondSlotId]
            shifts()[0].slots()[0].title() == "First Slot"
            shifts()[0].slots()[0].capacity() == 3
            shifts()[0].slots()[0].remainingSpots() == 2
            shifts()[0].slots()[0].contributionType() == ContributionType.IN_PERSON
            shifts()[0].slots()[1].title() == "Second Slot"
            shifts()[0].slots()[1].remainingSpots() == null
            shifts()[1].id() == laterShift.id()
            shifts()[1].capacity() == null
            shifts()[1].remainingSpots() == null
            shifts()[1].slots().isEmpty()
        }
        verifyAll(body.locations()[1]) {
            id() == westLocation.id()
            name() == "West Pantry Hub"
            timezone() == null
            accessibilityNotes() == null
            shifts().isEmpty()
        }
    }

    def "LOCATIONS | anonymous GET /projects/{id}/locations with upcomingOnly=true retains ongoing and future shifts on physical locations"() {
        given: "an active project with two physical locations having ended, ongoing, and future shifts"
        def alphaLocation = dataBuilder.location()
                .withName("Alpha Hall")
                .withAddress("100 Alpha St", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7392d)
                .persist()
        def betaLocation = dataBuilder.location()
                .withName("Beta Annex")
                .withAddress("200 Beta St", "Denver", "CO", "80202", "US")
                .atPoint(-104.9850d, 39.7410d)
                .persist()
        def project = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Physical Upcoming Locations ${UUID.randomUUID()}")
                .withDescription("Active project testing upcomingOnly across physical locations.")
                .withStatus(ACTIVE)
                .atLocation(alphaLocation)
                .atLocation(betaLocation)
                .persist()

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC)
        def alphaEnded = dataBuilder.shift().forProject(project).atLocation(alphaLocation)
                .withTimes(now.minusDays(2), now.minusDays(2).plusHours(2)).withCapacity(5).persist()
        def alphaOngoing = dataBuilder.shift().forProject(project).atLocation(alphaLocation)
                .withTimes(now.minusHours(1), now.plusHours(1)).withCapacity(6).persist()
        def alphaFuture = dataBuilder.shift().forProject(project).atLocation(alphaLocation)
                .withTimes(now.plusDays(2), now.plusDays(2).plusHours(2)).withCapacity(7).persist()
        def betaEnded = dataBuilder.shift().forProject(project).atLocation(betaLocation)
                .withTimes(now.minusDays(1), now.minusDays(1).plusHours(2)).withCapacity(4).persist()

        when: "requesting locations with default params and with upcomingOnly=true"
        ProjectLocationsView allBody = client.exchange(HttpRequest.GET("/projects/${project.id()}/locations"), ProjectLocationsView).body()
        ProjectLocationsView upcomingBody = client.exchange(HttpRequest.GET("/projects/${project.id()}/locations?upcomingOnly=true"), ProjectLocationsView).body()

        then: "upcomingOnly=true keeps ongoing/future shifts on Alpha and shows shifts: [] on Beta"
        verifyAll {
            allBody.locations()[0].shifts()*.id() == [alphaEnded.id(), alphaOngoing.id(), alphaFuture.id()]
            allBody.locations()[1].shifts()*.id() == [betaEnded.id()]
            upcomingBody.locations()[0].id() == alphaLocation.id()
            upcomingBody.locations()[0].shifts()*.id() == [alphaOngoing.id(), alphaFuture.id()]
            upcomingBody.locations()[1].id() == betaLocation.id()
            upcomingBody.locations()[1].shifts().isEmpty()
        }
    }

    def "LOCATIONS | anonymous GET /projects/{id}/locations handles projects without locations and filters upcomingOnly"() {
        given: "an active virtual project with one past virtual shift and one upcoming virtual shift"
        def virtualProject = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Virtual Locations Proj ${UUID.randomUUID()}")
                .withDescription("Active virtual project with no physical locations and two virtual shifts.")
                .withStatus(ACTIVE)
                .persist()
        OffsetDateTime pastStart = OffsetDateTime.now(ZoneOffset.UTC).minusDays(2)
        OffsetDateTime futureStart = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2)
        def pastShift = dataBuilder.shift()
                .forProject(virtualProject)
                .asVirtual()
                .withTimes(pastStart, pastStart.plusHours(2))
                .withCapacity(10)
                .persist()
        def futureShift = dataBuilder.shift()
                .forProject(virtualProject)
                .asVirtual()
                .withTimes(futureStart, futureStart.plusHours(2))
                .withCapacity(5)
                .persist()

        when: "requesting locations with default params and with upcomingOnly=true"
        def allResp = client.exchange(HttpRequest.GET("/projects/${virtualProject.id()}/locations"), ProjectLocationsView)
        def upcomingResp = client.exchange(HttpRequest.GET("/projects/${virtualProject.id()}/locations?upcomingOnly=true"), ProjectLocationsView)

        then: "locations is empty and upcomingOnly excludes ended shifts"
        verifyAll {
            allResp.status == HttpStatus.OK
            allResp.body().locations().isEmpty()
            allResp.body().virtualShifts()*.id() == [pastShift.id(), futureShift.id()]
            upcomingResp.status == HttpStatus.OK
            upcomingResp.body().locations().isEmpty()
            upcomingResp.body().virtualShifts()*.id() == [futureShift.id()]
        }
    }

    @Unroll
    def "LOCATIONS | anonymous GET /projects/{id}/locations returns 404 for #scenario"(String scenario) {
        given: "a project matching #scenario"
        UUID targetId = switch (scenario) {
            case "missing project" -> UUID.randomUUID()
            case "soft-deleted project" -> dataBuilder.project()
                    .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                    .withTitle("Deleted Locations Proj ${UUID.randomUUID()}")
                    .withDescription("Soft-deleted project whose locations must not be exposed.")
                    .withStatus(ACTIVE)
                    .deleted()
                    .persist().id()
            case "draft project" -> dataBuilder.project()
                    .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                    .withTitle("Draft Locations Proj ${UUID.randomUUID()}")
                    .withDescription("Draft project whose locations are hidden from anonymous visitors.")
                    .withStatus(DRAFT)
                    .persist().id()
            case "pending project" -> dataBuilder.project()
                    .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                    .withTitle("Pending Locations Proj ${UUID.randomUUID()}")
                    .withDescription("Pending project whose locations are hidden from anonymous visitors.")
                    .withStatus(PENDING)
                    .persist().id()
            default -> {
                def org = persistRestrictedOrg(scenario.replace(" org", ""))
                yield dataBuilder.project()
                        .forOrg(org)
                        .withTitle("Restricted Locations Proj ${UUID.randomUUID()}")
                        .withDescription("Project belonging to a restricted organization.")
                        .withStatus(ACTIVE)
                        .persist().id()
            }
        }

        when: "an anonymous visitor requests GET /projects/{id}/locations"
        client.exchange(HttpRequest.GET("/projects/${targetId}/locations"), ProjectLocationsView)

        then: "404 NOT_FOUND is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND

        where:
        scenario << [
                "missing project",
                "soft-deleted project",
                "draft project",
                "pending project",
                "private org",
                "UNVERIFIED org",
                "PENDING_REVIEW org",
                "suspended org",
                "revoked org",
                "expired org"
        ]
    }

    def "LOCATIONS | non-active project locations allow authorized members and deny outsiders with 403"() {
        given: "a draft project with one location"
        def location = dataBuilder.location()
                .withName("Draft Location")
                .withAddress("500 Draft Way", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7392d)
                .persist()
        def draftProject = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Draft Auth Locations ${UUID.randomUUID()}")
                .withDescription("Draft project visible only to authorized members and admins.")
                .withStatus(DRAFT)
                .atLocation(location)
                .persist()

        when: "the owning org manager requests GET /projects/{id}/locations"
        def managerResp = client.exchange(
                asOrgManager(HttpRequest.GET("/projects/${draftProject.id()}/locations"), TestPersonas.LAURA_LOCAL_MANAGER),
                ProjectLocationsView
        )

        then: "200 OK is returned with the location"
        verifyAll(managerResp.body()) {
            managerResp.status == HttpStatus.OK
            projectId() == draftProject.id()
            locations().size() == 1
            locations()[0].id() == location.id()
        }

        when: "an unrelated standard user requests GET /projects/{id}/locations"
        client.exchange(
                asVolunteer(HttpRequest.GET("/projects/${draftProject.id()}/locations"), TestPersonas.VICTOR_VOLUNTEER),
                ProjectLocationsView
        )

        then: "403 FORBIDDEN is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    @Unroll
    def "LOCATIONS | authenticated GET /projects/{id}/locations returns 403 for outsiders and 200 for org members on #orgMode org"(String orgMode) {
        given: "an active project under a #orgMode organization with an org member"
        def org = persistRestrictedOrg(orgMode)
        def member = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgMember(member, org).persist()
        def location = dataBuilder.location()
                .withName("Restricted Org Location")
                .withAddress("700 Restricted Ave", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7392d)
                .persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Restricted Auth Locations ${UUID.randomUUID()}")
                .withDescription("Active project under restricted org for authenticated visibility tests.")
                .withStatus(ACTIVE)
                .atLocation(location)
                .persist()

        when: "an unrelated authenticated volunteer requests GET /projects/{id}/locations"
        client.exchange(
                asVolunteer(HttpRequest.GET("/projects/${project.id()}/locations"), TestPersonas.VICTOR_VOLUNTEER),
                ProjectLocationsView
        )

        then: "403 FORBIDDEN is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN

        when: "an organization member requests GET /projects/{id}/locations"
        def memberResp = client.exchange(
                authenticated(HttpRequest.GET("/projects/${project.id()}/locations"), member.id().toString(), [member.role().name()]),
                ProjectLocationsView
        )

        then: "200 OK is returned with the location"
        verifyAll(memberResp.body()) {
            memberResp.status == HttpStatus.OK
            projectId() == project.id()
            locations()*.id() == [location.id()]
        }

        where:
        orgMode << RESTRICTED_ORG_MODES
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
    def "READ | #orgMode org active project returns 404 for anonymous and 403 for standard user on GET /projects/{id}"(String orgMode) {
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

        then: "403 FORBIDDEN is returned"
        def userEx = thrown(HttpClientResponseException)
        userEx.status == HttpStatus.FORBIDDEN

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
    def "SEARCH BY LOCATION | excludes active projects from #orgMode organizations"(String orgMode) {
        given: "an active project under a #orgMode org and one under a public verified org at the same isolated point"
        double lon = 12.3456d
        double lat = 45.6789d
        def restrictedOrg = persistRestrictedOrg(orgMode)
        def visibleOrg = dataBuilder.organization()
                .withName("Visible Search Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
                .persist()
        def (hiddenEntry) = createSearchProjects(org: restrictedOrg, [
                [title: "Hidden Search ${orgMode}", sites: [[name: "Hidden Site", lon: lon, lat: lat]]]
        ])
        def (visibleEntry) = createSearchProjects(org: visibleOrg, [
                [title: "Visible Search ${orgMode}", sites: [[name: "Visible Site", lon: lon, lat: lat]]]
        ])

        when: "searching projects by location anonymously"
        def response = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 1000.0d, size: 100)
        List<String> returnedIds = (response.body().content as List)*.projectId.collect { it.toString() }

        then: "only the public verified org project is returned"
        verifyAll {
            response.status == HttpStatus.OK
            returnedIds.contains(visibleEntry.project.id().toString())
            !returnedIds.contains(hiddenEntry.project.id().toString())
        }

        where:
        orgMode << RESTRICTED_ORG_MODES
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

    def "CREATE | persists imageUrl, auto-generated slug, participation constraints, and structured contributions (Issue #212)"() {
        given: "a verified organization and a create request with structured contributions and constraints"
        def org = getRandomOrganization()
        String uniqueSuffix = UUID.randomUUID().toString().take(8)
        String title = "Neighborhood Garden & Tool Share ${uniqueSuffix}"
        def request = new CreateProjectRequest(
                org.id(),
                null,
                title,
                "Help build raised beds, donate garden tools, and support weekend planting.",
                STANDARD,
                DRAFT,
                [],
                defaultBoundaries(),
                "  https://example.org/projects/garden-${uniqueSuffix}.jpg  ",
                null,
                12,
                10,
                PhysicalDemand.MODERATE,
                "  Bring gardening gloves and water bottles.  ",
                [
                        new ProjectContributionRequest(ContributionType.IN_PERSON, null, "Garden Crew", "Planting and mulching"),
                        new ProjectContributionRequest(ContributionType.DONATION, AvailabilityUnit.ITEM, "Shovels and Rakes", "Clean hand tools"),
                        new ProjectContributionRequest(ContributionType.REMOTE, AvailabilityUnit.HOURS, "Flyer Design", null)
                ]
        )

        when: "creating the project via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", request)), Project)
        Project created = track(response.body())

        and: "fetching the saved project via HTTP GET"
        Project fetched = client.exchange(asGlobalAdmin(HttpRequest.GET("/projects/${created.id()}")), Project).body()

        then: "constraints, normalized text, auto-generated slug, and contributions are persisted and returned"
        verifyAll(created) {
            response.status == HttpStatus.OK
            imageUrl() == "https://example.org/projects/garden-${uniqueSuffix}.jpg"
            slug() == "neighborhood-garden-tool-share-${uniqueSuffix}"
            minAge() == 12
            maxGroupSize() == 10
            physicalDemand() == PhysicalDemand.MODERATE
            preparationNotes() == "Bring gardening gloves and water bottles."
            contributions()?.size() == 3
            contributions().every { it.id() != null }
            contributions().find { it.contributionType() == ContributionType.IN_PERSON }.availabilityUnit() == AvailabilityUnit.SPOT
            contributions().find { it.contributionType() == ContributionType.DONATION }.availabilityUnit() == AvailabilityUnit.ITEM
            contributions().find { it.contributionType() == ContributionType.REMOTE }.availabilityUnit() == AvailabilityUnit.HOURS
        }
        verifyAll(fetched) {
            imageUrl() == created.imageUrl()
            slug() == created.slug()
            minAge() == 12
            maxGroupSize() == 10
            physicalDemand() == PhysicalDemand.MODERATE
            preparationNotes() == "Bring gardening gloves and water bottles."
            contributions()?.size() == 3
            contributions()*.contributionType() as Set == [
                    ContributionType.IN_PERSON,
                    ContributionType.DONATION,
                    ContributionType.REMOTE
            ] as Set
        }
    }

    def "CREATE | auto-generates unique slugs for matching titles, rejects duplicate active slugs, and frees slug on soft delete (Issue #212)"() {
        given: "an organization and a shared title"
        def org = getRandomOrganization()
        String uniqueKey = UUID.randomUUID().toString().take(8)
        String sharedTitle = "River Trail Cleanup ${uniqueKey}"
        String expectedBaseSlug = "river-trail-cleanup-${uniqueKey}"

        when: "creating two projects with the same title and no explicit slug"
        Project first = track(client.exchange(
                asGlobalAdmin(HttpRequest.POST("/projects", createProjectRequest(org.id(), sharedTitle))),
                Project
        ).body())
        Project second = track(client.exchange(
                asGlobalAdmin(HttpRequest.POST("/projects", createProjectRequest(org.id(), sharedTitle))),
                Project
        ).body())

        then: "each project receives a unique slug"
        verifyAll {
            first.slug() == expectedBaseSlug
            second.slug() == "${expectedBaseSlug}-2"
        }

        when: "creating a third project with an explicit slug matching an active project case-insensitively"
        def duplicateSlugRequest = new CreateProjectRequest(
                org.id(),
                null,
                "Different Title ${uniqueKey}",
                "Description with at least twenty characters here.",
                STANDARD,
                DRAFT,
                [],
                defaultBoundaries(),
                null,
                expectedBaseSlug.toUpperCase(Locale.ROOT),
                null,
                null,
                null,
                null,
                null
        )
        client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", duplicateSlugRequest)), Project)

        then: "409 Conflict is returned"
        def conflictEx = thrown(HttpClientResponseException)
        conflictEx.status == HttpStatus.CONFLICT

        when: "soft-deleting the first project and reusing its slug on a new project"
        client.exchange(asGlobalAdmin(HttpRequest.DELETE("/projects/${first.id()}")))
        Project reusedSlugProject = track(client.exchange(
                asGlobalAdmin(HttpRequest.POST("/projects", duplicateSlugRequest)),
                Project
        ).body())

        then: "the slug can be claimed by the new active project"
        reusedSlugProject.slug() == expectedBaseSlug
    }

    def "UPDATE | updates constraints, slug, and contributions while preserving slug and contributions when omitted (Issue #212)"() {
        given: "an existing project seeded via KaijuDataBuilder with constraints and contributions"
        def org = getRandomOrganization()
        String uniqueKey = UUID.randomUUID().toString().take(8)
        Project initial = dataBuilder.project()
                .forOrg(org)
                .withTitle("Initial Drive ${uniqueKey}")
                .withDescription("Description with at least twenty characters here.")
                .withStatus(DRAFT)
                .withSlug("initial-drive-${uniqueKey}")
                .withImageUrl("https://example.org/initial.png")
                .withMinAge(16)
                .withMaxGroupSize(6)
                .withPhysicalDemand(PhysicalDemand.HIGH)
                .withPreparationNotes("Heavy lifting required.")
                .withContribution(ContributionType.IN_PERSON, AvailabilityUnit.SPOT, "Load Boxes", "Load food crates")
                .withContribution(ContributionType.DONATION, AvailabilityUnit.ITEM, "Canned Goods", "Non-perishable food")
                .persist()

        when: "updating via PUT with new constraints while omitting slug and contributions (null)"
        def partialUpdate = new UpdateProjectRequest(
                org.id(),
                null,
                "Updated Drive ${uniqueKey}",
                "Updated description with at least twenty characters.",
                STANDARD,
                [],
                defaultBoundaries(),
                "https://example.org/updated.png",
                null,
                10,
                15,
                PhysicalDemand.LOW,
                "Wear comfortable shoes.",
                null
        )
        Project afterPartial = client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${initial.id()}", partialUpdate)), Project).body()

        then: "constraints update while existing slug and contributions are preserved"
        verifyAll(afterPartial) {
            slug() == "initial-drive-${uniqueKey}"
            imageUrl() == "https://example.org/updated.png"
            minAge() == 10
            maxGroupSize() == 15
            physicalDemand() == PhysicalDemand.LOW
            preparationNotes() == "Wear comfortable shoes."
            contributions()?.size() == 2
            contributions()*.title() as Set == ["Load Boxes", "Canned Goods"] as Set
        }

        when: "updating via PUT with explicit slug and replacement contributions"
        def replaceContributionsUpdate = new UpdateProjectRequest(
                org.id(),
                null,
                "Updated Drive ${uniqueKey}",
                "Updated description with at least twenty characters.",
                STANDARD,
                [],
                defaultBoundaries(),
                "https://example.org/updated.png",
                "custom-drive-${uniqueKey}",
                10,
                15,
                PhysicalDemand.LOW,
                "Wear comfortable shoes.",
                [
                        new ProjectContributionRequest(ContributionType.GROUP_PROJECT, AvailabilityUnit.SLOT, "Team Packing", "Pack supply kits"),
                        new ProjectContributionRequest(ContributionType.EVENT_SUPPORT, AvailabilityUnit.HOURS, "Check-in Desk", "Welcome volunteers")
                ]
        )
        Project afterReplace = client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${initial.id()}", replaceContributionsUpdate)), Project).body()
        Project fetchedAfterReplace = client.exchange(asGlobalAdmin(HttpRequest.GET("/projects/${initial.id()}")), Project).body()

        then: "slug and contributions are replaced in PostgreSQL"
        verifyAll(afterReplace) {
            slug() == "custom-drive-${uniqueKey}"
            contributions()?.size() == 2
            contributions()*.contributionType() as Set == [ContributionType.GROUP_PROJECT, ContributionType.EVENT_SUPPORT] as Set
        }
        verifyAll(fetchedAfterReplace) {
            slug() == "custom-drive-${uniqueKey}"
            contributions()?.size() == 2
            contributions()*.contributionType() as Set == [ContributionType.GROUP_PROJECT, ContributionType.EVENT_SUPPORT] as Set
        }

        when: "updating via PUT with an empty contributions list"
        def clearContributionsUpdate = new UpdateProjectRequest(
                org.id(),
                null,
                "Updated Drive ${uniqueKey}",
                "Updated description with at least twenty characters.",
                STANDARD,
                [],
                defaultBoundaries(),
                null,
                null,
                null,
                null,
                null,
                null,
                []
        )
        Project afterClear = client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${initial.id()}", clearContributionsUpdate)), Project).body()
        Project fetchedAfterClear = client.exchange(asGlobalAdmin(HttpRequest.GET("/projects/${initial.id()}")), Project).body()

        then: "contributions and nullable constraints are cleared while slug remains"
        verifyAll(afterClear) {
            slug() == "custom-drive-${uniqueKey}"
            imageUrl() == null
            minAge() == null
            maxGroupSize() == null
            physicalDemand() == null
            preparationNotes() == null
            contributions().isEmpty()
        }
        fetchedAfterClear.contributions().isEmpty()
    }

    @Unroll
    def "CREATE | rejects invalid participation constraints, imageUrl, slug, or contributions: #testCase"(String testCase, Map overrides) {
        given: "a project create payload with an invalid field"
        def org = getRandomOrganization()
        Map payload = [
                organizationId: org.id(),
                title         : "Validation Project ${UUID.randomUUID().toString().take(8)}".toString(),
                description   : "Description with at least twenty characters here.",
                projectType   : "STANDARD",
                status        : "DRAFT",
                boundaries    : defaultBoundaries()
        ] + overrides

        when: "submitting via HTTP POST"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", payload)), Project)

        then: "400 Bad Request is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.BAD_REQUEST

        where:
        testCase                                  | overrides
        "negative minAge"                         | [minAge: -1]
        "zero maxGroupSize"                       | [maxGroupSize: 0]
        "negative maxGroupSize"                   | [maxGroupSize: -3]
        "javascript imageUrl"                     | [imageUrl: "javascript:alert(1)"]
        "ftp imageUrl"                            | [imageUrl: "ftp://example.com/banner.png"]
        "imageUrl over 500 chars"                 | [imageUrl: "https://example.com/" + ("a" * 490)]
        "imageUrl with userinfo"                  | [imageUrl: "https://user:pass@example.org/banner.png"]
        "imageUrl with empty userinfo"            | [imageUrl: "https://@example.org/banner.png"]
        "imageUrl targeting localhost"            | [imageUrl: "http://localhost:8080/banner.png"]
        "imageUrl targeting .local host"          | [imageUrl: "https://printer.local/banner.png"]
        "imageUrl targeting .internal host"       | [imageUrl: "https://metadata.google.internal/banner.png"]
        "imageUrl targeting loopback IPv4"        | [imageUrl: "http://127.0.0.1/banner.png"]
        "imageUrl targeting link-local IP"        | [imageUrl: "http://169.254.169.254/latest/meta-data/"]
        "imageUrl targeting loopback IPv6"        | [imageUrl: "http://[::1]/banner.png"]
        "imageUrl targeting 10/8 private IP"      | [imageUrl: "http://10.0.0.1/banner.png"]
        "imageUrl targeting 172.16/12 private IP"  | [imageUrl: "http://172.16.0.1/banner.png"]
        "imageUrl targeting 192.168/16 private IP" | [imageUrl: "http://192.168.1.1/banner.png"]
        "imageUrl with quote in host"             | [imageUrl: "https://bad'host.com/banner.png"]
        "slug with no alphanumeric chars"         | [slug: "!!!---!!!"]
        "contribution missing type"               | [contributions: [[availabilityUnit: "SPOT", title: "Missing Type"]]]
        "null contribution item"                  | [contributions: [null]]
        "duplicate contribution type+title"       | [contributions: [[contributionType: "DONATION", availabilityUnit: "ITEM", title: "Coats"], [contributionType: "DONATION", availabilityUnit: "SPOT", title: "Coats"]]]
        "duplicate untitled contributions"        | [contributions: [[contributionType: "DONATION", availabilityUnit: "ITEM", title: null], [contributionType: "DONATION", availabilityUnit: "SPOT", title: "   "]]]
    }

    def "CREATE | accepts uppercase HTTPS imageUrl scheme and normalizes to lowercase (Issue #212)"() {
        given: "a create request with an uppercase HTTPS scheme"
        def org = getRandomOrganization()
        String suffix = UUID.randomUUID().toString().take(8)
        def request = new CreateProjectRequest(
                org.id(),
                null,
                "Uppercase Scheme ${suffix}",
                "Description with at least twenty characters here.",
                STANDARD,
                DRAFT,
                [],
                defaultBoundaries(),
                "HTTPS://Example.Org/Path/Banner-${suffix}.png",
                null,
                null,
                null,
                null,
                null,
                null
        )

        when: "creating the project via HTTP POST"
        Project created = track(client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", request)), Project).body())

        then: "the scheme is lowercased while preserving path case"
        created.imageUrl() == "https://Example.Org/Path/Banner-${suffix}.png"
    }

    def "UPDATE | rejects explicit slug matching another active project with 409 Conflict (Issue #212)"() {
        given: "two active projects"
        def org = getRandomOrganization()
        String suffix = UUID.randomUUID().toString().take(8)
        Project first = dataBuilder.project()
                .forOrg(org)
                .withTitle("First Slug Owner ${suffix}")
                .withSlug("taken-slug-${suffix}")
                .withStatus(DRAFT)
                .persist()
        Project second = dataBuilder.project()
                .forOrg(org)
                .withTitle("Second Project ${suffix}")
                .withSlug("second-slug-${suffix}")
                .withStatus(DRAFT)
                .persist()
        def updateReq = new UpdateProjectRequest(
                org.id(),
                null,
                second.title(),
                second.description(),
                STANDARD,
                [],
                defaultBoundaries(),
                null,
                first.slug().toUpperCase(Locale.ROOT),
                null,
                null,
                null,
                null,
                null
        )

        when: "updating the second project to reuse the first project's active slug"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${second.id()}", updateReq)), Project)

        then: "409 Conflict is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.CONFLICT
    }

    @Unroll
    def "UPDATE | rejects invalid participation constraints, imageUrl, or duplicate contributions: #testCase"(String testCase, Map overrides) {
        given: "an existing project"
        def org = getRandomOrganization()
        Project saved = dataBuilder.project()
                .forOrg(org)
                .withTitle("Update Validation Target ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Description with at least twenty characters here.")
                .withStatus(DRAFT)
                .persist()
        Map payload = [
                organizationId: org.id(),
                title         : saved.title(),
                description   : saved.description(),
                projectType   : "STANDARD",
                boundaries    : defaultBoundaries()
        ] + overrides

        when: "updating via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${saved.id()}", payload)), Project)

        then: "400 Bad Request is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.BAD_REQUEST

        where:
        testCase                             | overrides
        "negative minAge"                    | [minAge: -1]
        "zero maxGroupSize"                  | [maxGroupSize: 0]
        "javascript imageUrl"                | [imageUrl: "javascript:alert(1)"]
        "imageUrl targeting metadata IP"     | [imageUrl: "http://169.254.169.254/latest/meta-data/"]
        "null contribution item"             | [contributions: [null]]
        "duplicate contribution type+title"  | [contributions: [[contributionType: "SKILL_BASED", availabilityUnit: "HOURS", title: "Translator"], [contributionType: "SKILL_BASED", availabilityUnit: "HOURS", title: "Translator"]]]
        "duplicate untitled contributions"   | [contributions: [[contributionType: "IN_PERSON", availabilityUnit: "SPOT", title: null], [contributionType: "IN_PERSON", availabilityUnit: "HOURS", title: ""]]]
    }

    /********** DETAIL & SLUG LOOKUP Tests (Issue #207) **********/

    def "DETAIL | anonymous GET /projects/{id}/detail returns enriched view and filters upcomingOnly"() {
        given: "a public verified org with an active project, contributions, physical locations, shifts, slots, and virtual shifts"
        String suffix = UUID.randomUUID().toString().take(8)
        def org = dataBuilder.organization()
                .withName("Detail Kitchen Org ${suffix}")
                .withWebsiteUrl("https://detail-org-${suffix}.example.org")
                .asPublic()
                .verified()
                .persist()
        def alphaLoc = dataBuilder.location()
                .withName("Alpha Pantry")
                .withAddress("100 Alpha Way", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7392d)
                .withAccessibilityNotes("Ground floor ramp access.")
                .persist()
        def betaLoc = dataBuilder.location()
                .withName("Beta Storage")
                .withAddress("200 Beta Way", "Denver", "CO", "80203", "US")
                .atPoint(-104.9850d, 39.7410d)
                .persist()
        String expectedSlug = "community-pantry-${suffix}"
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Community Pantry ${suffix}")
                .withDescription("Weekly pantry sorting, fresh produce packing, and remote dispatch.")
                .withStatus(ACTIVE)
                .withSlug(expectedSlug)
                .withImageUrl("https://cdn.example.org/pantry-${suffix}.jpg")
                .withMinAge(14)
                .withMaxGroupSize(12)
                .withPhysicalDemand(PhysicalDemand.MODERATE)
                .withPreparationNotes("Wear closed-toe shoes.")
                .withContribution(ContributionType.IN_PERSON, AvailabilityUnit.SPOT, "Box Packer", "Sort and pack produce boxes")
                .withContribution(ContributionType.DONATION, AvailabilityUnit.ITEM, "Reusable Bags", "Clean tote bags")
                .atLocation(betaLoc)
                .atLocation(alphaLoc)
                .persist()

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC)
        def pastPhysicalShift = dataBuilder.shift()
                .forProject(project)
                .atLocation(alphaLoc)
                .withTimes(now.minusDays(2), now.minusDays(2).plusHours(2))
                .withCapacity(6)
                .persist()
        def futurePhysicalShift = dataBuilder.shift()
                .forProject(project)
                .atLocation(alphaLoc)
                .withTimes(now.plusDays(2), now.plusDays(2).plusHours(3))
                .withCapacity(4)
                .persist()
        def slotOneId = dataBuilder.addShiftSlot(
                futurePhysicalShift.id(),
                now.plusDays(2),
                now.plusDays(2).plusHours(1),
                "Morning Slot",
                3,
                ContributionType.IN_PERSON
        )
        def slotTwoId = dataBuilder.addShiftSlot(
                futurePhysicalShift.id(),
                now.plusDays(2).plusHours(1),
                now.plusDays(2).plusHours(3),
                "Open Slot",
                null,
                ContributionType.IN_PERSON
        )
        dataBuilder.addShiftSignup(futurePhysicalShift, dataBuilder.user().asStandardUser().persist(), "REGISTERED", slotOneId)
        dataBuilder.addShiftSignup(futurePhysicalShift, dataBuilder.user().asStandardUser().persist(), "ATTENDED")
        dataBuilder.addShiftSignup(futurePhysicalShift, dataBuilder.user().asStandardUser().persist(), "CANCELLED", slotOneId)

        def pastVirtualShift = dataBuilder.shift()
                .forProject(project)
                .asVirtual()
                .withTimes(now.minusDays(1), now.minusDays(1).plusHours(2))
                .withCapacity(10)
                .persist()
        def futureVirtualShift = dataBuilder.shift()
                .forProject(project)
                .asVirtual()
                .withTimes(now.plusDays(3), now.plusDays(3).plusHours(2))
                .withCapacity(8)
                .persist()

        when: "requesting GET /projects/{id}/detail with and without upcomingOnly"
        def allResp = client.exchange(HttpRequest.GET("/projects/${project.id()}/detail"), ProjectDetailView)
        def upcomingResp = client.exchange(HttpRequest.GET("/projects/${project.id()}/detail?upcomingOnly=true"), ProjectDetailView)

        then: "full detail view is returned and upcomingOnly filters ended shifts"
        verifyAll(allResp.body()) {
            allResp.status == HttpStatus.OK
            id() == project.id()
            title() == project.title()
            description() == project.description()
            projectType() == STANDARD
            status() == ACTIVE
            slug() == expectedSlug
            imageUrl() == "https://cdn.example.org/pantry-${suffix}.jpg"
            canonicalPath() == "/projects/${project.id()}/${expectedSlug}"
            organization() != null
            organization().id() == org.id()
            organization().name() == org.name()
            organization().websiteUrl() == "https://detail-org-${suffix}.example.org"
            minAge() == 14
            maxGroupSize() == 12
            physicalDemand() == PhysicalDemand.MODERATE
            preparationNotes() == "Wear closed-toe shoes."
            createdAt() != null
            contributions().size() == 2
            contributions()*.contributionType() as Set == [ContributionType.IN_PERSON, ContributionType.DONATION] as Set
            contributions()*.title() as Set == ["Box Packer", "Reusable Bags"] as Set
            locations().size() == 2
            locations()[0].id() == alphaLoc.id()
            locations()[0].name() == "Alpha Pantry"
            locations()[0].accessibilityNotes() == "Ground floor ramp access."
            locations()[0].shifts()*.id() == [pastPhysicalShift.id(), futurePhysicalShift.id()]
            locations()[0].shifts()[1].remainingSpots() == 2
            locations()[0].shifts()[1].slots().size() == 2
            locations()[0].shifts()[1].slots()*.id() == [slotOneId, slotTwoId]
            locations()[0].shifts()[1].slots()[0].remainingSpots() == 2
            locations()[0].shifts()[1].slots()[1].remainingSpots() == null
            locations()[1].id() == betaLoc.id()
            locations()[1].shifts().isEmpty()
            virtualShifts()*.id() == [pastVirtualShift.id(), futureVirtualShift.id()]
        }
        verifyAll(upcomingResp.body()) {
            upcomingResp.status == HttpStatus.OK
            locations()[0].shifts()*.id() == [futurePhysicalShift.id()]
            virtualShifts()*.id() == [futureVirtualShift.id()]
        }
    }

    def "DETAIL | anonymous GET /projects/{id}/detail omits slug from canonicalPath when slug is null"() {
        given: "an active project with no slug, contributions, or locations"
        def project = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Slugless Detail ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Active project without a slug for canonicalPath verification.")
                .withStatus(ACTIVE)
                .withSlug(null)
                .persist()

        when: "an anonymous visitor requests GET /projects/{id}/detail"
        def response = client.exchange(HttpRequest.GET("/projects/${project.id()}/detail"), ProjectDetailView)

        then: "canonicalPath falls back to /projects/{id} and lists default to empty"
        verifyAll(response.body()) {
            response.status == HttpStatus.OK
            id() == project.id()
            slug() == null
            canonicalPath() == "/projects/${project.id()}"
            contributions().isEmpty()
            locations().isEmpty()
            virtualShifts().isEmpty()
        }
    }

    def "DETAIL | anonymous GET /projects/slug/{slug} matches exact and mixed-case slugs and filters upcomingOnly"() {
        given: "an active project with a slug, location, and past and upcoming shifts"
        String suffix = UUID.randomUUID().toString().take(8)
        String expectedSlug = "river-cleanup-${suffix}"
        def location = dataBuilder.location()
                .withName("River Trailhead")
                .withAddress("400 River Rd", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7392d)
                .persist()
        def project = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("River Cleanup ${suffix}")
                .withDescription("Clean trash and invasive weeds along the riverfront path.")
                .withStatus(ACTIVE)
                .withSlug(expectedSlug)
                .withContribution(ContributionType.IN_PERSON, AvailabilityUnit.SPOT, "Trail Crew", "Trash pickup")
                .atLocation(location)
                .persist()

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC)
        def pastShift = dataBuilder.shift()
                .forProject(project)
                .atLocation(location)
                .withTimes(now.minusDays(2), now.minusDays(2).plusHours(2))
                .withCapacity(5)
                .persist()
        def futureShift = dataBuilder.shift()
                .forProject(project)
                .atLocation(location)
                .withTimes(now.plusDays(2), now.plusDays(2).plusHours(2))
                .withCapacity(5)
                .persist()

        when: "requesting by exact slug, uppercase slug, and upcomingOnly=true"
        def exactResp = client.exchange(HttpRequest.GET("/projects/slug/${expectedSlug}"), ProjectDetailView)
        def upperResp = client.exchange(HttpRequest.GET("/projects/slug/${expectedSlug.toUpperCase(Locale.ROOT)}"), ProjectDetailView)
        def upcomingResp = client.exchange(
                HttpRequest.GET("/projects/slug/${expectedSlug.toUpperCase(Locale.ROOT)}?upcomingOnly=true"),
                ProjectDetailView
        )

        then: "all requests resolve to the same project with case-insensitive matching and upcoming filtering"
        verifyAll(exactResp.body()) {
            exactResp.status == HttpStatus.OK
            id() == project.id()
            slug() == expectedSlug
            canonicalPath() == "/projects/${project.id()}/${expectedSlug}"
            contributions().size() == 1
            locations().size() == 1
            locations()[0].shifts()*.id() == [pastShift.id(), futureShift.id()]
        }
        verifyAll(upperResp.body()) {
            upperResp.status == HttpStatus.OK
            id() == project.id()
            slug() == expectedSlug
            locations()[0].shifts()*.id() == [pastShift.id(), futureShift.id()]
        }
        verifyAll(upcomingResp.body()) {
            upcomingResp.status == HttpStatus.OK
            id() == project.id()
            locations()[0].shifts()*.id() == [futureShift.id()]
        }
    }

    @Unroll
    def "DETAIL | anonymous GET #endpointType returns 404 for #scenario"(String endpointType, String scenario) {
        given: "a target path matching #scenario"
        String path = switch (scenario) {
            case "missing id" -> "/projects/${UUID.randomUUID()}/detail"
            case "soft-deleted project id" -> {
                def deleted = dataBuilder.project()
                        .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                        .withTitle("Deleted Detail Proj ${UUID.randomUUID().toString().take(8)}")
                        .withDescription("Soft-deleted project whose detail must return 404.")
                        .withStatus(ACTIVE)
                        .deleted()
                        .persist()
                yield "/projects/${deleted.id()}/detail"
            }
            case "unknown slug" -> "/projects/slug/does-not-exist-${UUID.randomUUID().toString().take(8)}"
            case "soft-deleted project slug" -> {
                String deletedSlug = "deleted-slug-${UUID.randomUUID().toString().take(8)}"
                dataBuilder.project()
                        .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                        .withTitle("Deleted Slug Proj ${UUID.randomUUID().toString().take(8)}")
                        .withDescription("Soft-deleted project whose slug must return 404.")
                        .withStatus(ACTIVE)
                        .withSlug(deletedSlug)
                        .deleted()
                        .persist()
                yield "/projects/slug/${deletedSlug}"
            }
            default -> throw new IllegalArgumentException(scenario)
        }

        when: "an anonymous visitor requests GET #path"
        client.exchange(HttpRequest.GET(path), ProjectDetailView)

        then: "404 NOT_FOUND is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.NOT_FOUND

        where:
        endpointType            | scenario
        "/projects/{id}/detail" | "missing id"
        "/projects/{id}/detail" | "soft-deleted project id"
        "/projects/slug/{slug}" | "unknown slug"
        "/projects/slug/{slug}" | "soft-deleted project slug"
    }

    @Unroll
    def "DETAIL | enforces visibility and authorization on #endpointType for draft and private-org projects"(String endpointType) {
        given: "a draft project under a public org and an active project under a private org with an org manager"
        String suffix = UUID.randomUUID().toString().take(8)
        def draftProject = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Draft Detail Proj ${suffix}")
                .withDescription("Draft project visible only to authorized members and admins.")
                .withStatus(DRAFT)
                .withSlug("draft-detail-${suffix}")
                .persist()

        def privateOrg = persistRestrictedOrg("private")
        def privateManager = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgManager(privateManager, privateOrg).persist()
        def privateProject = dataBuilder.project()
                .forOrg(privateOrg)
                .withTitle("Private Detail Proj ${suffix}")
                .withDescription("Active project under a private org for detail visibility checks.")
                .withStatus(ACTIVE)
                .withSlug("private-detail-${suffix}")
                .persist()

        String draftPath = endpointType == "id detail"
                ? "/projects/${draftProject.id()}/detail"
                : "/projects/slug/${draftProject.slug()}"
        String privatePath = endpointType == "id detail"
                ? "/projects/${privateProject.id()}/detail"
                : "/projects/slug/${privateProject.slug()}"

        when: "an anonymous visitor requests the draft project"
        client.exchange(HttpRequest.GET(draftPath), ProjectDetailView)

        then: "404 NOT_FOUND is returned"
        def anonDraftEx = thrown(HttpClientResponseException)
        anonDraftEx.status == HttpStatus.NOT_FOUND

        when: "an anonymous visitor requests the private-org project"
        client.exchange(HttpRequest.GET(privatePath), ProjectDetailView)

        then: "404 NOT_FOUND is returned"
        def anonPrivateEx = thrown(HttpClientResponseException)
        anonPrivateEx.status == HttpStatus.NOT_FOUND

        when: "an unauthorized authenticated user requests the draft project"
        client.exchange(asVolunteer(HttpRequest.GET(draftPath), TestPersonas.VICTOR_VOLUNTEER), ProjectDetailView)

        then: "403 FORBIDDEN is returned"
        def userDraftEx = thrown(HttpClientResponseException)
        userDraftEx.status == HttpStatus.FORBIDDEN

        when: "an unauthorized authenticated user requests the private-org project"
        client.exchange(asVolunteer(HttpRequest.GET(privatePath), TestPersonas.VICTOR_VOLUNTEER), ProjectDetailView)

        then: "403 FORBIDDEN is returned"
        def userPrivateEx = thrown(HttpClientResponseException)
        userPrivateEx.status == HttpStatus.FORBIDDEN

        when: "the owning org manager requests their draft project and private-org manager requests their private project"
        def draftManagerResp = client.exchange(
                asOrgManager(HttpRequest.GET(draftPath), TestPersonas.LAURA_LOCAL_MANAGER),
                ProjectDetailView
        )
        def privateManagerResp = client.exchange(
                authenticated(HttpRequest.GET(privatePath), privateManager.id().toString(), [privateManager.role().name()]),
                ProjectDetailView
        )

        then: "200 OK is returned for both managers"
        verifyAll(draftManagerResp.body()) {
            draftManagerResp.status == HttpStatus.OK
            id() == draftProject.id()
            status() == DRAFT
        }
        verifyAll(privateManagerResp.body()) {
            privateManagerResp.status == HttpStatus.OK
            id() == privateProject.id()
            organization().id() == privateOrg.id()
        }

        where:
        endpointType << ["id detail", "slug"]
    }
}
