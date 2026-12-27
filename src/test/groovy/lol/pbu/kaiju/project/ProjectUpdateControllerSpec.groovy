package lol.pbu.kaiju.project

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.boundary.BoundaryRepository
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.location.LocationRepository
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.organization.VerificationStatus
import lol.pbu.kaiju.shared.Coordinates
import lol.pbu.kaiju.user.User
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
import static lol.pbu.kaiju.project.ProjectType.STANDARD

@MicronautTest(transactional = false)
class ProjectUpdateControllerSpec extends BaseControllerSpec {
    @Inject
    ProjectRepository projectRepository

    @Inject
    LocationRepository locationRepository

    @Inject
    BoundaryRepository boundaryRepository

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

    private List<ProjectBoundaryRequest> denverBoundaries(String name = "Denver Boundary") {
        [
                new ProjectBoundaryRequest(
                        name,
                        [
                                new Coordinates(-105.0, 39.65),
                                new Coordinates(-104.8, 39.65),
                                new Coordinates(-104.8, 39.75),
                                new Coordinates(-105.0, 39.65)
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
                denverBoundaries()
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

    @Unroll
    def "UPDATE | org[#orgState] + mutation[#mutationKind] -> results in #expectedStatus"() {
        given: "a Denver region, organization in state #orgState, org manager, and ACTIVE physical project"
        Coordinate[] denverCoords = [
                new Coordinate(-105.1099, 39.7891),
                new Coordinate(-104.7432, 39.7912),
                new Coordinate(-104.7528, 39.6158),
                new Coordinate(-105.0536, 39.6137),
                new Coordinate(-105.1099, 39.7891)
        ]
        def region = dataBuilder.region()
                .withName("Journey1 Matrix Region ${UUID.randomUUID().toString().take(5)}")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(denverCoords))
                .persist()
        def orgBuilder = dataBuilder.organization()
                .withName("Journey1 Matrix Org ${UUID.randomUUID().toString().take(5)}")
                .asPublic()
        switch (orgState) {
            case "VERIFIED" -> orgBuilder.verified()
            case "UNVERIFIED" -> orgBuilder.unverified()
            case "PENDING_REVIEW" -> orgBuilder.withVerificationStatus(VerificationStatus.PENDING_REVIEW)
            case "SUSPENDED" -> orgBuilder.withVerificationStatus(VerificationStatus.SUSPENDED)
            case "REVOKED" -> orgBuilder.withVerificationStatus(VerificationStatus.REVOKED)
            case "EXPIRED" -> orgBuilder.verified().withVerificationExpiresAt(OffsetDateTime.now(ZoneOffset.UTC).minusHours(1))
        }
        def org = orgBuilder.persist()
        dataBuilder.linkOrganizationToRegion(org, region)
        User manager = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgManager(manager, org).persist()

        def initialLoc = dataBuilder.location()
                .withName("Matrix Initial Loc")
                .withAddressLine("1600 Stout St")
                .withCity("Denver")
                .withStateProvince("CO")
                .withPostalCode("80202")
                .withCountryCode("US")
                .atPoint(-104.9903, 39.7392)
                .persist()
        def initialBoundary = dataBuilder.boundary()
                .withName("Matrix Initial Bnd")
                .withGeometry(dataBuilder.geometryFactory.createPolygon([
                        new Coordinate(-105.00, 39.65),
                        new Coordinate(-104.85, 39.65),
                        new Coordinate(-104.85, 39.75),
                        new Coordinate(-105.00, 39.75),
                        new Coordinate(-105.00, 39.65)
                ] as Coordinate[]))
                .persist()
        def saved = dataBuilder.project()
                .forOrg(org)
                .withTitle("Matrix Active Project")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(ACTIVE)
                .atLocation(initialLoc)
                .withBoundary(initialBoundary)
                .persist()

        def sameLocReq = new ProjectLocationRequest("Matrix Initial Loc", "1600 Stout St", "Denver", "CO", "80202", "US", -104.9903d, 39.7392d)
        def movedLocReq = new ProjectLocationRequest("Matrix Moved Loc", "1700 Lincoln St", "Denver", "CO", "80203", "US", -104.9850d, 39.7435d)
        def sameBndReq = new ProjectBoundaryRequest("Matrix Initial Bnd", [
                new Coordinates(-105.00d, 39.65d),
                new Coordinates(-104.85d, 39.65d),
                new Coordinates(-104.85d, 39.75d),
                new Coordinates(-105.00d, 39.75d),
                new Coordinates(-105.00d, 39.65d)
        ])
        def inRegionBndReq = new ProjectBoundaryRequest("Matrix Moved In-Region Bnd", [
                new Coordinates(-104.95d, 39.66d),
                new Coordinates(-104.80d, 39.66d),
                new Coordinates(-104.80d, 39.76d),
                new Coordinates(-104.95d, 39.76d),
                new Coordinates(-104.95d, 39.66d)
        ])
        def partialBndReq = new ProjectBoundaryRequest("Matrix Partial Overhang Bnd", [
                new Coordinates(-105.20d, 39.66d),
                new Coordinates(-104.85d, 39.66d),
                new Coordinates(-104.85d, 39.76d),
                new Coordinates(-105.20d, 39.76d),
                new Coordinates(-105.20d, 39.66d)
        ])
        def outsideBndReq = new ProjectBoundaryRequest("Matrix Outside Bnd", [
                new Coordinates(-105.35d, 40.00d),
                new Coordinates(-105.25d, 40.00d),
                new Coordinates(-105.25d, 40.05d),
                new Coordinates(-105.35d, 40.05d),
                new Coordinates(-105.35d, 40.00d)
        ])

        List<ProjectLocationRequest> reqLocs = mutationKind == "MOVE_LOCATION_IN_REGION" ? [movedLocReq] : [sameLocReq]
        List<ProjectBoundaryRequest> reqBnds = switch (mutationKind) {
            case "MOVE_BOUNDARY_IN_REGION" -> [inRegionBndReq]
            case "MOVE_BOUNDARY_PARTIAL_OVERHANG" -> [partialBndReq]
            case "MOVE_BOUNDARY_OUTSIDE_REGION" -> [outsideBndReq]
            default -> [sameBndReq]
        }

        when: "the org manager updates the ACTIVE project"
        def updateReq = new UpdateProjectRequest(
                org.id(),
                null,
                "Updated Matrix Title",
                "Updated description with at least twenty characters.",
                STANDARD,
                reqLocs,
                reqBnds
        )
        def response = client.exchange(
                asStandardUser(HttpRequest.PUT("/projects/${saved.id()}", updateReq), manager.id().toString()),
                Project
        )
        Project updated = response.body()
        updated.locations()?.each { trackLocation(it.id()) }
        updated.boundaries()?.each { trackBoundary(it.id()) }

        then: "status in response and DB matches #expectedStatus"
        Project dbRow = projectRepository.findById(saved.id()).orElse(null)
        verifyAll {
            response.status == HttpStatus.OK
            updated.status() == expectedStatus
            dbRow != null
            dbRow.status() == expectedStatus
        }

        where:
        [orgState, mutationKind] << [
                ["VERIFIED", "UNVERIFIED", "PENDING_REVIEW", "SUSPENDED", "REVOKED", "EXPIRED"],
                [
                        "MOVE_LOCATION_IN_REGION",
                        "MOVE_BOUNDARY_IN_REGION",
                        "MOVE_BOUNDARY_PARTIAL_OVERHANG",
                        "MOVE_BOUNDARY_OUTSIDE_REGION",
                        "TITLE_ONLY_UNCHANGED_SPATIAL"
                ]
        ].combinations()

        expectedStatus = (mutationKind == "TITLE_ONLY_UNCHANGED_SPATIAL"
                || (orgState == "VERIFIED" && mutationKind in ["MOVE_LOCATION_IN_REGION", "MOVE_BOUNDARY_IN_REGION"]))
                ? ACTIVE
                : PENDING
    }

    @Unroll
    def "UPDATE | boundary expiry precision (#expiryLabel) and box-edge/multi-region/overlapping/virtual checks"() {
        given: "two adjacent integer-box regions linked to a verified org with an org manager"
        def regWest = dataBuilder.region()
                .withName("Adjacent West ${UUID.randomUUID().toString().take(5)}")
                .withGeometry(dataBuilder.geometryFactory.createPolygon([
                        new Coordinate(-105.0, 39.0),
                        new Coordinate(-104.0, 39.0),
                        new Coordinate(-104.0, 40.0),
                        new Coordinate(-105.0, 40.0),
                        new Coordinate(-105.0, 39.0)
                ] as Coordinate[]))
                .persist()
        def regEast = dataBuilder.region()
                .withName("Adjacent East ${UUID.randomUUID().toString().take(5)}")
                .withGeometry(dataBuilder.geometryFactory.createPolygon([
                        new Coordinate(-104.0, 39.0),
                        new Coordinate(-103.0, 39.0),
                        new Coordinate(-103.0, 40.0),
                        new Coordinate(-104.0, 40.0),
                        new Coordinate(-104.0, 39.0)
                ] as Coordinate[]))
                .persist()

        OffsetDateTime expiresAt = switch (expiryLabel) {
            case "1s past" -> OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(1)
            case "1h future" -> OffsetDateTime.now(ZoneOffset.UTC).plusHours(1)
            default -> null
        }
        def org = dataBuilder.organization()
                .withName("Journey1 Edge Org ${UUID.randomUUID().toString().take(5)}")
                .asPublic()
                .verified()
                .withVerificationExpiresAt(expiresAt)
                .persist()
        dataBuilder.linkOrganizationToRegion(org, regWest)
        dataBuilder.linkOrganizationToRegion(org, regEast)
        User manager = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgManager(manager, org).persist()

        def loc = dataBuilder.location()
                .withName("Box Site")
                .withAddressLine("10 Box Rd")
                .withCity("Denver")
                .withStateProvince("CO")
                .withPostalCode("80202")
                .withCountryCode("US")
                .atPoint(-104.5d, 39.5d)
                .persist()
        def savedBuilder = dataBuilder.project()
                .forOrg(org)
                .withTitle("Journey1 Edge Project")
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus(ACTIVE)
        if (!isVirtual) {
            savedBuilder.atLocation(loc)
        }
        def saved = savedBuilder.persist()

        List<ProjectLocationRequest> reqLocs = isVirtual
                ? []
                : [new ProjectLocationRequest("Box Site", "10 Box Rd", "Denver", "CO", "80202", "US", -104.5d, 39.5d)]

        List<ProjectBoundaryRequest> reqBnds = switch (boundaryCase) {
            case "exact box edge" -> [
                    new ProjectBoundaryRequest("Exact Box", [
                            new Coordinates(-105.0d, 39.0d),
                            new Coordinates(-104.0d, 39.0d),
                            new Coordinates(-104.0d, 40.0d),
                            new Coordinates(-105.0d, 40.0d),
                            new Coordinates(-105.0d, 39.0d)
                    ])
            ]
            case "spanning overlapping boundaries" -> [
                    new ProjectBoundaryRequest("Span West-East", [
                            new Coordinates(-104.5d, 39.2d),
                            new Coordinates(-103.5d, 39.2d),
                            new Coordinates(-103.5d, 39.8d),
                            new Coordinates(-104.5d, 39.8d),
                            new Coordinates(-104.5d, 39.2d)
                    ]),
                    new ProjectBoundaryRequest("Overlapping Zone", [
                            new Coordinates(-104.3d, 39.4d),
                            new Coordinates(-103.7d, 39.4d),
                            new Coordinates(-103.7d, 39.9d),
                            new Coordinates(-104.3d, 39.9d),
                            new Coordinates(-104.3d, 39.4d)
                    ])
            ]
            case "second boundary outside" -> [
                    new ProjectBoundaryRequest("First Inside", [
                            new Coordinates(-104.8d, 39.2d),
                            new Coordinates(-104.2d, 39.2d),
                            new Coordinates(-104.2d, 39.8d),
                            new Coordinates(-104.8d, 39.8d),
                            new Coordinates(-104.8d, 39.2d)
                    ]),
                    new ProjectBoundaryRequest("Second Outside", [
                            new Coordinates(-106.0d, 41.0d),
                            new Coordinates(-105.5d, 41.0d),
                            new Coordinates(-105.5d, 41.5d),
                            new Coordinates(-106.0d, 41.5d),
                            new Coordinates(-106.0d, 41.0d)
                    ])
            ]
            default -> [
                    new ProjectBoundaryRequest("Inside Box", [
                            new Coordinates(-104.8d, 39.2d),
                            new Coordinates(-104.2d, 39.2d),
                            new Coordinates(-104.2d, 39.8d),
                            new Coordinates(-104.8d, 39.8d),
                            new Coordinates(-104.8d, 39.2d)
                    ])
            ]
        }

        when: "updating the ACTIVE project boundary"
        def response = client.exchange(
                asStandardUser(HttpRequest.PUT("/projects/${saved.id()}", new UpdateProjectRequest(
                        org.id(),
                        null,
                        "Edge Updated Title",
                        "Updated description with at least twenty characters.",
                        STANDARD,
                        reqLocs,
                        reqBnds
                )), manager.id().toString()),
                Project
        )
        Project updated = response.body()
        updated.boundaries()?.each { trackBoundary(it.id()) }

        then: "resulting status matches #expectedStatus"
        verifyAll(updated) {
            status() == expectedStatus
            projectRepository.findById(saved.id()).orElseThrow().status() == expectedStatus
        }

        where:
        expiryLabel | isVirtual | boundaryCase                        || expectedStatus
        "1s past"   | false     | "inside"                            || PENDING
        "1h future" | false     | "inside"                            || ACTIVE
        "none"      | false     | "exact box edge"                    || ACTIVE
        "none"      | false     | "spanning overlapping boundaries"   || ACTIVE
        "none"      | false     | "second boundary outside"           || PENDING
        "none"      | true      | "inside"                            || PENDING
    }
}
