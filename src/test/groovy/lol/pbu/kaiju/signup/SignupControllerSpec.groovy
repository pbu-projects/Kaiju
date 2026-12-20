package lol.pbu.kaiju.signup

import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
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
        return lookupManagedSignup("GET + query", token)
    }

    private HttpResponse<ManagedSignupView> lookupManagedSignup(String delivery, String token) {
        def request = switch (delivery) {
            case "GET + query" -> {
                String uri = token == null
                        ? "/signups/manage"
                        : UriBuilder.of("/signups/manage").queryParam("token", token).build().toString()
                yield HttpRequest.GET(uri)
            }
            case "GET + header" -> {
                def req = HttpRequest.GET("/signups/manage")
                yield token == null ? req : req.header(SignupController.MANAGEMENT_TOKEN_HEADER, token)
            }
            case "POST + header" -> {
                def req = HttpRequest.POST("/signups/manage", null)
                yield token == null ? req : req.header(SignupController.MANAGEMENT_TOKEN_HEADER, token)
            }
            case "POST + body" -> HttpRequest.POST("/signups/manage", [token: token])
            default -> throw new IllegalArgumentException("Unknown lookup delivery: ${delivery}")
        }
        return client.exchange(request, ManagedSignupView)
    }

    private HttpResponse<ManagedSignupView> cancelManagedSignup(String token, boolean viaBody = false) {
        return cancelManagedSignupByDelivery(viaBody ? "JSON body" : "query parameter", token)
    }

    private HttpResponse<ManagedSignupView> cancelManagedSignupByDelivery(String delivery, String token) {
        def request = switch (delivery) {
            case "header" -> {
                def req = HttpRequest.POST("/signups/manage/cancel", null)
                yield token == null ? req : req.header(SignupController.MANAGEMENT_TOKEN_HEADER, token)
            }
            case "query parameter" -> {
                String uri = token == null
                        ? "/signups/manage/cancel"
                        : UriBuilder.of("/signups/manage/cancel").queryParam("token", token).build().toString()
                yield HttpRequest.POST(uri, null)
            }
            case "JSON body" -> HttpRequest.POST("/signups/manage/cancel", [token: token])
            default -> throw new IllegalArgumentException("Unknown cancel delivery: ${delivery}")
        }
        return client.exchange(request, ManagedSignupView)
    }

    private HttpResponse<ManagedSignupView> sendManageRequest(String delivery, String token) {
        return switch (delivery) {
            case "GET + header", "GET + query", "POST + header", "POST + body" ->
                lookupManagedSignup(delivery, token)
            case "CANCEL + header" -> cancelManagedSignupByDelivery("header", token)
            case "CANCEL + query" -> cancelManagedSignupByDelivery("query parameter", token)
            case "CANCEL + body" -> cancelManagedSignupByDelivery("JSON body", token)
            default -> throw new IllegalArgumentException("Unknown delivery: ${delivery}")
        }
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

    @Unroll
    def "lookup via #delivery returns safe booking, slot, and venue details with no-store cache header"() {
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

        when: "the guest fetches their booking via #delivery"
        HttpResponse<ManagedSignupView> response = lookupManagedSignup(delivery, created.managementToken())
        ManagedSignupView view = response.body()

        then: "200 OK is returned with Cache-Control no-store and all expected booking and venue fields"
        verifyAll(view) {
            response.status == HttpStatus.OK
            response.header(HttpHeaders.CACHE_CONTROL) == "no-store"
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

        where:
        delivery << ["GET + header", "GET + query", "POST + header", "POST + body"]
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

        then: "200 OK is returned with Cache-Control no-store, isVirtual true, null venue fields, and expected effective timezone"
        verifyAll(getResp.body()) {
            getResp.status == HttpStatus.OK
            getResp.header(HttpHeaders.CACHE_CONTROL) == "no-store"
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
            cancelResp.header(HttpHeaders.CACHE_CONTROL) == "no-store"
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
    def "POST #endpoint with header token succeeds for body mode #bodyMode"() {
        given: "an active guest signup"
        Map ctx = createManageFixture()
        Shift shift = ctx.shift as Shift
        ShiftSignupView created = postGuestSignup(shift.id(), [
                guestName : "Casey Lin",
                guestEmail: "casey-${UUID.randomUUID().toString().take(6)}@example.com".toString()
        ])

        and: "a POST request using #bodyMode and X-Signup-Management-Token"
        def request = switch (bodyMode) {
            case "noBody" -> HttpRequest.POST(endpoint, null)
            case "emptyJson" -> HttpRequest.POST(endpoint, "").contentType(MediaType.APPLICATION_JSON_TYPE)
            case "emptyObject" -> HttpRequest.POST(endpoint, "{}").contentType(MediaType.APPLICATION_JSON_TYPE)
            default -> throw new IllegalArgumentException("Unknown bodyMode: ${bodyMode}")
        }
        request.header(SignupController.MANAGEMENT_TOKEN_HEADER, created.managementToken())

        when: "sending the POST request"
        HttpResponse<ManagedSignupView> response = client.exchange(request, ManagedSignupView)

        then: "200 OK is returned with Cache-Control no-store and expected signup status"
        verifyAll(response.body()) {
            response.status == HttpStatus.OK
            response.header(HttpHeaders.CACHE_CONTROL) == "no-store"
            id() == created.id()
            status() == (endpoint == "/signups/manage" ? SignupStatus.REGISTERED : SignupStatus.CANCELLED)
        }

        where:
        [endpoint, bodyMode] << [
                ["/signups/manage", "/signups/manage/cancel"],
                ["noBody", "emptyJson", "emptyObject"]
        ].combinations()
    }

    @Unroll
    def "token precedence selects #winningSource on #endpoint (#scenario)"() {
        given: "an active guest signup"
        Map ctx = createManageFixture()
        Shift shift = ctx.shift as Shift
        ShiftSignupView created = postGuestSignup(shift.id(), [
                guestName : "Robin Hart",
                guestEmail: "robin-${UUID.randomUUID().toString().take(6)}@example.com".toString()
        ])

        and: "a request with tokens placed according to #scenario"
        String valid = created.managementToken()
        def resolveToken = { String mode, String wrongValue ->
            switch (mode) {
                case "valid": return valid
                case "empty": return ""
                case "wrong": return wrongValue
                default: return null
            }
        }
        String headerVal = resolveToken(headerMode, "wrong-header-token")
        String queryVal = resolveToken(queryMode, "wrong-query-token")
        String bodyVal = resolveToken(bodyMode, "wrong-body-token")

        String uri = queryVal == null
                ? endpoint
                : UriBuilder.of(endpoint).queryParam("token", queryVal).build().toString()
        def postBody = bodyMode == "none" ? null : [token: bodyVal]
        def request = endpoint == "/signups/manage" && method == "GET"
                ? HttpRequest.GET(uri)
                : HttpRequest.POST(uri, postBody)
        if (headerVal != null) {
            request.header(SignupController.MANAGEMENT_TOKEN_HEADER, headerVal)
        }

        when: "calling the endpoint"
        HttpResponse<ManagedSignupView> response = client.exchange(request, ManagedSignupView)

        then: "the winning token succeeds with 200 OK and Cache-Control no-store"
        verifyAll(response.body()) {
            response.status == HttpStatus.OK
            response.header(HttpHeaders.CACHE_CONTROL) == "no-store"
            id() == created.id()
            status() == (endpoint == "/signups/manage/cancel" ? SignupStatus.CANCELLED : SignupStatus.REGISTERED)
        }

        where:
        endpoint                 | method | scenario                     | headerMode | queryMode | bodyMode | winningSource
        "/signups/manage"        | "GET"  | "header beats query"         | "valid"    | "wrong"   | "none"   | "header"
        "/signups/manage"        | "GET"  | "empty header falls back"    | "empty"    | "valid"   | "none"   | "query"
        "/signups/manage"        | "POST" | "header beats body"          | "valid"    | "none"    | "wrong"  | "header"
        "/signups/manage"        | "POST" | "empty header falls back"    | "empty"    | "none"    | "valid"  | "body"
        "/signups/manage/cancel" | "POST" | "header beats query & body"  | "valid"    | "wrong"   | "wrong"  | "header"
        "/signups/manage/cancel" | "POST" | "query beats body"           | "none"     | "valid"   | "wrong"  | "query"
        "/signups/manage/cancel" | "POST" | "empty header uses query"    | "empty"    | "valid"   | "wrong"  | "query"
    }

    def "POST /signups/manage ignores query string token when header and body are absent"() {
        given: "an active guest signup"
        Map ctx = createManageFixture()
        Shift shift = ctx.shift as Shift
        ShiftSignupView created = postGuestSignup(shift.id(), [
                guestName : "Devon Reed",
                guestEmail: "devon@example.com"
        ])

        when: "POST /signups/manage is called with only ?token= in the query string"
        String uri = UriBuilder.of("/signups/manage").queryParam("token", created.managementToken()).build().toString()
        client.exchange(HttpRequest.POST(uri, null), ManagedSignupView)

        then: "400 BAD_REQUEST is returned with Cache-Control no-store"
        def ex = thrown(HttpClientResponseException)
        verifyAll {
            ex.status == HttpStatus.BAD_REQUEST
            ex.response.header(HttpHeaders.CACHE_CONTROL) == "no-store"
        }
    }

    @Unroll
    def "manage #delivery rejects #tokenCase token with 400 BAD_REQUEST and no-store without echoing token"() {
        given: "an invalid token matching #tokenCase"
        String oversizedToken = "a" * 257
        String tokenToUse = switch (tokenCase) {
            case "missing" -> null
            case "empty" -> ""
            case "blank" -> "   "
            case "oversized" -> oversizedToken
            default -> throw new IllegalArgumentException("Unknown tokenCase: ${tokenCase}")
        }

        when: "calling the manage endpoint"
        sendManageRequest(delivery, tokenToUse)

        then: "400 BAD_REQUEST is returned with Cache-Control no-store and without echoing the token"
        def ex = thrown(HttpClientResponseException)
        String errorBody = ex.response.getBody(String).orElse("")
        Map parsedError = ex.response.getBody(Map).orElse([:])
        String topMessage = parsedError?.message?.toString() ?: ""
        List<String> errorMessages = ((parsedError?._embedded?.errors ?: []) as List<Map>)
                .collect { it.message?.toString() ?: "" }
        verifyAll {
            ex.status == HttpStatus.BAD_REQUEST
            ex.response.header(HttpHeaders.CACHE_CONTROL) == "no-store"
            !topMessage.contains(oversizedToken)
            errorMessages.every { !it.contains(oversizedToken) }
            // Query error responses echo the request URL query string in Micronaut's _links.self.href.
            tokenCase != "oversized" || delivery.contains("query") || !errorBody.contains(oversizedToken)
            tokenCase != "oversized" || errorMessages.any { it.contains("Management token must be at most 256 characters.") }
        }

        where:
        [delivery, tokenCase] << (
                [
                        ["GET + query", "POST + body", "CANCEL + query", "CANCEL + body"],
                        ["missing", "empty", "blank", "oversized"]
                ].combinations() + [
                        ["GET + header", "POST + header", "CANCEL + header"],
                        ["missing", "empty", "oversized"]
                ].combinations()
        )
    }

    def "256-character unknown token passes length check and returns 404 NOT_FOUND"() {
        given: "an unknown token of exactly 256 characters"
        String maxValidLengthToken = "b" * 256

        when: "looking up via POST /signups/manage body"
        lookupManagedSignup("POST + body", maxValidLengthToken)

        then: "404 NOT_FOUND is returned with Cache-Control no-store"
        def ex = thrown(HttpClientResponseException)
        verifyAll {
            ex.status == HttpStatus.NOT_FOUND
            ex.response.header(HttpHeaders.CACHE_CONTROL) == "no-store"
        }
    }

    @Unroll
    def "lookup via #delivery rejects #scenario with #expectedStatus"() {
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
        lookupManagedSignup(delivery, tokenToUse)

        then: "the expected error status is returned with Cache-Control no-store"
        def ex = thrown(HttpClientResponseException)
        verifyAll {
            ex.status == expectedStatus
            ex.response.header(HttpHeaders.CACHE_CONTROL) == "no-store"
        }

        where:
        scenario                  | delivery        | setupMode        | rawToken        | fixtureOpts                            | expectedStatus
        "missing token"           | "GET + query"   | "direct"         | null            | [:]                                    | HttpStatus.BAD_REQUEST
        "empty token"             | "GET + header"  | "direct"         | ""              | [:]                                    | HttpStatus.BAD_REQUEST
        "blank token"             | "POST + body"   | "direct"         | "   "           | [:]                                    | HttpStatus.BAD_REQUEST
        "unknown token"           | "POST + header" | "direct"         | "unknown-token" | [:]                                    | HttpStatus.NOT_FOUND
        "raw signup UUID"         | "POST + body"   | "rawUuid"        | null            | [:]                                    | HttpStatus.NOT_FOUND
        "soft-deleted project"    | "GET + header"  | "deletedProject" | null            | [:]                                    | HttpStatus.NOT_FOUND
        "DRAFT project"           | "POST + header" | "hidden"         | null            | [projectStatus: ProjectStatus.DRAFT]   | HttpStatus.NOT_FOUND
        "PENDING project"         | "POST + body"   | "hidden"         | null            | [projectStatus: ProjectStatus.PENDING] | HttpStatus.NOT_FOUND
        "private organization"    | "GET + query"   | "hidden"         | null            | [orgMode: "private"]                   | HttpStatus.NOT_FOUND
        "unverified organization" | "GET + header"  | "hidden"         | null            | [orgMode: "unverified"]                | HttpStatus.NOT_FOUND
        "suspended organization"  | "POST + header" | "hidden"         | null            | [orgMode: "suspended"]                 | HttpStatus.NOT_FOUND
        "expired organization"    | "POST + body"   | "hidden"         | null            | [orgMode: "expired"]                   | HttpStatus.NOT_FOUND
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
        HttpResponse<ManagedSignupView> cancelResponse = cancelManagedSignupByDelivery(delivery, initial.managementToken())
        ManagedSignupView cancelled = cancelResponse.body()

        then: "200 OK is returned with Cache-Control no-store, CANCELLED status, and capacity drops to 0"
        HttpResponse<ManagedSignupView> fetchedResponse = lookupManagedSignup("POST + header", initial.managementToken())
        ManagedSignupView fetchedAfterCancel = fetchedResponse.body()
        verifyAll(cancelled) {
            cancelResponse.status == HttpStatus.OK
            cancelResponse.header(HttpHeaders.CACHE_CONTROL) == "no-store"
            fetchedResponse.header(HttpHeaders.CACHE_CONTROL) == "no-store"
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
        delivery << ["header", "query parameter", "JSON body"]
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
        HttpResponse<ManagedSignupView> first = cancelManagedSignupByDelivery("header", created.managementToken())
        HttpResponse<ManagedSignupView> second = cancelManagedSignupByDelivery("JSON body", created.managementToken())

        then: "both calls return 200 OK with CANCELLED status and matching cancelledAt timestamp"
        verifyAll {
            first.status == HttpStatus.OK
            second.status == HttpStatus.OK
            first.header(HttpHeaders.CACHE_CONTROL) == "no-store"
            second.header(HttpHeaders.CACHE_CONTROL) == "no-store"
            first.body().status() == SignupStatus.CANCELLED
            second.body().status() == SignupStatus.CANCELLED
            first.body().cancelledAt() != null
            second.body().cancelledAt() != null
            first.body().cancelledAt().toInstant() == second.body().cancelledAt().toInstant()
        }
    }

    @Unroll
    def "POST /signups/manage/cancel via #delivery rejects #scenario with #expectedStatus"() {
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
        cancelManagedSignupByDelivery(delivery, tokenToUse)

        then: "the expected HTTP error status is returned with Cache-Control no-store"
        def ex = thrown(HttpClientResponseException)
        verifyAll {
            ex.status == expectedStatus
            ex.response.header(HttpHeaders.CACHE_CONTROL) == "no-store"
        }

        where:
        scenario                      | setupMode             | delivery          | fixtureOpts                            | expectedStatus
        "ATTENDED signup"             | "attended"            | "query parameter" | [:]                                    | HttpStatus.CONFLICT
        "NO_SHOW signup"              | "noShow"              | "JSON body"       | [:]                                    | HttpStatus.CONFLICT
        "past shift endTime"          | "pastShift"           | "header"          | [:]                                    | HttpStatus.BAD_REQUEST
        "past shift with future slot" | "pastShiftFutureSlot" | "query parameter" | [:]                                    | HttpStatus.BAD_REQUEST
        "past slot endTime"           | "pastSlot"            | "JSON body"       | [:]                                    | HttpStatus.BAD_REQUEST
        "missing token"               | "missingToken"        | "header"          | [:]                                    | HttpStatus.BAD_REQUEST
        "blank token"                 | "blankToken"          | "query parameter" | [:]                                    | HttpStatus.BAD_REQUEST
        "unknown token"               | "unknownToken"        | "header"          | [:]                                    | HttpStatus.NOT_FOUND
        "soft-deleted project"        | "deletedProject"      | "JSON body"       | [:]                                    | HttpStatus.NOT_FOUND
        "DRAFT project"               | "hidden"              | "query parameter" | [projectStatus: ProjectStatus.DRAFT]   | HttpStatus.NOT_FOUND
        "PENDING project"             | "hidden"              | "JSON body"       | [projectStatus: ProjectStatus.PENDING] | HttpStatus.NOT_FOUND
        "private organization"        | "hidden"              | "header"          | [orgMode: "private"]                   | HttpStatus.NOT_FOUND
        "unverified organization"     | "hidden"              | "JSON body"       | [orgMode: "unverified"]                | HttpStatus.NOT_FOUND
        "suspended organization"      | "hidden"              | "query parameter" | [orgMode: "suspended"]                 | HttpStatus.NOT_FOUND
        "expired organization"        | "hidden"              | "header"          | [orgMode: "expired"]                   | HttpStatus.NOT_FOUND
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
