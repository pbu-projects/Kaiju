package lol.pbu.kaiju.shift

import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.location.LocationRepository
import lol.pbu.kaiju.project.ContributionType
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectService
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.signup.ShiftRosterEntryView
import lol.pbu.kaiju.signup.ShiftSignupView
import lol.pbu.kaiju.signup.SignupStatus
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.util.UUID

import static java.time.temporal.ChronoUnit.SECONDS

@MicronautTest(transactional = false)
class ShiftCrudControllerSpec extends BaseControllerSpec {

    @Inject
    ShiftRepository shiftRepository

    @Inject
    LocationRepository locationRepository

    @Inject
    ShiftController shiftController

    @Inject
    ShiftService shiftService

    @Inject
    ProjectService projectService

    def setup() {
        ensureFixtures()
    }

    private long countPublicActiveShifts() {
        return shiftRepository.countByIdIsNotNull()
    }

    private CursoredPage<Shift> findPublicActiveShifts(CursoredPageable pageable) {
        return shiftService.getActiveShifts(pageable)
    }

    private void ensureFixtures() {
        if (locationRepository.count() == 0) {
            dataBuilder.location()
                    .withName("Default Shift Loc")
                    .withAddressLine("123 Main")
                    .withCity("Denver")
                    .withStateProvince("CO")
                    .withPostalCode("80202")
                    .withCountryCode("US")
                    .atPoint(-104.9903d, 39.7392d)
                    .persist()
        }
        UUID projectId = getRandomProject().id()
        if (countPublicActiveShifts() == 0) {
            dataBuilder.shift()
                    .forProject(projectId)
                    .asVirtual()
                    .persist()
        }
    }

    private Project getRandomProject() {
        def projects = projectService.getPublicProjects(CursoredPageable.from(1, Sort.UNSORTED)).content
        if (projects.isEmpty()) {
            return dataBuilder.project()
                    .withTitle("Shift Test Proj")
                    .withDescription("Test project description exceeding 20 chars")
                    .withStatus(ProjectStatus.ACTIVE)
                    .persist()
        }
        return projects.first()
    }

    private Location getRandomLocation() {
        def locs = locationRepository.findAll(CursoredPageable.from(1, Sort.UNSORTED)).content
        if (locs.isEmpty()) {
            return dataBuilder.location()
                    .withName("Default Shift Loc")
                    .withAddressLine("123 Main")
                    .withCity("Denver")
                    .withStateProvince("CO")
                    .withPostalCode("80202")
                    .withCountryCode("US")
                    .atPoint(-104.9903d, 39.7392d)
                    .persist()
        }
        return locs.first()
    }

    private UUID getAnyShiftId() {
        def shifts = findPublicActiveShifts(CursoredPageable.from(1, Sort.UNSORTED)).content
        if (shifts.isEmpty()) {
            def shift = dataBuilder.shift()
                    .forProject(getRandomProject())
                    .asVirtual()
                    .persist()
            return shift.id()
        }
        return shifts.first().id()
    }

    /********** CREATE Tests **********/

    def "CREATE | should successfully save a valid virtual shift when called by admin"() {
        given: "a new valid virtual shift request"
        def project = getRandomProject()
        def startTime = OffsetDateTime.now()
        def endTime = startTime.plusHours(2)
        def request = new CreateShiftRequest(project.id(), true, null, startTime, endTime, null)

        when: "the shift is added by admin via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/shifts", request)), Shift)
        Shift saved = track(response.body())

        then: "the response is 200 OK and shift is persisted with a generated ID"
        verifyAll {
            response.status == HttpStatus.OK
            saved.id() != null
            saved.project().id() == project.id()
            saved.isVirtual()
            saved.location() == null
        }

        and: "it can be retrieved from the database"
        def result = shiftRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            it != null
            it.id() == saved.id()
            it.project().id() == project.id()
            it.isVirtual() == true
            it.location() == null
        }
    }

    def "CREATE | should successfully save a valid physical shift when called by admin"() {
        given: "a new valid physical shift request"
        def location = getRandomLocation()
        def project = dataBuilder.project()
                .withTitle("Physical Shift Test Proj")
                .withDescription("Test project description exceeding 20 chars")
                .withStatus(ProjectStatus.ACTIVE)
                .atLocation(location)
                .persist()
        def startTime = OffsetDateTime.now()
        def endTime = startTime.plusHours(2)
        def request = new CreateShiftRequest(project.id(), false, location.id(), startTime, endTime, null)

        when: "the shift is added by admin via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/shifts", request)), Shift)
        Shift saved = track(response.body())

        then: "the response is 200 OK and shift is persisted with a generated ID"
        verifyAll {
            response.status == HttpStatus.OK
            saved.id() != null
            saved.project().id() == project.id()
            (!saved.isVirtual())
            saved.location().id() == location.id()
        }

        and: "it can be retrieved from the database"
        def result = shiftRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            it != null
            it.id() == saved.id()
            it.project().id() == project.id()
            it.isVirtual() == false
            it.location().id() == location.id()
        }
    }

    def "CREATE | should succeed when called by org manager of project organization"() {
        given: "a project belonging to Denver Metro Branch where Laura is Org Manager"
        def project = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Laura Managed Proj")
                .withDescription("Project managed by Laura exceeding 20 chars")
                .persist()
        UUID projectId = project.id()
        def request = new CreateShiftRequest(projectId, true, null, OffsetDateTime.now(), OffsetDateTime.now().plusHours(2), null)

        when: "the org manager adds shift via HTTP POST"
        def response = client.exchange(asOrgManager(HttpRequest.POST("/shifts", request), TestPersonas.LAURA_LOCAL_MANAGER), Shift)
        Shift saved = track(response.body())

        then: "the shift is persisted with 200 OK"
        verifyAll {
            response.status == HttpStatus.OK
            saved.id() != null
        }
    }

    def "CREATE | should throw 403 Forbidden when standard user attempts to add shift for unmanaged project"() {
        given: "a standard user and a project"
        def project = getRandomProject()
        def request = new CreateShiftRequest(project.id(), true, null, OffsetDateTime.now(), OffsetDateTime.now().plusHours(2), null)

        when: "the standard user attempts to add shift via HTTP POST"
        client.exchange(asVolunteer(HttpRequest.POST("/shifts", request), TestPersonas.VICTOR_VOLUNTEER), Shift)

        then: "a 403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "CREATE | should batch resolve tags when creating a shift"() {
        given: "an active project and two persisted tags"
        def project = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Shift Tag Proj ${UUID.randomUUID()}")
                .withDescription("Active project used to test tag batching.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        def tag1 = dataBuilder.tag().withName("shift-tag-a-${UUID.randomUUID().toString().take(8)}").persist()
        def tag2 = dataBuilder.tag().withName("shift-tag-b-${UUID.randomUUID().toString().take(8)}").persist()
        def start = OffsetDateTime.now().plusDays(1)
        def end = start.plusHours(2)
        def createRequest = new CreateShiftRequest(project.id(), true, null, start, end, [tag1.id(), tag2.id()])

        when: "an authorized manager creates a virtual shift with two tags"
        def response = client.exchange(
                asOrgManager(HttpRequest.POST("/shifts", createRequest), TestPersonas.LAURA_LOCAL_MANAGER),
                Shift
        )
        Shift saved = track(response.body())

        then: "both tags are attached and persisted in PostgreSQL"
        def fetched = client.exchange(
                asOrgManager(HttpRequest.GET("/shifts/${saved.id()}"), TestPersonas.LAURA_LOCAL_MANAGER),
                ShiftView
        ).body()
        def dbShift = shiftRepository.findById(saved.id()).orElse(null)
        verifyAll {
            response.status == HttpStatus.OK
            saved.tags() != null
            saved.tags()*.id().toSet() == [tag1.id(), tag2.id()].toSet()
            fetched.tags() != null
            fetched.tags()*.id().toSet() == [tag1.id(), tag2.id()].toSet()
            dbShift != null
            dbShift.tags() != null
            dbShift.tags()*.id().toSet() == [tag1.id(), tag2.id()].toSet()
        }
    }

    def "CREATE | should hide location existence oracle from unauthorized callers"() {
        given: "an active project and a request referencing a non-existent location"
        def project = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Shift Oracle Proj ${UUID.randomUUID()}")
                .withDescription("Active project used to test location oracle.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        def start = OffsetDateTime.now().plusDays(1)
        def end = start.plusHours(2)
        def oracleRequest = new CreateShiftRequest(project.id(), false, UUID.randomUUID(), start, end, null)

        when: "an outsider tries to create a shift referencing a non-existent location"
        client.exchange(asVolunteer(HttpRequest.POST("/shifts", oracleRequest), TestPersonas.VICTOR_VOLUNTEER), Shift)

        then: "403 FORBIDDEN is returned instead of leaking 404 for the location"
        def outsiderErr = thrown(HttpClientResponseException)
        outsiderErr.status == HttpStatus.FORBIDDEN
    }

    def "CREATE | should reject unauthenticated POST /shifts with 401 UNAUTHORIZED"() {
        given: "a valid create shift request"
        def project = getRandomProject()
        def request = new CreateShiftRequest(project.id(), true, null, OffsetDateTime.now(), OffsetDateTime.now().plusHours(2), null)

        when: "an unauthenticated caller attempts to add shift"
        client.exchange(HttpRequest.POST("/shifts", request), Shift)

        then: "a 401 UNAUTHORIZED is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    @Unroll
    def "CREATE | should throw 400 Bad Request on invalid location logic: #testCase"(String testCase, boolean isVirtual, UUID locationId) {
        given: "a request with invalid location logic"
        def project = getRandomProject()
        def request = new CreateShiftRequest(project.id(), isVirtual, locationId, OffsetDateTime.now(), OffsetDateTime.now().plusHours(2), null)

        when: "attempting to create shift via HTTP POST"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/shifts", request)), Shift)

        then: "a 400 Bad Request is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        testCase                            | isVirtual | locationId
        "physical shift without locationId" | false     | null
        "virtual shift with locationId"     | true      | UUID.randomUUID()
    }

    def "CREATE | should throw 404 Not Found when project does not exist"() {
        given: "a non-existent project id"
        def nonExistentProjectId = UUID.randomUUID()
        def request = new CreateShiftRequest(nonExistentProjectId, true, null, OffsetDateTime.now(), OffsetDateTime.now().plusHours(2), null)

        when: "attempting to create shift"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/shifts", request)), Shift)

        then: "a 404 Not Found is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "CREATE | should return 403 Forbidden when outsider targets non-existent project"() {
        given: "a shift request targeting a non-existent project ID"
        def start = OffsetDateTime.now().plusDays(1)
        def end = start.plusHours(2)
        def request = new CreateShiftRequest(UUID.randomUUID(), true, null, start, end, null)

        when: "an unrelated volunteer tries to add a shift to a non-existent project"
        client.exchange(
                asVolunteer(HttpRequest.POST("/shifts", request), TestPersonas.VICTOR_VOLUNTEER),
                Shift
        )

        then: "403 Forbidden is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "CREATE | should return 403 Forbidden when outsider targets soft-deleted project"() {
        given: "a soft-deleted project"
        def deletedProject = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Deleted Shift Oracle Proj ${UUID.randomUUID()}")
                .withDescription("Soft-deleted project used to verify outsiders receive 403 instead of 404.")
                .withStatus(ProjectStatus.ACTIVE)
                .deleted()
                .persist()
        def start = OffsetDateTime.now().plusDays(1)
        def end = start.plusHours(2)
        def request = new CreateShiftRequest(deletedProject.id(), true, null, start, end, null)

        when: "an unrelated volunteer tries to add a shift to the soft-deleted project"
        client.exchange(
                asVolunteer(HttpRequest.POST("/shifts", request), TestPersonas.VICTOR_VOLUNTEER),
                Shift
        )

        then: "403 Forbidden is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "CREATE | should persist shift capacity"() {
        given: "an active virtual project and a create shift request with capacity 15"
        def project = getRandomProject()
        def start = OffsetDateTime.now().plusDays(1)
        def end = start.plusHours(2)
        def createRequest = new CreateShiftRequest(project.id(), true, null, start, end, 15, null)

        when: "creating the shift via HTTP POST"
        def createResponse = client.exchange(asGlobalAdmin(HttpRequest.POST("/shifts", createRequest)), Shift)
        Shift created = track(createResponse.body())

        then: "capacity is persisted and returned"
        verifyAll(created) {
            createResponse.status == HttpStatus.OK
            id() != null
            capacity() == 15
            shiftRepository.findById(id()).orElseThrow().capacity() == 15
        }
    }

    @Unroll
    def "CREATE | should reject invalid capacity #invalidCapacity with 400 BAD_REQUEST"(Integer invalidCapacity) {
        given: "an active virtual project and a create shift request with invalid capacity"
        def project = getRandomProject()
        def start = OffsetDateTime.now().plusDays(1)
        def request = new CreateShiftRequest(project.id(), true, null, start, start.plusHours(2), invalidCapacity, null)

        when: "attempting to create a shift with invalid capacity"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/shifts", request)), Shift)

        then: "400 Bad Request is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        invalidCapacity << [0, -1]
    }

    def "CREATE | empty tagIds list creates shift with no tags"() {
        given: "a project and a create shift request with an empty tag list"
        def project = getRandomProject()
        def start = OffsetDateTime.now().plusDays(1)
        def end = start.plusHours(2)
        def request = new CreateShiftRequest(project.id(), true, null, start, end, [])

        when: "addShift is called directly with an empty tagIds list"
        Shift saved = track(shiftController.addShift(request, createPrincipal(TestPersonas.SARAH_ADMIN.id)))

        then: "the shift is created with an empty tags list"
        verifyAll(saved) {
            id() != null
            tags() != null
            tags().isEmpty()
        }
    }

    @Unroll
    def "CREATE | virtual shift timezone '#rawTimezone' persists as '#expectedStored' and reads as '#expectedView'"() {
        given: "an active virtual project"
        def project = getRandomProject()
        def start = OffsetDateTime.now().plusDays(1).truncatedTo(SECONDS)
        def end = start.plusHours(2)
        def request = new CreateShiftRequest(project.id(), true, null, start, end, 10, rawTimezone, null)

        when: "creating the virtual shift and reading it via GET /shifts/{id}"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/shifts", request)), Shift)
        Shift saved = track(response.body())
        ShiftView view = client.exchange(asGlobalAdmin(HttpRequest.GET("/shifts/${saved.id()}")), ShiftView).body()
        Shift dbShift = shiftRepository.findById(saved.id()).orElseThrow()

        then: "raw response and DB store normalized timezone while ShiftView returns effective timezone"
        verifyAll {
            response.status == HttpStatus.OK
            saved.timezone() == expectedStored
            dbShift.timezone() == expectedStored
            view.timezone() == expectedView
        }

        where:
        rawTimezone          | expectedStored   | expectedView
        "  America/Denver  " | "America/Denver" | "America/Denver"
        null                 | null             | "UTC"
        "   "                | null             | "UTC"
    }

    def "CREATE | physical shift returns venue timezone on GET /shifts/{id} and keeps shift timezone null"() {
        given: "an active project with a Denver location"
        def location = dataBuilder.location()
                .withName("Venue TZ Loc")
                .withAddress("123 Main", "Denver", "CO", "80202", "US")
                .withTimezone("America/Denver")
                .persist()
        def project = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Physical TZ Proj ${UUID.randomUUID()}")
                .withDescription("Project for testing physical shift effective timezone.")
                .withStatus(ProjectStatus.ACTIVE)
                .atLocation(location)
                .persist()
        def start = OffsetDateTime.now().plusDays(1).truncatedTo(SECONDS)
        def request = new CreateShiftRequest(project.id(), false, location.id(), start, start.plusHours(2), 10, null, null)

        when: "creating the physical shift and fetching it via GET /shifts/{id}"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/shifts", request)), Shift)
        Shift saved = track(response.body())
        ShiftView view = client.exchange(asGlobalAdmin(HttpRequest.GET("/shifts/${saved.id()}")), ShiftView).body()

        then: "raw shift timezone is null and ShiftView returns the venue timezone"
        verifyAll {
            response.status == HttpStatus.OK
            saved.timezone() == null
            view.timezone() == "America/Denver"
        }
    }

    /********** UPDATE Tests **********/

    def "UPDATE | should replace persisted shift tags in PostgreSQL"() {
        given: "an existing virtual shift with an initial tag and a replacement tag"
        def project = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Shift Update Tag Proj ${UUID.randomUUID()}")
                .withDescription("Active project used to test updating shift tags.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        def oldTag = dataBuilder.tag().withName("old-shift-tag-${UUID.randomUUID().toString().take(8)}").persist()
        def newTag = dataBuilder.tag().withName("new-shift-tag-${UUID.randomUUID().toString().take(8)}").persist()
        def start = OffsetDateTime.now().plusDays(1)
        def end = start.plusHours(2)
        Shift created = track(client.exchange(
                asOrgManager(HttpRequest.POST("/shifts", new CreateShiftRequest(project.id(), true, null, start, end, [oldTag.id()])), TestPersonas.LAURA_LOCAL_MANAGER),
                Shift
        ).body())

        when: "updating the shift with a new tag list"
        def updateRequest = new UpdateShiftRequest(true, null, start.plusHours(1), end.plusHours(1), [newTag.id()])
        def response = client.exchange(
                asOrgManager(HttpRequest.PUT("/shifts/${created.id()}", updateRequest), TestPersonas.LAURA_LOCAL_MANAGER),
                Shift
        )
        Shift updated = response.body()

        then: "GET /shifts/{id} and PostgreSQL reflect the replaced tags"
        def fetched = client.exchange(
                asOrgManager(HttpRequest.GET("/shifts/${created.id()}"), TestPersonas.LAURA_LOCAL_MANAGER),
                ShiftView
        ).body()
        def dbShift = shiftRepository.findById(created.id()).orElse(null)
        verifyAll {
            response.status == HttpStatus.OK
            updated.tags()*.id().toSet() == [newTag.id()].toSet()
            fetched.tags()*.id().toSet() == [newTag.id()].toSet()
            dbShift != null
            dbShift.tags()*.id().toSet() == [newTag.id()].toSet()
        }
    }

    def "UPDATE | should update shift capacity"() {
        given: "an existing virtual shift with capacity 15"
        def start = OffsetDateTime.now().plusDays(1)
        def end = start.plusHours(2)
        Shift created = track(dataBuilder.shift()
                .forProject(getRandomProject())
                .asVirtual()
                .withTimes(start, end)
                .withCapacity(15)
                .persist())

        when: "updating the shift capacity to 30"
        def updateRequest = new UpdateShiftRequest(true, null, start.plusHours(1), end.plusHours(1), 30, null)
        def updateResponse = client.exchange(asGlobalAdmin(HttpRequest.PUT("/shifts/${created.id()}", updateRequest)), Shift)

        then: "updated capacity is returned and saved in PostgreSQL"
        verifyAll {
            updateResponse.status == HttpStatus.OK
            updateResponse.body().capacity() == 30
            shiftRepository.findById(created.id()).orElseThrow().capacity() == 30
        }
    }

    @Unroll
    def "UPDATE | should reject invalid capacity #invalidCapacity with 400 BAD_REQUEST"(Integer invalidCapacity) {
        given: "an existing shift ID and an update request with invalid capacity"
        UUID id = getAnyShiftId()
        def start = OffsetDateTime.now().plusDays(1)
        def updateRequest = new UpdateShiftRequest(true, null, start, start.plusHours(2), invalidCapacity, null)

        when: "attempting to update the shift with invalid capacity"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/shifts/${id}", updateRequest)), Shift)

        then: "400 Bad Request is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        invalidCapacity << [0, -1]
    }

    def "UPDATE | should successfully update an existing shift when called by admin"() {
        given: "an existing shift's details"
        def shift = track(dataBuilder.shift()
                .forProject(getRandomProject())
                .asVirtual()
                .persist())
        UUID id = shift.id()
        def newStart = OffsetDateTime.now().plusDays(1)
        def newEnd = newStart.plusHours(4)
        def updateRequest = new UpdateShiftRequest(true, null, newStart, newEnd, null)

        when: "the shift is updated by admin via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/shifts/${id}", updateRequest)), Shift)
        Shift updated = response.body()

        then: "the response is 200 OK and contains updated data"
        verifyAll {
            response.status == HttpStatus.OK
            updated.id() == id
            updated.startTime() == newStart
            updated.endTime() == newEnd
        }

        and: "the changes are persisted in the database"
        def dbResult = shiftRepository.findById(id).orElse(null)
        verifyAll {
            dbResult != null
            dbResult.startTime().toInstant().truncatedTo(SECONDS) == newStart.toInstant().truncatedTo(SECONDS)
            dbResult.endTime().toInstant().truncatedTo(SECONDS) == newEnd.toInstant().truncatedTo(SECONDS)
        }
    }

    def "UPDATE | should throw 403 Forbidden when standard user attempts to update unmanaged shift"() {
        given: "an existing shift and an unauthorized user"
        UUID id = getAnyShiftId()
        def updateRequest = new UpdateShiftRequest(true, null, OffsetDateTime.now().plusDays(1), OffsetDateTime.now().plusDays(1).plusHours(2), null)

        when: "unauthorized user attempts to update shift via HTTP PUT"
        client.exchange(asVolunteer(HttpRequest.PUT("/shifts/${id}", updateRequest), TestPersonas.VICTOR_VOLUNTEER), Shift)

        then: "a 403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "UPDATE | should reject unauthenticated PUT /shifts/{id} with 401 UNAUTHORIZED"() {
        given: "an existing shift ID and update request"
        UUID id = getAnyShiftId()
        def updateRequest = new UpdateShiftRequest(true, null, OffsetDateTime.now().plusDays(1), OffsetDateTime.now().plusDays(1).plusHours(2), null)

        when: "an unauthenticated caller attempts to update a shift"
        client.exchange(HttpRequest.PUT("/shifts/${id}", updateRequest), Shift)

        then: "a 401 UNAUTHORIZED is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "UPDATE | should fail to update a non-existent shift when called by admin"() {
        given: "a random non-existent ID and an update request"
        def nonExistentId = UUID.randomUUID()
        def updateRequest = new UpdateShiftRequest(true, null, OffsetDateTime.now(), OffsetDateTime.now().plusHours(2), null)

        when: "an update is attempted by admin via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/shifts/${nonExistentId}", updateRequest)), Shift)

        then: "a 404 NOT FOUND is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "UPDATE | should return 403 Forbidden when outsider targets non-existent shift"() {
        given: "a valid update request for a non-existent shift ID"
        def start = OffsetDateTime.now().plusDays(1)
        def end = start.plusHours(2)
        def updateRequest = new UpdateShiftRequest(true, null, start, end, null)

        when: "an unrelated volunteer tries to update a non-existent shift"
        client.exchange(
                asVolunteer(HttpRequest.PUT("/shifts/${UUID.randomUUID()}", updateRequest), TestPersonas.VICTOR_VOLUNTEER),
                Shift
        )

        then: "403 Forbidden is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "UPDATE | should return 403 Forbidden when outsider targets shift on soft-deleted project"() {
        given: "a shift on a soft-deleted project"
        def deletedProject = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Deleted Update Shift Proj ${UUID.randomUUID()}")
                .withDescription("Soft-deleted project with a shift for update oracle protection.")
                .withStatus(ProjectStatus.ACTIVE)
                .deleted()
                .persist()
        def deletedShift = dataBuilder.shift().forProject(deletedProject).asVirtual().persist()
        def start = OffsetDateTime.now().plusDays(1)
        def end = start.plusHours(2)
        def updateRequest = new UpdateShiftRequest(true, null, start, end, null)

        when: "an unrelated volunteer tries to update the shift on the soft-deleted project"
        client.exchange(
                asVolunteer(HttpRequest.PUT("/shifts/${deletedShift.id()}", updateRequest), TestPersonas.VICTOR_VOLUNTEER),
                Shift
        )

        then: "403 Forbidden is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "UPDATE | should return 404 Not Found when owning org manager targets shift on soft-deleted project"() {
        given: "a shift on a soft-deleted project"
        def deletedProject = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Deleted Update Shift Proj ${UUID.randomUUID()}")
                .withDescription("Soft-deleted project with a shift for update oracle protection.")
                .withStatus(ProjectStatus.ACTIVE)
                .deleted()
                .persist()
        def deletedShift = dataBuilder.shift().forProject(deletedProject).asVirtual().persist()
        def start = OffsetDateTime.now().plusDays(1)
        def end = start.plusHours(2)
        def updateRequest = new UpdateShiftRequest(true, null, start, end, null)

        when: "the owning org manager tries to update the shift on the soft-deleted project"
        client.exchange(
                asOrgManager(HttpRequest.PUT("/shifts/${deletedShift.id()}", updateRequest), TestPersonas.LAURA_LOCAL_MANAGER),
                Shift
        )

        then: "404 Not Found is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "UPDATE | should throw 400 Bad Request on invalid location logic: #testCase"(String testCase, boolean isVirtual, UUID locationId) {
        given: "an existing shift and an update request with invalid location logic"
        UUID id = getAnyShiftId()
        def updateRequest = new UpdateShiftRequest(isVirtual, locationId, OffsetDateTime.now().plusDays(1), OffsetDateTime.now().plusDays(1).plusHours(2), null)

        when: "attempting to update shift via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/shifts/${id}", updateRequest)), Shift)

        then: "a 400 Bad Request is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        testCase                            | isVirtual | locationId
        "physical shift without locationId" | false     | null
        "virtual shift with locationId"     | true      | UUID.randomUUID()
    }

    def "UPDATE | updates and clears virtual shift timezone and clears timezone when switching to physical"() {
        given: "a project with a location and a virtual shift initialized with America/Denver"
        def location = dataBuilder.location()
                .withName("Switch Loc")
                .withAddress("456 Main", "Denver", "CO", "80202", "US")
                .withTimezone("America/Denver")
                .persist()
        def project = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Switch Shift TZ Proj ${UUID.randomUUID()}")
                .withDescription("Project for virtual and physical shift timezone updates.")
                .withStatus(ProjectStatus.ACTIVE)
                .atLocation(location)
                .persist()
        def start = OffsetDateTime.now().plusDays(2).truncatedTo(SECONDS)
        def end = start.plusHours(2)
        Shift created = track(client.exchange(
                asGlobalAdmin(HttpRequest.POST("/shifts", new CreateShiftRequest(project.id(), true, null, start, end, 10, "America/Denver", null))),
                Shift
        ).body())

        when: "updating virtual shift timezone to America/New_York"
        def nyResp = client.exchange(
                asGlobalAdmin(HttpRequest.PUT("/shifts/${created.id()}", new UpdateShiftRequest(true, null, start, end, 10, "America/New_York", null))),
                Shift
        )
        ShiftView nyView = client.exchange(asGlobalAdmin(HttpRequest.GET("/shifts/${created.id()}")), ShiftView).body()

        then: "timezone is updated in DB and ShiftView"
        verifyAll {
            nyResp.status == HttpStatus.OK
            nyResp.body().timezone() == "America/New_York"
            shiftRepository.findById(created.id()).orElseThrow().timezone() == "America/New_York"
            nyView.timezone() == "America/New_York"
        }

        when: "clearing virtual shift timezone with blank whitespace"
        def clearedResp = client.exchange(
                asGlobalAdmin(HttpRequest.PUT("/shifts/${created.id()}", new UpdateShiftRequest(true, null, start, end, 10, "   ", null))),
                Shift
        )
        ShiftView clearedView = client.exchange(asGlobalAdmin(HttpRequest.GET("/shifts/${created.id()}")), ShiftView).body()

        then: "DB stores null and ShiftView defaults to UTC"
        verifyAll {
            clearedResp.status == HttpStatus.OK
            clearedResp.body().timezone() == null
            shiftRepository.findById(created.id()).orElseThrow().timezone() == null
            clearedView.timezone() == "UTC"
        }

        when: "setting timezone back to America/Chicago and then converting to a physical shift"
        client.exchange(
                asGlobalAdmin(HttpRequest.PUT("/shifts/${created.id()}", new UpdateShiftRequest(true, null, start, end, 10, "America/Chicago", null))),
                Shift
        )
        def physicalResp = client.exchange(
                asGlobalAdmin(HttpRequest.PUT("/shifts/${created.id()}", new UpdateShiftRequest(false, location.id(), start, end, 10, null, null))),
                Shift
        )
        ShiftView physicalView = client.exchange(asGlobalAdmin(HttpRequest.GET("/shifts/${created.id()}")), ShiftView).body()

        then: "DB timezone is cleared to null and ShiftView uses the venue timezone"
        verifyAll {
            physicalResp.status == HttpStatus.OK
            !physicalResp.body().isVirtual()
            physicalResp.body().timezone() == null
            shiftRepository.findById(created.id()).orElseThrow().timezone() == null
            physicalView.timezone() == "America/Denver"
        }

        when: "converting the physical shift back to virtual with America/Denver"
        def backToVirtualResp = client.exchange(
                asGlobalAdmin(HttpRequest.PUT("/shifts/${created.id()}", new UpdateShiftRequest(true, null, start, end, 10, "America/Denver", null))),
                Shift
        )

        then: "virtual timezone is persisted again"
        verifyAll {
            backToVirtualResp.status == HttpStatus.OK
            backToVirtualResp.body().isVirtual()
            backToVirtualResp.body().timezone() == "America/Denver"
            shiftRepository.findById(created.id()).orElseThrow().timezone() == "America/Denver"
        }
    }

    @Unroll
    def "#operation | rejects invalid timezone '#badTimezone' for virtual=#isVirtual with 400 BAD_REQUEST"() {
        given: "an active project with a location and an existing virtual shift"
        def location = getRandomLocation()
        def project = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Bad TZ Proj ${UUID.randomUUID()}")
                .withDescription("Project for invalid shift timezone validation tests.")
                .withStatus(ProjectStatus.ACTIVE)
                .atLocation(location)
                .persist()
        def start = OffsetDateTime.now().plusDays(2).truncatedTo(SECONDS)
        def end = start.plusHours(2)
        def existing = operation == "UPDATE"
                ? track(dataBuilder.shift().forProject(project).asVirtual().withTimes(start, end).persist())
                : null
        UUID locId = isVirtual ? null : location.id()

        when: "sending the invalid timezone request"
        if (operation == "CREATE") {
            def request = new CreateShiftRequest(project.id(), isVirtual, locId, start, end, 10, badTimezone, null)
            client.exchange(asGlobalAdmin(HttpRequest.POST("/shifts", request)), Shift)
        } else {
            def request = new UpdateShiftRequest(isVirtual, locId, start, end, 10, badTimezone, null)
            client.exchange(asGlobalAdmin(HttpRequest.PUT("/shifts/${existing.id()}", request)), Shift)
        }

        then: "400 Bad Request is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        [operation, testCase] << [
                ["CREATE", "UPDATE"],
                [
                        [isVirtual: true, tz: "Mars/Olympus"],
                        [isVirtual: true, tz: "Not/A_Zone"],
                        [isVirtual: true, tz: "+05:00"],
                        [isVirtual: true, tz: "Z"],
                        [isVirtual: true, tz: "EST"],
                        [isVirtual: true, tz: "America/Not_Real"],
                        [isVirtual: true, tz: "A" * 65],
                        [isVirtual: false, tz: "America/Denver"],
                        [isVirtual: false, tz: "Mars/Olympus"]
                ]
        ].combinations()
        isVirtual = testCase.isVirtual
        badTimezone = testCase.tz
    }

    /********** DELETE Tests **********/

    def "DELETE | should remove an existing shift when called by admin"() {
        given: "a new shift to be deleted"
        def project = getRandomProject()
        def request = new CreateShiftRequest(project.id(), true, null, OffsetDateTime.now(), OffsetDateTime.now().plusHours(2), null)
        def createResponse = client.exchange(asGlobalAdmin(HttpRequest.POST("/shifts", request)), Shift)
        UUID id = track(createResponse.body()).id()
        assert shiftRepository.existsById(id)

        when: "the shift is deleted by admin via HTTP DELETE"
        def response = client.exchange(asGlobalAdmin(HttpRequest.DELETE("/shifts/${id}")))

        then: "the response is 200 OK and shift no longer exists"
        verifyAll {
            response.status == HttpStatus.OK
            !shiftRepository.findById(id).isPresent()
            !shiftRepository.existsById(id)
        }
    }

    def "DELETE | should throw 403 Forbidden when standard user attempts to delete unmanaged shift"() {
        given: "an existing shift and an unauthorized user"
        UUID id = getAnyShiftId()

        when: "unauthorized user attempts to delete shift via HTTP DELETE"
        client.exchange(asVolunteer(HttpRequest.DELETE("/shifts/${id}"), TestPersonas.VICTOR_VOLUNTEER))

        then: "a 403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "DELETE | should reject unauthenticated DELETE /shifts/{id} with 401 UNAUTHORIZED"() {
        given: "an existing shift ID"
        UUID id = getAnyShiftId()

        when: "an unauthenticated caller attempts to delete a shift"
        client.exchange(HttpRequest.DELETE("/shifts/${id}"))

        then: "a 401 UNAUTHORIZED is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "DELETE | should fail to delete a non-existent shift when called by admin"() {
        given: "a random non-existent ID"
        def nonExistentId = UUID.randomUUID()

        when: "a delete is attempted by admin via HTTP DELETE"
        client.exchange(asGlobalAdmin(HttpRequest.DELETE("/shifts/${nonExistentId}")))

        then: "a 404 NOT FOUND is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "DELETE | should return 403 Forbidden when outsider targets non-existent shift"() {
        when: "an unrelated volunteer tries to delete a non-existent shift"
        client.exchange(asVolunteer(HttpRequest.DELETE("/shifts/${UUID.randomUUID()}"), TestPersonas.VICTOR_VOLUNTEER))

        then: "403 Forbidden is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "DELETE | should return 403 Forbidden when outsider targets shift on soft-deleted project"() {
        given: "a shift on a soft-deleted project"
        def deletedProject = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Deleted Delete Shift Proj ${UUID.randomUUID()}")
                .withDescription("Soft-deleted project with a shift for delete oracle protection.")
                .withStatus(ProjectStatus.ACTIVE)
                .deleted()
                .persist()
        def deletedShift = dataBuilder.shift().forProject(deletedProject).asVirtual().persist()

        when: "an unrelated volunteer tries to delete the shift on the soft-deleted project"
        client.exchange(asVolunteer(HttpRequest.DELETE("/shifts/${deletedShift.id()}"), TestPersonas.VICTOR_VOLUNTEER))

        then: "403 Forbidden is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "DELETE | should return 404 Not Found when owning org manager targets shift on soft-deleted project"() {
        given: "a shift on a soft-deleted project"
        def deletedProject = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Deleted Delete Shift Proj ${UUID.randomUUID()}")
                .withDescription("Soft-deleted project with a shift for delete oracle protection.")
                .withStatus(ProjectStatus.ACTIVE)
                .deleted()
                .persist()
        def deletedShift = dataBuilder.shift().forProject(deletedProject).asVirtual().persist()

        when: "the owning org manager tries to delete the shift on the soft-deleted project"
        client.exchange(asOrgManager(HttpRequest.DELETE("/shifts/${deletedShift.id()}"), TestPersonas.LAURA_LOCAL_MANAGER))

        then: "404 Not Found is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    private Project createLifecycleProject(ProjectStatus status) {
        return dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("${status} Shift CRUD Proj ${UUID.randomUUID()}")
                .withDescription("Project used to test shift and slot CRUD on ${status} projects.")
                .withStatus(status)
                .persist()
    }

    private HttpStatus exchangeStatus(HttpRequest<?> request, Class<?> bodyType) {
        try {
            return client.exchange(request, bodyType).status
        } catch (HttpClientResponseException ex) {
            return ex.status
        }
    }

    private void performBlockedShiftOperation(
            String operation,
            UUID projectId,
            UUID shiftId,
            UUID slotId,
            OffsetDateTime start,
            OffsetDateTime end
    ) {
        switch (operation) {
            case "createShift":
                client.exchange(
                        asOrgManager(HttpRequest.POST("/shifts", new CreateShiftRequest(projectId, true, null, start, end, 5, null, null)), TestPersonas.LAURA_LOCAL_MANAGER),
                        Shift
                )
                return
            case "updateShift":
                client.exchange(
                        asOrgManager(HttpRequest.PUT("/shifts/${shiftId}", new UpdateShiftRequest(true, null, start, end, 4, null, null)), TestPersonas.LAURA_LOCAL_MANAGER),
                        Shift
                )
                return
            case "createSlot":
                client.exchange(
                        asOrgManager(HttpRequest.POST("/shifts/${shiftId}/slots", new CreateShiftSlotRequest("New", start, start.plusHours(1), 2, null)), TestPersonas.LAURA_LOCAL_MANAGER),
                        ShiftSlotView
                )
                return
            case "updateSlot":
                client.exchange(
                        asOrgManager(HttpRequest.PUT("/shifts/${shiftId}/slots/${slotId}", new UpdateShiftSlotRequest("Edit", start, start.plusHours(1), 2, null)), TestPersonas.LAURA_LOCAL_MANAGER),
                        ShiftSlotView
                )
                return
            case "deleteSlot":
                client.exchange(
                        asOrgManager(HttpRequest.DELETE("/shifts/${shiftId}/slots/${slotId}"), TestPersonas.LAURA_LOCAL_MANAGER)
                )
                return
            default:
                throw new IllegalArgumentException("Unknown operation: ${operation}")
        }
    }

    @Unroll
    def "LIFECYCLE | org manager can create, update, and delete shifts and slots on #status project"() {
        given: "a project in #status status under Denver Metro Branch"
        def project = createLifecycleProject(status)
        def start = OffsetDateTime.now().plusDays(2).truncatedTo(SECONDS)
        def end = start.plusHours(3)

        when: "the org manager creates and updates a shift and slot, then deletes the slot"
        def shiftResp = client.exchange(
                asOrgManager(HttpRequest.POST("/shifts", new CreateShiftRequest(project.id(), true, null, start, end, 5, null, null)), TestPersonas.LAURA_LOCAL_MANAGER),
                Shift
        )
        Shift shift = track(shiftResp.body())
        def updateShiftResp = client.exchange(
                asOrgManager(HttpRequest.PUT("/shifts/${shift.id()}", new UpdateShiftRequest(true, null, start, end.plusHours(1), 6, null, null)), TestPersonas.LAURA_LOCAL_MANAGER),
                Shift
        )
        def slotResp = client.exchange(
                asOrgManager(HttpRequest.POST("/shifts/${shift.id()}/slots", new CreateShiftSlotRequest("Setup", start, start.plusHours(1), 3, ContributionType.IN_PERSON)), TestPersonas.LAURA_LOCAL_MANAGER),
                ShiftSlotView
        )
        ShiftSlotView slot = slotResp.body()
        dataBuilder.trackShiftSlot(slot.id())
        def updateSlotResp = client.exchange(
                asOrgManager(HttpRequest.PUT("/shifts/${shift.id()}/slots/${slot.id()}", new UpdateShiftSlotRequest("Setup Updated", start, start.plusHours(1), 4, null)), TestPersonas.LAURA_LOCAL_MANAGER),
                ShiftSlotView
        )
        def delSlotResp = client.exchange(
                asOrgManager(HttpRequest.DELETE("/shifts/${shift.id()}/slots/${slot.id()}"), TestPersonas.LAURA_LOCAL_MANAGER)
        )

        then: "all CRUD calls succeed"
        verifyAll {
            shiftResp.status == HttpStatus.OK
            updateShiftResp.status == HttpStatus.OK
            updateShiftResp.body().capacity() == 6
            slotResp.status == HttpStatus.OK
            updateSlotResp.status == HttpStatus.OK
            updateSlotResp.body().title() == "Setup Updated"
            updateSlotResp.body().capacity() == 4
            delSlotResp.status == HttpStatus.OK
        }

        where:
        status << [ProjectStatus.DRAFT, ProjectStatus.PENDING, ProjectStatus.ACTIVE]
    }

    @Unroll
    def "LIFECYCLE | anonymous shift and slot visibility matches #status project status"() {
        given: "a shift and slot on a #status project"
        def project = createLifecycleProject(status)
        def start = OffsetDateTime.now().plusDays(2).truncatedTo(SECONDS)
        def end = start.plusHours(2)
        def shift = track(dataBuilder.shift().forProject(project).asVirtual().withTimes(start, end).withCapacity(5).persist())
        dataBuilder.addShiftSlot(shift.id(), start, start.plusHours(1), "Setup", 3, null)
        boolean expectPublic = status == ProjectStatus.ACTIVE

        when: "an anonymous caller queries public shift endpoints"
        def listResp = client.exchange(HttpRequest.GET("/shifts?projectId=${project.id()}"), Map)
        HttpStatus anonShiftStatus = exchangeStatus(HttpRequest.GET("/shifts/${shift.id()}"), ShiftView)
        HttpStatus anonSlotStatus = exchangeStatus(HttpRequest.GET("/shifts/${shift.id()}/slots"), List)

        then: "only ACTIVE shifts and slots are visible to anonymous callers"
        verifyAll {
            (listResp.body().content as List).size() == (expectPublic ? 1 : 0)
            anonShiftStatus == (expectPublic ? HttpStatus.OK : HttpStatus.NOT_FOUND)
            anonSlotStatus == (expectPublic ? HttpStatus.OK : HttpStatus.NOT_FOUND)
        }

        where:
        status << [ProjectStatus.DRAFT, ProjectStatus.PENDING, ProjectStatus.ACTIVE]
    }

    @Unroll
    def "LIFECYCLE | #operation rejects #blockedStatus project with 400 BAD_REQUEST"() {
        given: "a shift and slot on a project moved to #blockedStatus"
        def project = createLifecycleProject(ProjectStatus.ACTIVE)
        def start = OffsetDateTime.now().plusDays(2).truncatedTo(SECONDS)
        def end = start.plusHours(2)
        def shift = track(dataBuilder.shift().forProject(project).asVirtual().withTimes(start, end).withCapacity(5).persist())
        def slotId = dataBuilder.addShiftSlot(shift.id(), start, start.plusHours(1), "Slot", 3, null)
        dataBuilder.updateProjectStatus(project.id(), blockedStatus)

        when: "performing #operation on the #blockedStatus project"
        performBlockedShiftOperation(operation, project.id(), shift.id(), slotId, start, end)

        then: "400 BAD_REQUEST is thrown"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.BAD_REQUEST

        where:
        [blockedStatus, operation] << [
                [ProjectStatus.PENDING_UPDATE, ProjectStatus.FLAGGED, ProjectStatus.REJECTED],
                ["createShift", "updateShift", "createSlot", "updateSlot", "deleteSlot"]
        ].combinations()
    }

    private Map createBookedCapacityFixture() {
        def project = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Capacity Lowering Proj ${UUID.randomUUID()}")
                .withDescription("Project for verifying capacity lowering guard and volunteer removal flow.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        def start = OffsetDateTime.now().plusDays(2).truncatedTo(SECONDS)
        def end = start.plusHours(3)
        def shift = track(dataBuilder.shift().forProject(project).asVirtual().withTimes(start, end).withCapacity(4).persist())
        def slotId = dataBuilder.addShiftSlot(shift.id(), start, start.plusHours(1), "Intake", 3, null)

        def guestSignupResp = client.exchange(
                HttpRequest.POST("/shifts/${shift.id()}/signups", [slotId: slotId, guestName: "Guest One", guestEmail: "guest1@example.com", groupSize: 2]),
                ShiftSignupView
        )
        dataBuilder.trackShiftSignup(guestSignupResp.body().id())
        def userSignupResp = client.exchange(
                asVolunteer(HttpRequest.POST("/shifts/${shift.id()}/signups", [groupSize: 1]), TestPersonas.VICTOR_VOLUNTEER),
                ShiftSignupView
        )
        dataBuilder.trackShiftSignup(userSignupResp.body().id())
        return [shift: shift, slotId: slotId, guestSignupId: guestSignupResp.body().id(), start: start, end: end]
    }

    @Unroll
    def "CAPACITY | lowering #target capacity below active spots returns 409 CONFLICT"() {
        given: "an active shift (capacity 4) and slot (capacity 3) with 2 spots booked on slot and 3 on shift"
        Map fixture = createBookedCapacityFixture()
        Shift shift = fixture.shift as Shift
        UUID slotId = fixture.slotId as UUID
        OffsetDateTime start = fixture.start as OffsetDateTime
        OffsetDateTime end = fixture.end as OffsetDateTime

        when: "Laura tries to lower #target capacity below active booked spots"
        if (target == "shift") {
            client.exchange(
                    asOrgManager(HttpRequest.PUT("/shifts/${shift.id()}", new UpdateShiftRequest(true, null, start, end, 2, null, null)), TestPersonas.LAURA_LOCAL_MANAGER),
                    Shift
            )
        } else {
            client.exchange(
                    asOrgManager(HttpRequest.PUT("/shifts/${shift.id()}/slots/${slotId}", new UpdateShiftSlotRequest("Intake", start, start.plusHours(1), 1, null)), TestPersonas.LAURA_LOCAL_MANAGER),
                    ShiftSlotView
            )
        }

        then: "capacity update fails with 409 CONFLICT"
        def conflict = thrown(HttpClientResponseException)
        conflict.status == HttpStatus.CONFLICT

        where:
        target << ["shift", "slot"]
    }

    def "CAPACITY | organizer removal frees spots so shift and slot capacity can be lowered"() {
        given: "an active shift and slot with 2 booked guest spots and 1 volunteer spot"
        Map fixture = createBookedCapacityFixture()
        Shift shift = fixture.shift as Shift
        UUID slotId = fixture.slotId as UUID
        UUID guestSignupId = fixture.guestSignupId as UUID
        OffsetDateTime start = fixture.start as OffsetDateTime
        OffsetDateTime end = fixture.end as OffsetDateTime

        when: "Laura removes the guest signup and lowers shift and slot capacity to 1"
        def removeResp = client.exchange(
                asOrgManager(HttpRequest.DELETE("/shifts/${shift.id()}/signups/${guestSignupId}"), TestPersonas.LAURA_LOCAL_MANAGER),
                ShiftRosterEntryView
        )
        def updatedShift = client.exchange(
                asOrgManager(HttpRequest.PUT("/shifts/${shift.id()}", new UpdateShiftRequest(true, null, start, end, 1, null, null)), TestPersonas.LAURA_LOCAL_MANAGER),
                Shift
        )
        def updatedSlot = client.exchange(
                asOrgManager(HttpRequest.PUT("/shifts/${shift.id()}/slots/${slotId}", new UpdateShiftSlotRequest("Intake", start, start.plusHours(1), 1, null)), TestPersonas.LAURA_LOCAL_MANAGER),
                ShiftSlotView
        )

        then: "volunteer removal succeeded and both capacity reductions succeed"
        verifyAll {
            removeResp.status == HttpStatus.OK
            removeResp.body().status() == SignupStatus.CANCELLED
            removeResp.body().cancelledAt() != null
            updatedShift.status == HttpStatus.OK
            updatedShift.body().capacity() == 1
            updatedSlot.status == HttpStatus.OK
            updatedSlot.body().capacity() == 1
            updatedSlot.body().remainingSpots() == 1
        }
    }
}
