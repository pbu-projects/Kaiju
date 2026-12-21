package lol.pbu.kaiju.signup

import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.organization.VerificationStatus
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.shift.Shift
import lol.pbu.kaiju.shift.ShiftController
import lol.pbu.kaiju.shift.ShiftView
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRepository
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
class ShiftSignupControllerSpec extends BaseControllerSpec {

    @Inject
    ShiftSignupRepository shiftSignupRepository

    @Inject
    ShiftController shiftController

    @Inject
    ManagementTokenService managementTokenService

    @Inject
    UserRepository userRepository

    private Map createSignupFixture(Map opts = [:]) {
        boolean isPublic = opts.containsKey("isPublic") ? opts.isPublic as boolean : true
        VerificationStatus verificationStatus = (opts.verificationStatus ?: VerificationStatus.VERIFIED) as VerificationStatus
        OffsetDateTime verificationExpiresAt = opts.verificationExpiresAt as OffsetDateTime
        ProjectStatus projectStatus = (opts.projectStatus ?: ProjectStatus.ACTIVE) as ProjectStatus
        Integer maxGroupSize = opts.maxGroupSize as Integer
        boolean deleted = opts.containsKey("deleted") ? opts.deleted as boolean : false
        Integer shiftCapacity = opts.containsKey("shiftCapacity") ? opts.shiftCapacity as Integer : 10
        OffsetDateTime shiftStart = (opts.shiftStart ?: OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(ChronoUnit.SECONDS)) as OffsetDateTime
        OffsetDateTime shiftEnd = (opts.shiftEnd ?: shiftStart.plusHours(4)) as OffsetDateTime
        List<Integer> slotCapacities = (opts.slotCapacities ?: []) as List<Integer>

        def orgBuilder = dataBuilder.organization()
                .withName("Signup Org ${UUID.randomUUID().toString().take(8)}")
                .withPublic(isPublic)
                .withVerificationStatus(verificationStatus)
        if (verificationExpiresAt != null) {
            orgBuilder.withVerificationExpiresAt(verificationExpiresAt)
        }
        def org = orgBuilder.persist()

        def projectBuilder = dataBuilder.project()
                .forOrg(org)
                .withTitle("Signup Project ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Project for public and volunteer shift signup tests.")
                .withStatus(projectStatus)
        if (maxGroupSize != null) {
            projectBuilder.withMaxGroupSize(maxGroupSize)
        }
        if (deleted) {
            projectBuilder.deleted()
        }
        def project = projectBuilder.persist()

        Shift shift = dataBuilder.shift()
                .forProject(project)
                .asVirtual()
                .withTimes(shiftStart, shiftEnd)
                .withCapacity(shiftCapacity)
                .persist()

        List<UUID> slots = []
        slotCapacities.eachWithIndex { Integer cap, int index ->
            OffsetDateTime slotStart = shiftStart.plusHours(index)
            OffsetDateTime slotEnd = slotStart.plusHours(1)
            UUID slotId = dataBuilder.addShiftSlot(shift.id(), slotStart, slotEnd, "Slot ${index + 1}", cap, null)
            slots.add(slotId)
        }

        return [org: org, project: project, shift: shift, slots: slots]
    }

    private Map createHiddenShiftFixture(String hiddenType, List<Integer> slotCapacities = [5]) {
        switch (hiddenType) {
            case "deletedProject":
                return createSignupFixture(deleted: true, slotCapacities: slotCapacities)
            case "pendingProject":
                return createSignupFixture(projectStatus: ProjectStatus.PENDING, slotCapacities: slotCapacities)
            case "draftProject":
                return createSignupFixture(projectStatus: ProjectStatus.DRAFT, slotCapacities: slotCapacities)
            case "privateOrg":
                return createSignupFixture(isPublic: false, slotCapacities: slotCapacities)
            case "unverifiedOrg":
                return createSignupFixture(verificationStatus: VerificationStatus.UNVERIFIED, slotCapacities: slotCapacities)
            case "expiredOrg":
                OffsetDateTime expiredAt = OffsetDateTime.now(ZoneOffset.UTC).minusHours(1)
                return createSignupFixture(verificationExpiresAt: expiredAt, slotCapacities: slotCapacities)
            default:
                throw new IllegalArgumentException("Unknown hiddenType: ${hiddenType}")
        }
    }

    private HttpResponse<ShiftSignupView> postSignup(UUID shiftId, Object body, Map opts = [:]) {
        MutableHttpRequest<Object> request = HttpRequest.POST("/shifts/${shiftId}/signups", body)
        if (opts.idempotencyKey != null) {
            request.header("Idempotency-Key", opts.idempotencyKey.toString())
        }
        if (opts.user instanceof User) {
            asStandardUser(request, (opts.user as User).id().toString())
        } else if (opts.user instanceof TestPersonas.Persona) {
            asPersona(request, opts.user as TestPersonas.Persona)
        }
        HttpResponse<ShiftSignupView> response = client.exchange(request, ShiftSignupView)
        if (response.body()?.id() != null) {
            dataBuilder.trackShiftSignup(response.body().id())
        }
        return response
    }

    def "guest can sign up for a shift with normalized fields and default group size"() {
        given: "an active public shift"
        def ctx = createSignupFixture()
        Shift shift = ctx.shift as Shift

        when: "a guest posts a signup with extra spaces and uppercase email"
        def response = postSignup(shift.id(), [
                guestName : "  Alex Rivera  ",
                guestEmail: "  Alex.Rivera@Example.COM  "
        ])
        ShiftSignupView body = response.body()
        ShiftSignup saved = shiftSignupRepository.findById(body.id()).orElse(null)

        then: "201 Created is returned with normalized guest fields and default group size 1"
        verifyAll(body) {
            response.status == HttpStatus.CREATED
            id() != null
            shiftId() == shift.id()
            slotId() == null
            userId() == null
            guestName() == "Alex Rivera"
            guestEmail() == "alex.rivera@example.com"
            groupSize() == 1
            status() == SignupStatus.REGISTERED
            createdAt() != null
            managementToken() != null
            !managementToken().isBlank()
        }

        and: "the signup is stored in the database"
        verifyAll(saved) {
            it != null
            id() == body.id()
            guestName() == "Alex Rivera"
            guestEmail() == "alex.rivera@example.com"
            groupSize() == 1
            status() == SignupStatus.REGISTERED
            managementTokenHash() == managementTokenService.hashToken(body.managementToken())
            managementTokenHash() != body.managementToken()
        }
    }

    def "guest can sign up for a specific slot with an explicit group size"() {
        given: "an active public shift with a slot"
        def ctx = createSignupFixture(shiftCapacity: 10, slotCapacities: [6])
        Shift shift = ctx.shift as Shift
        UUID slotId = (ctx.slots as List<UUID>).first()

        when: "a guest books the slot for a group of 3"
        def response = postSignup(shift.id(), new CreateShiftSignupRequest(
                slotId,
                "Jordan Lee",
                "jordan@example.com",
                3
        ))
        ShiftSignupView body = response.body()

        then: "201 Created is returned with the slot ID and group size preserved"
        verifyAll(body) {
            response.status == HttpStatus.CREATED
            id() != null
            shiftId() == shift.id()
            it.slotId() == slotId
            userId() == null
            guestName() == "Jordan Lee"
            guestEmail() == "jordan@example.com"
            groupSize() == 3
            status() == SignupStatus.REGISTERED
        }
    }

    def "signed-in user can sign up without guest fields"() {
        given: "an active shift with a slot and a standard user"
        def ctx = createSignupFixture(slotCapacities: [5])
        Shift shift = ctx.shift as Shift
        UUID slotId = (ctx.slots as List<UUID>).first()
        User volunteer = dataBuilder.user().asStandardUser().persist()

        when: "the signed-in user signs up for the slot"
        def response = postSignup(shift.id(), [slotId: slotId, groupSize: 2], [user: volunteer])
        ShiftSignupView body = response.body()

        then: "201 Created is returned with userId populated and guest fields null"
        verifyAll(body) {
            response.status == HttpStatus.CREATED
            id() != null
            shiftId() == shift.id()
            it.slotId() == slotId
            userId() == volunteer.id()
            guestName() == null
            guestEmail() == null
            groupSize() == 2
            status() == SignupStatus.REGISTERED
            managementToken() == null
        }
    }

    @Unroll
    def "rejects signed-in user who sends guest fields (#label)"() {
        given: "an active public shift and a standard user"
        def ctx = createSignupFixture()
        Shift shift = ctx.shift as Shift
        User volunteer = dataBuilder.user().asStandardUser().persist()

        when: "the signed-in user sends guest fields"
        postSignup(shift.id(), [guestName: guestName, guestEmail: guestEmail, groupSize: 1], [user: volunteer])

        then: "400 Bad Request is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.BAD_REQUEST

        where:
        label             | guestName   | guestEmail
        "guestName only"  | "Pat Kim"   | null
        "guestEmail only" | null        | "pat@example.com"
        "both guest info" | "Pat Kim"   | "pat@example.com"
    }

    @Unroll
    def "replaying #callerType signup with the same Idempotency-Key returns 200 OK without double-counting"() {
        given: "an active shift and a signup payload"
        def ctx = createSignupFixture(shiftCapacity: 10)
        Shift shift = ctx.shift as Shift
        User volunteer = asUser ? dataBuilder.user().asStandardUser().persist() : null
        String idemKey = "idem-replay-${UUID.randomUUID()}"
        Map firstBody = asUser ? [:] : [guestName: "Sam Coe", guestEmail: "sam@example.com", groupSize: 2]
        Map replayBody = asUser ? [groupSize: 1] : firstBody
        int expectedGroupSize = asUser ? 1 : 2

        when: "the same signup request is sent twice with the same key"
        def first = postSignup(shift.id(), firstBody, [user: volunteer, idempotencyKey: idemKey])
        def second = postSignup(shift.id(), replayBody, [user: volunteer, idempotencyKey: idemKey])

        then: "the first call returns 201, the replay returns 200 with the same ID, and spots are counted once"
        verifyAll {
            first.status == HttpStatus.CREATED
            asUser ? first.body().managementToken() == null : (first.body().managementToken() != null && !first.body().managementToken().isBlank())
            second.status == HttpStatus.OK
            second.body().id() == first.body().id()
            second.body().groupSize() == expectedGroupSize
            second.body().managementToken() == null
            shiftSignupRepository.sumActiveGroupSizeByShiftId(shift.id()) == expectedGroupSize
        }

        where:
        callerType           | asUser
        "guest"              | false
        "authenticated user" | true
    }

    def "replaying an Idempotency-Key returns 200 OK even after the shift reaches 0 remaining spots"() {
        given: "a shift with capacity 2 where one booking used an Idempotency-Key and another took the last spot"
        def ctx = createSignupFixture(shiftCapacity: 2)
        Shift shift = ctx.shift as Shift
        String idemKey = "idem-full-${UUID.randomUUID()}"
        Map firstBody = [guestName: "Sam Coe", guestEmail: "sam@example.com", groupSize: 1]

        def first = postSignup(shift.id(), firstBody, [idempotencyKey: idemKey])
        assert first.status == HttpStatus.CREATED
        def secondGuest = postSignup(shift.id(), [guestName: "Pat Lee", guestEmail: "pat@example.com", groupSize: 1])
        assert secondGuest.status == HttpStatus.CREATED

        when: "the first guest replays the request when 0 spots remain"
        def replay = postSignup(shift.id(), firstBody, [idempotencyKey: idemKey])

        then: "200 OK is returned with the original signup and total spots remain 2"
        verifyAll {
            replay.status == HttpStatus.OK
            replay.body().id() == first.body().id()
            replay.body().managementToken() == null
            shiftSignupRepository.sumActiveGroupSizeByShiftId(shift.id()) == 2
        }
    }

    @Unroll
    def "reusing an Idempotency-Key with #scenario returns 409 Conflict"() {
        given: "a shift with two slots and an existing signup using an Idempotency-Key"
        def ctx = createSignupFixture(shiftCapacity: 10, slotCapacities: [5, 5])
        Shift shift = ctx.shift as Shift
        List<UUID> slots = ctx.slots as List<UUID>
        User volunteer = dataBuilder.user().asStandardUser().persist()
        String idemKey = "idem-conflict-${UUID.randomUUID()}"

        def initial = postSignup(shift.id(), [
                slotId    : slots[0],
                guestName : "Taylor Quinn",
                guestEmail: "taylor@example.com",
                groupSize : 2
        ], [idempotencyKey: idemKey])
        assert initial.status == HttpStatus.CREATED

        when: "the same key is sent with a different payload or caller"
        UUID replaySlot = useSecondSlot ? slots[1] : slots[0]
        Map replayBody = replayAsUser
                ? [slotId: replaySlot, groupSize: replayGroupSize]
                : [slotId: replaySlot, guestName: replayGuestName, guestEmail: replayGuestEmail, groupSize: replayGroupSize]
        postSignup(shift.id(), replayBody, [user: replayAsUser ? volunteer : null, idempotencyKey: idemKey])

        then: "409 Conflict is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.CONFLICT

        where:
        scenario                 | useSecondSlot | replayGroupSize | replayGuestName | replayGuestEmail     | replayAsUser
        "different groupSize"    | false         | 3               | "Taylor Quinn"  | "taylor@example.com" | false
        "different slotId"       | true          | 2               | "Taylor Quinn"  | "taylor@example.com" | false
        "different guestName"    | false         | 2               | "Other Name"    | "taylor@example.com" | false
        "different guestEmail"   | false         | 2               | "Taylor Quinn"  | "other@example.com"  | false
        "authenticated vs guest" | false         | 2               | null            | null                 | true
    }

    def "rejects an Idempotency-Key longer than 128 characters"() {
        given: "an active public shift"
        def ctx = createSignupFixture()
        Shift shift = ctx.shift as Shift
        String longKey = "k" * 129

        when: "a guest posts with a 129-character Idempotency-Key"
        postSignup(shift.id(), [guestName: "Morgan Fox", guestEmail: "morgan@example.com"], [idempotencyKey: longKey])

        then: "400 Bad Request is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.BAD_REQUEST
    }

    @Unroll
    def "blocks duplicate active signup for #scenario"() {
        given: "an active shift with a slot and an existing active signup"
        def ctx = createSignupFixture(slotCapacities: [5])
        Shift shift = ctx.shift as Shift
        UUID slotId = useSlot ? (ctx.slots as List<UUID>).first() : null
        User volunteer = asUser ? dataBuilder.user().asStandardUser().persist() : null

        Map firstBody = asUser
                ? [slotId: slotId, groupSize: 1]
                : [slotId: slotId, guestName: "Casey Bell", guestEmail: "Casey.Bell@Example.COM", groupSize: 1]
        def first = postSignup(shift.id(), firstBody, [user: volunteer])
        assert first.status == HttpStatus.CREATED

        when: "the same person tries to sign up again for the same target"
        Map dupBody = asUser
                ? [slotId: slotId, groupSize: 1]
                : [slotId: slotId, guestName: "Casey Bell", guestEmail: "casey.bell@example.com", groupSize: 1]
        postSignup(shift.id(), dupBody, [user: volunteer])

        then: "409 Conflict is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.CONFLICT

        where:
        scenario                     | asUser | useSlot
        "guest on shift"             | false  | false
        "guest on slot"              | false  | true
        "authenticated user on shift"| true   | false
        "authenticated user on slot" | true   | true
    }

    @Unroll
    def "#callerType can sign up for a second slot on the same shift"() {
        given: "an active shift with two slots and an initial signup on slot 1"
        def ctx = createSignupFixture(shiftCapacity: 10, slotCapacities: [5, 5])
        Shift shift = ctx.shift as Shift
        List<UUID> slots = ctx.slots as List<UUID>
        User volunteer = asUser ? dataBuilder.user().asStandardUser().persist() : null
        Map slot1Body = asUser ? [slotId: slots[0]] : [slotId: slots[0], guestName: "Riley Hart", guestEmail: "riley@example.com"]
        Map slot2Body = asUser ? [slotId: slots[1]] : [slotId: slots[1], guestName: "Riley Hart", guestEmail: "riley@example.com"]
        assert postSignup(shift.id(), slot1Body, [user: volunteer]).status == HttpStatus.CREATED

        when: "the same caller signs up for slot 2 on the same shift"
        def slot2Response = postSignup(shift.id(), slot2Body, [user: volunteer])

        then: "201 Created is returned for slot 2"
        verifyAll(slot2Response.body()) {
            slot2Response.status == HttpStatus.CREATED
            slotId() == slots[1]
        }

        where:
        callerType           | asUser
        "guest"              | false
        "authenticated user" | true
    }

    @Unroll
    def "#callerType can re-book a slot after cancelling an earlier signup"() {
        given: "an active shift with a slot and a cancelled signup"
        def ctx = createSignupFixture(shiftCapacity: 10, slotCapacities: [5])
        Shift shift = ctx.shift as Shift
        UUID slotId = (ctx.slots as List<UUID>).first()
        User volunteer = asUser ? dataBuilder.user().asStandardUser().persist() : null
        Map body = asUser ? [slotId: slotId] : [slotId: slotId, guestName: "Riley Hart", guestEmail: "riley@example.com"]

        def first = postSignup(shift.id(), body, [user: volunteer])
        assert first.status == HttpStatus.CREATED
        ShiftSignup existing = shiftSignupRepository.findById(first.body().id()).orElseThrow()
        shiftSignupRepository.save(existing.withStatus(SignupStatus.CANCELLED, OffsetDateTime.now(ZoneOffset.UTC)))

        when: "the same caller books the slot again"
        def rebooked = postSignup(shift.id(), body, [user: volunteer])

        then: "201 Created is returned with a new signup ID"
        verifyAll(rebooked.body()) {
            rebooked.status == HttpStatus.CREATED
            id() != first.body().id()
            it.slotId() == slotId
        }

        where:
        callerType           | asUser
        "guest"              | false
        "authenticated user" | true
    }

    def "allows signup at the project maxGroupSize"() {
        given: "an active shift whose project limits groups to 3"
        def ctx = createSignupFixture(maxGroupSize: 3, shiftCapacity: 10)
        Shift shift = ctx.shift as Shift

        when: "a guest books at the maximum group size of 3"
        def allowed = postSignup(shift.id(), [guestName: "Dana Cho", guestEmail: "dana@example.com", groupSize: 3])

        then: "201 Created is returned"
        verifyAll(allowed.body()) {
            allowed.status == HttpStatus.CREATED
            groupSize() == 3
        }
    }

    def "rejects signup above the project maxGroupSize"() {
        given: "an active shift whose project limits groups to 3"
        def ctx = createSignupFixture(maxGroupSize: 3, shiftCapacity: 10)
        Shift shift = ctx.shift as Shift

        when: "a guest exceeds the project maximum with groupSize 4"
        postSignup(shift.id(), [guestName: "Evan Cho", guestEmail: "evan@example.com", groupSize: 4])

        then: "400 Bad Request is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.BAD_REQUEST
    }

    def "rejects group signup when shift lacks enough remaining spots"() {
        given: "a shift with capacity 3 and 2 spots already taken"
        def ctx = createSignupFixture(shiftCapacity: 3)
        Shift shift = ctx.shift as Shift
        assert postSignup(shift.id(), [guestName: "Guest One", guestEmail: "one@example.com", groupSize: 2]).status == HttpStatus.CREATED

        when: "a second guest requests 2 spots when only 1 remains"
        postSignup(shift.id(), [guestName: "Guest Two", guestEmail: "two@example.com", groupSize: 2])

        then: "409 Conflict is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.CONFLICT
    }

    def "allows group signup that fills the last remaining shift spots"() {
        given: "a shift with capacity 3 and 2 spots already taken"
        def ctx = createSignupFixture(shiftCapacity: 3)
        Shift shift = ctx.shift as Shift
        assert postSignup(shift.id(), [guestName: "Guest One", guestEmail: "one@example.com", groupSize: 2]).status == HttpStatus.CREATED

        when: "a guest requests the last 1 spot"
        def finalSpot = postSignup(shift.id(), [guestName: "Guest Three", guestEmail: "three@example.com", groupSize: 1])

        then: "201 Created is returned and the shift is full"
        verifyAll {
            finalSpot.status == HttpStatus.CREATED
            shiftSignupRepository.sumActiveGroupSizeByShiftId(shift.id()) == 3
        }
    }

    def "enforces remaining slot capacity even when the parent shift still has open spots"() {
        given: "a shift with capacity 10 and a slot with capacity 2"
        def ctx = createSignupFixture(shiftCapacity: 10, slotCapacities: [2])
        Shift shift = ctx.shift as Shift
        UUID slotId = (ctx.slots as List<UUID>).first()
        def first = postSignup(shift.id(), [slotId: slotId, guestName: "Slot First", guestEmail: "slot1@example.com", groupSize: 2])
        assert first.status == HttpStatus.CREATED

        when: "another guest tries to book 1 spot in the full slot"
        postSignup(shift.id(), [slotId: slotId, guestName: "Slot Second", guestEmail: "slot2@example.com", groupSize: 1])

        then: "409 Conflict is returned even though the shift has 8 spots left"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.CONFLICT
    }

    @Unroll
    def "hidden #hiddenType returns 404 Shift not found for #callerType with #slotMode slotId"() {
        given: "a hidden shift that has an existing slot"
        Map ctx = createHiddenShiftFixture(hiddenType)
        Shift shift = ctx.shift as Shift
        UUID existingSlotId = (ctx.slots as List<UUID>).first()
        UUID requestedSlotId = useValidSlot ? existingSlotId : UUID.randomUUID()
        boolean isOutsider = callerType == "outsider"
        Map payload = isOutsider
                ? [slotId: requestedSlotId, groupSize: 1]
                : [slotId: requestedSlotId, guestName: "Valid Guest", guestEmail: "valid@example.com", groupSize: 1]

        when: "the caller posts a signup targeting the hidden shift with a slotId"
        postSignup(shift.id(), payload, [user: isOutsider ? TestPersonas.VICTOR_VOLUNTEER : null])

        then: "404 Not Found with 'Shift not found' is returned without leaking slot existence"
        def ex = thrown(HttpClientResponseException)
        verifyAll {
            ex.status == HttpStatus.NOT_FOUND
            ex.response.getBody(String).orElse("").contains("Shift not found")
        }

        where:
        [callerType, hiddenType, useValidSlot] << [
                ["anonymous", "outsider"],
                ["pendingProject", "draftProject", "privateOrg", "unverifiedOrg", "expiredOrg", "deletedProject"],
                [true, false]
        ].combinations()
        slotMode = useValidSlot ? "valid" : "invalid"
    }

    @Unroll
    def "returns 401 Unauthorized when authenticated user is #scenario"() {
        given: "an active public shift"
        def ctx = createSignupFixture()
        Shift shift = ctx.shift as Shift
        UUID actorId = softDeleted
                ? dataBuilder.user().asStandardUser().withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC)).persist().id()
                : UUID.randomUUID()

        when: "createSignup is called for a soft-deleted or missing user"
        shiftController.createSignup(
                shift.id(),
                new CreateShiftSignupRequest(null, null, null, 1),
                createPrincipal(actorId),
                null
        )

        then: "401 Unauthorized is thrown"
        def ex = thrown(HttpStatusException)
        verifyAll(ex) {
            status == HttpStatus.UNAUTHORIZED
            message == "Actor user not found"
        }

        where:
        scenario          | softDeleted
        "soft-deleted"    | true
        "missing from DB" | false
    }

    @Unroll
    def "rejects invalid request payload (#scenario) with 400 Bad Request"() {
        given: "an active public shift"
        def ctx = createSignupFixture()
        Shift shift = ctx.shift as Shift

        when: "an invalid signup payload is submitted"
        postSignup(shift.id(), [guestName: guestName, guestEmail: guestEmail, groupSize: groupSize])

        then: "400 Bad Request is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.BAD_REQUEST

        where:
        scenario              | guestName    | guestEmail                                                 | groupSize
        "invalid guestEmail"  | "Valid Name" | "not-an-email"                                             | 1
        "groupSize 0"         | "Valid Name" | "valid@example.com"                                        | 0
        "negative groupSize"  | "Valid Name" | "valid@example.com"                                        | -1
        "guestName over 150"  | "a" * 151    | "valid@example.com"                                        | 1
        "guestEmail over 255" | "Valid Name" | ("a" * 60) + "@" + (("b" * 60 + ".") * 3) + "examplex.org" | 1
    }

    def "rejects signup on a slot whose endTime has passed even if the shift is still open"() {
        given: "an active shift ending in the future with a slot that has already ended"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
        def ctx = createSignupFixture(shiftStart: now.minusHours(3), shiftEnd: now.plusHours(3))
        Shift shift = ctx.shift as Shift
        UUID endedSlotId = dataBuilder.addShiftSlot(shift.id(), now.minusHours(2), now.minusHours(1), "Ended Slot", 5, null)

        when: "a guest tries to sign up for the ended slot"
        postSignup(shift.id(), [slotId: endedSlotId, guestName: "Late Guest", guestEmail: "late@example.com"])

        then: "400 Bad Request is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.BAD_REQUEST
    }

    @Unroll
    def "eligibility and input validation: #scenario returns #expectedStatus"() {
        given: "a shift matching the scenario setup"
        UUID targetShiftId
        Map payload = [guestName: "Valid Guest", guestEmail: "valid@example.com", groupSize: 1]
        TestPersonas.Persona caller = useAdmin ? TestPersonas.SARAH_ADMIN : null

        switch (setupType) {
            case "missingShift":
                targetShiftId = UUID.randomUUID()
                break
            case "deletedProject":
            case "pendingProject":
            case "draftProject":
            case "privateOrg":
            case "unverifiedOrg":
            case "expiredOrg":
                targetShiftId = (createHiddenShiftFixture(setupType, []).shift as Shift).id()
                break
            case "pastShift":
                OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).minusHours(5)
                OffsetDateTime end = OffsetDateTime.now(ZoneOffset.UTC).minusHours(1)
                targetShiftId = (createSignupFixture(shiftStart: start, shiftEnd: end).shift as Shift).id()
                break
            case "missingGuestName":
                targetShiftId = (createSignupFixture().shift as Shift).id()
                payload = [guestName: null, guestEmail: "valid@example.com", groupSize: 1]
                break
            case "missingGuestEmail":
                targetShiftId = (createSignupFixture().shift as Shift).id()
                payload = [guestName: "Valid Guest", guestEmail: null, groupSize: 1]
                break
            case "foreignSlot":
                targetShiftId = (createSignupFixture().shift as Shift).id()
                UUID otherSlotId = (createSignupFixture(slotCapacities: [5]).slots as List<UUID>).first()
                payload = [slotId: otherSlotId, guestName: "Valid Guest", guestEmail: "valid@example.com", groupSize: 1]
                break
            default:
                throw new IllegalArgumentException("Unknown setupType: ${setupType}")
        }

        when: "the signup request is submitted"
        postSignup(targetShiftId, payload, [user: caller])

        then: "the expected HTTP error status is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == expectedStatus

        where:
        scenario                               | setupType           | useAdmin | expectedStatus
        "non-existent shift"                   | "missingShift"      | false    | HttpStatus.NOT_FOUND
        "soft-deleted project"                 | "deletedProject"    | false    | HttpStatus.NOT_FOUND
        "PENDING project for authorized caller"| "pendingProject"    | true     | HttpStatus.BAD_REQUEST
        "DRAFT project for authorized caller"  | "draftProject"      | true     | HttpStatus.BAD_REQUEST
        "PENDING project for anonymous caller" | "pendingProject"    | false    | HttpStatus.NOT_FOUND
        "non-public org for anonymous"         | "privateOrg"        | false    | HttpStatus.NOT_FOUND
        "unverified org for anonymous"         | "unverifiedOrg"     | false    | HttpStatus.NOT_FOUND
        "expired org for anonymous"            | "expiredOrg"        | false    | HttpStatus.NOT_FOUND
        "past shift endTime"                   | "pastShift"         | false    | HttpStatus.BAD_REQUEST
        "missing guestName for anonymous"      | "missingGuestName"  | false    | HttpStatus.BAD_REQUEST
        "missing guestEmail for anonymous"     | "missingGuestEmail" | false    | HttpStatus.BAD_REQUEST
        "slotId belonging to another shift"    | "foreignSlot"       | false    | HttpStatus.NOT_FOUND
    }

    def "concurrent guest bookings enforce shift capacity without overselling"() {
        given: "an active shift with capacity 2"
        def ctx = createSignupFixture(shiftCapacity: 2)
        Shift shift = ctx.shift as Shift
        int workerCount = 6
        ExecutorService executor = Executors.newFixedThreadPool(workerCount)
        CountDownLatch ready = new CountDownLatch(workerCount)
        CountDownLatch start = new CountDownLatch(1)
        CountDownLatch done = new CountDownLatch(workerCount)
        ConcurrentLinkedQueue<HttpStatus> statuses = new ConcurrentLinkedQueue<>()
        ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>()

        when: "6 concurrent guest requests race for the 2 spots"
        try {
            (1..workerCount).each { int idx ->
                executor.submit({
                    ready.countDown()
                    start.await()
                    attemptConcurrentGuestSignup(shift.id(), idx, statuses, errors, done)
                } as Runnable)
            }
            assert ready.await(10, TimeUnit.SECONDS)
            start.countDown()
            assert done.await(30, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }

        then: "exactly 2 succeed, 4 conflict, and active booked capacity equals 2"
        verifyAll {
            errors.isEmpty()
            statuses.size() == workerCount
            statuses.count { it == HttpStatus.CREATED } == 2
            statuses.count { it == HttpStatus.CONFLICT } == 4
            shiftSignupRepository.sumActiveGroupSizeByShiftId(shift.id()) == 2
        }
    }

    private void attemptConcurrentGuestSignup(
            UUID shiftId,
            int idx,
            Queue<HttpStatus> statuses,
            Queue<Throwable> errors,
            CountDownLatch done
    ) {
        try {
            def response = postSignup(shiftId, new CreateShiftSignupRequest(
                    null,
                    "Concurrent Guest ${idx}".toString(),
                    "concurrent-${idx}@example.com".toString(),
                    1
            ))
            statuses.add(response.status)
        } catch (HttpClientResponseException ex) {
            statuses.add(ex.status)
        } catch (Throwable t) {
            errors.add(t)
        } finally {
            done.countDown()
        }
    }

    private Map createManagedShiftRosterFixture() {
        def project = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .inRegion(TestPersonas.DENVER_COUNTY_REGION_ID)
                .withTitle("Roster Project ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Project for organizer shift roster and removal tests.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(ChronoUnit.SECONDS)
        Shift shift = dataBuilder.shift()
                .forProject(project)
                .asVirtual()
                .withTimes(start, start.plusHours(4))
                .withCapacity(10)
                .persist()
        UUID slotId = dataBuilder.addShiftSlot(shift.id(), start, start.plusHours(2), "Morning Intake", 5, null)
        return [project: project, shift: shift, slotId: slotId]
    }

    private void softDeleteUser(UUID userId) {
        userRepository.softDeleteById(userId, OffsetDateTime.now(ZoneOffset.UTC))
    }

    private void bindUserIdentity(UUID userId, String issuer, String subject) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement ps = conn.prepareStatement("UPDATE users SET issuer = ?, subject = ? WHERE id = ?")) {
            ps.setString(1, issuer)
            ps.setString(2, subject)
            ps.setObject(3, userId)
            ps.executeUpdate()
        }
    }

    private void authenticateShiftRosterCaller(MutableHttpRequest<?> request, String caller, User sponsor) {
        switch (caller) {
            case "anonymous":
                return
            case "outsider":
                asPersona(request, TestPersonas.VICTOR_VOLUNTEER)
                return
            case "orgMember":
                asPersona(request, TestPersonas.LUKE_LOCAL_MEMBER)
                return
            case "crossOrgManager":
                asPersona(request, TestPersonas.URSULA_UTAH_ADMIN)
                return
            case "outOfJurisdictionRegionalAdmin":
                asPersona(request, TestPersonas.ETHAN_SIBLING_DIRECTOR)
                return
            case "orgManager":
                asPersona(request, TestPersonas.LAURA_LOCAL_MANAGER)
                return
            case "sponsor":
                asStandardUser(request, sponsor.id().toString())
                return
            case "inJurisdictionRegionalAdmin":
                asPersona(request, TestPersonas.DANIEL_COUNTY_DIRECTOR)
                return
            case "globalAdmin":
                asPersona(request, TestPersonas.SARAH_ADMIN)
                return
            default:
                throw new IllegalArgumentException("Unknown caller: ${caller}")
        }
    }

    private static HttpStatus expectedRosterStatus(String caller, String targetScenario) {
        if (caller == "anonymous") {
            return HttpStatus.UNAUTHORIZED
        }
        if (caller in ["outsider", "orgMember", "crossOrgManager", "outOfJurisdictionRegionalAdmin"]) {
            return HttpStatus.FORBIDDEN
        }
        if (targetScenario == "missingShift") {
            return caller == "globalAdmin" ? HttpStatus.NOT_FOUND : HttpStatus.FORBIDDEN
        }
        if (targetScenario in ["deletedProjShift", "missingSignup", "otherShiftSignup"]) {
            return HttpStatus.NOT_FOUND
        }
        return HttpStatus.OK
    }

    private UUID createSoftDeletedProjectShift(User sponsor = null) {
        def deletedProj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .inRegion(TestPersonas.DENVER_COUNTY_REGION_ID)
                .withTitle("Deleted Roster Proj ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Soft-deleted project for roster oracle protection.")
                .withStatus(ProjectStatus.ACTIVE)
                .deleted()
                .persist()
        if (sponsor != null) {
            assignProjectSponsor(sponsor.id(), deletedProj.id())
        }
        return dataBuilder.shift().forProject(deletedProj).asVirtual().persist().id()
    }

    def "organizer can view full and status-filtered shift roster with safe fields only"() {
        given: "an active shift with guest, signed-in, attended, and cancelled signups"
        Map ctx = createManagedShiftRosterFixture()
        Shift shift = ctx.shift as Shift
        UUID slotId = ctx.slotId as UUID
        User volunteer = dataBuilder.user().asStandardUser().persist()
        User attendedUser = dataBuilder.user().asStandardUser().persist()

        def guestResp = postSignup(shift.id(), [
                slotId    : slotId,
                guestName : "Taylor Guest",
                guestEmail: "taylor.guest@example.com",
                groupSize : 2
        ], [idempotencyKey: "roster-idem-key-1"])
        def userResp = postSignup(shift.id(), [groupSize: 1], [user: volunteer])
        bindUserIdentity(volunteer.id(), "https://auth.example.com/issuer-secret", "oidc-subject-secret")
        def attendedResp = postSignup(shift.id(), [groupSize: 1], [user: attendedUser])

        ShiftSignup attendedSignup = shiftSignupRepository.findById(attendedResp.body().id()).orElseThrow()
        shiftSignupRepository.save(attendedSignup.withStatus(SignupStatus.ATTENDED, null))

        def cancelledResp = postSignup(shift.id(), [guestName: "Cancelled Guest", guestEmail: "cancelled@example.com"])
        OffsetDateTime cancelAt = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
        shiftSignupRepository.markCancelled(cancelledResp.body().id(), cancelAt)

        when: "Laura (org manager) fetches GET /shifts/{id}/signups without and with status filters"
        def allRawResp = client.exchange(
                asOrgManager(HttpRequest.GET("/shifts/${shift.id()}/signups"), TestPersonas.LAURA_LOCAL_MANAGER),
                String
        )
        def allEntries = client.exchange(
                asOrgManager(HttpRequest.GET("/shifts/${shift.id()}/signups"), TestPersonas.LAURA_LOCAL_MANAGER),
                Argument.listOf(ShiftRosterEntryView)
        ).body()
        def registeredEntries = client.exchange(
                asOrgManager(HttpRequest.GET("/shifts/${shift.id()}/signups?status=REGISTERED"), TestPersonas.LAURA_LOCAL_MANAGER),
                Argument.listOf(ShiftRosterEntryView)
        ).body()
        def attendedEntries = client.exchange(
                asOrgManager(HttpRequest.GET("/shifts/${shift.id()}/signups?status=ATTENDED"), TestPersonas.LAURA_LOCAL_MANAGER),
                Argument.listOf(ShiftRosterEntryView)
        ).body()
        def cancelledEntries = client.exchange(
                asOrgManager(HttpRequest.GET("/shifts/${shift.id()}/signups?status=CANCELLED"), TestPersonas.LAURA_LOCAL_MANAGER),
                Argument.listOf(ShiftRosterEntryView)
        ).body()

        then: "all entries are returned in creation order with safe fields and no secret token fields"
        String rawJson = allRawResp.body()
        verifyAll {
            !rawJson.contains("managementToken")
            !rawJson.contains("managementTokenHash")
            !rawJson.contains("idempotencyKey")
            !rawJson.contains("roster-idem-key-1")
            !rawJson.contains("issuer")
            !rawJson.contains("subject")
            allEntries*.id() == [guestResp.body().id(), userResp.body().id(), attendedResp.body().id(), cancelledResp.body().id()]
            registeredEntries*.id() == [guestResp.body().id(), userResp.body().id()]
            attendedEntries*.id() == [attendedResp.body().id()]
            cancelledEntries*.id() == [cancelledResp.body().id()]
        }
        verifyAll(allEntries[0]) {
            shiftId() == shift.id()
            it.slotId() == slotId
            slotTitle() == "Morning Intake"
            userId() == null
            displayName() == "Taylor Guest"
            email() == "taylor.guest@example.com"
            isGuest()
            groupSize() == 2
            status() == SignupStatus.REGISTERED
            createdAt() != null
            cancelledAt() == null
        }
        verifyAll(allEntries[1]) {
            shiftId() == shift.id()
            it.slotId() == null
            slotTitle() == null
            userId() == volunteer.id()
            displayName() == volunteer.email()
            email() == volunteer.email()
            !isGuest()
            groupSize() == 1
            status() == SignupStatus.REGISTERED
            createdAt() != null
            cancelledAt() == null
        }
        verifyAll(cancelledEntries[0]) {
            status() == SignupStatus.CANCELLED
            cancelledAt() != null
        }
    }

    private Map createSoftDeletedVolunteerSignup(Shift shift) {
        String volunteerEmail = "deleted.vol.${UUID.randomUUID().toString().take(8)}@example.com"
        User volunteer = dataBuilder.user().withEmail(volunteerEmail).asStandardUser().persist()
        UUID signupId = postSignup(shift.id(), [groupSize: 1], [user: volunteer]).body().id()
        softDeleteUser(volunteer.id())
        return [signupId: signupId, volunteerEmail: volunteerEmail]
    }

    def "organizer GET roster masks PII for soft-deleted users"() {
        given: "an active shift with a signed-in volunteer who is later soft-deleted"
        Map ctx = createManagedShiftRosterFixture()
        Shift shift = ctx.shift as Shift
        Map deletedSignup = createSoftDeletedVolunteerSignup(shift)
        UUID signupId = deletedSignup.signupId as UUID
        String volunteerEmail = deletedSignup.volunteerEmail as String

        when: "Laura fetches the shift roster"
        String rawJson = client.exchange(
                asOrgManager(HttpRequest.GET("/shifts/${shift.id()}/signups"), TestPersonas.LAURA_LOCAL_MANAGER),
                String
        ).body()
        List<ShiftRosterEntryView> roster = client.exchange(
                asOrgManager(HttpRequest.GET("/shifts/${shift.id()}/signups"), TestPersonas.LAURA_LOCAL_MANAGER),
                Argument.listOf(ShiftRosterEntryView)
        ).body()

        then: "the deleted volunteer's PII is masked"
        verifyAll {
            !rawJson.contains(volunteerEmail)
            roster.size() == 1
        }
        verifyAll(roster[0]) {
            id() == signupId
            userId() == null
            email() == null
            displayName() == "Deleted user"
            !isGuest()
            status() == SignupStatus.REGISTERED
        }
    }

    def "organizer DELETE removal masks PII for soft-deleted users"() {
        given: "an active shift with a signed-in volunteer who is later soft-deleted"
        Map ctx = createManagedShiftRosterFixture()
        Shift shift = ctx.shift as Shift
        Map deletedSignup = createSoftDeletedVolunteerSignup(shift)
        UUID signupId = deletedSignup.signupId as UUID

        when: "Laura removes the soft-deleted volunteer's signup"
        def removed = client.exchange(
                asOrgManager(HttpRequest.DELETE("/shifts/${shift.id()}/signups/${signupId}"), TestPersonas.LAURA_LOCAL_MANAGER),
                ShiftRosterEntryView
        )

        then: "the removal succeeds and also masks PII"
        verifyAll(removed.body()) {
            removed.status == HttpStatus.OK
            id() == signupId
            userId() == null
            email() == null
            displayName() == "Deleted user"
            !isGuest()
            status() == SignupStatus.CANCELLED
            cancelledAt() != null
        }
    }

    def "organizer removing a volunteer cancels signup, preserves history, and frees capacity"() {
        given: "a shift with capacity 10, a slot with capacity 5, and a registered guest signup of size 2"
        Map ctx = createManagedShiftRosterFixture()
        Shift shift = ctx.shift as Shift
        UUID slotId = ctx.slotId as UUID
        def guestResp = postSignup(shift.id(), [
                slotId    : slotId,
                guestName : "Removable Guest",
                guestEmail: "remove.me@example.com",
                groupSize : 2
        ])
        UUID signupId = guestResp.body().id()

        when: "Laura removes the signup via DELETE /shifts/{id}/signups/{signupId}"
        def removeResp = client.exchange(
                asOrgManager(HttpRequest.DELETE("/shifts/${shift.id()}/signups/${signupId}"), TestPersonas.LAURA_LOCAL_MANAGER),
                ShiftRosterEntryView
        )
        ShiftView shiftAfterRemove = client.exchange(HttpRequest.GET("/shifts/${shift.id()}"), ShiftView).body()
        def cancelledRoster = client.exchange(
                asOrgManager(HttpRequest.GET("/shifts/${shift.id()}/signups?status=CANCELLED"), TestPersonas.LAURA_LOCAL_MANAGER),
                Argument.listOf(ShiftRosterEntryView)
        ).body()

        then: "signup is marked CANCELLED with cancelledAt, history is preserved, and spots are freed"
        verifyAll(removeResp.body()) {
            removeResp.status == HttpStatus.OK
            id() == signupId
            status() == SignupStatus.CANCELLED
            cancelledAt() != null
        }
        verifyAll {
            shiftAfterRemove.remainingSpots() == 10
            shiftAfterRemove.slots()[0].remainingSpots() == 5
            cancelledRoster*.id() == [signupId]
        }
    }

    def "repeat DELETE on an already cancelled signup is idempotent"() {
        given: "a shift signup that an organizer has already cancelled"
        Map ctx = createManagedShiftRosterFixture()
        Shift shift = ctx.shift as Shift
        UUID signupId = postSignup(shift.id(), [
                guestName : "Repeat Remove Guest",
                guestEmail: "repeat.remove@example.com",
                groupSize : 1
        ]).body().id()
        ShiftRosterEntryView initialRemove = client.exchange(
                asOrgManager(HttpRequest.DELETE("/shifts/${shift.id()}/signups/${signupId}"), TestPersonas.LAURA_LOCAL_MANAGER),
                ShiftRosterEntryView
        ).body()

        when: "Laura deletes the same already-cancelled signup again"
        def repeatResp = client.exchange(
                asOrgManager(HttpRequest.DELETE("/shifts/${shift.id()}/signups/${signupId}"), TestPersonas.LAURA_LOCAL_MANAGER),
                ShiftRosterEntryView
        )

        then: "200 OK is returned idempotently with the original cancelledAt"
        verifyAll(repeatResp.body()) {
            repeatResp.status == HttpStatus.OK
            id() == signupId
            status() == SignupStatus.CANCELLED
            cancelledAt()?.toInstant() == initialRemove.cancelledAt()?.toInstant()
        }
    }

    @Unroll
    def "DELETE /shifts/{id}/signups/{signupId} returns 409 CONFLICT when signup status is #status"() {
        given: "a shift with a signup in #status status"
        Map ctx = createManagedShiftRosterFixture()
        Shift shift = ctx.shift as Shift
        User volunteer = dataBuilder.user().asStandardUser().persist()
        def signupResp = postSignup(shift.id(), [groupSize: 1], [user: volunteer])
        UUID signupId = signupResp.body().id()
        ShiftSignup saved = shiftSignupRepository.findById(signupId).orElseThrow()
        shiftSignupRepository.save(saved.withStatus(status, null))

        when: "Laura tries to remove the #status signup"
        client.exchange(
                asOrgManager(HttpRequest.DELETE("/shifts/${shift.id()}/signups/${signupId}"), TestPersonas.LAURA_LOCAL_MANAGER),
                ShiftRosterEntryView
        )

        then: "409 CONFLICT is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.CONFLICT

        where:
        status << [SignupStatus.ATTENDED, SignupStatus.NO_SHOW]
    }

    @Unroll
    def "GET /shifts/{id}/signups enforces RBAC and anti-oracle rules for #caller on #targetScenario"() {
        given: "a managed shift with a project sponsor and a signup"
        Map ctx = createManagedShiftRosterFixture()
        Shift shift = ctx.shift as Shift
        User sponsor = dataBuilder.user().asStandardUser().persist()
        assignProjectSponsor(sponsor.id(), (ctx.project as Project).id())
        User volunteer = dataBuilder.user().asStandardUser().persist()
        postSignup(shift.id(), [groupSize: 1], [user: volunteer])

        UUID targetShiftId = switch (targetScenario) {
            case "missingShift" -> UUID.randomUUID()
            case "deletedProjShift" -> createSoftDeletedProjectShift(caller == "sponsor" ? sponsor : null)
            default -> shift.id()
        }

        def request = HttpRequest.GET("/shifts/${targetShiftId}/signups")
        authenticateShiftRosterCaller(request, caller, sponsor)
        HttpStatus expectedStatus = expectedRosterStatus(caller, targetScenario)

        when: "calling GET /shifts/{id}/signups"
        HttpStatus actualStatus
        try {
            actualStatus = client.exchange(request, Argument.listOf(ShiftRosterEntryView)).status
        } catch (HttpClientResponseException ex) {
            actualStatus = ex.status
        }

        then: "response status matches expected RBAC and anti-oracle policy"
        actualStatus == expectedStatus

        where:
        [caller, targetScenario] << [
                [
                        "anonymous",
                        "outsider",
                        "orgMember",
                        "crossOrgManager",
                        "outOfJurisdictionRegionalAdmin",
                        "orgManager",
                        "sponsor",
                        "inJurisdictionRegionalAdmin",
                        "globalAdmin"
                ],
                ["existing", "missingShift", "deletedProjShift"]
        ].combinations()
    }

    @Unroll
    def "DELETE /shifts/{id}/signups/{signupId} enforces RBAC and anti-oracle rules for #caller on #targetScenario"() {
        given: "a managed shift with a project sponsor and a signup"
        Map ctx = createManagedShiftRosterFixture()
        Shift shift = ctx.shift as Shift
        User sponsor = dataBuilder.user().asStandardUser().persist()
        assignProjectSponsor(sponsor.id(), (ctx.project as Project).id())
        User volunteer = dataBuilder.user().asStandardUser().persist()
        UUID signupId = postSignup(shift.id(), [groupSize: 1], [user: volunteer]).body().id()

        UUID targetShiftId = switch (targetScenario) {
            case "missingShift" -> UUID.randomUUID()
            case "deletedProjShift" -> createSoftDeletedProjectShift(caller == "sponsor" ? sponsor : null)
            case "otherShiftSignup" -> {
                Map otherCtx = createManagedShiftRosterFixture()
                if (caller == "sponsor") {
                    assignProjectSponsor(sponsor.id(), (otherCtx.project as Project).id())
                }
                yield (otherCtx.shift as Shift).id()
            }
            default -> shift.id()
        }
        UUID targetSignupId = targetScenario == "missingSignup" ? UUID.randomUUID() : signupId

        def request = HttpRequest.DELETE("/shifts/${targetShiftId}/signups/${targetSignupId}")
        authenticateShiftRosterCaller(request, caller, sponsor)
        HttpStatus expectedStatus = expectedRosterStatus(caller, targetScenario)

        when: "calling DELETE /shifts/{id}/signups/{signupId}"
        HttpStatus actualStatus
        try {
            actualStatus = client.exchange(request, ShiftRosterEntryView).status
        } catch (HttpClientResponseException ex) {
            actualStatus = ex.status
        }

        then: "response status matches expected RBAC and anti-oracle policy"
        actualStatus == expectedStatus

        where:
        [caller, targetScenario] << [
                [
                        "anonymous",
                        "outsider",
                        "orgMember",
                        "crossOrgManager",
                        "outOfJurisdictionRegionalAdmin",
                        "orgManager",
                        "sponsor",
                        "inJurisdictionRegionalAdmin",
                        "globalAdmin"
                ],
                ["existing", "missingShift", "deletedProjShift", "missingSignup", "otherShiftSignup"]
        ].combinations()
    }
}
