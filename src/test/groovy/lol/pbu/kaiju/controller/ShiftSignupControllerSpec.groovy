package lol.pbu.kaiju.controller

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.domain.Shift
import lol.pbu.kaiju.domain.ShiftSignup
import lol.pbu.kaiju.domain.User
import lol.pbu.kaiju.dto.CreateShiftSignupRequest
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.model.ProjectStatus
import lol.pbu.kaiju.model.ShiftSignupView
import lol.pbu.kaiju.model.SignupStatus
import lol.pbu.kaiju.model.VerificationStatus
import lol.pbu.kaiju.repository.ShiftSignupRepository
import lol.pbu.kaiju.service.ManagementTokenService
import spock.lang.Unroll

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
}
