package lol.pbu.kaiju.shift

import jakarta.validation.ValidationException
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.project.Project
import spock.lang.Specification
import spock.lang.Unroll

import java.time.OffsetDateTime

import static lol.pbu.kaiju.organization.VerificationStatus.UNVERIFIED
import static lol.pbu.kaiju.project.ProjectStatus.DRAFT
import static lol.pbu.kaiju.project.ProjectType.STANDARD

class ShiftSpec extends Specification {

    private static Project createDummyProject() {
        def org = new Organization(UUID.randomUUID(), "Dummy Org", null, null, null, true, UNVERIFIED, null, [])
        return new Project(UUID.randomUUID(), org, null, "Dummy Project", "Description", STANDARD, DRAFT, OffsetDateTime.now(), null, null, [], [])
    }

    private static Location createDummyLocation(String timezone = null) {
        return new Location(UUID.randomUUID(), "Dummy Location", "123 St", "City", null, null, "US", null, timezone)
    }

    def "positive testing | constructs a virtual shift without a location"() {
        given:
        def expectedProject = createDummyProject()
        def expectedStart = OffsetDateTime.now()
        def expectedEnd = expectedStart.plusHours(2)

        when: "creating a valid virtual shift"
        def virtualShift = new Shift(UUID.randomUUID(), expectedProject, true, null, expectedStart, expectedEnd, [])

        then: "the virtual shift is constructed without a location"
        verifyAll(virtualShift) {
            isVirtual()
            location() == null
            project() == expectedProject
            startTime() == expectedStart
            endTime() == expectedEnd
        }
    }

    def "positive testing | constructs a physical shift with a location"() {
        given:
        def expectedProject = createDummyProject()
        def expectedLocation = createDummyLocation()
        def expectedStart = OffsetDateTime.now()
        def expectedEnd = expectedStart.plusHours(2)

        when: "creating a valid physical shift"
        def physicalShift = new Shift(UUID.randomUUID(), expectedProject, false, expectedLocation, expectedStart, expectedEnd, [])

        then: "the physical shift is constructed with the location"
        verifyAll(physicalShift) {
            !isVirtual()
            location() == expectedLocation
            project() == expectedProject
            startTime() == expectedStart
            endTime() == expectedEnd
        }
    }

    @Unroll
    def "negative testing | constructor throws ValidationException for invalid configuration: #caseName"(Boolean isVirtual, Location location) {
        given:
        def project = createDummyProject()

        when:
        new Shift(UUID.randomUUID(), project, isVirtual, location, OffsetDateTime.now(), OffsetDateTime.now().plusHours(2), [])

        then:
        def ex = thrown(ValidationException)
        ex.message == "A shift must have a location if it is not virtual, and must not have a location if it is virtual."

        where:
        caseName                            | isVirtual | location
        "virtual shift with a location"     | true      | createDummyLocation()
        "physical shift without a location" | false     | null
    }

    def "positive testing | preserves capacity across factory and copy helpers"() {
        given:
        def project = createDummyProject()
        def location = createDummyLocation()
        def start = OffsetDateTime.now()
        def end = start.plusHours(2)
        def newId = UUID.randomUUID()

        when:
        def submitted = Shift.forSubmission(null, project, true, null, start, end, 15, [])
        def withId = submitted.withId(newId)
        def forCreation = submitted.withCreationDetails(project, null, [])
        def updatedSource = Shift.forSubmission(newId, project, false, location, start.plusHours(1), end.plusHours(1), 30, [])
        def updated = withId.withUpdatedDetails(updatedSource, location, [])

        then:
        verifyAll {
            submitted.capacity() == 15
            withId.id() == newId
            withId.capacity() == 15
            forCreation.id() == null
            forCreation.capacity() == 15
            updated.id() == newId
            updated.capacity() == 30
        }
    }

    @Unroll
    def "negative testing | constructor throws ValidationException for invalid capacity #invalidCapacity"(Integer invalidCapacity) {
        given:
        def project = createDummyProject()

        when:
        Shift.forSubmission(UUID.randomUUID(), project, true, null, OffsetDateTime.now(), OffsetDateTime.now().plusHours(2), invalidCapacity, [])

        then:
        def ex = thrown(ValidationException)
        ex.message == "Shift capacity must be at least 1."

        where:
        invalidCapacity << [0, -1, -5]
    }

    def "positive testing | normalizes and preserves virtual shift timezone across factory and copy helpers"() {
        given:
        def project = createDummyProject()
        def location = createDummyLocation("  America/Denver  ")
        def start = OffsetDateTime.now()
        def end = start.plusHours(2)
        def newId = UUID.randomUUID()

        when:
        def virtualWithZone = Shift.forSubmission(null, project, true, null, start, end, 10, "  America/Denver  ", [])
        def virtualBlankZone = Shift.forSubmission(null, project, true, null, start, end, 10, "   ", [])
        def unknownStoredZone = Shift.forSubmission(newId, project, true, null, start, end, 10, "Old/Zone", [])
        def withId = virtualWithZone.withId(newId)
        def forCreation = virtualWithZone.withCreationDetails(project, null, [])
        def updatedSource = Shift.forSubmission(newId, project, true, null, start.plusHours(1), end.plusHours(1), 20, "America/New_York", [])
        def updatedVirtual = withId.withUpdatedDetails(updatedSource, null, [])
        def physicalSource = Shift.forSubmission(newId, project, false, location, start.plusHours(1), end.plusHours(1), 20, null, [])
        def updatedPhysical = withId.withUpdatedDetails(physicalSource, location, [])

        then:
        verifyAll {
            virtualWithZone.timezone() == "America/Denver"
            virtualWithZone.effectiveTimezone() == "America/Denver"
            virtualBlankZone.timezone() == null
            virtualBlankZone.effectiveTimezone() == "UTC"
            unknownStoredZone.timezone() == "Old/Zone"
            unknownStoredZone.effectiveTimezone() == "Old/Zone"
            withId.timezone() == "America/Denver"
            forCreation.timezone() == "America/Denver"
            updatedVirtual.timezone() == "America/New_York"
            updatedPhysical.timezone() == null
            updatedPhysical.effectiveTimezone() == "America/Denver"
            new Shift(UUID.randomUUID(), project, false, createDummyLocation("   "), start, end, []).effectiveTimezone() == null
        }
    }

    def "negative testing | constructor rejects timezone on physical shift"() {
        given:
        def project = createDummyProject()
        def location = createDummyLocation("America/Denver")
        def start = OffsetDateTime.now()

        when:
        Shift.forSubmission(UUID.randomUUID(), project, false, location, start, start.plusHours(2), 10, "America/Denver", [])

        then:
        def ex = thrown(ValidationException)
        ex.message == "Timezone can only be set for virtual shifts."
    }
}
