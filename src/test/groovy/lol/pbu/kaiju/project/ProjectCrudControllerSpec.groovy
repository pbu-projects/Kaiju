package lol.pbu.kaiju.project

import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.uri.UriBuilder
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.audit.ProjectAuditLogRepository
import lol.pbu.kaiju.boundary.BoundaryRepository
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.shared.Coordinates
import lol.pbu.kaiju.user.UserRole
import net.datafaker.Faker
import org.locationtech.jts.geom.Coordinate
import spock.lang.Shared
import spock.lang.Unroll

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.util.UUID

import static lol.pbu.kaiju.project.ProjectStatus.DRAFT
import static lol.pbu.kaiju.project.ProjectStatus.PENDING
import static lol.pbu.kaiju.project.ProjectType.STANDARD

@MicronautTest(transactional = false)
class ProjectCrudControllerSpec extends BaseControllerSpec {
    @Inject
    ProjectRepository projectRepository

    @Inject
    BoundaryRepository boundaryRepository

    @Inject
    ProjectAuditLogRepository projectAuditLogRepository

    @Inject
    ProjectController projectController

    private long countOutboxRows() {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement("SELECT COUNT(*) FROM notification_outbox");
             ResultSet rs = stmt.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 0L
        }
    }

    @Shared
    Faker faker = new Faker()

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
        "plain http imageUrl"                     | [imageUrl: "http://example.com/banner.png"]
        "uppercase http imageUrl"                 | [imageUrl: "HTTP://example.com/banner.png"]
        "javascript imageUrl"                     | [imageUrl: "javascript:alert(1)"]
        "ftp imageUrl"                            | [imageUrl: "ftp://example.com/banner.png"]
        "imageUrl over 500 chars"                 | [imageUrl: "https://example.com/" + ("a" * 490)]
        "imageUrl with userinfo"                  | [imageUrl: "https://user:pass@example.org/banner.png"]
        "imageUrl with empty userinfo"            | [imageUrl: "https://@example.org/banner.png"]
        "imageUrl targeting localhost"            | [imageUrl: "https://localhost:8080/banner.png"]
        "imageUrl targeting .local host"          | [imageUrl: "https://printer.local/banner.png"]
        "imageUrl targeting .internal host"       | [imageUrl: "https://metadata.google.internal/banner.png"]
        "imageUrl targeting loopback IPv4"        | [imageUrl: "https://127.0.0.1/banner.png"]
        "imageUrl targeting link-local IP"        | [imageUrl: "https://169.254.169.254/latest/meta-data/"]
        "imageUrl targeting loopback IPv6"        | [imageUrl: "https://[::1]/banner.png"]
        "imageUrl targeting 10/8 private IP"      | [imageUrl: "https://10.0.0.1/banner.png"]
        "imageUrl targeting 172.16/12 private IP"  | [imageUrl: "https://172.16.0.1/banner.png"]
        "imageUrl targeting 192.168/16 private IP" | [imageUrl: "https://192.168.1.1/banner.png"]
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
        "plain http imageUrl"                | [imageUrl: "http://example.com/banner.png"]
        "javascript imageUrl"                | [imageUrl: "javascript:alert(1)"]
        "imageUrl targeting metadata IP"     | [imageUrl: "https://169.254.169.254/latest/meta-data/"]
        "null contribution item"             | [contributions: [null]]
        "duplicate contribution type+title"  | [contributions: [[contributionType: "SKILL_BASED", availabilityUnit: "HOURS", title: "Translator"], [contributionType: "SKILL_BASED", availabilityUnit: "HOURS", title: "Translator"]]]
        "duplicate untitled contributions"   | [contributions: [[contributionType: "IN_PERSON", availabilityUnit: "SPOT", title: null], [contributionType: "IN_PERSON", availabilityUnit: "HOURS", title: ""]]]
    }

    @Unroll
    def "#method /projects by #callerLabel rejects #scenario with #expectedStatus without persisting changes"(
            String method,
            String callerLabel,
            String scenario,
            Map overrides,
            HttpStatus expectedStatus
    ) {
        given: "an organization with LEO_LOCAL_ADMIN as org admin and an existing project for PUT"
        def org = getRandomOrganization()
        dataBuilder.organizationUser().asOrgAdmin(TestPersonas.LEO_LOCAL_ADMIN.id, org.id()).persist()
        Project existing = method == "PUT"
                ? dataBuilder.project()
                        .forOrg(org)
                        .withTitle("Original Valid Project")
                        .withDescription("Original description that exceeds twenty characters.")
                        .withStatus(DRAFT)
                        .persist()
                : null
        long projectCountBefore = projectRepository.count()
        long boundaryCountBefore = boundaryRepository.count()
        Map payload = [
                organizationId: org.id(),
                title         : "Updated Spatial Project",
                description   : "Updated description that exceeds twenty characters.",
                projectType   : "STANDARD",
                status        : "DRAFT",
                boundaries    : defaultBoundaries()
        ] + overrides
        def baseRequest = method == "POST"
                ? HttpRequest.POST("/projects", payload)
                : HttpRequest.PUT("/projects/${existing.id()}", payload)
        def request = callerLabel == "globalAdmin"
                ? asGlobalAdmin(baseRequest)
                : asOrgAdmin(baseRequest, TestPersonas.LEO_LOCAL_ADMIN)

        when: "submitting the invalid spatial payload"
        client.exchange(request, Project)

        then: "expected HTTP status is returned and no project or boundary is created or mutated"
        def e = thrown(HttpClientResponseException)
        Project reloaded = existing != null ? projectRepository.findById(existing.id()).orElse(null) : null
        verifyAll {
            e.status == expectedStatus
            projectRepository.count() == projectCountBefore
            boundaryRepository.count() == boundaryCountBefore
            existing == null || (reloaded != null && reloaded.title() == "Original Valid Project")
        }

        where:
        [method, callerLabel, invalidCase] << [
                ["POST", "PUT"],
                ["globalAdmin", "orgAdmin"],
                [
                        [
                                scenario: "self-intersecting bowtie",
                                status  : HttpStatus.UNPROCESSABLE_ENTITY,
                                overrides: [boundaries: [[name: "Bowtie", coordinates: [
                                        [longitude: 0.0, latitude: 0.0],
                                        [longitude: 1.0, latitude: 1.0],
                                        [longitude: 1.0, latitude: 0.0],
                                        [longitude: 0.0, latitude: 1.0]
                                ]]]]
                        ],
                        [
                                scenario: "valid first boundary and bowtie second boundary",
                                status  : HttpStatus.UNPROCESSABLE_ENTITY,
                                overrides: [boundaries: [
                                        [name: "Valid", coordinates: [
                                                [longitude: -105.0, latitude: 39.0],
                                                [longitude: -104.0, latitude: 39.0],
                                                [longitude: -104.0, latitude: 40.0],
                                                [longitude: -105.0, latitude: 39.0]
                                        ]],
                                        [name: "Bowtie", coordinates: [
                                                [longitude: 0.0, latitude: 0.0],
                                                [longitude: 1.0, latitude: 1.0],
                                                [longitude: 1.0, latitude: 0.0],
                                                [longitude: 0.0, latitude: 1.0]
                                        ]]
                                ]]
                        ],
                        [
                                scenario: "degenerate closed 3-point ring",
                                status  : HttpStatus.BAD_REQUEST,
                                overrides: [boundaries: [[name: "Degenerate", coordinates: [
                                        [longitude: 0.0, latitude: 0.0],
                                        [longitude: 1.0, latitude: 1.0],
                                        [longitude: 0.0, latitude: 0.0]
                                ]]]]
                        ],
                        [
                                scenario: "null element in boundaries",
                                status  : HttpStatus.BAD_REQUEST,
                                overrides: [boundaries: [null]]
                        ],
                        [
                                scenario: "null element in locations",
                                status  : HttpStatus.BAD_REQUEST,
                                overrides: [locations: [null]]
                        ]
                ]
        ].combinations()
        scenario = invalidCase.scenario
        overrides = invalidCase.overrides
        expectedStatus = invalidCase.status
    }

    @Unroll
    def "#method /projects rejects #callerLabel with #expectedStatus before geometry validation on bowtie payload"(
            String method,
            String callerLabel,
            HttpStatus expectedStatus
    ) {
        given: "an existing project for PUT and a bowtie polygon payload"
        def org = getRandomOrganization()
        Project existing = method == "PUT"
                ? dataBuilder.project().forOrg(org).withStatus(DRAFT).persist()
                : null
        Map payload = [
                organizationId: org.id(),
                title         : "Unauthorized Bowtie Project",
                description   : "Description that exceeds twenty characters here.",
                projectType   : "STANDARD",
                status        : "DRAFT",
                boundaries    : [[name: "Bowtie", coordinates: [
                        [longitude: 0.0, latitude: 0.0],
                        [longitude: 1.0, latitude: 1.0],
                        [longitude: 1.0, latitude: 0.0],
                        [longitude: 0.0, latitude: 1.0]
                ]]]
        ]
        def baseRequest = method == "POST"
                ? HttpRequest.POST("/projects", payload)
                : HttpRequest.PUT("/projects/${existing.id()}", payload)
        def request = switch (callerLabel) {
            case "unauthenticated" -> baseRequest
            case "standardUser" -> asVolunteer(baseRequest, TestPersonas.VICTOR_VOLUNTEER)
            default -> asOrgAdmin(baseRequest, TestPersonas.URSULA_UTAH_ADMIN)
        }

        when: "submitting the bowtie payload as #callerLabel"
        client.exchange(request, Project)

        then: "auth fails before validation and never returns 422"
        def e = thrown(HttpClientResponseException)
        verifyAll {
            e.status == expectedStatus
            e.status != HttpStatus.UNPROCESSABLE_ENTITY
        }

        where:
        [method, callerSpec] << [
                ["POST", "PUT"],
                [
                        [label: "unauthenticated", status: HttpStatus.UNAUTHORIZED],
                        [label: "standardUser", status: HttpStatus.FORBIDDEN],
                        [label: "otherOrgAdmin", status: HttpStatus.FORBIDDEN]
                ]
        ].combinations()
        callerLabel = callerSpec.label
        expectedStatus = callerSpec.status
    }

    @Unroll
    def "CREATE | #actorRole with initial status #initialStatus produces expected outcome"() {
        given: "a region, verified org in that region, and actor matching #actorRole"
        Coordinate[] regionCoords = [
                new Coordinate(-105.1, 39.6),
                new Coordinate(-104.7, 39.6),
                new Coordinate(-104.7, 39.8),
                new Coordinate(-105.1, 39.8),
                new Coordinate(-105.1, 39.6)
        ]
        def region = dataBuilder.region()
                .withName("Initial Status Region ${UUID.randomUUID().toString().take(5)}")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(regionCoords))
                .persist()
        def org = dataBuilder.organization()
                .withName("Initial Status Org ${UUID.randomUUID().toString().take(5)}")
                .asPublic()
                .verified()
                .persist()
        dataBuilder.linkOrganizationToRegion(org, region)
        def actor = switch (actorRole) {
            case "GLOBAL_ADMIN" -> dataBuilder.user().asAdmin().persist()
            case "ORG_MANAGER" -> {
                def u = dataBuilder.user().asStandardUser().persist()
                dataBuilder.organizationUser().asOrgManager(u, org).persist()
                yield u
            }
            case "ORG_MEMBER" -> {
                def u = dataBuilder.user().asStandardUser().persist()
                dataBuilder.organizationUser().asOrgMember(u, org).persist()
                yield u
            }
            case "REGION_AGENT" -> {
                def u = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
                dataBuilder.regionUser().asRegionAgent(u, region).persist()
                yield u
            }
            case "REGION_DIRECTOR" -> {
                def u = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
                dataBuilder.regionUser().asRegionDirector(u, region).persist()
                yield u
            }
            default -> dataBuilder.user().asStandardUser().persist()
        }

        long projectCountBefore = projectRepository.count()
        long auditCountBefore = projectAuditLogRepository.count()
        long outboxCountBefore = countOutboxRows()

        Map payload = [
                organizationId: org.id(),
                title         : "Init Status ${actorRole} ${initialStatus}".toString(),
                description   : "Description with at least twenty characters here.",
                projectType   : "STANDARD",
                status        : initialStatus?.name(),
                locations     : [[
                        name       : "Denver Init Loc",
                        addressLine: "100 Main St",
                        city       : "Denver",
                        countryCode: "US",
                        longitude  : -104.9903d,
                        latitude   : 39.7392d
                ]],
                boundaries    : [[
                        name       : "Denver Init Bnd",
                        coordinates: [
                                [longitude: -105.0, latitude: 39.65],
                                [longitude: -104.8, latitude: 39.65],
                                [longitude: -104.8, latitude: 39.75],
                                [longitude: -105.0, latitude: 39.65]
                        ]
                ]]
        ]
        def req = switch (actorRole) {
            case "GLOBAL_ADMIN" -> asGlobalAdmin(HttpRequest.POST("/projects", payload), actor.id().toString())
            case "REGION_AGENT" -> asRegionAgent(HttpRequest.POST("/projects", payload), actor.id().toString())
            case "REGION_DIRECTOR" -> asRegionDirector(HttpRequest.POST("/projects", payload), actor.id().toString())
            default -> asStandardUser(HttpRequest.POST("/projects", payload), actor.id().toString())
        }

        when: "creating the project via HTTP POST"
        Project created = null
        HttpStatus actualHttpStatus = HttpStatus.OK
        try {
            def resp = client.exchange(req, Project)
            actualHttpStatus = resp.status
            created = track(resp.body())
            created.locations()?.each { trackLocation(it.id()) }
            created.boundaries()?.each { trackBoundary(it.id()) }
        } catch (HttpClientResponseException ex) {
            actualHttpStatus = ex.status
        }

        then: "HTTP status, persisted state, and side effects match expectations"
        boolean allowed = initialStatus in [null, DRAFT, PENDING, ProjectStatus.ACTIVE]
        HttpStatus expectedHttpStatus = actorRole == "STANDARD_USER_NON_MEMBER"
                ? HttpStatus.FORBIDDEN
                : (allowed ? HttpStatus.OK : HttpStatus.BAD_REQUEST)
        ProjectStatus expectedSavedStatus = switch (initialStatus) {
            case null, DRAFT -> DRAFT
            case PENDING, ProjectStatus.ACTIVE -> (actorRole in ["ORG_MANAGER", "REGION_AGENT", "REGION_DIRECTOR"])
                    ? ProjectStatus.ACTIVE
                    : PENDING
            default -> null
        }
        if (expectedHttpStatus == HttpStatus.OK) {
            verifyAll {
                actualHttpStatus == HttpStatus.OK
                created != null
                created.status() == expectedSavedStatus
            }
        } else {
            verifyAll {
                actualHttpStatus == expectedHttpStatus
                projectRepository.count() == projectCountBefore
                projectAuditLogRepository.count() == auditCountBefore
                countOutboxRows() == outboxCountBefore
            }
        }

        where:
        [actorRole, initialStatus] << [
                ["GLOBAL_ADMIN", "ORG_MANAGER", "ORG_MEMBER", "REGION_AGENT", "REGION_DIRECTOR", "STANDARD_USER_NON_MEMBER"],
                [null, DRAFT, PENDING, ProjectStatus.ACTIVE, ProjectStatus.PENDING_UPDATE, ProjectStatus.FLAGGED, ProjectStatus.REJECTED]
        ].combinations()
    }

    def "CREATE | non-member gets 403 before validation on REJECTED bowtie payload, and GLOBAL_ADMIN gets 400 on REJECTED without org"() {
        given: "a non-member standard user, a global admin, and a valid organization"
        def org = getRandomOrganization()
        def nonMember = dataBuilder.user().asStandardUser().persist()
        def admin = dataBuilder.user().asAdmin().persist()

        when: "non-member submits REJECTED status with a self-intersecting bowtie boundary"
        client.exchange(
                asStandardUser(HttpRequest.POST("/projects", [
                        organizationId: org.id(),
                        title         : "Non-member Rejected Bowtie",
                        description   : "Description with at least twenty characters here.",
                        projectType   : "STANDARD",
                        status        : "REJECTED",
                        boundaries    : [[name: "Bowtie", coordinates: [
                                [longitude: 0.0, latitude: 0.0],
                                [longitude: 1.0, latitude: 1.0],
                                [longitude: 1.0, latitude: 0.0],
                                [longitude: 0.0, latitude: 1.0]
                        ]]]
                ]), nonMember.id().toString()),
                Project
        )

        then: "403 Forbidden is thrown before status or geometry validation"
        def forbiddenEx = thrown(HttpClientResponseException)
        forbiddenEx.status == HttpStatus.FORBIDDEN

        when: "global admin submits REJECTED status without an organization"
        client.exchange(
                asGlobalAdmin(HttpRequest.POST("/projects", [
                        organizationId: null,
                        title         : "Admin Rejected Missing Org",
                        description   : "Description with at least twenty characters here.",
                        projectType   : "STANDARD",
                        status        : "REJECTED",
                        boundaries    : defaultBoundaries()
                ]), admin.id().toString()),
                Project
        )

        then: "400 Bad Request is thrown"
        def badEx = thrown(HttpClientResponseException)
        badEx.status == HttpStatus.BAD_REQUEST
    }
}
