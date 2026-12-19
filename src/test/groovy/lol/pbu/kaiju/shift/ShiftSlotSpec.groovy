package lol.pbu.kaiju.shift

import jakarta.validation.ValidationException
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.organization.VerificationStatus
import lol.pbu.kaiju.project.ContributionType
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.project.ProjectType
import spock.lang.Specification
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset

class ShiftSlotSpec extends Specification {

    private static Shift createDummyShift() {
        def org = new Organization(UUID.randomUUID(), "Dummy Org", null, null, null, true, VerificationStatus.UNVERIFIED, null, [])
        def project = new Project(UUID.randomUUID(), org, null, "Dummy Project", "Description long enough", ProjectType.STANDARD, ProjectStatus.ACTIVE, OffsetDateTime.now(ZoneOffset.UTC), null, null, [], [])
        def start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(1)
        return new Shift(UUID.randomUUID(), project, true, null, start, start.plusHours(4), 10, [])
    }

    def "positive testing | forCreation normalizes title and copy helpers preserve fields"() {
        given: "a parent shift and valid slot window"
        def parentShift = createDummyShift()
        def start = parentShift.startTime().plusMinutes(30)
        def end = start.plusMinutes(45)

        when: "building a slot with padded title and applying withId, withShift, and withUpdatedDetails"
        def created = ShiftSlot.forCreation("  Morning Check-in  ", start, end, 3, ContributionType.IN_PERSON)
        def blankTitle = ShiftSlot.forCreation("   ", start, end, null, null)
        def slotId = UUID.randomUUID()
        def attached = created.withId(slotId).withShift(parentShift)
        def updated = attached.withUpdatedDetails(
                "  Afternoon Check-in  ",
                start.plusHours(1),
                end.plusHours(1),
                5,
                ContributionType.EVENT_SUPPORT
        )

        then: "title is normalized and fields are preserved across helpers"
        verifyAll(created) {
            id() == null
            it.shift() == null
            title() == "Morning Check-in"
            startTime() == start
            endTime() == end
            capacity() == 3
            contributionType() == ContributionType.IN_PERSON
        }
        blankTitle.title() == null
        verifyAll(attached) {
            id() == slotId
            it.shift() == parentShift
            title() == "Morning Check-in"
        }
        verifyAll(updated) {
            id() == slotId
            it.shift() == parentShift
            title() == "Afternoon Check-in"
            startTime() == start.plusHours(1)
            endTime() == end.plusHours(1)
            capacity() == 5
            contributionType() == ContributionType.EVENT_SUPPORT
        }
    }

    @Unroll
    def "negative testing | constructor rejects #scenario with ValidationException"() {
        given: "a base timestamp"
        def base = OffsetDateTime.now(ZoneOffset.UTC).plusDays(1)
        def start = missingStart ? null : base
        def end = missingEnd ? null : (equalTimes ? base : (reversedTimes ? base.minusMinutes(15) : base.plusMinutes(30)))

        when: "constructing an invalid ShiftSlot"
        ShiftSlot.forCreation(title, start, end, capacity, null)

        then: "ValidationException is thrown with the expected message"
        ValidationException ex = thrown()
        ex.message == expectedMessage

        where:
        scenario              | title        | missingStart | missingEnd | equalTimes | reversedTimes | capacity || expectedMessage
        "null startTime"      | "Check-in"   | true         | false      | false      | false         | 2        || "Slot start time and end time are required."
        "null endTime"        | "Check-in"   | false        | true       | false      | false         | 2        || "Slot start time and end time are required."
        "equal start and end" | "Check-in"   | false        | false      | true       | false         | 2        || "Slot end time must be after start time."
        "end before start"    | "Check-in"   | false        | false      | false      | true          | 2        || "Slot end time must be after start time."
        "zero capacity"       | "Check-in"   | false        | false      | false      | false         | 0        || "Slot capacity must be at least 1."
        "negative capacity"   | "Check-in"   | false        | false      | false      | false         | -2       || "Slot capacity must be at least 1."
        "title over 150"      | "a" * 151    | false        | false      | false      | false         | 2        || "Slot title must be at most 150 characters."
    }
}
