package lol.pbu.kaiju.plan

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.uri.UriBuilder
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.shift.Shift
import lol.pbu.kaiju.shift.ShiftSlot
import lol.pbu.kaiju.shift.ShiftSlotRepository
import lol.pbu.kaiju.signup.ShiftSignup
import lol.pbu.kaiju.signup.ShiftSignupRepository
import lol.pbu.kaiju.signup.ShiftSignupView
import lol.pbu.kaiju.signup.SignupStatus
import lol.pbu.kaiju.user.User
import spock.lang.Unroll

import java.sql.Connection
import java.sql.PreparedStatement
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@MicronautTest(transactional = false)
class PersonalPlanControllerSpec extends BaseControllerSpec {

    @Inject
    ShiftSignupRepository shiftSignupRepository

    @Inject
    ShiftSlotRepository shiftSlotRepository

    private Map createPlanFixture(Map opts = [:]) {
        String suffix = UUID.randomUUID().toString().take(8)
        boolean isVirtual = opts.containsKey("isVirtual") ? opts.isVirtual as boolean : false
        boolean withSlot = opts.containsKey("withSlot") ? opts.withSlot as boolean : false
        Integer shiftCapacity = opts.containsKey("shiftCapacity") ? opts.shiftCapacity as Integer : 10
        Integer slotCapacity = opts.containsKey("slotCapacity") ? opts.slotCapacity as Integer : 5
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
        OffsetDateTime shiftStart = (opts.shiftStart ?: now.plusDays(2)) as OffsetDateTime
        OffsetDateTime shiftEnd = (opts.shiftEnd ?: shiftStart.plusHours(4)) as OffsetDateTime
        OffsetDateTime slotStart = (opts.slotStart ?: shiftStart) as OffsetDateTime
        OffsetDateTime slotEnd = (opts.slotEnd ?: shiftStart.plusHours(2)) as OffsetDateTime
        String slotTitle = opts.slotTitle ?: "Morning Setup"
        ProjectStatus projectStatus = (opts.projectStatus ?: ProjectStatus.ACTIVE) as ProjectStatus

        Organization org = dataBuilder.organization()
                .withName("Plan Org ${suffix}")
                .asPublic()
                .verified()
                .persist()

        Location location = isVirtual ? null : dataBuilder.location()
                .withName(opts.locationName ?: "Plan Venue ${suffix}")
                .withAddress("450 Oak Ave", "Denver", "CO", "80203", "US")
                .withTimezone("America/Denver")
                .withAccessibilityNotes("Step-free side entrance.")
                .persist()

        def projectBuilder = dataBuilder.project()
                .forOrg(org)
                .withTitle(opts.projectTitle ?: "Plan Project ${suffix}")
                .withSlug(opts.slug ?: "plan-proj-${suffix}")
                .withImageUrl("https://example.org/plan-${suffix}.png")
                .withDescription("Project for personal plan tests.")
                .withPreparationNotes("Bring water bottle.")
                .withStatus(projectStatus)
        if (location != null) {
            projectBuilder.atLocation(location)
        }
        Project project = projectBuilder.persist()

        def shiftBuilder = dataBuilder.shift()
                .forProject(project)
                .withTimes(shiftStart, shiftEnd)
                .withCapacity(shiftCapacity)
        if (isVirtual) {
            shiftBuilder.asVirtual()
            if (opts.containsKey("timezone")) {
                shiftBuilder.withTimezone(opts.timezone as String)
            }
        } else {
            shiftBuilder.atLocation(location)
        }
        Shift shift = shiftBuilder.persist()

        ShiftSlot slot = null
        if (withSlot) {
            UUID slotId = dataBuilder.addShiftSlot(shift.id(), slotStart, slotEnd, slotTitle, slotCapacity, null)
            slot = shiftSlotRepository.findById(slotId).orElseThrow()
        }

        return [
                org     : org,
                location: location,
                project : project,
                shift   : shift,
                slot    : slot
        ]
    }

    private ShiftSignupView bookViaHttp(UUID shiftId, User user, Map body = [groupSize: 1]) {
        MutableHttpRequest<?> request = HttpRequest.POST("/shifts/${shiftId}/signups", body)
        if (user != null) {
            asStandardUser(request, user.id().toString())
        }
        HttpResponse<ShiftSignupView> response = client.exchange(request, ShiftSignupView)
        assert response.status == HttpStatus.CREATED
        ShiftSignupView view = response.body()
        dataBuilder.trackShiftSignup(view.id())
        return view
    }

    private ShiftSignup insertDirectUserSignup(Map ctx, User user, Map opts = [:]) {
        Shift shift = ctx.shift as Shift
        ShiftSlot slot = opts.containsKey("slot") ? opts.slot as ShiftSlot : ctx.slot as ShiftSlot
        SignupStatus status = (opts.status ?: SignupStatus.REGISTERED) as SignupStatus
        int groupSize = opts.containsKey("groupSize") ? opts.groupSize as int : 1
        ShiftSignup signup = ShiftSignup.forUser(shift, slot, user, groupSize, null)
        if (status != SignupStatus.REGISTERED) {
            OffsetDateTime cancelledAt = status == SignupStatus.CANCELLED
                    ? OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
                    : null
            signup = signup.withStatus(status, cancelledAt)
        }
        ShiftSignup saved = shiftSignupRepository.save(signup)
        dataBuilder.trackShiftSignup(saved.id())
        return saved
    }

    private ShiftSignup insertDirectGuestSignup(Map ctx, String guestEmail = null) {
        Shift shift = ctx.shift as Shift
        ShiftSlot slot = ctx.slot as ShiftSlot
        String resolvedEmail = guestEmail ?: "guest-${UUID.randomUUID().toString().take(8)}@example.com"
        ShiftSignup saved = shiftSignupRepository.save(ShiftSignup.forGuest(
                shift,
                slot,
                "Guest Volunteer",
                resolvedEmail,
                1,
                null,
                "hash-${UUID.randomUUID()}"
        ))
        dataBuilder.trackShiftSignup(saved.id())
        return saved
    }

    private HttpResponse<Map> getPlans(User caller, Map query = [:]) {
        UriBuilder builder = UriBuilder.of("/users/me/plans")
        if (query.scope != null) {
            builder.queryParam("scope", query.scope)
        }
        if (query.page != null) {
            builder.queryParam("page", query.page)
        }
        if (query.size != null) {
            builder.queryParam("size", query.size)
        }
        MutableHttpRequest<?> request = HttpRequest.GET(builder.build().toString())
        if (caller != null) {
            asStandardUser(request, caller.id().toString())
        }
        return client.exchange(request, Map)
    }

    private HttpResponse<PersonalPlanView> cancelPlan(Object signupId, User caller) {
        MutableHttpRequest<?> request = HttpRequest.POST("/users/me/plans/${signupId}/cancel", null)
        if (caller != null) {
            asStandardUser(request, caller.id().toString())
        }
        return client.exchange(request, PersonalPlanView)
    }

    private void softDeleteProject(UUID projectId) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement("UPDATE projects SET deleted_at = NOW() WHERE id = ?")) {
            stmt.setObject(1, projectId)
            stmt.executeUpdate()
        }
    }

    private void attemptConcurrentCancel(
            UUID signupId,
            User caller,
            Queue<HttpResponse<PersonalPlanView>> responses,
            Queue<Throwable> errors,
            CountDownLatch done
    ) {
        try {
            responses.add(cancelPlan(signupId, caller))
        } catch (Throwable t) {
            errors.add(t)
        } finally {
            done.countDown()
        }
    }

    @Unroll
    def "rejects unauthenticated #action on personal plans with 401"() {
        given: "a random signup ID"
        UUID signupId = UUID.randomUUID()

        when: "calling #action without authentication"
        if (action == "GET") {
            getPlans(null)
        } else {
            cancelPlan(signupId, null)
        }

        then: "401 Unauthorized is returned"
        HttpClientResponseException ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        action << ["GET", "POST cancel"]
    }

    @Unroll
    def "rejects soft-deleted user on #action personal plans with 401"() {
        given: "a soft-deleted user"
        User deletedUser = dataBuilder.user()
                .asStandardUser()
                .withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC))
                .persist()

        when: "the soft-deleted user calls #action"
        if (action == "GET") {
            getPlans(deletedUser)
        } else {
            cancelPlan(UUID.randomUUID(), deletedUser)
        }

        then: "401 Unauthorized is returned"
        HttpClientResponseException ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        action << ["GET", "POST cancel"]
    }

    def "GET returns upcoming shift, slot, and claimed guest signups with full details"() {
        given: "a volunteer with an in-person shift signup, a virtual slot signup, and a claimed guest signup"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)

        Map shiftCtx = createPlanFixture(isVirtual: false, withSlot: false, shiftStart: now.plusDays(1))
        Shift shift = shiftCtx.shift as Shift
        Project shiftProject = shiftCtx.project as Project
        Organization shiftOrg = shiftCtx.org as Organization
        Location shiftLoc = shiftCtx.location as Location
        ShiftSignupView shiftSignup = bookViaHttp(shift.id(), volunteer, [groupSize: 2])

        Map slotCtx = createPlanFixture(
                isVirtual: true,
                timezone: "America/Denver",
                withSlot: true,
                shiftStart: now.plusDays(2),
                slotStart: now.plusDays(2),
                slotEnd: now.plusDays(2).plusHours(1),
                slotTitle: "Virtual Intake"
        )
        ShiftSlot slot = slotCtx.slot as ShiftSlot
        ShiftSignupView slotSignup = bookViaHttp((slotCtx.shift as Shift).id(), volunteer, [slotId: slot.id(), groupSize: 1])

        Map guestCtx = createPlanFixture(isVirtual: false, withSlot: false, shiftStart: now.plusDays(3))
        ShiftSignupView guestSignup = bookViaHttp((guestCtx.shift as Shift).id(), null, [
                guestName : "Claimed Guest",
                guestEmail: volunteer.email(),
                groupSize : 1
        ])
        client.exchange(asStandardUser(HttpRequest.POST("/users/me/claim-signups", null), volunteer.id().toString()), Map)

        when: "listing plans with default scope and explicit UPCOMING scope"
        HttpResponse<Map> defaultResp = getPlans(volunteer)
        HttpResponse<Map> explicitResp = getPlans(volunteer, [scope: "UPCOMING"])

        then: "all three signups are returned with full venue, slot, and project fields"
        List<Map> items = defaultResp.body().content as List<Map>
        Map inPersonPlan = items.find { it.id == shiftSignup.id().toString() }
        Map virtualSlotPlan = items.find { it.id == slotSignup.id().toString() }
        Map claimedPlan = items.find { it.id == guestSignup.id().toString() }
        verifyAll {
            defaultResp.status == HttpStatus.OK
            explicitResp.status == HttpStatus.OK
            defaultResp.body().totalSize == 3
            explicitResp.body().content*.id == items*.id
            inPersonPlan != null
            inPersonPlan.status == "REGISTERED"
            inPersonPlan.groupSize == 2
            inPersonPlan.createdAt != null
            inPersonPlan.cancelledAt == null
            inPersonPlan.projectId == shiftProject.id().toString()
            inPersonPlan.projectTitle == shiftProject.title()
            inPersonPlan.projectSlug == shiftProject.slug()
            inPersonPlan.projectImageUrl == shiftProject.imageUrl()
            inPersonPlan.projectStatus == "ACTIVE"
            inPersonPlan.organizationId == shiftOrg.id().toString()
            inPersonPlan.organizationName == shiftOrg.name()
            inPersonPlan.shiftId == shift.id().toString()
            inPersonPlan.isVirtual == false
            inPersonPlan.slotId == null
            inPersonPlan.locationId == shiftLoc.id().toString()
            inPersonPlan.venueName == shiftLoc.name()
            inPersonPlan.venueAddressLine == shiftLoc.addressLine()
            inPersonPlan.venueCity == shiftLoc.city()
            inPersonPlan.venueStateProvince == shiftLoc.stateProvince()
            inPersonPlan.venuePostalCode == shiftLoc.postalCode()
            inPersonPlan.venueCountryCode == shiftLoc.countryCode()
            inPersonPlan.venueTimezone == "America/Denver"
            inPersonPlan.timezone == "America/Denver"
            inPersonPlan.accessibilityNotes == "Step-free side entrance."
            inPersonPlan.preparationNotes == "Bring water bottle."
            virtualSlotPlan != null
            virtualSlotPlan.isVirtual == true
            virtualSlotPlan.slotId == slot.id().toString()
            virtualSlotPlan.slotTitle == "Virtual Intake"
            virtualSlotPlan.slotStartTime != null
            virtualSlotPlan.slotEndTime != null
            virtualSlotPlan.locationId == null
            virtualSlotPlan.venueName == null
            virtualSlotPlan.venueTimezone == null
            virtualSlotPlan.timezone == "America/Denver"
            claimedPlan != null
            claimedPlan.status == "REGISTERED"
        }
    }

    def "GET includes PENDING project signup in UPCOMING plans and allows cancelling it"() {
        given: "a volunteer with a REGISTERED signup on a PENDING project"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        Map ctx = createPlanFixture(projectStatus: ProjectStatus.PENDING)
        ShiftSignup signup = insertDirectUserSignup(ctx, volunteer)

        when: "listing UPCOMING plans and then cancelling the PENDING project signup"
        HttpResponse<Map> upcoming = getPlans(volunteer, [scope: "UPCOMING"])
        HttpResponse<PersonalPlanView> cancelResp = cancelPlan(signup.id(), volunteer)

        then: "the signup is visible in UPCOMING and cancels cleanly with 200 OK"
        verifyAll {
            upcoming.status == HttpStatus.OK
            upcoming.body().totalSize == 1
            upcoming.body().content[0].id == signup.id().toString()
            upcoming.body().content[0].projectStatus == "PENDING"
            cancelResp.status == HttpStatus.OK
            cancelResp.body().id() == signup.id()
            cancelResp.body().status() == SignupStatus.CANCELLED
            cancelResp.body().projectStatus() == ProjectStatus.PENDING
            cancelResp.body().cancelledAt() != null
        }
    }

    def "GET omits signups on soft-deleted projects across UPCOMING, PAST, and ALL"() {
        given: "a volunteer with upcoming and past signups on both soft-deleted and active projects"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)

        Map deletedUpcomingCtx = createPlanFixture(shiftStart: now.plusDays(2))
        insertDirectUserSignup(deletedUpcomingCtx, volunteer)
        softDeleteProject((deletedUpcomingCtx.project as Project).id())

        Map deletedPastCtx = createPlanFixture(shiftStart: now.minusDays(2), shiftEnd: now.minusDays(1))
        insertDirectUserSignup(deletedPastCtx, volunteer)
        softDeleteProject((deletedPastCtx.project as Project).id())

        ShiftSignup activeUpcoming = insertDirectUserSignup(createPlanFixture(shiftStart: now.plusDays(3)), volunteer)
        ShiftSignup activePast = insertDirectUserSignup(createPlanFixture(shiftStart: now.minusDays(3), shiftEnd: now.minusDays(2)), volunteer)

        when: "listing personal plans across UPCOMING, PAST, and ALL scopes"
        HttpResponse<Map> upcomingResp = getPlans(volunteer, [scope: "UPCOMING"])
        HttpResponse<Map> pastResp = getPlans(volunteer, [scope: "PAST"])
        HttpResponse<Map> allResp = getPlans(volunteer, [scope: "ALL"])

        then: "signups on soft-deleted projects are omitted from every scope"
        verifyAll {
            upcomingResp.status == HttpStatus.OK
            upcomingResp.body().totalSize == 1
            upcomingResp.body().content*.id == [activeUpcoming.id().toString()]
            pastResp.status == HttpStatus.OK
            pastResp.body().totalSize == 1
            pastResp.body().content*.id == [activePast.id().toString()]
            allResp.status == HttpStatus.OK
            allResp.body().totalSize == 2
            allResp.body().content*.id == [activeUpcoming.id().toString(), activePast.id().toString()]
        }
    }

    def "GET isolates personal plans across users and omits unclaimed guest signups"() {
        given: "two volunteers plus unclaimed guest signups including one matching user A's email"
        User userA = dataBuilder.user().asVolunteer().persist()
        User userB = dataBuilder.user().asVolunteer().persist()

        ShiftSignup signupA = insertDirectUserSignup(createPlanFixture(), userA)
        ShiftSignup signupB = insertDirectUserSignup(createPlanFixture(), userB)
        insertDirectGuestSignup(createPlanFixture())
        insertDirectGuestSignup(createPlanFixture(), userA.email())

        when: "each user lists ALL personal plans"
        HttpResponse<Map> listA = getPlans(userA, [scope: "ALL"])
        HttpResponse<Map> listB = getPlans(userB, [scope: "ALL"])

        then: "each user sees only their own claimed/user signups and never unclaimed guest signups"
        verifyAll {
            listA.status == HttpStatus.OK
            listA.body().totalSize == 1
            listA.body().content*.id == [signupA.id().toString()]
            listB.status == HttpStatus.OK
            listB.body().totalSize == 1
            listB.body().content*.id == [signupB.id().toString()]
        }
    }

    @Unroll
    def "GET excludes #scenario from UPCOMING and includes it in PAST and ALL"() {
        given: "a volunteer with a signup matching #scenario"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
        Map ctx
        SignupStatus status = SignupStatus.REGISTERED
        switch (scenario) {
            case "CANCELLED signup":
                ctx = createPlanFixture()
                status = SignupStatus.CANCELLED
                break
            case "ATTENDED signup":
                ctx = createPlanFixture()
                status = SignupStatus.ATTENDED
                break
            case "NO_SHOW signup":
                ctx = createPlanFixture()
                status = SignupStatus.NO_SHOW
                break
            case "past shift":
                ctx = createPlanFixture(shiftStart: now.minusDays(2), shiftEnd: now.minusDays(1))
                break
            case "past slot on future shift":
                ctx = createPlanFixture(
                        withSlot: true,
                        shiftStart: now.minusHours(4),
                        shiftEnd: now.plusHours(4),
                        slotStart: now.minusHours(3),
                        slotEnd: now.minusHours(1)
                )
                break
            case "past shift with future slot":
                ctx = createPlanFixture(
                        withSlot: true,
                        shiftStart: now.minusHours(4),
                        shiftEnd: now.minusHours(1),
                        slotStart: now.minusHours(1),
                        slotEnd: now.plusHours(2)
                )
                break
            default:
                throw new IllegalArgumentException("Unknown scenario: ${scenario}")
        }
        ShiftSignup signup = insertDirectUserSignup(ctx, volunteer, [status: status])

        when: "querying UPCOMING, PAST, and ALL scopes"
        HttpResponse<Map> upcomingResp = getPlans(volunteer, [scope: "UPCOMING"])
        HttpResponse<Map> pastResp = getPlans(volunteer, [scope: "PAST"])
        HttpResponse<Map> allResp = getPlans(volunteer, [scope: "ALL"])

        then: "UPCOMING omits it while PAST and ALL include it"
        verifyAll {
            upcomingResp.body().totalSize == 0
            pastResp.body().totalSize == 1
            pastResp.body().content[0].id == signup.id().toString()
            allResp.body().totalSize == 1
            allResp.body().content[0].id == signup.id().toString()
        }

        where:
        scenario << [
                "CANCELLED signup",
                "ATTENDED signup",
                "NO_SHOW signup",
                "past shift",
                "past slot on future shift",
                "past shift with future slot"
        ]
    }

    def "GET orders UPCOMING ascending and PAST and ALL descending with pagination and size cap"() {
        given: "a volunteer with three upcoming signups and two past signups"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)

        ShiftSignup upcomingSoon = insertDirectUserSignup(
                createPlanFixture(shiftStart: now.plusDays(1), shiftEnd: now.plusDays(1).plusHours(2)),
                volunteer
        )
        ShiftSignup upcomingMidSlot = insertDirectUserSignup(
                createPlanFixture(
                        withSlot: true,
                        shiftStart: now.plusDays(1),
                        shiftEnd: now.plusDays(5),
                        slotStart: now.plusDays(2),
                        slotEnd: now.plusDays(2).plusHours(2)
                ),
                volunteer
        )
        ShiftSignup upcomingLater = insertDirectUserSignup(
                createPlanFixture(shiftStart: now.plusDays(4), shiftEnd: now.plusDays(4).plusHours(2)),
                volunteer
        )
        ShiftSignup pastOlder = insertDirectUserSignup(
                createPlanFixture(shiftStart: now.minusDays(5), shiftEnd: now.minusDays(5).plusHours(2)),
                volunteer
        )
        ShiftSignup pastRecent = insertDirectUserSignup(
                createPlanFixture(shiftStart: now.minusDays(1), shiftEnd: now.minusDays(1).plusHours(2)),
                volunteer
        )

        when: "listing UPCOMING pages, PAST, ALL, and oversized size=500"
        HttpResponse<Map> upPage0 = getPlans(volunteer, [scope: "UPCOMING", page: 0, size: 2])
        HttpResponse<Map> upPage1 = getPlans(volunteer, [scope: "UPCOMING", page: 1, size: 2])
        HttpResponse<Map> pastResp = getPlans(volunteer, [scope: "PAST", page: 0, size: 10])
        HttpResponse<Map> allResp = getPlans(volunteer, [scope: "ALL", page: 0, size: 500])

        then: "UPCOMING is ascending, PAST and ALL are descending, and size is capped at 100"
        verifyAll {
            upPage0.body().totalSize == 3
            upPage0.body().pageable.number == 0
            upPage0.body().pageable.size == 2
            upPage0.body().content*.id == [upcomingSoon.id().toString(), upcomingMidSlot.id().toString()]
            upPage1.body().pageable.number == 1
            upPage1.body().content*.id == [upcomingLater.id().toString()]
            pastResp.body().totalSize == 2
            pastResp.body().content*.id == [pastRecent.id().toString(), pastOlder.id().toString()]
            allResp.body().pageable.size == 100
            allResp.body().totalSize == 5
            allResp.body().content*.id == [
                    upcomingLater.id().toString(),
                    upcomingMidSlot.id().toString(),
                    upcomingSoon.id().toString(),
                    pastRecent.id().toString(),
                    pastOlder.id().toString()
            ]
        }
    }

    def "POST cancel updates status to CANCELLED, frees capacity, and allows rebooking"() {
        given: "a shift with capacity 2 booked by a volunteer"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        Map ctx = createPlanFixture(shiftCapacity: 2)
        Shift shift = ctx.shift as Shift
        ShiftSignupView initial = bookViaHttp(shift.id(), volunteer, [groupSize: 2])
        assert shiftSignupRepository.sumActiveGroupSizeByShiftId(shift.id()) == 2

        when: "the volunteer cancels their personal plan"
        HttpResponse<PersonalPlanView> cancelResp = cancelPlan(initial.id(), volunteer)
        PersonalPlanView cancelled = cancelResp.body()

        then: "200 OK is returned, status is CANCELLED, and shift capacity is freed"
        verifyAll(cancelled) {
            cancelResp.status == HttpStatus.OK
            id() == initial.id()
            status() == SignupStatus.CANCELLED
            cancelledAt() != null
            shiftId() == shift.id()
            shiftSignupRepository.sumActiveGroupSizeByShiftId(shift.id()) == 0
        }

        when: "the volunteer rebooks the freed shift"
        ShiftSignupView rebooked = bookViaHttp(shift.id(), volunteer, [groupSize: 2])

        then: "the new booking succeeds with REGISTERED status and fills capacity again"
        verifyAll {
            rebooked.id() != initial.id()
            rebooked.status() == SignupStatus.REGISTERED
            shiftSignupRepository.sumActiveGroupSizeByShiftId(shift.id()) == 2
        }
    }

    def "POST cancel on a slot signup frees slot capacity, allows rebooking, and preserves slot fields"() {
        given: "a shift slot with capacity 2 booked by a volunteer"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
        Map ctx = createPlanFixture(
                withSlot: true,
                shiftCapacity: 10,
                slotCapacity: 2,
                shiftStart: now.plusDays(2),
                shiftEnd: now.plusDays(2).plusHours(4),
                slotStart: now.plusDays(2),
                slotEnd: now.plusDays(2).plusHours(2),
                slotTitle: "Afternoon Greeter"
        )
        Shift shift = ctx.shift as Shift
        ShiftSlot slot = ctx.slot as ShiftSlot
        ShiftSignupView initial = bookViaHttp(shift.id(), volunteer, [slotId: slot.id(), groupSize: 2])
        assert shiftSignupRepository.sumActiveGroupSizeBySlotId(slot.id()) == 2

        when: "the volunteer cancels their slot signup"
        HttpResponse<PersonalPlanView> cancelResp = cancelPlan(initial.id(), volunteer)
        PersonalPlanView cancelled = cancelResp.body()

        then: "200 OK is returned with preserved slot fields and freed slot capacity"
        verifyAll(cancelled) {
            cancelResp.status == HttpStatus.OK
            id() == initial.id()
            status() == SignupStatus.CANCELLED
            cancelledAt() != null
            shiftId() == shift.id()
            slotId() == slot.id()
            slotTitle() == slot.title()
            slotStartTime() != null
            slotStartTime().toInstant() == slot.startTime().toInstant()
            slotEndTime() != null
            slotEndTime().toInstant() == slot.endTime().toInstant()
            shiftSignupRepository.sumActiveGroupSizeBySlotId(slot.id()) == 0
        }

        when: "the volunteer rebooks the freed slot"
        ShiftSignupView rebooked = bookViaHttp(shift.id(), volunteer, [slotId: slot.id(), groupSize: 2])

        then: "the new slot booking succeeds with REGISTERED status and fills slot capacity again"
        verifyAll {
            rebooked.id() != initial.id()
            rebooked.status() == SignupStatus.REGISTERED
            rebooked.slotId() == slot.id()
            shiftSignupRepository.sumActiveGroupSizeBySlotId(slot.id()) == 2
        }
    }

    def "POST cancel is idempotent on repeat calls"() {
        given: "a volunteer with an active signup"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        Shift shift = createPlanFixture().shift as Shift
        ShiftSignupView created = bookViaHttp(shift.id(), volunteer)

        when: "cancelling the same plan twice"
        HttpResponse<PersonalPlanView> first = cancelPlan(created.id(), volunteer)
        HttpResponse<PersonalPlanView> second = cancelPlan(created.id(), volunteer)

        then: "both calls return 200 OK with CANCELLED status and matching cancelledAt"
        verifyAll {
            first.status == HttpStatus.OK
            second.status == HttpStatus.OK
            first.body().status() == SignupStatus.CANCELLED
            second.body().status() == SignupStatus.CANCELLED
            first.body().cancelledAt() != null
            second.body().cancelledAt() != null
            first.body().cancelledAt().toInstant() == second.body().cancelledAt().toInstant()
        }
    }

    def "concurrent POST cancel requests all return 200 OK with matching cancelledAt"() {
        given: "a volunteer with an active signup"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        Shift shift = createPlanFixture().shift as Shift
        ShiftSignupView created = bookViaHttp(shift.id(), volunteer, [groupSize: 2])

        int workerCount = 4
        ExecutorService executor = Executors.newFixedThreadPool(workerCount)
        CountDownLatch ready = new CountDownLatch(workerCount)
        CountDownLatch start = new CountDownLatch(1)
        CountDownLatch done = new CountDownLatch(workerCount)
        ConcurrentLinkedQueue<HttpResponse<PersonalPlanView>> responses = new ConcurrentLinkedQueue<>()
        ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>()

        when: "4 threads cancel the same personal plan concurrently"
        try {
            (1..workerCount).each {
                executor.submit({
                    ready.countDown()
                    start.await()
                    attemptConcurrentCancel(created.id(), volunteer, responses, errors, done)
                } as Runnable)
            }
            assert ready.await(10, TimeUnit.SECONDS)
            start.countDown()
            assert done.await(30, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }

        then: "all 4 requests succeed with CANCELLED status and identical cancelledAt"
        List<OffsetDateTime> cancelledAts = responses.collect { it.body().cancelledAt() }
        OffsetDateTime persistedCancelledAt = shiftSignupRepository.findById(created.id()).orElseThrow().cancelledAt()
        verifyAll {
            errors.isEmpty()
            responses.size() == workerCount
            responses.every { it.status == HttpStatus.OK }
            responses.every { it.body().status() == SignupStatus.CANCELLED }
            persistedCancelledAt != null
            cancelledAts.every { it != null && it.toInstant() == persistedCancelledAt.toInstant() }
            shiftSignupRepository.sumActiveGroupSizeByShiftId(shift.id()) == 0
        }
    }

    @Unroll
    def "POST cancel rejects #scenario with #expectedStatus"() {
        given: "a volunteer and a target signup matching #scenario"
        User caller = dataBuilder.user().asVolunteer().persist()
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
        UUID targetSignupId

        switch (setupMode) {
            case "otherUser":
                User owner = dataBuilder.user().asVolunteer().persist()
                Map ctx = createPlanFixture()
                targetSignupId = insertDirectUserSignup(ctx, owner).id()
                break
            case "guestSignup":
                Map ctx = createPlanFixture()
                targetSignupId = insertDirectGuestSignup(ctx).id()
                break
            case "missing":
                targetSignupId = UUID.randomUUID()
                break
            case "deletedProject":
                Map ctx = createPlanFixture()
                targetSignupId = insertDirectUserSignup(ctx, caller).id()
                softDeleteProject((ctx.project as Project).id())
                break
            case "attended":
                targetSignupId = insertDirectUserSignup(createPlanFixture(), caller, [status: SignupStatus.ATTENDED]).id()
                break
            case "noShow":
                targetSignupId = insertDirectUserSignup(createPlanFixture(), caller, [status: SignupStatus.NO_SHOW]).id()
                break
            case "pastShift":
                Map ctx = createPlanFixture(shiftStart: now.minusHours(4), shiftEnd: now.minusHours(1))
                targetSignupId = insertDirectUserSignup(ctx, caller).id()
                break
            case "pastSlot":
                Map ctx = createPlanFixture(
                        withSlot: true,
                        shiftStart: now.minusHours(4),
                        shiftEnd: now.plusHours(4),
                        slotStart: now.minusHours(3),
                        slotEnd: now.minusHours(1)
                )
                targetSignupId = insertDirectUserSignup(ctx, caller).id()
                break
            case "pastShiftFutureSlot":
                Map ctx = createPlanFixture(
                        withSlot: true,
                        shiftStart: now.minusHours(4),
                        shiftEnd: now.minusHours(1),
                        slotStart: now.minusHours(1),
                        slotEnd: now.plusHours(2)
                )
                targetSignupId = insertDirectUserSignup(ctx, caller).id()
                break
            default:
                throw new IllegalArgumentException("Unknown setupMode: ${setupMode}")
        }

        when: "attempting to cancel the signup"
        cancelPlan(targetSignupId, caller)

        then: "the expected HTTP status is returned"
        HttpClientResponseException ex = thrown(HttpClientResponseException)
        ex.status == expectedStatus

        where:
        scenario                      | setupMode             | expectedStatus
        "another user's signup"       | "otherUser"           | HttpStatus.NOT_FOUND
        "unclaimed guest signup"      | "guestSignup"         | HttpStatus.NOT_FOUND
        "non-existent signup"         | "missing"             | HttpStatus.NOT_FOUND
        "soft-deleted project"        | "deletedProject"      | HttpStatus.NOT_FOUND
        "ATTENDED signup"             | "attended"            | HttpStatus.CONFLICT
        "NO_SHOW signup"              | "noShow"              | HttpStatus.CONFLICT
        "past shift endTime"          | "pastShift"           | HttpStatus.BAD_REQUEST
        "past slot endTime"           | "pastSlot"            | HttpStatus.BAD_REQUEST
        "past shift with future slot" | "pastShiftFutureSlot" | HttpStatus.BAD_REQUEST
    }

    def "POST cancel returns effective timezone for virtual and physical shifts across scopes"() {
        given: "a volunteer with a virtual Denver shift, a virtual UTC shift, and an upcoming physical shift"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)

        Shift virtualDenverShift = createPlanFixture(
                isVirtual: true,
                timezone: "America/Denver",
                shiftStart: now.plusDays(2)
        ).shift as Shift
        Shift physicalDenverShift = createPlanFixture(
                isVirtual: false,
                shiftStart: now.plusDays(3)
        ).shift as Shift
        Shift virtualUtcPastShift = createPlanFixture(
                isVirtual: true,
                timezone: null,
                shiftStart: now.minusDays(2),
                shiftEnd: now.minusDays(1)
        ).shift as Shift
        ShiftSignupView virtualDenverBooking = bookViaHttp(virtualDenverShift.id(), volunteer, [groupSize: 1])
        ShiftSignupView physicalDenverBooking = bookViaHttp(physicalDenverShift.id(), volunteer, [groupSize: 1])
        ShiftSignup pastUtcSignup = insertDirectUserSignup([shift: virtualUtcPastShift, slot: null], volunteer)

        when: "listing UPCOMING, PAST, and ALL plans and cancelling both upcoming bookings"
        HttpResponse<Map> upcoming = getPlans(volunteer, [scope: "UPCOMING"])
        HttpResponse<Map> past = getPlans(volunteer, [scope: "PAST"])
        HttpResponse<Map> all = getPlans(volunteer, [scope: "ALL"])
        HttpResponse<PersonalPlanView> cancelledVirtual = cancelPlan(virtualDenverBooking.id(), volunteer)
        HttpResponse<PersonalPlanView> cancelledPhysical = cancelPlan(physicalDenverBooking.id(), volunteer)

        then: "venueTimezone stays null for virtual shifts while timezone returns the effective timezone"
        Map upcomingById = (upcoming.body().content as List<Map>).collectEntries { [(it.id): it] }
        Map allById = (all.body().content as List<Map>).collectEntries { [(it.id): it] }
        verifyAll {
            upcomingById[virtualDenverBooking.id().toString()].venueTimezone == null
            upcomingById[virtualDenverBooking.id().toString()].timezone == "America/Denver"
            upcomingById[physicalDenverBooking.id().toString()].venueTimezone == "America/Denver"
            upcomingById[physicalDenverBooking.id().toString()].timezone == "America/Denver"

            past.body().content[0].id == pastUtcSignup.id().toString()
            past.body().content[0].venueTimezone == null
            past.body().content[0].timezone == "UTC"

            allById[virtualDenverBooking.id().toString()].venueTimezone == null
            allById[virtualDenverBooking.id().toString()].timezone == "America/Denver"
            allById[physicalDenverBooking.id().toString()].venueTimezone == "America/Denver"
            allById[physicalDenverBooking.id().toString()].timezone == "America/Denver"
            allById[pastUtcSignup.id().toString()].venueTimezone == null
            allById[pastUtcSignup.id().toString()].timezone == "UTC"

            cancelledVirtual.status == HttpStatus.OK
            cancelledVirtual.body().venueTimezone() == null
            cancelledVirtual.body().timezone() == "America/Denver"

            cancelledPhysical.status == HttpStatus.OK
            cancelledPhysical.body().venueTimezone() == "America/Denver"
            cancelledPhysical.body().timezone() == "America/Denver"
        }
    }

    @Unroll
    def "rejects invalid #scenario with 400 Bad Request"() {
        given: "an authenticated volunteer"
        User volunteer = dataBuilder.user().asVolunteer().persist()

        when: "sending a malformed parameter"
        if (action == "GET") {
            getPlans(volunteer, [scope: "INVALID_SCOPE"])
        } else {
            cancelPlan("not-a-uuid", volunteer)
        }

        then: "400 Bad Request is returned"
        HttpClientResponseException ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.BAD_REQUEST

        where:
        scenario           | action
        "scope query"      | "GET"
        "signupId path"    | "POST"
    }
}
