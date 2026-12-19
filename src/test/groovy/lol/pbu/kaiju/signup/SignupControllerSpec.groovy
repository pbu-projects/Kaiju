package lol.pbu.kaiju.signup

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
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
class SignupControllerSpec extends BaseControllerSpec {

    @Inject
    ShiftSignupRepository shiftSignupRepository

    @Inject
    ShiftSlotRepository shiftSlotRepository

    @Inject
    ManagementTokenService managementTokenService

    private Map createManageFixture(Map opts = [:]) {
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
        String preparationNotes = opts.containsKey("preparationNotes") ? opts.preparationNotes as String : "Bring work gloves and water."
        ProjectStatus projectStatus = (opts.projectStatus ?: ProjectStatus.ACTIVE) as ProjectStatus
        String orgMode = opts.orgMode as String
        String slug = "manage-proj-${UUID.randomUUID().toString().take(8)}"

        def orgBuilder = dataBuilder.organization()
                .withName("Manage Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
        if (orgMode != null) {
            orgBuilder.withRestrictedMode(orgMode)
        }
        Organization org = orgBuilder.persist()

        Location location = isVirtual ? null : dataBuilder.location()
                .withName("Denver Community Hub")
                .withAddress("450 Oak Ave", "Denver", "CO", "80203", "US")
                .withTimezone("America/Denver")
                .persist()

        def projectBuilder = dataBuilder.project()
                .forOrg(org)
                .withTitle("Manage Project ${UUID.randomUUID().toString().take(8)}")
                .withSlug(slug)
                .withDescription("Project for guest signup lookup and cancellation tests.")
                .withPreparationNotes(preparationNotes)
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

        UUID slotId = null
        ShiftSlot slot = null
        if (withSlot) {
            slotId = dataBuilder.addShiftSlot(shift.id(), slotStart, slotEnd, slotTitle, slotCapacity, null)
            slot = shiftSlotRepository.findById(slotId).orElseThrow()
        }

        return [
                org     : org,
                location: location,
                project : project,
                shift   : shift,
                slotId  : slotId,
                slot    : slot
        ]
    }

    private ShiftSignupView postGuestSignup(UUID shiftId, Map body) {
        HttpResponse<ShiftSignupView> response = client.exchange(
                HttpRequest.POST("/shifts/${shiftId}/signups", body),
                ShiftSignupView
        )
        assert response.status == HttpStatus.CREATED
        ShiftSignupView view = response.body()
        if (view?.id() != null) {
            dataBuilder.trackShiftSignup(view.id())
        }
        return view
    }

    private Map insertDirectGuestSignup(Map ctx, Map opts = [:]) {
        Shift shift = ctx.shift as Shift
        ShiftSlot slot = opts.containsKey("slot") ? opts.slot as ShiftSlot : ctx.slot as ShiftSlot
        SignupStatus status = (opts.status ?: SignupStatus.REGISTERED) as SignupStatus
        String rawToken = managementTokenService.generateToken()
        String tokenHash = managementTokenService.hashToken(rawToken)
        ShiftSignup signup = ShiftSignup.forGuest(
                shift,
                slot,
                "Direct Guest",
                "direct-${UUID.randomUUID().toString().take(6)}@example.com",
                1,
                null,
                tokenHash
        )
        if (status != SignupStatus.REGISTERED) {
            signup = signup.withStatus(status, null)
        }
        ShiftSignup saved = shiftSignupRepository.save(signup)
        dataBuilder.trackShiftSignup(saved.id())
        return [signup: saved, token: rawToken]
    }

    private String createHiddenManageToken(Map fixtureOpts) {
        Map ctx = createManageFixture(fixtureOpts)
        return insertDirectGuestSignup(ctx).token as String
    }

    private void softDeleteProject(UUID projectId) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement("UPDATE projects SET deleted_at = NOW() WHERE id = ?")) {
            stmt.setObject(1, projectId)
            stmt.executeUpdate()
        }
    }

    private HttpResponse<ManagedSignupView> getManagedSignup(String token) {
        String uri = token == null
                ? "/signups/manage"
                : UriBuilder.of("/signups/manage").queryParam("token", token).build().toString()
        return client.exchange(HttpRequest.GET(uri), ManagedSignupView)
    }

    private HttpResponse<ManagedSignupView> cancelManagedSignup(String token, boolean viaBody = false) {
        if (viaBody) {
            return client.exchange(
                    HttpRequest.POST("/signups/manage/cancel", [token: token]),
                    ManagedSignupView
            )
        }
        String uri = token == null
                ? "/signups/manage/cancel"
                : UriBuilder.of("/signups/manage/cancel").queryParam("token", token).build().toString()
        return client.exchange(HttpRequest.POST(uri, null), ManagedSignupView)
    }

    private void attemptConcurrentCancel(
            String managementToken,
            Queue<HttpResponse<ManagedSignupView>> responses,
            Queue<Throwable> errors,
            CountDownLatch done
    ) {
        try {
            responses.add(cancelManagedSignup(managementToken))
        } catch (Throwable t) {
            errors.add(t)
        } finally {
            done.countDown()
        }
    }

    def "GET /signups/manage returns safe booking, slot, and venue details for an in-person shift"() {
        given: "an in-person shift with a slot and a guest signup"
        Map ctx = createManageFixture(withSlot: true)
        Organization org = ctx.org as Organization
        Location loc = ctx.location as Location
        Project project = ctx.project as Project
        Shift shift = ctx.shift as Shift
        ShiftSlot slot = ctx.slot as ShiftSlot

        ShiftSignupView created = postGuestSignup(shift.id(), [
                slotId    : slot.id(),
                guestName : "Alex Rivera",
                guestEmail: "alex.rivera@example.com",
                groupSize : 2
        ])

        when: "the guest fetches their booking with the management token"
        HttpResponse<ManagedSignupView> response = getManagedSignup(created.managementToken())
        ManagedSignupView view = response.body()

        then: "200 OK is returned with all expected booking and venue fields"
        verifyAll(view) {
            response.status == HttpStatus.OK
            id() == created.id()
            status() == SignupStatus.REGISTERED
            groupSize() == 2
            guestName() == "Alex Rivera"
            guestEmail() == "alex.rivera@example.com"
            createdAt() != null
            cancelledAt() == null
            projectId() == project.id()
            projectTitle() == project.title()
            projectSlug() == project.slug()
            organizationName() == org.name()
            shiftId() == shift.id()
            shiftStartTime().toInstant() == shift.startTime().toInstant()
            shiftEndTime().toInstant() == shift.endTime().toInstant()
            !isVirtual()
            slotId() == slot.id()
            slotTitle() == slot.title()
            slotStartTime().toInstant() == slot.startTime().toInstant()
            slotEndTime().toInstant() == slot.endTime().toInstant()
            venueName() == loc.name()
            venueAddressLine() == loc.addressLine()
            venueCity() == loc.city()
            venueStateProvince() == loc.stateProvince()
            venuePostalCode() == loc.postalCode()
            venueCountryCode() == loc.countryCode()
            venueTimezone() == "America/Denver"
            timezone() == "America/Denver"
            preparationNotes() == project.preparationNotes()
        }
    }

    @Unroll
    def "GET and POST /signups/manage return venueTimezone null and effective timezone '#expectedTimezone' for virtual shift with timezone='#configuredTimezone'"() {
        given: "a virtual shift with a guest signup"
        Map ctx = createManageFixture(isVirtual: true, timezone: configuredTimezone, withSlot: false)
        Project project = ctx.project as Project
        Shift shift = ctx.shift as Shift

        ShiftSignupView created = postGuestSignup(shift.id(), [
                guestName : "Jordan Lee",
                guestEmail: "jordan@example.com",
                groupSize : 1
        ])

        when: "the guest fetches and then cancels their virtual shift booking"
        HttpResponse<ManagedSignupView> getResp = getManagedSignup(created.managementToken())
        HttpResponse<ManagedSignupView> cancelResp = cancelManagedSignup(created.managementToken())

        then: "200 OK is returned with isVirtual true, null venue fields, and expected effective timezone"
        verifyAll(getResp.body()) {
            getResp.status == HttpStatus.OK
            id() == created.id()
            projectId() == project.id()
            shiftId() == shift.id()
            isVirtual()
            slotId() == null
            slotTitle() == null
            slotStartTime() == null
            slotEndTime() == null
            venueName() == null
            venueAddressLine() == null
            venueCity() == null
            venueStateProvince() == null
            venuePostalCode() == null
            venueCountryCode() == null
            venueTimezone() == null
            timezone() == expectedTimezone
        }
        verifyAll(cancelResp.body()) {
            cancelResp.status == HttpStatus.OK
            status() == SignupStatus.CANCELLED
            venueTimezone() == null
            timezone() == expectedTimezone
        }

        where:
        configuredTimezone | expectedTimezone
        null               | "UTC"
        "America/Denver"   | "America/Denver"
    }

    @Unroll
    def "GET /signups/manage rejects #scenario with #expectedStatus"() {
        given: "a token or signup matching the negative scenario"
        String tokenToUse = rawToken

        switch (setupMode) {
            case "direct":
                break
            case "rawUuid":
            case "deletedProject":
                Map ctx = createManageFixture()
                Shift shift = ctx.shift as Shift
                Project project = ctx.project as Project
                ShiftSignupView created = postGuestSignup(shift.id(), [
                        guestName : "Pat Kim",
                        guestEmail: "pat@example.com"
                ])
                if (setupMode == "rawUuid") {
                    tokenToUse = created.id().toString()
                } else {
                    softDeleteProject(project.id())
                    tokenToUse = created.managementToken()
                }
                break
            case "hidden":
                tokenToUse = createHiddenManageToken(fixtureOpts)
                break
            default:
                throw new IllegalArgumentException("Unknown setupMode: ${setupMode}")
        }

        when: "looking up the signup"
        getManagedSignup(tokenToUse)

        then: "the expected error status is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == expectedStatus

        where:
        scenario                  | setupMode        | rawToken        | fixtureOpts                              | expectedStatus
        "missing token"           | "direct"         | null            | [:]                                      | HttpStatus.BAD_REQUEST
        "empty token"             | "direct"         | ""              | [:]                                      | HttpStatus.BAD_REQUEST
        "blank token"             | "direct"         | "   "           | [:]                                      | HttpStatus.BAD_REQUEST
        "unknown token"           | "direct"         | "unknown-token" | [:]                                      | HttpStatus.NOT_FOUND
        "raw signup UUID"         | "rawUuid"        | null            | [:]                                      | HttpStatus.NOT_FOUND
        "soft-deleted project"    | "deletedProject" | null            | [:]                                      | HttpStatus.NOT_FOUND
        "DRAFT project"           | "hidden"         | null            | [projectStatus: ProjectStatus.DRAFT]     | HttpStatus.NOT_FOUND
        "PENDING project"         | "hidden"         | null            | [projectStatus: ProjectStatus.PENDING]   | HttpStatus.NOT_FOUND
        "private organization"    | "hidden"         | null            | [orgMode: "private"]                     | HttpStatus.NOT_FOUND
        "unverified organization" | "hidden"         | null            | [orgMode: "unverified"]                  | HttpStatus.NOT_FOUND
        "suspended organization"  | "hidden"         | null            | [orgMode: "suspended"]                   | HttpStatus.NOT_FOUND
        "expired organization"    | "hidden"         | null            | [orgMode: "expired"]                     | HttpStatus.NOT_FOUND
    }

    @Unroll
    def "POST /signups/manage/cancel via #delivery restores capacity and allows re-booking"() {
        given: "a shift and slot with capacity 2 filled by one guest signup"
        Map ctx = createManageFixture(withSlot: true, shiftCapacity: 2, slotCapacity: 2)
        Shift shift = ctx.shift as Shift
        UUID slotId = ctx.slotId as UUID
        Map guestPayload = [
                slotId    : slotId,
                guestName : "Taylor Quinn",
                guestEmail: "taylor@example.com",
                groupSize : 2
        ]
        ShiftSignupView initial = postGuestSignup(shift.id(), guestPayload)
        assert shiftSignupRepository.sumActiveGroupSizeByShiftId(shift.id()) == 2
        assert shiftSignupRepository.sumActiveGroupSizeBySlotId(slotId) == 2

        when: "the guest cancels the signup"
        HttpResponse<ManagedSignupView> cancelResponse = cancelManagedSignup(initial.managementToken(), viaBody)
        ManagedSignupView cancelled = cancelResponse.body()

        then: "200 OK is returned with CANCELLED status, GET /signups/manage reflects it, and capacity drops to 0"
        ManagedSignupView fetchedAfterCancel = getManagedSignup(initial.managementToken()).body()
        verifyAll(cancelled) {
            cancelResponse.status == HttpStatus.OK
            id() == initial.id()
            status() == SignupStatus.CANCELLED
            cancelledAt() != null
            fetchedAfterCancel.status() == SignupStatus.CANCELLED
            fetchedAfterCancel.cancelledAt() != null
            fetchedAfterCancel.cancelledAt().toInstant() == cancelledAt().toInstant()
            shiftSignupRepository.sumActiveGroupSizeByShiftId(shift.id()) == 0
            shiftSignupRepository.sumActiveGroupSizeBySlotId(slotId) == 0
        }

        when: "another guest takes 1 freed spot and the cancelled guest re-books the remaining spot"
        ShiftSignupView otherGuest = postGuestSignup(shift.id(), [
                slotId    : slotId,
                guestName : "Morgan Fox",
                guestEmail: "morgan@example.com",
                groupSize : 1
        ])
        ShiftSignupView rebooked = postGuestSignup(shift.id(), [
                slotId    : slotId,
                guestName : "Taylor Quinn",
                guestEmail: "taylor@example.com",
                groupSize : 1
        ])

        then: "both new bookings succeed and active capacity reflects the new bookings"
        verifyAll {
            otherGuest.id() != null
            rebooked.id() != initial.id()
            rebooked.status() == SignupStatus.REGISTERED
            shiftSignupRepository.sumActiveGroupSizeByShiftId(shift.id()) == 2
            shiftSignupRepository.sumActiveGroupSizeBySlotId(slotId) == 2
        }

        where:
        delivery          | viaBody
        "query parameter" | false
        "JSON body"       | true
    }

    def "POST /signups/manage/cancel is idempotent when called on an already cancelled signup"() {
        given: "an active guest signup"
        Map ctx = createManageFixture()
        Shift shift = ctx.shift as Shift
        ShiftSignupView created = postGuestSignup(shift.id(), [
                guestName : "Sam Coe",
                guestEmail: "sam@example.com"
        ])

        when: "the guest cancels twice with the same token"
        HttpResponse<ManagedSignupView> first = cancelManagedSignup(created.managementToken())
        HttpResponse<ManagedSignupView> second = cancelManagedSignup(created.managementToken(), true)

        then: "both calls return 200 OK with CANCELLED status and matching cancelledAt timestamp"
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

    @Unroll
    def "POST /signups/manage/cancel rejects #scenario with #expectedStatus"() {
        given: "a signup or token matching the negative scenario"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
        String tokenToUse = null

        switch (setupMode) {
            case "attended":
                Map ctx = createManageFixture()
                tokenToUse = insertDirectGuestSignup(ctx, [status: SignupStatus.ATTENDED]).token as String
                break
            case "noShow":
                Map ctx = createManageFixture()
                tokenToUse = insertDirectGuestSignup(ctx, [status: SignupStatus.NO_SHOW]).token as String
                break
            case "pastShift":
                Map ctx = createManageFixture(shiftStart: now.minusHours(4), shiftEnd: now.minusHours(1))
                tokenToUse = insertDirectGuestSignup(ctx).token as String
                break
            case "pastShiftFutureSlot":
                Map ctx = createManageFixture(
                        withSlot: true,
                        shiftStart: now.minusHours(4),
                        shiftEnd: now.minusHours(1),
                        slotStart: now.minusHours(1),
                        slotEnd: now.plusHours(2)
                )
                tokenToUse = insertDirectGuestSignup(ctx).token as String
                break
            case "pastSlot":
                Map ctx = createManageFixture(
                        withSlot: true,
                        shiftStart: now.minusHours(4),
                        shiftEnd: now.plusHours(4),
                        slotStart: now.minusHours(3),
                        slotEnd: now.minusHours(1)
                )
                tokenToUse = insertDirectGuestSignup(ctx).token as String
                break
            case "missingToken":
                tokenToUse = null
                break
            case "blankToken":
                tokenToUse = "   "
                break
            case "unknownToken":
                tokenToUse = "unknown-cancel-token"
                break
            case "deletedProject":
                Map ctx = createManageFixture()
                Project project = ctx.project as Project
                Shift shift = ctx.shift as Shift
                ShiftSignupView created = postGuestSignup(shift.id(), [
                        guestName : "Deleted Proj Guest",
                        guestEmail: "deleted@example.com"
                ])
                softDeleteProject(project.id())
                tokenToUse = created.managementToken()
                break
            case "hidden":
                tokenToUse = createHiddenManageToken(fixtureOpts)
                break
            default:
                throw new IllegalArgumentException("Unknown setupMode: ${setupMode}")
        }

        when: "attempting to cancel"
        cancelManagedSignup(tokenToUse, viaBody)

        then: "the expected HTTP error status is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == expectedStatus

        where:
        scenario                         | setupMode             | viaBody | fixtureOpts                            | expectedStatus
        "ATTENDED signup"                | "attended"            | false   | [:]                                    | HttpStatus.CONFLICT
        "NO_SHOW signup"                 | "noShow"              | true    | [:]                                    | HttpStatus.CONFLICT
        "past shift endTime"             | "pastShift"           | false   | [:]                                    | HttpStatus.BAD_REQUEST
        "past shift with future slot"    | "pastShiftFutureSlot" | false   | [:]                                    | HttpStatus.BAD_REQUEST
        "past slot endTime"              | "pastSlot"            | true    | [:]                                    | HttpStatus.BAD_REQUEST
        "missing token"                  | "missingToken"        | true    | [:]                                    | HttpStatus.BAD_REQUEST
        "blank token"                    | "blankToken"          | false   | [:]                                    | HttpStatus.BAD_REQUEST
        "unknown token"                  | "unknownToken"        | false   | [:]                                    | HttpStatus.NOT_FOUND
        "soft-deleted project"           | "deletedProject"      | true    | [:]                                    | HttpStatus.NOT_FOUND
        "DRAFT project"                  | "hidden"              | false   | [projectStatus: ProjectStatus.DRAFT]   | HttpStatus.NOT_FOUND
        "PENDING project"                | "hidden"              | true    | [projectStatus: ProjectStatus.PENDING] | HttpStatus.NOT_FOUND
        "private organization"           | "hidden"              | false   | [orgMode: "private"]                   | HttpStatus.NOT_FOUND
        "unverified organization"        | "hidden"              | true    | [orgMode: "unverified"]                | HttpStatus.NOT_FOUND
        "suspended organization"         | "hidden"              | false   | [orgMode: "suspended"]                 | HttpStatus.NOT_FOUND
        "expired organization"           | "hidden"              | true    | [orgMode: "expired"]                   | HttpStatus.NOT_FOUND
    }

    def "concurrent cancel requests with the same token all return 200 OK with the same cancelledAt"() {
        given: "an active guest signup"
        Map ctx = createManageFixture()
        Shift shift = ctx.shift as Shift
        ShiftSignupView created = postGuestSignup(shift.id(), [
                guestName : "Concurrent Guest",
                guestEmail: "concurrent@example.com",
                groupSize : 2
        ])

        int workerCount = 4
        ExecutorService executor = Executors.newFixedThreadPool(workerCount)
        CountDownLatch ready = new CountDownLatch(workerCount)
        CountDownLatch start = new CountDownLatch(1)
        CountDownLatch done = new CountDownLatch(workerCount)
        ConcurrentLinkedQueue<HttpResponse<ManagedSignupView>> responses = new ConcurrentLinkedQueue<>()
        ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>()

        when: "4 threads cancel the same signup at the same time"
        try {
            (1..workerCount).each {
                executor.submit({
                    ready.countDown()
                    start.await()
                    attemptConcurrentCancel(created.managementToken(), responses, errors, done)
                } as Runnable)
            }
            assert ready.await(10, TimeUnit.SECONDS)
            start.countDown()
            assert done.await(30, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }

        then: "all 4 calls return 200 OK, CANCELLED status, and the same cancelledAt timestamp"
        List<OffsetDateTime> cancelledAts = responses.collect { it.body().cancelledAt() }
        OffsetDateTime persistedCancelledAt = shiftSignupRepository.findById(created.id()).orElseThrow().cancelledAt()
        verifyAll {
            errors.isEmpty()
            responses.size() == workerCount
            responses.every { it.status == HttpStatus.OK }
            responses.every { it.body().status() == SignupStatus.CANCELLED }
            persistedCancelledAt != null
            cancelledAts.every { it != null }
            cancelledAts.every {
                it.toInstant() == persistedCancelledAt.toInstant()
            }
            shiftSignupRepository.sumActiveGroupSizeByShiftId(shift.id()) == 0
        }
    }
}
