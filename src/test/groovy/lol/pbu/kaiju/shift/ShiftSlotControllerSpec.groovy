package lol.pbu.kaiju.shift

import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.project.ContributionType
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.user.User
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

import static java.time.temporal.ChronoUnit.SECONDS

@MicronautTest(transactional = false)
class ShiftSlotControllerSpec extends BaseControllerSpec {

    @Inject
    ShiftSlotRepository shiftSlotRepository

    @Inject
    ShiftController shiftController

    /********** Appointment Slots Tests **********/

    def "SLOTS | org manager can create, list, update, and delete appointment slots and ShiftView includes ordered slots"() {
        given: "an active project shift under Denver Metro Branch"
        def proj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Slot Flow Proj ${UUID.randomUUID()}")
                .withDescription("Active project used to verify appointment slot CRUD and views.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(SECONDS)
        OffsetDateTime end = start.plusHours(3)
        def shift = dataBuilder.shift().forProject(proj).asVirtual().withTimes(start, end).withCapacity(10).persist()

        def lateRequest = new CreateShiftSlotRequest("Late Slot", start.plusHours(2), end, null, ContributionType.EVENT_SUPPORT)
        def earlyRequest = new CreateShiftSlotRequest("  Early Slot  ", start, start.plusMinutes(45), 3, ContributionType.IN_PERSON)

        when: "Laura (org manager) creates two slots out of chronological order"
        def lateResp = client.exchange(asOrgManager(HttpRequest.POST("/shifts/${shift.id()}/slots", lateRequest), TestPersonas.LAURA_LOCAL_MANAGER), ShiftSlotView)
        def earlyResp = client.exchange(asOrgManager(HttpRequest.POST("/shifts/${shift.id()}/slots", earlyRequest), TestPersonas.LAURA_LOCAL_MANAGER), ShiftSlotView)
        ShiftSlotView lateSlot = lateResp.body()
        ShiftSlotView earlySlot = earlyResp.body()
        dataBuilder.trackShiftSlot(lateSlot.id())
        dataBuilder.trackShiftSlot(earlySlot.id())

        and: "volunteers sign up for the early slot in REGISTERED, ATTENDED, and CANCELLED states"
        def v1 = dataBuilder.user().asStandardUser().persist()
        def v2 = dataBuilder.user().asStandardUser().persist()
        def v3 = dataBuilder.user().asStandardUser().persist()
        dataBuilder.addShiftSignup(shift, v1, "REGISTERED", earlySlot.id())
        dataBuilder.addShiftSignup(shift, v2, "ATTENDED", earlySlot.id())
        dataBuilder.addShiftSignup(shift, v3, "CANCELLED", earlySlot.id())

        and: "an anonymous caller fetches GET /shifts/{id}/slots, GET /shifts/{id}, and GET /shifts"
        def slotsResp = client.exchange(HttpRequest.GET("/shifts/${shift.id()}/slots"), Argument.listOf(ShiftSlotView))
        def shiftResp = client.exchange(HttpRequest.GET("/shifts/${shift.id()}"), ShiftView)
        def listResp = client.exchange(HttpRequest.GET("/shifts?projectId=${proj.id()}"), Map)

        then: "slots are ordered by startTime with accurate remainingSpots across all endpoints"
        verifyAll {
            lateResp.status == HttpStatus.OK
            earlyResp.status == HttpStatus.OK
            earlySlot.title() == "Early Slot"
            earlySlot.remainingSpots() == 3
            slotsResp.status == HttpStatus.OK
            slotsResp.body().size() == 2
            slotsResp.body()*.id() == [earlySlot.id(), lateSlot.id()]
            slotsResp.body()[0].remainingSpots() == 1
            slotsResp.body()[0].contributionType() == ContributionType.IN_PERSON
            slotsResp.body()[1].capacity() == null
            slotsResp.body()[1].remainingSpots() == null
            shiftResp.body().slots()*.id() == [earlySlot.id(), lateSlot.id()]
            shiftResp.body().slots()[0].remainingSpots() == 1
            ((listResp.body().content as List)[0].slots as List).collect { it.id.toString() } == [earlySlot.id().toString(), lateSlot.id().toString()]
        }

        when: "Laura updates the early slot capacity to 5"
        def updateReq = new UpdateShiftSlotRequest("Early Slot Updated", start.plusMinutes(15), start.plusMinutes(45), 5, ContributionType.SKILL_BASED)
        def updateResp = client.exchange(
                asOrgManager(HttpRequest.PUT("/shifts/${shift.id()}/slots/${earlySlot.id()}", updateReq), TestPersonas.LAURA_LOCAL_MANAGER),
                ShiftSlotView
        )

        then: "remainingSpots reflects existing active signups against the updated capacity"
        verifyAll(updateResp.body()) {
            updateResp.status == HttpStatus.OK
            id() == earlySlot.id()
            title() == "Early Slot Updated"
            capacity() == 5
            remainingSpots() == 3
            contributionType() == ContributionType.SKILL_BASED
        }

        when: "Laura deletes the late slot"
        def deleteResp = client.exchange(asOrgManager(HttpRequest.DELETE("/shifts/${shift.id()}/slots/${lateSlot.id()}"), TestPersonas.LAURA_LOCAL_MANAGER))

        then: "200 OK is returned and only the updated early slot remains"
        verifyAll {
            deleteResp.status == HttpStatus.OK
            !shiftSlotRepository.findById(lateSlot.id()).isPresent()
            client.exchange(HttpRequest.GET("/shifts/${shift.id()}/slots"), Argument.listOf(ShiftSlotView)).body()*.id() == [earlySlot.id()]
        }
    }

    @Unroll
    def "SLOTS | POST and PUT reject invalid slot payload (#scenario) with 400 BAD_REQUEST"() {
        given: "an active shift with a 2-hour window and an existing slot"
        def proj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Invalid Slot Proj ${UUID.randomUUID()}")
                .withDescription("Active project used to test appointment slot validation.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(SECONDS)
        OffsetDateTime end = start.plusHours(2)
        def shift = dataBuilder.shift().forProject(proj).asVirtual().withTimes(start, end).persist()
        def existingSlotId = dataBuilder.addShiftSlot(shift.id(), start, start.plusHours(1), "Existing", 2, null)
        def createReq = new CreateShiftSlotRequest(
                "Bad Slot",
                start.plusMinutes(startMin),
                start.plusMinutes(endMin),
                capacity,
                null
        )
        def updateReq = new UpdateShiftSlotRequest(
                "Bad Slot",
                start.plusMinutes(startMin),
                start.plusMinutes(endMin),
                capacity,
                null
        )

        when: "submitting invalid create slot request"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/shifts/${shift.id()}/slots", createReq)), ShiftSlotView)

        then: "400 BAD_REQUEST is thrown"
        def createEx = thrown(HttpClientResponseException)
        createEx.status == HttpStatus.BAD_REQUEST

        when: "submitting invalid update slot request"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/shifts/${shift.id()}/slots/${existingSlotId}", updateReq)), ShiftSlotView)

        then: "400 BAD_REQUEST is thrown"
        def updateEx = thrown(HttpClientResponseException)
        updateEx.status == HttpStatus.BAD_REQUEST

        where:
        scenario                   | startMin | endMin | capacity
        "end equal to start"       | 30       | 30     | 2
        "end before start"         | 60       | 30     | 2
        "starts before shift"      | -10      | 30     | 2
        "ends after shift"         | 60       | 130    | 2
        "capacity less than 1"     | 0        | 30     | 0
    }

    def "SLOTS | enforces auth, oracle protection, and cross-shift isolation on slot mutations"() {
        given: "two shifts under Denver Metro Branch and a slot on shift1"
        def proj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Slot Auth Proj ${UUID.randomUUID()}")
                .withDescription("Active project used to test slot authorization and cross-shift isolation.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(SECONDS)
        OffsetDateTime end = start.plusHours(2)
        def shift1 = dataBuilder.shift().forProject(proj).asVirtual().withTimes(start, end).persist()
        def shift2 = dataBuilder.shift().forProject(proj).asVirtual().withTimes(start, end).persist()
        def slotId = dataBuilder.addShiftSlot(shift1.id(), start, start.plusHours(1), "Intake", 3, null)
        def createReq = new CreateShiftSlotRequest("New", start, start.plusHours(1), 2, null)
        def updateReq = new UpdateShiftSlotRequest("Edited", start, start.plusHours(1), 2, null)

        when: "unauthenticated caller attempts POST, PUT, DELETE on shift slots"
        client.exchange(HttpRequest.POST("/shifts/${shift1.id()}/slots", createReq), ShiftSlotView)
        then:
        def unauthPostEx = thrown(HttpClientResponseException)
        unauthPostEx.status == HttpStatus.UNAUTHORIZED

        when:
        client.exchange(HttpRequest.PUT("/shifts/${shift1.id()}/slots/${slotId}", updateReq), ShiftSlotView)
        then:
        def unauthPutEx = thrown(HttpClientResponseException)
        unauthPutEx.status == HttpStatus.UNAUTHORIZED

        when:
        client.exchange(HttpRequest.DELETE("/shifts/${shift1.id()}/slots/${slotId}"))
        then:
        def unauthDelEx = thrown(HttpClientResponseException)
        unauthDelEx.status == HttpStatus.UNAUTHORIZED

        when: "outsider volunteer attempts POST, PUT, DELETE on existing and missing shift"
        client.exchange(asVolunteer(HttpRequest.POST("/shifts/${shift1.id()}/slots", createReq), TestPersonas.VICTOR_VOLUNTEER), ShiftSlotView)
        then:
        def forbiddenPostEx = thrown(HttpClientResponseException)
        forbiddenPostEx.status == HttpStatus.FORBIDDEN

        when:
        client.exchange(asVolunteer(HttpRequest.PUT("/shifts/${shift1.id()}/slots/${slotId}", updateReq), TestPersonas.VICTOR_VOLUNTEER), ShiftSlotView)
        then:
        def forbiddenPutEx = thrown(HttpClientResponseException)
        forbiddenPutEx.status == HttpStatus.FORBIDDEN

        when:
        client.exchange(asVolunteer(HttpRequest.DELETE("/shifts/${UUID.randomUUID()}/slots/${slotId}"), TestPersonas.VICTOR_VOLUNTEER))
        then:
        def forbiddenDelEx = thrown(HttpClientResponseException)
        forbiddenDelEx.status == HttpStatus.FORBIDDEN

        when: "admin targets a slot under the wrong parent shiftId or missing shiftId"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/shifts/${shift2.id()}/slots/${slotId}", updateReq)), ShiftSlotView)
        then:
        def wrongShiftPutEx = thrown(HttpClientResponseException)
        wrongShiftPutEx.status == HttpStatus.NOT_FOUND

        when:
        client.exchange(asGlobalAdmin(HttpRequest.DELETE("/shifts/${shift2.id()}/slots/${slotId}")))
        then:
        def wrongShiftDelEx = thrown(HttpClientResponseException)
        wrongShiftDelEx.status == HttpStatus.NOT_FOUND

        when:
        client.exchange(asGlobalAdmin(HttpRequest.POST("/shifts/${UUID.randomUUID()}/slots", createReq)), ShiftSlotView)
        then:
        def missingShiftPostEx = thrown(HttpClientResponseException)
        missingShiftPostEx.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "SLOTS | GET /shifts/{id}/slots matches shift visibility for #orgMode organization"(String orgMode) {
        given: "an active project shift under a #orgMode organization with one appointment slot"
        def ctx = persistRestrictedProjectWithViewers(orgMode, true)
        Shift restrictedShift = ctx.shift as Shift
        def slotId = dataBuilder.addShiftSlot(
                restrictedShift.id(),
                restrictedShift.startTime(),
                restrictedShift.startTime().plusMinutes(30),
                "Private Slot",
                2,
                null
        )

        when: "an anonymous caller requests GET /shifts/{id}/slots"
        client.exchange(HttpRequest.GET("/shifts/${restrictedShift.id()}/slots"), Argument.listOf(ShiftSlotView))

        then: "404 NOT_FOUND is returned"
        def anonEx = thrown(HttpClientResponseException)
        anonEx.status == HttpStatus.NOT_FOUND

        when: "an unrelated volunteer requests GET /shifts/{id}/slots"
        client.exchange(
                asVolunteer(HttpRequest.GET("/shifts/${restrictedShift.id()}/slots"), TestPersonas.VICTOR_VOLUNTEER),
                Argument.listOf(ShiftSlotView)
        )

        then: "404 NOT_FOUND is returned"
        def outsiderEx = thrown(HttpClientResponseException)
        outsiderEx.status == HttpStatus.NOT_FOUND

        when: "an authorized organization member requests GET /shifts/{id}/slots"
        def memberResp = client.exchange(
                asViewerRole("/shifts/${restrictedShift.id()}/slots", "orgMember", ctx),
                Argument.listOf(ShiftSlotView)
        )

        then: "200 OK is returned with the slot"
        verifyAll {
            memberResp.status == HttpStatus.OK
            memberResp.body()*.id() == [slotId]
        }

        where:
        orgMode << RESTRICTED_ORG_MODES
    }

    @Unroll
    def "SLOTS | GET /shifts/{id}/slots matches shift visibility for #projState project"(String projState) {
        given: "a #projState project shift with one appointment slot"
        def builder = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Slot Visibility ${projState} ${UUID.randomUUID()}")
                .withDescription("Project used to verify slot listing visibility matches shift visibility.")
        Project targetProj = switch (projState) {
            case "DRAFT" -> builder.withStatus(ProjectStatus.DRAFT).persist()
            case "PENDING" -> builder.withStatus(ProjectStatus.PENDING).persist()
            case "soft-deleted" -> builder.withStatus(ProjectStatus.ACTIVE).deleted().persist()
            default -> throw new IllegalArgumentException("Unknown projState: ${projState}")
        }
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(SECONDS)
        def shift = dataBuilder.shift().forProject(targetProj).asVirtual().withTimes(start, start.plusHours(2)).persist()
        def slotId = dataBuilder.addShiftSlot(shift.id(), start, start.plusHours(1), "Slot", 2, null)

        when: "an anonymous caller requests GET /shifts/{id}/slots"
        client.exchange(HttpRequest.GET("/shifts/${shift.id()}/slots"), Argument.listOf(ShiftSlotView))

        then: "404 NOT_FOUND is returned"
        def anonEx = thrown(HttpClientResponseException)
        anonEx.status == HttpStatus.NOT_FOUND

        when: "an unrelated volunteer requests GET /shifts/{id}/slots"
        client.exchange(
                asVolunteer(HttpRequest.GET("/shifts/${shift.id()}/slots"), TestPersonas.VICTOR_VOLUNTEER),
                Argument.listOf(ShiftSlotView)
        )

        then: "outsider gets 404 NOT_FOUND across all non-active and soft-deleted projects"
        def outsiderEx = thrown(HttpClientResponseException)
        outsiderEx.status == HttpStatus.NOT_FOUND

        when: "the owning org manager requests GET /shifts/{id}/slots"
        def managerReq = asOrgManager(HttpRequest.GET("/shifts/${shift.id()}/slots"), TestPersonas.LAURA_LOCAL_MANAGER)
        def managerStatus = null
        List<UUID> managerSlotIds = []
        try {
            def resp = client.exchange(managerReq, Argument.listOf(ShiftSlotView))
            managerStatus = resp.status
            managerSlotIds = resp.body()*.id()
        } catch (HttpClientResponseException ex) {
            managerStatus = ex.status
        }

        then: "manager gets 404 for soft-deleted project or 200 with slots for draft/pending"
        if (projState == "soft-deleted") {
            managerStatus == HttpStatus.NOT_FOUND
        } else {
            verifyAll {
                managerStatus == HttpStatus.OK
                managerSlotIds == [slotId]
            }
        }

        where:
        projState << ["DRAFT", "PENDING", "soft-deleted"]
    }

    def "SLOTS | POST, PUT, DELETE on soft-deleted project return 403 for outsiders and 404 for managers"() {
        given: "a soft-deleted project with a shift and slot"
        def deletedProj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Deleted Slot Mutation Proj ${UUID.randomUUID()}")
                .withDescription("Soft-deleted project for slot mutation oracle protection.")
                .withStatus(ProjectStatus.ACTIVE)
                .deleted()
                .persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(SECONDS)
        def shift = dataBuilder.shift().forProject(deletedProj).asVirtual().withTimes(start, start.plusHours(2)).persist()
        def slotId = dataBuilder.addShiftSlot(shift.id(), start, start.plusHours(1), "Deleted Proj Slot", 2, null)
        def createReq = new CreateShiftSlotRequest("New", start, start.plusHours(1), 2, null)
        def updateReq = new UpdateShiftSlotRequest("Edit", start, start.plusHours(1), 2, null)

        when: "an outsider volunteer attempts POST, PUT, DELETE on the soft-deleted project's shift slots"
        client.exchange(asVolunteer(HttpRequest.POST("/shifts/${shift.id()}/slots", createReq), TestPersonas.VICTOR_VOLUNTEER), ShiftSlotView)
        then:
        def outsiderPostEx = thrown(HttpClientResponseException)
        outsiderPostEx.status == HttpStatus.FORBIDDEN

        when:
        client.exchange(asVolunteer(HttpRequest.PUT("/shifts/${shift.id()}/slots/${slotId}", updateReq), TestPersonas.VICTOR_VOLUNTEER), ShiftSlotView)
        then:
        def outsiderPutEx = thrown(HttpClientResponseException)
        outsiderPutEx.status == HttpStatus.FORBIDDEN

        when:
        client.exchange(asVolunteer(HttpRequest.DELETE("/shifts/${shift.id()}/slots/${slotId}"), TestPersonas.VICTOR_VOLUNTEER))
        then:
        def outsiderDelEx = thrown(HttpClientResponseException)
        outsiderDelEx.status == HttpStatus.FORBIDDEN

        when: "the owning org manager attempts POST, PUT, DELETE on the soft-deleted project's shift slots"
        client.exchange(asOrgManager(HttpRequest.POST("/shifts/${shift.id()}/slots", createReq), TestPersonas.LAURA_LOCAL_MANAGER), ShiftSlotView)
        then:
        def managerPostEx = thrown(HttpClientResponseException)
        managerPostEx.status == HttpStatus.NOT_FOUND

        when:
        client.exchange(asOrgManager(HttpRequest.PUT("/shifts/${shift.id()}/slots/${slotId}", updateReq), TestPersonas.LAURA_LOCAL_MANAGER), ShiftSlotView)
        then:
        def managerPutEx = thrown(HttpClientResponseException)
        managerPutEx.status == HttpStatus.NOT_FOUND

        when:
        client.exchange(asOrgManager(HttpRequest.DELETE("/shifts/${shift.id()}/slots/${slotId}"), TestPersonas.LAURA_LOCAL_MANAGER))
        then:
        def managerDelEx = thrown(HttpClientResponseException)
        managerDelEx.status == HttpStatus.NOT_FOUND
    }

    def "SLOTS | DELETE returns 409 CONFLICT when active volunteer signups exist"() {
        given: "an active shift slot with a registered volunteer signup"
        def proj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Slot Delete Conflict Proj ${UUID.randomUUID()}")
                .withDescription("Active project used to test delete conflict when signups exist.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(SECONDS)
        def shift = dataBuilder.shift().forProject(proj).asVirtual().withTimes(start, start.plusHours(2)).persist()
        def slotId = dataBuilder.addShiftSlot(shift.id(), start, start.plusHours(1), "Booked Slot", 3, null)
        def volunteer = dataBuilder.user().asStandardUser().persist()
        dataBuilder.addShiftSignup(shift, volunteer, "REGISTERED", slotId)

        when: "the org manager attempts to delete the slot with an active signup"
        client.exchange(asOrgManager(HttpRequest.DELETE("/shifts/${shift.id()}/slots/${slotId}"), TestPersonas.LAURA_LOCAL_MANAGER))

        then: "409 CONFLICT is returned and the slot remains in PostgreSQL"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.CONFLICT
        shiftSlotRepository.findById(slotId).isPresent()
    }

    private UUID persistSlotShiftForState(String shiftState) {
        if (shiftState == "NON_EXISTENT") {
            return UUID.randomUUID()
        }
        Project proj = persistProjectForVisibilityState(shiftState)
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(SECONDS)
        def shift = dataBuilder.shift().forProject(proj).asVirtual().withTimes(start, start.plusHours(2)).persist()
        dataBuilder.addShiftSlot(shift.id(), start, start.plusHours(1), "Hidden Slot", 2, null)
        return shift.id()
    }

    @Unroll
    def "SLOTS | #callerKey gets 404 with uniform body on GET /shifts/{id}/slots for #shiftState"() {
        given: "a missing shift baseline and a target shift with a slot in state #shiftState"
        UUID missingId = UUID.randomUUID()
        String missingBody = fetchNotFoundBody(
                requestForVisibilityCaller("/shifts/${missingId}/slots", callerKey),
                String,
                [(missingId.toString()): "<ID>"]
        )
        UUID shiftId = persistSlotShiftForState(shiftState)

        when: "the caller requests GET /shifts/{id}/slots"
        client.exchange(requestForVisibilityCaller("/shifts/${shiftId}/slots", callerKey), Argument.listOf(ShiftSlotView))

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
    def "SLOTS | allows #authorizedRole to view slots on a private draft project shift"() {
        given: "a private draft project shift with one slot in a covering region and an authorized viewer"
        def ctx = persistPrivateDraftProjectWithLocation(null, true)
        Shift shift = ctx.shift as Shift
        UUID slotId = dataBuilder.addShiftSlot(
                shift.id(),
                shift.startTime(),
                shift.startTime().plusMinutes(30),
                "Authorized Slot",
                2,
                null
        )
        def authedReq = requestForAuthorizedProjectRole("/shifts/${shift.id()}/slots", authorizedRole, ctx)

        when: "requesting GET /shifts/{id}/slots"
        def response = client.exchange(authedReq, Argument.listOf(ShiftSlotView))

        then: "200 OK is returned with the slot"
        verifyAll {
            response.status == HttpStatus.OK
            response.body()*.id() == [slotId]
        }

        where:
        authorizedRole << [
                "GLOBAL_ADMIN", "ORG_ADMIN", "ORG_MANAGER", "ORG_MEMBER",
                "PROJECT_SPONSOR", "COVERING_REGION_DIRECTOR", "COVERING_REGION_AGENT"
        ]
    }

    @Unroll
    def "SLOTS | soft-deleted user receives 401 UNAUTHORIZED uniformly for #shiftScenario shift"() {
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

        when: "the soft-deleted user calls ShiftController.getShiftSlots directly"
        shiftController.getShiftSlots(targetId, createPrincipal(deletedUser.id()))

        then: "401 Unauthorized is returned"
        def ex = thrown(HttpStatusException)
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        shiftScenario << ["activePublic", "draftHidden", "missing"]
    }
}
