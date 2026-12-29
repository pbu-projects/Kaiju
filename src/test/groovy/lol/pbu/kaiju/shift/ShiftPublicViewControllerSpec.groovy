package lol.pbu.kaiju.shift

import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.location.LocationRepository
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectService
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.user.User
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

@MicronautTest(transactional = false)
class ShiftPublicViewControllerSpec extends BaseControllerSpec {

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

    def "READ | should return 404 Not Found when standard user requests unauthorized draft or pending shift"() {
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

        then: "404 Not Found is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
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
    def "READ | authenticated GET /shifts/{id} returns 404 for outsiders and 200 for org members on #orgMode organization"(String orgMode) {
        given: "an active project shift belonging to a #orgMode organization with an org member"
        def restricted = persistRestrictedOrgShift(orgMode)
        def member = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgMember(member, restricted.org as Organization).persist()

        when: "an unrelated volunteer requests the shift"
        client.exchange(
                asVolunteer(HttpRequest.GET("/shifts/${restricted.shift.id()}"), TestPersonas.VICTOR_VOLUNTEER),
                ShiftView
        )

        then: "404 NOT_FOUND is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND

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

    private UUID persistShiftForVisibilityState(String shiftState) {
        if (shiftState == "NON_EXISTENT") {
            return UUID.randomUUID()
        }
        Project proj = persistProjectForVisibilityState(shiftState)
        return dataBuilder.shift().forProject(proj).asVirtual().persist().id()
    }

    @Unroll
    def "READ | #callerKey gets 404 with uniform body for hidden or missing shift (#shiftState)"() {
        given: "a missing shift baseline and a target shift in state #shiftState"
        UUID missingId = UUID.randomUUID()
        String missingBody = fetchNotFoundBody(
                requestForVisibilityCaller("/shifts/${missingId}", callerKey),
                String,
                [(missingId.toString()): "<ID>"]
        )
        UUID shiftId = persistShiftForVisibilityState(shiftState)

        when: "the caller requests GET /shifts/{id}"
        client.exchange(requestForVisibilityCaller("/shifts/${shiftId}", callerKey), ShiftView)

        then: "404 Not Found is returned with the same body as a missing shift"
        def ex = thrown(HttpClientResponseException)
        verifyAll {
            ex.status == HttpStatus.NOT_FOUND
            normalizeErrorBody(ex.response.getBody(String).orElse(""), [(shiftId.toString()): "<ID>"]) == missingBody
        }

        where:
        [shiftState, callerKey] << [
                [
                        "DRAFT_PROJECT", "PENDING_PROJECT", "PENDING_UPDATE_PROJECT",
                        "FLAGGED_PROJECT", "REJECTED_PROJECT", "SOFT_DELETED_PROJECT",
                        "NON_EXISTENT", "RESTRICTED_ORG_PRIVATE", "RESTRICTED_ORG_UNVERIFIED",
                        "RESTRICTED_ORG_EXPIRED", "PERSONAL_WORKSPACE"
                ],
                ["anonymous", "VICTOR_VOLUNTEER", "URSULA_UTAH_ADMIN", "ETHAN_SIBLING_DIRECTOR"]
        ].combinations()
    }

    @Unroll
    def "READ | allows #authorizedRole to view a shift on a private draft project"() {
        given: "a private draft project shift in a covering region and an authorized viewer"
        def ctx = persistPrivateDraftProjectWithLocation(null, true)
        Shift shift = ctx.shift as Shift
        def authedReq = requestForAuthorizedProjectRole("/shifts/${shift.id()}", authorizedRole, ctx)

        when: "requesting GET /shifts/{id}"
        def response = client.exchange(authedReq, ShiftView)

        then: "200 OK is returned"
        verifyAll {
            response.status == HttpStatus.OK
            response.body().id() == shift.id()
        }

        where:
        authorizedRole << [
                "GLOBAL_ADMIN", "ORG_ADMIN", "ORG_MANAGER", "ORG_MEMBER",
                "PROJECT_SPONSOR", "COVERING_REGION_DIRECTOR", "COVERING_REGION_AGENT"
        ]
    }

    @Unroll
    def "READ | soft-deleted user receives 401 UNAUTHORIZED uniformly for #shiftScenario shift"() {
        given: "a soft-deleted user and a target shift ID"
        User deletedUser = dataBuilder.user().asStandardUser().withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC)).persist()
        UUID targetId = switch (shiftScenario) {
            case "activePublic" -> {
                def org = dataBuilder.organization().asPublic().verified().persist()
                def proj = dataBuilder.project().forOrg(org).withStatus(ProjectStatus.ACTIVE).persist()
                yield dataBuilder.shift().forProject(proj).asVirtual().persist().id()
            }
            case "draftHidden" -> {
                def proj = dataBuilder.project().forOrg(TestPersonas.DENVER_METRO_BRANCH_ID).withStatus(ProjectStatus.DRAFT).persist()
                yield dataBuilder.shift().forProject(proj).asVirtual().persist().id()
            }
            default -> UUID.randomUUID()
        }

        when: "the soft-deleted user calls ShiftController.getShift directly"
        shiftController.getShift(targetId, createPrincipal(deletedUser.id()))

        then: "401 Unauthorized is returned"
        def ex = thrown(HttpStatusException)
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        shiftScenario << ["activePublic", "draftHidden", "missing"]
    }
}
