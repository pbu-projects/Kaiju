package lol.pbu.kaiju.signup

import io.micronaut.data.exceptions.DataAccessException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import jakarta.validation.ValidationException
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.project.ProjectType
import lol.pbu.kaiju.shift.ShiftRepository
import lol.pbu.kaiju.shift.ShiftSlot
import lol.pbu.kaiju.shift.ShiftSlotRepository
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

@MicronautTest(transactional = false)
class ShiftSignupRepositorySpec extends BaseControllerSpec {

    @Inject
    ShiftSignupRepository shiftSignupRepository

    @Inject
    ShiftRepository shiftRepository

    @Inject
    ShiftSlotRepository shiftSlotRepository

    private Map createShiftWithSlots() {
        def org = dataBuilder.organization()
                .withName("Signup Repo Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
                .persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Signup Repo Project ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Project for shift signup repository tests.")
                .withType(ProjectType.STANDARD)
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        def start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(ChronoUnit.SECONDS)
        def shift = dataBuilder.shift()
                .forProject(project)
                .asVirtual()
                .withTimes(start, start.plusHours(4))
                .withCapacity(20)
                .persist()
        ShiftSlot slotA = shiftSlotRepository.save(
                ShiftSlot.forCreation("Morning Slot", start, start.plusHours(2), 10, null).withShift(shift)
        )
        ShiftSlot slotB = shiftSlotRepository.save(
                ShiftSlot.forCreation("Afternoon Slot", start.plusHours(2), start.plusHours(4), 10, null).withShift(shift)
        )
        dataBuilder.trackShiftSlot(slotA.id())
        dataBuilder.trackShiftSlot(slotB.id())
        return [shift: shift, slotA: slotA, slotB: slotB]
    }

    def "saves and fetches guest and user signups for shifts and slots"() {
        given: "a shift with two slots and a registered user"
        def ctx = createShiftWithSlots()
        def shift = ctx.shift
        ShiftSlot slotA = ctx.slotA as ShiftSlot
        ShiftSlot slotB = ctx.slotB as ShiftSlot
        def volunteer = dataBuilder.user().asStandardUser().persist()

        when: "saving a shift-level guest signup, a slot-level user signup, and a slot-level guest signup"
        ShiftSignup shiftGuest = dataBuilder.track(shiftSignupRepository.save(
                ShiftSignup.forGuest(shift, null, "  Alex Rivera  ", "  Alex.Rivera@Example.COM  ", 3, "  idem-guest-1  ", "  hash-guest-1  ")
        ))
        ShiftSignup slotUser = dataBuilder.track(shiftSignupRepository.save(
                ShiftSignup.forUser(shift, slotA, volunteer, 2, "idem-user-1")
        ))
        ShiftSignup slotGuest = dataBuilder.track(shiftSignupRepository.save(
                ShiftSignup.forGuest(shift, slotB, "Jordan Lee", "JORDAN@EXAMPLE.COM", 4, "idem-slot-guest-1", "hash-slot-guest-1")
        ))

        and: "fetching via repository finders"
        def byId = shiftSignupRepository.findById(shiftGuest.id()).orElse(null)
        def byToken = shiftSignupRepository.findByManagementTokenHash("hash-slot-guest-1").orElse(null)
        def byIdem = shiftSignupRepository.findByShiftIdAndIdempotencyKey(shift.id(), "idem-user-1").orElse(null)
        def registered = shiftSignupRepository.findByShiftIdAndStatus(shift.id(), SignupStatus.REGISTERED)

        then: "normalized guest fields, relations, group sizes, and timestamps are persisted"
        assert byId != null
        assert byToken != null
        assert byIdem != null
        verifyAll(byId) {
            id() == shiftGuest.id()
            it.shift()?.id() == shift.id()
            slot() == null
            user() == null
            guestName() == "Alex Rivera"
            guestEmail() == "alex.rivera@example.com"
            groupSize() == 3
            status() == SignupStatus.REGISTERED
            idempotencyKey() == "idem-guest-1"
            managementTokenHash() == "hash-guest-1"
            createdAt() != null
            cancelledAt() == null
        }
        verifyAll(byToken) {
            id() == slotGuest.id()
            slot() != null
            slot()?.id() == slotB.id()
            guestEmail() == "jordan@example.com"
            groupSize() == 4
        }
        verifyAll(byIdem) {
            id() == slotUser.id()
            slot() != null
            slot()?.id() == slotA.id()
            user() != null
            user()?.id() == volunteer.id()
            guestName() == null
            guestEmail() == null
            groupSize() == 2
        }
        verifyAll {
            registered*.id().toSet() == [shiftGuest.id(), slotUser.id(), slotGuest.id()].toSet()
        }
    }

    def "enforces case-insensitive active duplicate prevention for shift and slot signups"() {
        given: "a shift with two slots and a user"
        def ctx = createShiftWithSlots()
        def shift = ctx.shift
        ShiftSlot slotA = ctx.slotA as ShiftSlot
        ShiftSlot slotB = ctx.slotB as ShiftSlot
        def volunteer = dataBuilder.user().asStandardUser().persist()

        and: "active signups for a guest and a user on shift and slotA"
        shiftSignupRepository.save(ShiftSignup.forGuest(shift, null, "Pat Kim", "Pat@Example.COM", 1, null, "tok-1"))
        shiftSignupRepository.save(ShiftSignup.forGuest(shift, slotA, "Sam Coe", "Sam@Example.COM", 1, null, "tok-2"))
        shiftSignupRepository.save(ShiftSignup.forUser(shift, null, volunteer, 1, null))
        shiftSignupRepository.save(ShiftSignup.forUser(shift, slotA, volunteer, 1, null))

        when: "inserting a duplicate active shift guest signup with different email casing"
        shiftSignupRepository.save(ShiftSignup.forGuest(shift, null, "Pat Kim", "pat@example.com", 2, null, "tok-dup-1"))

        then: "database rejects the duplicate active shift guest signup"
        thrown(DataAccessException)

        when: "inserting a duplicate active slot guest signup with different email casing"
        shiftSignupRepository.save(ShiftSignup.forGuest(shift, slotA, "Sam Coe", "sam@example.com", 1, null, "tok-dup-2"))

        then: "database rejects the duplicate active slot guest signup"
        thrown(DataAccessException)

        when: "inserting a duplicate active shift user signup"
        shiftSignupRepository.save(ShiftSignup.forUser(shift, null, volunteer, 1, null))

        then: "database rejects the duplicate active shift user signup"
        thrown(DataAccessException)

        when: "inserting a duplicate active slot user signup"
        shiftSignupRepository.save(ShiftSignup.forUser(shift, slotA, volunteer, 1, null))

        then: "database rejects the duplicate active slot user signup"
        thrown(DataAccessException)

        when: "registering the same guest email and same user on a different slot"
        def otherSlotGuest = shiftSignupRepository.save(ShiftSignup.forGuest(shift, slotB, "Sam Coe", "sam@example.com", 1, null, "tok-3"))
        def otherSlotUser = shiftSignupRepository.save(ShiftSignup.forUser(shift, slotB, volunteer, 1, null))

        then: "different slots allow independent active signups"
        verifyAll {
            otherSlotGuest.id() != null
            otherSlotUser.id() != null
        }
    }

    def "ATTENDED signup blocks duplicate REGISTERED signup on the same shift or slot"() {
        given: "a shift with a slot, an attended guest, and an attended user"
        def ctx = createShiftWithSlots()
        def shift = ctx.shift
        ShiftSlot slotA = ctx.slotA as ShiftSlot
        def volunteer = dataBuilder.user().asStandardUser().persist()

        dataBuilder.track(shiftSignupRepository.save(
                ShiftSignup.forGuest(shift, null, "Attended Shift Guest", "Attended.Shift@Example.COM", 1, null, "tok-att-1")
                        .withStatus(SignupStatus.ATTENDED, null)
        ))
        dataBuilder.track(shiftSignupRepository.save(
                ShiftSignup.forGuest(shift, slotA, "Attended Slot Guest", "Attended.Slot@Example.COM", 1, null, "tok-att-2")
                        .withStatus(SignupStatus.ATTENDED, null)
        ))
        dataBuilder.track(shiftSignupRepository.save(
                ShiftSignup.forUser(shift, null, volunteer, 1, null)
                        .withStatus(SignupStatus.ATTENDED, null)
        ))
        dataBuilder.track(shiftSignupRepository.save(
                ShiftSignup.forUser(shift, slotA, volunteer, 1, null)
                        .withStatus(SignupStatus.ATTENDED, null)
        ))

        when: "inserting a REGISTERED shift guest signup matching an ATTENDED guest"
        shiftSignupRepository.save(ShiftSignup.forGuest(shift, null, "Attended Shift Guest", "attended.shift@example.com", 1, null, "tok-att-dup-1"))

        then: "database rejects the duplicate shift guest signup"
        thrown(DataAccessException)

        when: "inserting a REGISTERED slot guest signup matching an ATTENDED guest"
        shiftSignupRepository.save(ShiftSignup.forGuest(shift, slotA, "Attended Slot Guest", "attended.slot@example.com", 1, null, "tok-att-dup-2"))

        then: "database rejects the duplicate slot guest signup"
        thrown(DataAccessException)

        when: "inserting a REGISTERED shift user signup matching an ATTENDED user"
        shiftSignupRepository.save(ShiftSignup.forUser(shift, null, volunteer, 1, null))

        then: "database rejects the duplicate shift user signup"
        thrown(DataAccessException)

        when: "inserting a REGISTERED slot user signup matching an ATTENDED user"
        shiftSignupRepository.save(ShiftSignup.forUser(shift, slotA, volunteer, 1, null))

        then: "database rejects the duplicate slot user signup"
        thrown(DataAccessException)
    }

    def "enforces idempotency key per shift and globally unique management token hash"() {
        given: "two shifts"
        def ctx1 = createShiftWithSlots()
        def shift1 = ctx1.shift
        def shift2 = dataBuilder.shift()
                .forProject(shift1.project())
                .asVirtual()
                .withTimes(shift1.startTime().plusDays(1), shift1.endTime().plusDays(1))
                .withCapacity(10)
                .persist()

        and: "an existing guest signup on shift1 with an idempotency key and management token hash"
        dataBuilder.track(shiftSignupRepository.save(
                ShiftSignup.forGuest(shift1, null, "First Guest", "first@example.com", 1, "idem-shared", "tok-global-1")
        ))

        when: "inserting a second signup on shift1 with the same idempotency key"
        shiftSignupRepository.save(
                ShiftSignup.forGuest(shift1, null, "Second Guest", "second@example.com", 1, "idem-shared", "tok-global-dup")
        )

        then: "database rejects the duplicate idempotency key on the same shift"
        thrown(DataAccessException)

        when: "inserting a signup on shift2 with the same idempotency key and a fresh token hash"
        def otherShiftSignup = dataBuilder.track(shiftSignupRepository.save(
                ShiftSignup.forGuest(shift2, null, "Other Shift Guest", "other@example.com", 1, "idem-shared", "tok-global-2")
        ))

        then: "the same idempotency key succeeds on a different shift"
        verifyAll(otherShiftSignup) {
            id() != null
            idempotencyKey() == "idem-shared"
        }

        when: "inserting a signup on shift2 with the same management token hash"
        shiftSignupRepository.save(
                ShiftSignup.forGuest(shift2, null, "Dup Token Guest", "duptok@example.com", 1, null, "tok-global-1")
        )

        then: "database rejects the duplicate management token hash across shifts"
        thrown(DataAccessException)
    }

    def "hydrates physical shift with location and shift slot via findById"() {
        given: "a physical shift with a location and a shift slot"
        def org = dataBuilder.organization()
                .withName("Physical Repo Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
                .persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Physical Repo Project ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Project for physical shift hydration test.")
                .withType(ProjectType.STANDARD)
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        def location = dataBuilder.location().persist()
        def start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).truncatedTo(ChronoUnit.SECONDS)
        def physicalShift = dataBuilder.shift()
                .forProject(project)
                .atLocation(location)
                .withTimes(start, start.plusHours(4))
                .withCapacity(15)
                .persist()
        ShiftSlot expectedSlot = shiftSlotRepository.save(
                ShiftSlot.forCreation("Check-in", start, start.plusHours(2), 5, null).withShift(physicalShift)
        )
        dataBuilder.trackShiftSlot(expectedSlot.id())

        when: "saving a guest signup on the physical shift slot and reloading via findById"
        def saved = dataBuilder.track(shiftSignupRepository.save(
                ShiftSignup.forGuest(physicalShift, expectedSlot, "Morgan Lee", "morgan@example.com", 2, "idem-phys-1", "tok-phys-1")
        ))
        def fetched = shiftSignupRepository.findById(saved.id()).orElse(null)

        then: "physical shift, location, and slot relations are hydrated"
        assert fetched != null
        verifyAll(fetched) {
            id() == saved.id()
            shift() != null
            shift()?.id() == physicalShift.id()
            shift()?.isVirtual() == false
            shift()?.location() != null
            shift()?.location()?.id() == location.id()
            shift()?.location()?.name() == location.name()
            slot() != null
            slot()?.id() == expectedSlot.id()
            slot()?.title() == "Check-in"
            slot()?.shift() != null
            slot()?.shift()?.id() == physicalShift.id()
            slot()?.shift()?.location() != null
            slot()?.shift()?.location()?.id() == location.id()
        }
    }

    def "allows re-registering after cancellation for both guests and users"() {
        given: "cancelled shift guest signup and cancelled slot user signup"
        def ctx = createShiftWithSlots()
        def shift = ctx.shift
        ShiftSlot slotA = ctx.slotA as ShiftSlot
        def volunteer = dataBuilder.user().asStandardUser().persist()
        def now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)

        def guestSignup = dataBuilder.track(shiftSignupRepository.save(
                ShiftSignup.forGuest(shift, null, "Riley Chen", "riley@example.com", 2, "idem-r1", "tok-r1")
        ))
        def userSlotSignup = dataBuilder.track(shiftSignupRepository.save(
                ShiftSignup.forUser(shift, slotA, volunteer, 1, "idem-u1")
        ))
        def beforeUpdateGuest = shiftSignupRepository.findById(guestSignup.id()).orElse(null)
        def beforeUpdateUser = shiftSignupRepository.findById(userSlotSignup.id()).orElse(null)
        assert beforeUpdateGuest != null
        assert beforeUpdateUser != null

        shiftSignupRepository.update(guestSignup.withStatus(SignupStatus.CANCELLED, now))
        shiftSignupRepository.update(userSlotSignup.withStatus(SignupStatus.CANCELLED, now))
        def reloadedCancelledGuest = shiftSignupRepository.findById(guestSignup.id()).orElse(null)
        def reloadedCancelledUser = shiftSignupRepository.findById(userSlotSignup.id()).orElse(null)

        when: "both the guest and the user re-register for the same shift and slot"
        def reRegisteredGuest = dataBuilder.track(shiftSignupRepository.save(
                ShiftSignup.forGuest(shift, null, "Riley Chen", "RILEY@example.com", 3, "idem-r2", "tok-r2")
        ))
        def reRegisteredUser = dataBuilder.track(shiftSignupRepository.save(
                ShiftSignup.forUser(shift, slotA, volunteer, 2, "idem-u2")
        ))
        def activeSignups = shiftSignupRepository.findByShiftIdAndStatus(shift.id(), SignupStatus.REGISTERED)
        def cancelledSignups = shiftSignupRepository.findByShiftIdAndStatus(shift.id(), SignupStatus.CANCELLED)

        then: "new active signups succeed while cancelled history preserves createdAt and persists cancelledAt"
        assert reloadedCancelledGuest != null
        assert reloadedCancelledUser != null
        verifyAll(reloadedCancelledGuest) {
            status() == SignupStatus.CANCELLED
            createdAt()?.toInstant() == beforeUpdateGuest.createdAt()?.toInstant()
            cancelledAt()?.toInstant() == now.toInstant()
        }
        verifyAll(reloadedCancelledUser) {
            status() == SignupStatus.CANCELLED
            createdAt()?.toInstant() == beforeUpdateUser.createdAt()?.toInstant()
            cancelledAt()?.toInstant() == now.toInstant()
        }
        verifyAll {
            reRegisteredGuest.id() != guestSignup.id()
            reRegisteredUser.id() != userSlotSignup.id()
            activeSignups*.id().toSet() == [reRegisteredGuest.id(), reRegisteredUser.id()].toSet()
            cancelledSignups*.id().toSet() == [guestSignup.id(), userSlotSignup.id()].toSet()
            cancelledSignups.every { it.cancelledAt() != null }
        }
    }

    def "ShiftRepository and ShiftSlotRepository sum group_size for active user and guest signups"() {
        given: "a shift with two slots and mixed active, cancelled, no-show, and soft-deleted user signups"
        def ctx = createShiftWithSlots()
        def shift = ctx.shift
        ShiftSlot slotA = ctx.slotA as ShiftSlot
        ShiftSlot slotB = ctx.slotB as ShiftSlot
        def activeUser1 = dataBuilder.user().asStandardUser().persist()
        def activeUser2 = dataBuilder.user().asStandardUser().persist()
        def deletedUser = dataBuilder.user()
                .asStandardUser()
                .withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC))
                .persist()

        shiftSignupRepository.save(ShiftSignup.forGuest(shift, null, "Guest One", "g1@example.com", 3, null, "t1"))
        shiftSignupRepository.save(ShiftSignup.forUser(shift, null, activeUser1, 2, null))
        shiftSignupRepository.save(
                ShiftSignup.forGuest(shift, slotA, "Guest Two", "g2@example.com", 4, null, "t2")
                        .withStatus(SignupStatus.ATTENDED, null)
        )
        shiftSignupRepository.save(ShiftSignup.forUser(shift, slotA, activeUser2, 2, null))
        shiftSignupRepository.save(ShiftSignup.forUser(shift, slotA, deletedUser, 5, null))
        shiftSignupRepository.save(
                ShiftSignup.forGuest(shift, slotA, "Cancelled Guest", "cancelled@example.com", 6, null, "t3")
                        .withStatus(SignupStatus.CANCELLED, OffsetDateTime.now(ZoneOffset.UTC))
        )
        shiftSignupRepository.save(
                ShiftSignup.forGuest(shift, slotB, "No Show Guest", "noshow@example.com", 3, null, "t4")
                        .withStatus(SignupStatus.NO_SHOW, null)
        )

        when: "counting active signups at shift and slot levels"
        def shiftCounts = shiftRepository.countActiveSignupsByShiftIds([shift.id()])
        def slotCounts = shiftSlotRepository.countActiveSignupsBySlotIds([slotA.id(), slotB.id()])

        then: "group_size is summed across active guest and active user signups only"
        verifyAll {
            shiftCounts.size() == 1
            shiftCounts[0].shiftId() == shift.id()
            shiftCounts[0].count() == 11L
            slotCounts.size() == 1
            slotCounts[0].slotId() == slotA.id()
            slotCounts[0].count() == 6L
        }
    }

    @Unroll
    def "rejects invalid ShiftSignup in compact constructor for #scenario"() {
        given: "an in-memory dummy shift and optional mismatched slot or user"
        def baseShift = dataBuilder.shift().asVirtual().build().withId(UUID.randomUUID())
        def otherShift = dataBuilder.shift().asVirtual().build().withId(UUID.randomUUID())
        def slot = hasMismatchedSlot
                ? ShiftSlot.forCreation("Other Slot", otherShift.startTime(), otherShift.endTime(), 5, null).withShift(otherShift)
                : null
        def user = hasUser ? dataBuilder.user().asStandardUser().build() : null

        when: "constructing an invalid ShiftSignup"
        new ShiftSignup(
                null,
                hasShift ? baseShift : null,
                slot,
                user,
                guestName,
                guestEmail,
                groupSize,
                SignupStatus.REGISTERED,
                idempotencyKey,
                managementTokenHash,
                null,
                null
        )

        then: "ValidationException is thrown"
        ValidationException ex = thrown()
        ex.message == expectedMessage

        where:
        scenario                      | hasShift | hasMismatchedSlot | hasUser | guestName | guestEmail         | groupSize | idempotencyKey | managementTokenHash || expectedMessage
        "null shift"                  | false    | false             | false   | "Alex"    | "alex@example.com" | 1         | null           | null                || "Signup shift is required."
        "mismatched slot shift"       | true     | true              | false   | "Alex"    | "alex@example.com" | 1         | null           | null                || "Signup slot must belong to the signup shift."
        "zero groupSize"              | true     | false             | false   | "Alex"    | "alex@example.com" | 0         | null           | null                || "Group size must be at least 1."
        "negative groupSize"          | true     | false             | false   | "Alex"    | "alex@example.com" | -2        | null           | null                || "Group size must be at least 1."
        "missing participant"         | true     | false             | false   | null      | null               | 1         | null           | null                || "Either a registered user or both guest name and guest email are required."
        "missing guestEmail"          | true     | false             | false   | "Alex"    | "   "              | 1         | null           | null                || "Either a registered user or both guest name and guest email are required."
        "missing guestName"           | true     | false             | false   | "   "     | "alex@example.com" | 1         | null           | null                || "Either a registered user or both guest name and guest email are required."
        "guestName over 150"          | true     | false             | false   | "a" * 151 | "alex@example.com" | 1         | null           | null                || "Guest name must be at most 150 characters."
        "guestEmail over 255"         | true     | false             | false   | "Alex"    | "a" * 251 + "@b.co"| 1         | null           | null                || "Guest email must be at most 255 characters."
        "idempotencyKey over 128"     | true     | false             | false   | "Alex"    | "alex@example.com" | 1         | "k" * 129      | null                || "Idempotency key must be at most 128 characters."
        "managementTokenHash over 128"| true     | false             | false   | "Alex"    | "alex@example.com" | 1         | null           | "h" * 129           || "Management token hash must be at most 128 characters."
        "hybrid user and guestName"   | true     | false             | true    | "Alex"    | null               | 1         | null           | null                || "Signup cannot have both a registered user and guest details."
        "hybrid user and guestEmail"  | true     | false             | true    | null      | "alex@example.com" | 1         | null           | null                || "Signup cannot have both a registered user and guest details."
    }
}
