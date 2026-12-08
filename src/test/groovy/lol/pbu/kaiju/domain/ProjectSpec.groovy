package lol.pbu.kaiju.domain

import lol.pbu.kaiju.model.AvailabilityUnit
import lol.pbu.kaiju.model.ContributionType
import lol.pbu.kaiju.model.PhysicalDemand
import lol.pbu.kaiju.model.ProjectStatus
import lol.pbu.kaiju.model.ProjectType
import lol.pbu.kaiju.model.UserRole
import lol.pbu.kaiju.model.VerificationStatus
import spock.lang.Specification

import java.time.OffsetDateTime
import java.time.ZoneOffset

class ProjectSpec extends Specification {

    def "enums expose expected contribution types, availability units, and physical demand levels"() {
        expect:
        verifyAll {
            ContributionType.values() as Set == [
                    ContributionType.IN_PERSON,
                    ContributionType.REMOTE,
                    ContributionType.DONATION,
                    ContributionType.GROUP_PROJECT,
                    ContributionType.SKILL_BASED,
                    ContributionType.EVENT_SUPPORT
            ] as Set
            AvailabilityUnit.values() as Set == [
                    AvailabilityUnit.SPOT,
                    AvailabilityUnit.SLOT,
                    AvailabilityUnit.ITEM,
                    AvailabilityUnit.HOURS
            ] as Set
            PhysicalDemand.values() as Set == [
                    PhysicalDemand.LOW,
                    PhysicalDemand.MODERATE,
                    PhysicalDemand.HIGH
            ] as Set
        }
    }

    def "ProjectContribution normalizes text and defaults availabilityUnit to SPOT"() {
        when: "creating contributions with padded text and null or explicit availability units"
        def defaulted = ProjectContribution.forCreation(
                ContributionType.IN_PERSON,
                null,
                "  Park Cleanup Lead  ",
                "   "
        )
        def withIdAndProject = defaulted.withId(UUID.randomUUID()).withProject(Project.forId(UUID.randomUUID()))

        then: "text is normalized and availabilityUnit defaults to SPOT"
        verifyAll(defaulted) {
            id() == null
            project() == null
            contributionType() == ContributionType.IN_PERSON
            availabilityUnit() == AvailabilityUnit.SPOT
            title() == "Park Cleanup Lead"
            description() == null
        }
        verifyAll(withIdAndProject) {
            id() != null
            project()?.id() != null
            contributionType() == ContributionType.IN_PERSON
            availabilityUnit() == AvailabilityUnit.SPOT
        }
    }

    def "Project backwards-compatible constructor and factory methods default new fields to null"() {
        given: "an organization and timestamps"
        def org = new Organization(UUID.randomUUID(), "Helping Hands", "https://example.org", null, true, VerificationStatus.VERIFIED, null, [])
        def now = OffsetDateTime.now(ZoneOffset.UTC)

        when: "constructing a project with the legacy 12-arg constructor and 8-arg factories"
        def legacy = new Project(
                UUID.randomUUID(),
                org,
                null,
                "Legacy Title",
                "Legacy description long enough for checks.",
                ProjectType.STANDARD,
                ProjectStatus.ACTIVE,
                now,
                null,
                null,
                [],
                []
        )
        def createdLegacy = Project.forCreation(
                org,
                null,
                "Created Legacy",
                "Description long enough for checks.",
                ProjectType.STANDARD,
                ProjectStatus.DRAFT,
                [],
                []
        )
        def updatedLegacy = Project.forUpdate(
                legacy.id(),
                org,
                null,
                "Updated Legacy",
                "Description long enough for checks.",
                ProjectType.OPEN_DOOR,
                [],
                []
        )

        then: "all new optional fields default to null"
        verifyAll(legacy) {
            imageUrl() == null
            slug() == null
            minAge() == null
            maxGroupSize() == null
            physicalDemand() == null
            preparationNotes() == null
            contributions() == null
        }
        verifyAll(createdLegacy) {
            imageUrl() == null
            slug() == null
            minAge() == null
            maxGroupSize() == null
            physicalDemand() == null
            preparationNotes() == null
            contributions() == null
        }
        verifyAll(updatedLegacy) {
            imageUrl() == null
            slug() == null
            minAge() == null
            maxGroupSize() == null
            physicalDemand() == null
            preparationNotes() == null
            contributions() == null
        }
    }

    def "Project preserves structured contributions and participation constraints across copy helpers"() {
        given: "a project with structured contributions and participation constraints"
        def org = new Organization(UUID.randomUUID(), "Helping Hands", "https://example.org", null, true, VerificationStatus.VERIFIED, null, [])
        def contribution = ProjectContribution.forCreation(
                ContributionType.DONATION,
                AvailabilityUnit.ITEM,
                "Winter Coats",
                "Bring clean winter coats"
        )
        def initial = Project.forCreation(
                org,
                null,
                "Winter Coat Drive",
                "Collecting warm winter coats for neighbors in need.",
                ProjectType.STANDARD,
                ProjectStatus.DRAFT,
                [],
                [],
                "  https://example.org/coat-drive.jpg  ",
                "  winter-coat-drive  ",
                14,
                8,
                PhysicalDemand.MODERATE,
                "  Wear closed-toe shoes  ",
                [contribution]
        )

        when: "applying withId, withStatus, withSlug, withContributions, and withDeleted"
        def projectId = UUID.randomUUID()
        def admin = new User(UUID.randomUUID(), "admin@example.com", UserRole.GLOBAL_ADMIN, OffsetDateTime.now(ZoneOffset.UTC))
        def updated = initial
                .withId(projectId)
                .withStatus(ProjectStatus.ACTIVE)
                .withSlug("custom-coat-drive")
                .withContributions([contribution.withId(UUID.randomUUID())])
                .withDeleted(OffsetDateTime.now(ZoneOffset.UTC), admin)

        then: "all constraint fields, imageUrl, slug, and contributions are preserved"
        verifyAll(updated) {
            id() == projectId
            status() == ProjectStatus.ACTIVE
            imageUrl() == "https://example.org/coat-drive.jpg"
            slug() == "custom-coat-drive"
            minAge() == 14
            maxGroupSize() == 8
            physicalDemand() == PhysicalDemand.MODERATE
            preparationNotes() == "Wear closed-toe shoes"
            contributions().size() == 1
            contributions()[0].contributionType() == ContributionType.DONATION
            contributions()[0].availabilityUnit() == AvailabilityUnit.ITEM
            deletedAt() != null
            deletedBy() == admin
        }
    }
}
