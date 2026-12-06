package lol.pbu.kaiju.controller

import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.domain.Location
import lol.pbu.kaiju.domain.Organization
import lol.pbu.kaiju.domain.Project
import lol.pbu.kaiju.domain.Shift
import lol.pbu.kaiju.dto.CreateShiftRequest
import lol.pbu.kaiju.dto.UpdateShiftRequest
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.model.ProjectStatus
import lol.pbu.kaiju.model.ShiftView
import lol.pbu.kaiju.repository.LocationRepository
import lol.pbu.kaiju.repository.ProjectRepository
import lol.pbu.kaiju.repository.ShiftRepository
import lol.pbu.kaiju.service.ProjectService
import lol.pbu.kaiju.service.ShiftService
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.util.UUID

import static java.time.temporal.ChronoUnit.SECONDS

@MicronautTest(transactional = false)
class ShiftControllerSpec extends BaseControllerSpec {

    @Inject
    ShiftRepository shiftRepository

    @Inject
    ProjectRepository projectRepository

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

    private Map persistRestrictedOrgShift(String orgMode) {
        Organization org = persistRestrictedOrg(orgMode)
        Project proj = dataBuilder.project()
                .forOrg(org)
                .withTitle("Restricted Shift Proj ${UUID.randomUUID()}")
                .withDescription("Active project under restricted organization for shift visibility tests.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        Shift shift = dataBuilder.shift()
                .forProject(proj)
                .asVirtual()
                .persist()
        return [org: org, project: proj, shift: shift]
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

    /********** READ Tests **********/

    def "READ | should retrieve an existing shift by ID"() {
        given: "an existing shift ID from the database"
        UUID id = getAnyShiftId()

        when: "the shift is requested by its ID via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/shifts/${id}")), ShiftView)

        then: "the correct shift is returned with 200 OK"
        verifyAll(response) {
            status == HttpStatus.OK
            body().id() == id
        }
    }

    def "READ | should return 403 Forbidden when standard user requests unauthorized draft or pending shift"() {
        given: "a shift belonging to a pending project"
        def pendingProj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Pending Shift Read ${UUID.randomUUID()}")
                .withDescription("Pending project whose shifts must be hidden from outsiders.")
                .withStatus(ProjectStatus.PENDING)
                .persist()
        def pendingShift = dataBuilder.shift()
                .forProject(pendingProj)
                .asVirtual()
                .persist()

        when: "an unrelated volunteer requests GET /shifts/{id}"
        client.exchange(
                asVolunteer(HttpRequest.GET("/shifts/${pendingShift.id()}"), TestPersonas.VICTOR_VOLUNTEER),
                ShiftView
        )

        then: "403 Forbidden is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "READ | should return 404 Not Found for a non-existent shift ID"() {
        when: "a non-existent shift is requested via HTTP GET"
        client.exchange(asGlobalAdmin(HttpRequest.GET("/shifts/${UUID.randomUUID()}")), ShiftView)

        then: "a 404 NOT FOUND is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "READ | direct getShift works with null principal for active shift"() {
        given: "an active shift ID"
        UUID id = getAnyShiftId()

        when: "getShift is called directly with a null principal"
        Optional<ShiftView> found = shiftController.getShift(id, null)

        then: "the active shift is returned"
        verifyAll {
            found.isPresent()
            found.get().id() == id
        }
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

    def "READ | anonymous GET /shifts/{id} returns active shift with remainingSpots excluding cancelled signups"() {
        given: "an active shift with capacity 4 and REGISTERED, ATTENDED, and CANCELLED signups"
        def activeProj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Public Shift Detail ${UUID.randomUUID()}")
                .withDescription("Active project with shift capacity for anonymous detail view.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        def limitedShift = dataBuilder.shift().forProject(activeProj).asVirtual().withCapacity(4).persist()
        def volunteer1 = dataBuilder.user().asStandardUser().persist()
        def volunteer2 = dataBuilder.user().asStandardUser().persist()
        def volunteer3 = dataBuilder.user().asStandardUser().persist()
        dataBuilder.addShiftSignup(limitedShift, volunteer1, "REGISTERED")
        dataBuilder.addShiftSignup(limitedShift, volunteer2, "ATTENDED")
        dataBuilder.addShiftSignup(limitedShift, volunteer3, "CANCELLED")

        when: "an anonymous caller requests the limited active shift"
        def limitedResp = client.exchange(HttpRequest.GET("/shifts/${limitedShift.id()}"), ShiftView)

        then: "200 OK is returned with remainingSpots excluding CANCELLED signups"
        verifyAll(limitedResp.body()) {
            limitedResp.status == HttpStatus.OK
            id() == limitedShift.id()
            capacity() == 4
            remainingSpots() == 2
        }
    }

    def "READ | anonymous GET /shifts/{id} returns null capacity and remainingSpots for unlimited active shift"() {
        given: "an active shift with unlimited (null) capacity"
        def activeProj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Public Unlimited Shift ${UUID.randomUUID()}")
                .withDescription("Active project with unlimited shift for anonymous detail view.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        def unlimitedShift = dataBuilder.shift().forProject(activeProj).asVirtual().withCapacity(null).persist()

        when: "an anonymous caller requests the unlimited active shift"
        def unlimitedResp = client.exchange(HttpRequest.GET("/shifts/${unlimitedShift.id()}"), ShiftView)

        then: "200 OK is returned with null capacity and null remainingSpots"
        verifyAll(unlimitedResp.body()) {
            unlimitedResp.status == HttpStatus.OK
            id() == unlimitedShift.id()
            capacity() == null
            remainingSpots() == null
        }
    }

    def "READ | anonymous GET /shifts/{id} returns 404 NOT_FOUND for non-active project shift"() {
        given: "a shift on a pending project"
        def pendingProj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Private Shift Detail ${UUID.randomUUID()}")
                .withDescription("Pending project hidden from anonymous shift detail requests.")
                .withStatus(ProjectStatus.PENDING)
                .persist()
        def pendingShift = dataBuilder.shift().forProject(pendingProj).asVirtual().persist()

        when: "an anonymous caller requests the pending project shift"
        client.exchange(HttpRequest.GET("/shifts/${pendingShift.id()}"), ShiftView)

        then: "404 NOT_FOUND is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "READ | anonymous GET /shifts/{id} returns 404 NOT_FOUND for #orgMode organization"(String orgMode) {
        given: "an active project shift belonging to a #orgMode organization"
        def restricted = persistRestrictedOrgShift(orgMode)

        when: "an anonymous caller requests the shift by ID"
        client.exchange(HttpRequest.GET("/shifts/${restricted.shift.id()}"), ShiftView)

        then: "404 NOT_FOUND is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND

        where:
        orgMode << RESTRICTED_ORG_MODES
    }

    @Unroll
    def "READ | authenticated GET /shifts/{id} returns 403 for outsiders and 200 for org members on #orgMode organization"(String orgMode) {
        given: "an active project shift belonging to a #orgMode organization with an org member"
        def restricted = persistRestrictedOrgShift(orgMode)
        def member = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgMember(member, restricted.org as Organization).persist()

        when: "an unrelated volunteer requests the shift"
        client.exchange(
                asVolunteer(HttpRequest.GET("/shifts/${restricted.shift.id()}"), TestPersonas.VICTOR_VOLUNTEER),
                ShiftView
        )

        then: "403 FORBIDDEN is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN

        when: "an organization member requests the shift"
        def memberResp = client.exchange(
                authenticated(HttpRequest.GET("/shifts/${restricted.shift.id()}"), member.id().toString(), [member.role().name()]),
                ShiftView
        )

        then: "200 OK is returned"
        verifyAll(memberResp.body()) {
            memberResp.status == HttpStatus.OK
            id() == restricted.shift.id()
        }

        where:
        orgMode << RESTRICTED_ORG_MODES
    }

    @Unroll
    def "READ | #viewerRole can view shift under #orgMode org on GET /shifts/{id}"(String orgMode, String viewerRole) {
        given: "an active project shift under a #orgMode organization in a region with authorized viewers"
        def ctx = persistRestrictedProjectWithViewers(orgMode, true)
        def request = asViewerRole("/shifts/${ctx.shift.id()}", viewerRole, ctx)

        when: "the authorized caller requests GET /shifts/{id}"
        def response = client.exchange(request, ShiftView)

        then: "200 OK is returned with the shift"
        verifyAll(response.body()) {
            response.status == HttpStatus.OK
            id() == ctx.shift.id()
        }

        where:
        [orgMode, viewerRole] << [
                ["private", "UNVERIFIED", "expired"],
                ["orgMember", "sponsor", "regionalAdmin", "globalAdmin"]
        ].combinations()
    }

    /********** UPDATE Tests **********/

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

    /********** LIST Tests **********/

    def "LIST | should fully drain all shifts sequentially using cursors"() {
        setup:
        UUID projectId = getRandomProject().id()
        while (countPublicActiveShifts() < 2) {
            dataBuilder.shift().forProject(projectId).asVirtual().persist()
        }
        Set<ShiftView> allShifts = new LinkedHashSet<>()
        int pageSize = 5
        def pageable = CursoredPageable.from(pageSize, Sort.of(Sort.Order.asc("id")))

        when: "iterating through pages until no more data remains"
        while (pageable != null) {
            CursoredPage<ShiftView> page = shiftController.getShifts(null, pageable, null)
            allShifts.addAll(page.content)
            pageable = page.hasNext() ? page.nextPageable() : null
        }

        then: "the collected set contains all active non-deleted public project shifts from the database"
        def totalCount = countPublicActiveShifts()
        verifyAll {
            allShifts.size() == totalCount
            allShifts.size() >= 2
        }
    }

    def "LIST | should drain all non-deleted project shifts for global admin and exclude draft shifts for standard users"() {
        setup:
        def draftProj = dataBuilder.project()
                .withTitle("Draft Shift Visibility Proj")
                .withDescription("Draft project used to test shift cursor filtering.")
                .withStatus(ProjectStatus.DRAFT)
                .persist()
        def draftShift = dataBuilder.shift().forProject(draftProj).asVirtual().persist()
        def adminPrincipal = createPrincipal(TestPersonas.SARAH_ADMIN.id)
        def volunteerPrincipal = createPrincipal(TestPersonas.VICTOR_VOLUNTEER.id)

        when: "draining shifts as global admin and as standard user"
        Set<UUID> adminShiftIds = [] as LinkedHashSet
        def adminPageable = CursoredPageable.from(20, Sort.of(Sort.Order.asc("id")))
        while (adminPageable != null) {
            CursoredPage<ShiftView> page = shiftController.getShifts(null, adminPageable, adminPrincipal)
            adminShiftIds.addAll(page.content*.id())
            adminPageable = page.hasNext() ? page.nextPageable() : null
        }

        Set<UUID> volunteerShiftIds = [] as LinkedHashSet
        def volPageable = CursoredPageable.from(20, Sort.of(Sort.Order.asc("id")))
        while (volPageable != null) {
            CursoredPage<ShiftView> page = shiftController.getShifts(null, volPageable, volunteerPrincipal)
            volunteerShiftIds.addAll(page.content*.id())
            volPageable = page.hasNext() ? page.nextPageable() : null
        }

        then: "global admin sees all non-deleted project shifts including draft, while standard user only sees active ones"
        verifyAll {
            adminShiftIds.size() == shiftRepository.countByProjectDeletedAtIsNull()
            adminShiftIds.contains(draftShift.id())
            volunteerShiftIds.size() == countPublicActiveShifts()
            !volunteerShiftIds.contains(draftShift.id())
        }
    }

    def "LIST | should retrieve shifts with pagination via HTTP GET"() {
        setup:
        UUID projectId = getRandomProject().id()
        while (shiftRepository.count() < 2) {
            dataBuilder.shift().forProject(projectId).asVirtual().persist()
        }

        when: "requesting shifts via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/shifts?size=5")), Map)

        then: "the response is 200 OK with content list"
        Map body = response.body()
        verifyAll {
            response.status == HttpStatus.OK
            body.content instanceof List
            body.content.size() >= 2
        }
    }

    def "LIST | anonymous GET /shifts returns active shifts with remainingSpots and excludes draft, pending, and soft-deleted"() {
        given: "an active project with capacity and signups, plus draft, pending, and soft-deleted projects"
        def activeProj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Public List Proj ${UUID.randomUUID()}")
                .withDescription("Active project included in anonymous shift listings.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        def draftProj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Draft List Proj ${UUID.randomUUID()}")
                .withDescription("Draft project excluded from anonymous shift listings.")
                .withStatus(ProjectStatus.DRAFT)
                .persist()
        def pendingProj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Pending List Proj ${UUID.randomUUID()}")
                .withDescription("Pending project excluded from anonymous shift listings.")
                .withStatus(ProjectStatus.PENDING)
                .persist()
        def deletedProj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Deleted List Proj ${UUID.randomUUID()}")
                .withDescription("Soft-deleted project excluded from shift listings.")
                .withStatus(ProjectStatus.ACTIVE)
                .deleted()
                .persist()

        def activeShift = dataBuilder.shift().forProject(activeProj).asVirtual().withCapacity(5).persist()
        def draftShift = dataBuilder.shift().forProject(draftProj).asVirtual().persist()
        def pendingShift = dataBuilder.shift().forProject(pendingProj).asVirtual().persist()
        def deletedShift = dataBuilder.shift().forProject(deletedProj).asVirtual().persist()

        def volunteer = dataBuilder.user().asStandardUser().persist()
        dataBuilder.addShiftSignup(activeShift, volunteer, "REGISTERED")

        when: "an anonymous caller requests GET /shifts without projectId"
        def httpResp = client.exchange(HttpRequest.GET("/shifts"), Map)
        List<Map> httpItems = httpResp.body().content as List<Map>
        Map<UUID, ShiftView> drainedById = [:]
        def pageable = CursoredPageable.from(50, Sort.of(Sort.Order.asc("id")))
        while (pageable != null) {
            def page = shiftController.getShifts(null, pageable, null)
            page.content.each { drainedById[it.id()] = it }
            pageable = page.hasNext() ? page.nextPageable() : null
        }

        then: "active shifts are returned with capacity and remainingSpots while draft, pending, and deleted are excluded"
        verifyAll {
            httpResp.status == HttpStatus.OK
            !httpItems.isEmpty()
            httpItems.any { it.containsKey("capacity") && it.containsKey("remainingSpots") }
            drainedById.containsKey(activeShift.id())
            drainedById[activeShift.id()].capacity() == 5
            drainedById[activeShift.id()].remainingSpots() == 4
            !drainedById.containsKey(draftShift.id())
            !drainedById.containsKey(pendingShift.id())
            !drainedById.containsKey(deletedShift.id())
        }
    }

    def "LIST | anonymous GET /shifts filters by active projectId"() {
        given: "two active projects with shifts"
        def activeProj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Filtered Active Proj ${UUID.randomUUID()}")
                .withDescription("First active project for projectId filter verification.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        def otherActiveProj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Other Active Proj ${UUID.randomUUID()}")
                .withDescription("Second active project excluded by projectId filter.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        def activeShift = dataBuilder.shift().forProject(activeProj).asVirtual().withCapacity(5).persist()
        dataBuilder.shift().forProject(otherActiveProj).asVirtual().withCapacity(3).persist()
        def volunteer = dataBuilder.user().asStandardUser().persist()
        dataBuilder.addShiftSignup(activeShift, volunteer, "REGISTERED")

        when: "an anonymous caller filters GET /shifts?projectId=..."
        def filteredResp = client.exchange(HttpRequest.GET("/shifts?projectId=${activeProj.id()}"), Map)
        List<Map> filteredItems = filteredResp.body().content as List<Map>

        then: "only shifts for that active project are returned with remainingSpots"
        verifyAll {
            filteredResp.status == HttpStatus.OK
            filteredItems.size() == 1
            filteredItems[0].id.toString() == activeShift.id().toString()
            filteredItems[0].remainingSpots == 4
        }
    }

    @Unroll
    def "LIST | anonymous GET /shifts?projectId= returns empty for #projState project"(String projState) {
        given: "a shift on a #projState project"
        def builder = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Hidden Filter Proj ${projState} ${UUID.randomUUID()}")
                .withDescription("Project hidden from anonymous shift filter queries.")
        Project hiddenProj = switch (projState) {
            case "draft" -> builder.withStatus(ProjectStatus.DRAFT).persist()
            case "pending" -> builder.withStatus(ProjectStatus.PENDING).persist()
            case "soft-deleted" -> builder.withStatus(ProjectStatus.ACTIVE).deleted().persist()
            default -> throw new IllegalArgumentException("Unknown projState: ${projState}")
        }
        dataBuilder.shift().forProject(hiddenProj).asVirtual().persist()

        when: "an anonymous caller filters GET /shifts by that projectId"
        def response = client.exchange(HttpRequest.GET("/shifts?projectId=${hiddenProj.id()}"), Map)

        then: "200 OK with empty content is returned"
        verifyAll {
            response.status == HttpStatus.OK
            (response.body().content as List).isEmpty()
        }

        where:
        projState << ["draft", "pending", "soft-deleted"]
    }

    def "LIST | global admin GET /shifts?projectId= returns non-deleted draft project shift"() {
        given: "a shift on a draft project"
        def draftProj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Admin Draft Filter Proj ${UUID.randomUUID()}")
                .withDescription("Draft project visible to global admin when filtering shifts.")
                .withStatus(ProjectStatus.DRAFT)
                .persist()
        def draftShift = dataBuilder.shift().forProject(draftProj).asVirtual().persist()

        when: "a global admin filters GET /shifts by the draft projectId"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/shifts?projectId=${draftProj.id()}")), Map)

        then: "the draft project shift is returned"
        verifyAll {
            response.status == HttpStatus.OK
            (response.body().content as List).collect { it.id.toString() } == [draftShift.id().toString()]
        }
    }

    def "LIST | GET /shifts populates batch-loaded tags on returned ShiftView items"() {
        given: "an active project shift with two persisted tags"
        def activeProj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Tagged List Proj ${UUID.randomUUID()}")
                .withDescription("Active project used to verify batch-loaded tags on GET /shifts.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        def tag1 = dataBuilder.tag().withName("list-tag-a-${UUID.randomUUID().toString().take(8)}").persist()
        def tag2 = dataBuilder.tag().withName("list-tag-b-${UUID.randomUUID().toString().take(8)}").persist()
        def taggedShift = dataBuilder.shift()
                .forProject(activeProj)
                .asVirtual()
                .withTag(tag1)
                .withTag(tag2)
                .persist()

        when: "an anonymous caller requests GET /shifts filtered by projectId"
        def response = client.exchange(HttpRequest.GET("/shifts?projectId=${activeProj.id()}"), Map)
        List<Map> items = response.body().content as List<Map>

        then: "the returned shift includes its batch-loaded tags"
        verifyAll {
            response.status == HttpStatus.OK
            items.size() == 1
            items[0].id.toString() == taggedShift.id().toString()
            (items[0].tags as List).collect { it.id.toString() }.toSet() == [tag1.id().toString(), tag2.id().toString()].toSet()
        }
    }

    @Unroll
    def "LIST | anonymous GET /shifts excludes shifts from #orgMode organizations"(String orgMode) {
        given: "an active project shift belonging to a #orgMode organization"
        def restricted = persistRestrictedOrgShift(orgMode)

        when: "an anonymous caller requests GET /shifts filtered by projectId and drains GET /shifts"
        def filteredResp = client.exchange(HttpRequest.GET("/shifts?projectId=${restricted.project.id()}"), Map)
        Set<UUID> drainedIds = [] as LinkedHashSet
        def pageable = CursoredPageable.from(50, Sort.of(Sort.Order.asc("id")))
        while (pageable != null) {
            def page = shiftController.getShifts(null, pageable, null)
            drainedIds.addAll(page.content*.id())
            pageable = page.hasNext() ? page.nextPageable() : null
        }

        then: "the restricted organization's shift is excluded from both"
        verifyAll {
            filteredResp.status == HttpStatus.OK
            (filteredResp.body().content as List).isEmpty()
            !drainedIds.contains(restricted.shift.id())
        }

        where:
        orgMode << RESTRICTED_ORG_MODES
    }

    @Unroll
    def "LIST | GET /shifts accepts allowed sort field #sortParam for anonymous users"(String sortParam) {
        given: "a public verified organization with an active project and shift"
        def org = dataBuilder.organization()
                .withName("Sortable Shift Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
                .persist()
        def proj = dataBuilder.project()
                .forOrg(org)
                .withTitle("Sortable Shift Proj ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Active project used to verify allowed sort fields on GET /shifts.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        dataBuilder.shift().forProject(proj).asVirtual().persist()

        when: "an anonymous caller requests GET /shifts with an allowed sort parameter"
        def response = client.exchange(HttpRequest.GET("/shifts?size=10&sort=${sortParam}"), Map)

        then: "200 OK is returned"
        verifyAll {
            response.status == HttpStatus.OK
            response.body().content instanceof List
        }

        where:
        sortParam << ["id,asc", "startTime,asc", "endTime,desc", "capacity,desc", "isVirtual,asc"]
    }

    @Unroll
    def "LIST | GET /shifts rejects unsupported sort field #sortField with 400 Bad Request for non-admin callers"(String sortField) {
        when: "an anonymous caller requests GET /shifts with an unsupported sort field"
        client.exchange(HttpRequest.GET("/shifts?sort=${sortField},asc"), Map)

        then: "400 BAD_REQUEST is returned"
        def anonEx = thrown(HttpClientResponseException)
        anonEx.status == HttpStatus.BAD_REQUEST

        when: "a standard user requests GET /shifts with an unsupported sort field"
        client.exchange(asVolunteer(HttpRequest.GET("/shifts?sort=${sortField},asc"), TestPersonas.VICTOR_VOLUNTEER), Map)

        then: "400 BAD_REQUEST is returned"
        def userEx = thrown(HttpClientResponseException)
        userEx.status == HttpStatus.BAD_REQUEST

        where:
        sortField << ["project.title", "location.name", "unknownField"]
    }
}
