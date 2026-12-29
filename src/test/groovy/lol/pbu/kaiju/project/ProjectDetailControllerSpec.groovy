package lol.pbu.kaiju.project

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.user.User
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

import static lol.pbu.kaiju.project.ProjectStatus.ACTIVE
import static lol.pbu.kaiju.project.ProjectStatus.DRAFT
import static lol.pbu.kaiju.project.ProjectStatus.PENDING
import static lol.pbu.kaiju.project.ProjectType.STANDARD

@MicronautTest(transactional = false)
class ProjectDetailControllerSpec extends BaseControllerSpec {
    @Inject
    ProjectController projectController

    /********** Public Locations & Schedules Tests **********/

    def "LOCATIONS | anonymous GET /projects/{id}/locations returns location details grouped with ordered schedules and remaining spots"() {
        given: "an active project at two locations including one unscheduled location with null timezone"
        def eastLocation = dataBuilder.location()
                .withName("East Community Kitchen")
                .withAddress("100 East Colfax Ave", "Denver", "CO", "80203", "US")
                .atPoint(-104.9847d, 39.7401d)
                .withTimezone("America/Denver")
                .withAccessibilityNotes("Step-free rear entrance and ADA restrooms.")
                .persist()
        def westLocation = dataBuilder.location()
                .withName("West Pantry Hub")
                .withAddress("2400 W Alameda Ave", "Denver", "CO", "80223", "US")
                .atPoint(-105.0156d, 39.7114d)
                .withTimezone(null)
                .persist()
        def project = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Multi-Location Food Support ${UUID.randomUUID()}")
                .withDescription("Active project serving two locations with grouped shift schedules.")
                .withStatus(ACTIVE)
                .atLocation(westLocation)
                .atLocation(eastLocation)
                .persist()

        def tag = dataBuilder.tag().withName("location-tag-${UUID.randomUUID().toString().take(8)}").persist()
        OffsetDateTime earlierStart = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2)
        OffsetDateTime laterStart = OffsetDateTime.now(ZoneOffset.UTC).plusDays(4)

        def laterShift = dataBuilder.shift()
                .forProject(project)
                .atLocation(eastLocation)
                .withTimes(laterStart, laterStart.plusHours(3))
                .withCapacity(null)
                .persist()
        def earlierShift = dataBuilder.shift()
                .forProject(project)
                .atLocation(eastLocation)
                .withTimes(earlierStart, earlierStart.plusHours(2))
                .withCapacity(4)
                .withTag(tag)
                .persist()

        def firstSlotId = dataBuilder.addShiftSlot(
                earlierShift.id(),
                earlierStart,
                earlierStart.plusHours(1),
                "First Slot",
                3,
                ContributionType.IN_PERSON
        )
        def secondSlotId = dataBuilder.addShiftSlot(
                earlierShift.id(),
                earlierStart.plusHours(1),
                earlierStart.plusHours(2),
                "Second Slot",
                null,
                ContributionType.IN_PERSON
        )

        dataBuilder.addShiftSignup(earlierShift, dataBuilder.user().asStandardUser().persist(), "REGISTERED", firstSlotId)
        dataBuilder.addShiftSignup(earlierShift, dataBuilder.user().asStandardUser().persist(), "ATTENDED")
        dataBuilder.addShiftSignup(earlierShift, dataBuilder.user().asStandardUser().persist(), "CANCELLED", firstSlotId)
        dataBuilder.addShiftSignup(earlierShift, dataBuilder.user().asStandardUser().persist(), "NO_SHOW")

        when: "an anonymous visitor requests GET /projects/{id}/locations"
        def response = client.exchange(HttpRequest.GET("/projects/${project.id()}/locations"), ProjectLocationsView)
        ProjectLocationsView body = response.body()

        then: "both locations are returned sorted by name with full location info and ordered shift capacities"
        verifyAll(body) {
            response.status == HttpStatus.OK
            projectId() == project.id()
            virtualShifts().isEmpty()
            locations().size() == 2
        }
        verifyAll(body.locations()[0]) {
            id() == eastLocation.id()
            name() == "East Community Kitchen"
            addressLine() == "100 East Colfax Ave"
            city() == "Denver"
            stateProvince() == "CO"
            postalCode() == "80203"
            countryCode() == "US"
            coordinates() != null
            Math.abs(coordinates().longitude() - (-104.9847d)) < 0.0001d
            Math.abs(coordinates().latitude() - 39.7401d) < 0.0001d
            accessibilityNotes() == "Step-free rear entrance and ADA restrooms."
            timezone() == "America/Denver"
            shifts().size() == 2
            shifts()[0].id() == earlierShift.id()
            shifts()[0].timezone() == "America/Denver"
            shifts()[0].capacity() == 4
            shifts()[0].remainingSpots() == 2
            shifts()[0].tags()*.id() == [tag.id()]
            shifts()[0].slots().size() == 2
            shifts()[0].slots()*.id() == [firstSlotId, secondSlotId]
            shifts()[0].slots()[0].title() == "First Slot"
            shifts()[0].slots()[0].capacity() == 3
            shifts()[0].slots()[0].remainingSpots() == 2
            shifts()[0].slots()[0].contributionType() == ContributionType.IN_PERSON
            shifts()[0].slots()[1].title() == "Second Slot"
            shifts()[0].slots()[1].remainingSpots() == null
            shifts()[1].id() == laterShift.id()
            shifts()[1].capacity() == null
            shifts()[1].remainingSpots() == null
            shifts()[1].slots().isEmpty()
        }
        verifyAll(body.locations()[1]) {
            id() == westLocation.id()
            name() == "West Pantry Hub"
            timezone() == null
            accessibilityNotes() == null
            shifts().isEmpty()
        }
    }

    def "LOCATIONS | anonymous GET /projects/{id}/locations with upcomingOnly=true retains ongoing and future shifts on physical locations"() {
        given: "an active project with two physical locations having ended, ongoing, and future shifts"
        def alphaLocation = dataBuilder.location()
                .withName("Alpha Hall")
                .withAddress("100 Alpha St", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7392d)
                .persist()
        def betaLocation = dataBuilder.location()
                .withName("Beta Annex")
                .withAddress("200 Beta St", "Denver", "CO", "80202", "US")
                .atPoint(-104.9850d, 39.7410d)
                .persist()
        def project = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Physical Upcoming Locations ${UUID.randomUUID()}")
                .withDescription("Active project testing upcomingOnly across physical locations.")
                .withStatus(ACTIVE)
                .atLocation(alphaLocation)
                .atLocation(betaLocation)
                .persist()

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC)
        def alphaEnded = dataBuilder.shift().forProject(project).atLocation(alphaLocation)
                .withTimes(now.minusDays(2), now.minusDays(2).plusHours(2)).withCapacity(5).persist()
        def alphaOngoing = dataBuilder.shift().forProject(project).atLocation(alphaLocation)
                .withTimes(now.minusHours(1), now.plusHours(1)).withCapacity(6).persist()
        def alphaFuture = dataBuilder.shift().forProject(project).atLocation(alphaLocation)
                .withTimes(now.plusDays(2), now.plusDays(2).plusHours(2)).withCapacity(7).persist()
        def betaEnded = dataBuilder.shift().forProject(project).atLocation(betaLocation)
                .withTimes(now.minusDays(1), now.minusDays(1).plusHours(2)).withCapacity(4).persist()

        when: "requesting locations with default params and with upcomingOnly=true"
        ProjectLocationsView allBody = client.exchange(HttpRequest.GET("/projects/${project.id()}/locations"), ProjectLocationsView).body()
        ProjectLocationsView upcomingBody = client.exchange(HttpRequest.GET("/projects/${project.id()}/locations?upcomingOnly=true"), ProjectLocationsView).body()

        then: "upcomingOnly=true keeps ongoing/future shifts on Alpha and shows shifts: [] on Beta"
        verifyAll {
            allBody.locations()[0].shifts()*.id() == [alphaEnded.id(), alphaOngoing.id(), alphaFuture.id()]
            allBody.locations()[1].shifts()*.id() == [betaEnded.id()]
            upcomingBody.locations()[0].id() == alphaLocation.id()
            upcomingBody.locations()[0].shifts()*.id() == [alphaOngoing.id(), alphaFuture.id()]
            upcomingBody.locations()[1].id() == betaLocation.id()
            upcomingBody.locations()[1].shifts().isEmpty()
        }
    }

    def "LOCATIONS | anonymous GET /projects/{id}/locations handles projects without locations and filters upcomingOnly"() {
        given: "an active virtual project with one past virtual shift and one upcoming virtual shift"
        def virtualProject = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Virtual Locations Proj ${UUID.randomUUID()}")
                .withDescription("Active virtual project with no physical locations and two virtual shifts.")
                .withStatus(ACTIVE)
                .persist()
        OffsetDateTime pastStart = OffsetDateTime.now(ZoneOffset.UTC).minusDays(2)
        OffsetDateTime futureStart = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2)
        def pastShift = dataBuilder.shift()
                .forProject(virtualProject)
                .asVirtual()
                .withTimezone("America/Denver")
                .withTimes(pastStart, pastStart.plusHours(2))
                .withCapacity(10)
                .persist()
        def futureShift = dataBuilder.shift()
                .forProject(virtualProject)
                .asVirtual()
                .withTimes(futureStart, futureStart.plusHours(2))
                .withCapacity(5)
                .persist()

        when: "requesting locations with default params and with upcomingOnly=true"
        def allResp = client.exchange(HttpRequest.GET("/projects/${virtualProject.id()}/locations"), ProjectLocationsView)
        def upcomingResp = client.exchange(HttpRequest.GET("/projects/${virtualProject.id()}/locations?upcomingOnly=true"), ProjectLocationsView)

        then: "locations is empty and upcomingOnly excludes ended shifts"
        verifyAll {
            allResp.status == HttpStatus.OK
            allResp.body().locations().isEmpty()
            allResp.body().virtualShifts()*.id() == [pastShift.id(), futureShift.id()]
            allResp.body().virtualShifts()*.timezone() == ["America/Denver", "UTC"]
            upcomingResp.status == HttpStatus.OK
            upcomingResp.body().locations().isEmpty()
            upcomingResp.body().virtualShifts()*.id() == [futureShift.id()]
            upcomingResp.body().virtualShifts()*.timezone() == ["UTC"]
        }
    }

    @Unroll
    def "LOCATIONS | anonymous GET /projects/{id}/locations returns 404 for #scenario"(String scenario) {
        given: "a project matching #scenario"
        UUID targetId = switch (scenario) {
            case "missing project" -> UUID.randomUUID()
            case "soft-deleted project" -> dataBuilder.project()
                    .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                    .withTitle("Deleted Locations Proj ${UUID.randomUUID()}")
                    .withDescription("Soft-deleted project whose locations must not be exposed.")
                    .withStatus(ACTIVE)
                    .deleted()
                    .persist().id()
            case "draft project" -> dataBuilder.project()
                    .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                    .withTitle("Draft Locations Proj ${UUID.randomUUID()}")
                    .withDescription("Draft project whose locations are hidden from anonymous visitors.")
                    .withStatus(DRAFT)
                    .persist().id()
            case "pending project" -> dataBuilder.project()
                    .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                    .withTitle("Pending Locations Proj ${UUID.randomUUID()}")
                    .withDescription("Pending project whose locations are hidden from anonymous visitors.")
                    .withStatus(PENDING)
                    .persist().id()
            default -> {
                def org = persistRestrictedOrg(scenario.replace(" org", ""))
                yield dataBuilder.project()
                        .forOrg(org)
                        .withTitle("Restricted Locations Proj ${UUID.randomUUID()}")
                        .withDescription("Project belonging to a restricted organization.")
                        .withStatus(ACTIVE)
                        .persist().id()
            }
        }

        when: "an anonymous visitor requests GET /projects/{id}/locations"
        client.exchange(HttpRequest.GET("/projects/${targetId}/locations"), ProjectLocationsView)

        then: "404 NOT_FOUND is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND

        where:
        scenario << [
                "missing project",
                "soft-deleted project",
                "draft project",
                "pending project",
                "private org",
                "UNVERIFIED org",
                "PENDING_REVIEW org",
                "suspended org",
                "revoked org",
                "expired org"
        ]
    }

    def "LOCATIONS | non-active project locations allow authorized members and hide from outsiders with 404"() {
        given: "a draft project with one location"
        def location = dataBuilder.location()
                .withName("Draft Location")
                .withAddress("500 Draft Way", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7392d)
                .persist()
        def draftProject = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Draft Auth Locations ${UUID.randomUUID()}")
                .withDescription("Draft project visible only to authorized members and admins.")
                .withStatus(DRAFT)
                .atLocation(location)
                .persist()

        when: "the owning org manager requests GET /projects/{id}/locations"
        def managerResp = client.exchange(
                asOrgManager(HttpRequest.GET("/projects/${draftProject.id()}/locations"), TestPersonas.LAURA_LOCAL_MANAGER),
                ProjectLocationsView
        )

        then: "200 OK is returned with the location"
        verifyAll(managerResp.body()) {
            managerResp.status == HttpStatus.OK
            projectId() == draftProject.id()
            locations().size() == 1
            locations()[0].id() == location.id()
        }

        when: "an unrelated standard user requests GET /projects/{id}/locations"
        client.exchange(
                asVolunteer(HttpRequest.GET("/projects/${draftProject.id()}/locations"), TestPersonas.VICTOR_VOLUNTEER),
                ProjectLocationsView
        )

        then: "404 NOT_FOUND is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "LOCATIONS | authenticated GET /projects/{id}/locations returns 404 for outsiders and 200 for org members on #orgMode org"(String orgMode) {
        given: "an active project under a #orgMode organization with an org member"
        def org = persistRestrictedOrg(orgMode)
        def member = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgMember(member, org).persist()
        def location = dataBuilder.location()
                .withName("Restricted Org Location")
                .withAddress("700 Restricted Ave", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7392d)
                .persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Restricted Auth Locations ${UUID.randomUUID()}")
                .withDescription("Active project under restricted org for authenticated visibility tests.")
                .withStatus(ACTIVE)
                .atLocation(location)
                .persist()

        when: "an unrelated authenticated volunteer requests GET /projects/{id}/locations"
        client.exchange(
                asVolunteer(HttpRequest.GET("/projects/${project.id()}/locations"), TestPersonas.VICTOR_VOLUNTEER),
                ProjectLocationsView
        )

        then: "404 NOT_FOUND is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND

        when: "an organization member requests GET /projects/{id}/locations"
        def memberResp = client.exchange(
                authenticated(HttpRequest.GET("/projects/${project.id()}/locations"), member.id().toString(), [member.role().name()]),
                ProjectLocationsView
        )

        then: "200 OK is returned with the location"
        verifyAll(memberResp.body()) {
            memberResp.status == HttpStatus.OK
            projectId() == project.id()
            locations()*.id() == [location.id()]
        }

        where:
        orgMode << RESTRICTED_ORG_MODES
    }

    /********** DETAIL & SLUG LOOKUP Tests (Issue #207) **********/

    def "DETAIL | anonymous GET /projects/{id}/detail returns enriched view and filters upcomingOnly"() {
        given: "a public verified org with an active project, contributions, physical locations, shifts, slots, and virtual shifts"
        String suffix = UUID.randomUUID().toString().take(8)
        def org = dataBuilder.organization()
                .withName("Detail Kitchen Org ${suffix}")
                .withWebsiteUrl("https://detail-org-${suffix}.example.org")
                .withLogoUrl("https://cdn.example.org/detail-org-logo-${suffix}.png")
                .asPublic()
                .verified()
                .persist()
        def alphaLoc = dataBuilder.location()
                .withName("Alpha Pantry")
                .withAddress("100 Alpha Way", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7392d)
                .withAccessibilityNotes("Ground floor ramp access.")
                .persist()
        def betaLoc = dataBuilder.location()
                .withName("Beta Storage")
                .withAddress("200 Beta Way", "Denver", "CO", "80203", "US")
                .atPoint(-104.9850d, 39.7410d)
                .persist()
        String expectedSlug = "community-pantry-${suffix}"
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Community Pantry ${suffix}")
                .withDescription("Weekly pantry sorting, fresh produce packing, and remote dispatch.")
                .withStatus(ACTIVE)
                .withSlug(expectedSlug)
                .withImageUrl("https://cdn.example.org/pantry-${suffix}.jpg")
                .withMinAge(14)
                .withMaxGroupSize(12)
                .withPhysicalDemand(PhysicalDemand.MODERATE)
                .withPreparationNotes("Wear closed-toe shoes.")
                .withContribution(ContributionType.IN_PERSON, AvailabilityUnit.SPOT, "Box Packer", "Sort and pack produce boxes")
                .withContribution(ContributionType.DONATION, AvailabilityUnit.ITEM, "Reusable Bags", "Clean tote bags")
                .atLocation(betaLoc)
                .atLocation(alphaLoc)
                .persist()

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC)
        def pastPhysicalShift = dataBuilder.shift()
                .forProject(project)
                .atLocation(alphaLoc)
                .withTimes(now.minusDays(2), now.minusDays(2).plusHours(2))
                .withCapacity(6)
                .persist()
        def futurePhysicalShift = dataBuilder.shift()
                .forProject(project)
                .atLocation(alphaLoc)
                .withTimes(now.plusDays(2), now.plusDays(2).plusHours(3))
                .withCapacity(4)
                .persist()
        def slotOneId = dataBuilder.addShiftSlot(
                futurePhysicalShift.id(),
                now.plusDays(2),
                now.plusDays(2).plusHours(1),
                "Morning Slot",
                3,
                ContributionType.IN_PERSON
        )
        def slotTwoId = dataBuilder.addShiftSlot(
                futurePhysicalShift.id(),
                now.plusDays(2).plusHours(1),
                now.plusDays(2).plusHours(3),
                "Open Slot",
                null,
                ContributionType.IN_PERSON
        )
        dataBuilder.addShiftSignup(futurePhysicalShift, dataBuilder.user().asStandardUser().persist(), "REGISTERED", slotOneId)
        dataBuilder.addShiftSignup(futurePhysicalShift, dataBuilder.user().asStandardUser().persist(), "ATTENDED")
        dataBuilder.addShiftSignup(futurePhysicalShift, dataBuilder.user().asStandardUser().persist(), "CANCELLED", slotOneId)

        def pastVirtualShift = dataBuilder.shift()
                .forProject(project)
                .asVirtual()
                .withTimes(now.minusDays(1), now.minusDays(1).plusHours(2))
                .withCapacity(10)
                .persist()
        def futureVirtualShift = dataBuilder.shift()
                .forProject(project)
                .asVirtual()
                .withTimes(now.plusDays(3), now.plusDays(3).plusHours(2))
                .withCapacity(8)
                .persist()

        when: "requesting GET /projects/{id}/detail with and without upcomingOnly"
        def allResp = client.exchange(HttpRequest.GET("/projects/${project.id()}/detail"), ProjectDetailView)
        def upcomingResp = client.exchange(HttpRequest.GET("/projects/${project.id()}/detail?upcomingOnly=true"), ProjectDetailView)

        then: "full detail view is returned and upcomingOnly filters ended shifts"
        verifyAll(allResp.body()) {
            allResp.status == HttpStatus.OK
            id() == project.id()
            title() == project.title()
            description() == project.description()
            projectType() == STANDARD
            status() == ACTIVE
            slug() == expectedSlug
            imageUrl() == "https://cdn.example.org/pantry-${suffix}.jpg"
            canonicalPath() == "/projects/${project.id()}/${expectedSlug}"
            organization() != null
            organization().id() == org.id()
            organization().name() == org.name()
            organization().websiteUrl() == "https://detail-org-${suffix}.example.org"
            organization().logoUrl() == "https://cdn.example.org/detail-org-logo-${suffix}.png"
            minAge() == 14
            maxGroupSize() == 12
            physicalDemand() == PhysicalDemand.MODERATE
            preparationNotes() == "Wear closed-toe shoes."
            createdAt() != null
            contributions().size() == 2
            contributions()*.contributionType() as Set == [ContributionType.IN_PERSON, ContributionType.DONATION] as Set
            contributions()*.title() as Set == ["Box Packer", "Reusable Bags"] as Set
            locations().size() == 2
            locations()[0].id() == alphaLoc.id()
            locations()[0].name() == "Alpha Pantry"
            locations()[0].accessibilityNotes() == "Ground floor ramp access."
            locations()[0].shifts()*.id() == [pastPhysicalShift.id(), futurePhysicalShift.id()]
            locations()[0].shifts()[1].remainingSpots() == 2
            locations()[0].shifts()[1].slots().size() == 2
            locations()[0].shifts()[1].slots()*.id() == [slotOneId, slotTwoId]
            locations()[0].shifts()[1].slots()[0].remainingSpots() == 2
            locations()[0].shifts()[1].slots()[1].remainingSpots() == null
            locations()[1].id() == betaLoc.id()
            locations()[1].shifts().isEmpty()
            virtualShifts()*.id() == [pastVirtualShift.id(), futureVirtualShift.id()]
        }
        verifyAll(upcomingResp.body()) {
            upcomingResp.status == HttpStatus.OK
            locations()[0].shifts()*.id() == [futurePhysicalShift.id()]
            virtualShifts()*.id() == [futureVirtualShift.id()]
        }
    }

    def "DETAIL | anonymous GET /projects/{id}/detail omits slug from canonicalPath when slug is null"() {
        given: "an active project with no slug, contributions, or locations"
        def project = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Slugless Detail ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Active project without a slug for canonicalPath verification.")
                .withStatus(ACTIVE)
                .withSlug(null)
                .persist()

        when: "an anonymous visitor requests GET /projects/{id}/detail"
        def response = client.exchange(HttpRequest.GET("/projects/${project.id()}/detail"), ProjectDetailView)

        then: "canonicalPath falls back to /projects/{id} and lists default to empty"
        verifyAll(response.body()) {
            response.status == HttpStatus.OK
            id() == project.id()
            slug() == null
            canonicalPath() == "/projects/${project.id()}"
            organization() != null
            organization().logoUrl() == null
            contributions().isEmpty()
            locations().isEmpty()
            virtualShifts().isEmpty()
        }
    }

    def "DETAIL | anonymous GET /projects/slug/{slug} matches exact and mixed-case slugs and filters upcomingOnly"() {
        given: "an active project with a slug, location, and past and upcoming shifts"
        String suffix = UUID.randomUUID().toString().take(8)
        String expectedSlug = "river-cleanup-${suffix}"
        def org = dataBuilder.organization()
                .withName("River Cleanup Org ${suffix}")
                .withWebsiteUrl("https://river-org-${suffix}.example.org")
                .withLogoUrl("https://cdn.example.org/river-org-logo-${suffix}.png")
                .asPublic()
                .verified()
                .persist()
        def location = dataBuilder.location()
                .withName("River Trailhead")
                .withAddress("400 River Rd", "Denver", "CO", "80202", "US")
                .withTimezone("America/Denver")
                .atPoint(-104.9903d, 39.7392d)
                .persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("River Cleanup ${suffix}")
                .withDescription("Clean trash and invasive weeds along the riverfront path.")
                .withStatus(ACTIVE)
                .withSlug(expectedSlug)
                .withContribution(ContributionType.IN_PERSON, AvailabilityUnit.SPOT, "Trail Crew", "Trash pickup")
                .atLocation(location)
                .persist()

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC)
        def pastShift = dataBuilder.shift()
                .forProject(project)
                .atLocation(location)
                .withTimes(now.minusDays(2), now.minusDays(2).plusHours(2))
                .withCapacity(5)
                .persist()
        def futureShift = dataBuilder.shift()
                .forProject(project)
                .atLocation(location)
                .withTimes(now.plusDays(2), now.plusDays(2).plusHours(2))
                .withCapacity(5)
                .persist()
        def virtualDenverShift = dataBuilder.shift()
                .forProject(project)
                .asVirtual()
                .withTimezone("America/Denver")
                .withTimes(now.plusDays(3), now.plusDays(3).plusHours(2))
                .withCapacity(5)
                .persist()
        def virtualUtcShift = dataBuilder.shift()
                .forProject(project)
                .asVirtual()
                .withTimes(now.plusDays(4), now.plusDays(4).plusHours(2))
                .withCapacity(5)
                .persist()

        when: "requesting by id detail, exact slug, uppercase slug, and upcomingOnly=true"
        def detailResp = client.exchange(HttpRequest.GET("/projects/${project.id()}/detail"), ProjectDetailView)
        def exactResp = client.exchange(HttpRequest.GET("/projects/slug/${expectedSlug}"), ProjectDetailView)
        def upperResp = client.exchange(HttpRequest.GET("/projects/slug/${expectedSlug.toUpperCase(Locale.ROOT)}"), ProjectDetailView)
        def upcomingResp = client.exchange(
                HttpRequest.GET("/projects/slug/${expectedSlug.toUpperCase(Locale.ROOT)}?upcomingOnly=true"),
                ProjectDetailView
        )

        then: "all requests resolve to the same project with case-insensitive matching, timezones, and upcoming filtering"
        verifyAll(detailResp.body()) {
            detailResp.status == HttpStatus.OK
            id() == project.id()
            locations()[0].shifts()*.timezone() == ["America/Denver", "America/Denver"]
            virtualShifts()*.id() == [virtualDenverShift.id(), virtualUtcShift.id()]
            virtualShifts()*.timezone() == ["America/Denver", "UTC"]
        }
        verifyAll(exactResp.body()) {
            exactResp.status == HttpStatus.OK
            id() == project.id()
            slug() == expectedSlug
            canonicalPath() == "/projects/${project.id()}/${expectedSlug}"
            organization() != null
            organization().id() == org.id()
            organization().websiteUrl() == "https://river-org-${suffix}.example.org"
            organization().logoUrl() == "https://cdn.example.org/river-org-logo-${suffix}.png"
            contributions().size() == 1
            locations().size() == 1
            locations()[0].shifts()*.id() == [pastShift.id(), futureShift.id()]
            locations()[0].shifts()*.timezone() == ["America/Denver", "America/Denver"]
            virtualShifts()*.id() == [virtualDenverShift.id(), virtualUtcShift.id()]
            virtualShifts()*.timezone() == ["America/Denver", "UTC"]
        }
        verifyAll(upperResp.body()) {
            upperResp.status == HttpStatus.OK
            id() == project.id()
            slug() == expectedSlug
            locations()[0].shifts()*.id() == [pastShift.id(), futureShift.id()]
        }
        verifyAll(upcomingResp.body()) {
            upcomingResp.status == HttpStatus.OK
            id() == project.id()
            locations()[0].shifts()*.id() == [futureShift.id()]
            locations()[0].shifts()*.timezone() == ["America/Denver"]
            virtualShifts()*.id() == [virtualDenverShift.id(), virtualUtcShift.id()]
            virtualShifts()*.timezone() == ["America/Denver", "UTC"]
        }
    }

    @Unroll
    def "DETAIL | anonymous GET #endpointType returns 404 for #scenario"(String endpointType, String scenario) {
        given: "a target path matching #scenario"
        String path = switch (scenario) {
            case "missing id" -> "/projects/${UUID.randomUUID()}/detail"
            case "soft-deleted project id" -> {
                def deleted = dataBuilder.project()
                        .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                        .withTitle("Deleted Detail Proj ${UUID.randomUUID().toString().take(8)}")
                        .withDescription("Soft-deleted project whose detail must return 404.")
                        .withStatus(ACTIVE)
                        .deleted()
                        .persist()
                yield "/projects/${deleted.id()}/detail"
            }
            case "unknown slug" -> "/projects/slug/does-not-exist-${UUID.randomUUID().toString().take(8)}"
            case "soft-deleted project slug" -> {
                String deletedSlug = "deleted-slug-${UUID.randomUUID().toString().take(8)}"
                dataBuilder.project()
                        .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                        .withTitle("Deleted Slug Proj ${UUID.randomUUID().toString().take(8)}")
                        .withDescription("Soft-deleted project whose slug must return 404.")
                        .withStatus(ACTIVE)
                        .withSlug(deletedSlug)
                        .deleted()
                        .persist()
                yield "/projects/slug/${deletedSlug}"
            }
            default -> throw new IllegalArgumentException(scenario)
        }

        when: "an anonymous visitor requests GET #path"
        client.exchange(HttpRequest.GET(path), ProjectDetailView)

        then: "404 NOT_FOUND is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.NOT_FOUND

        where:
        endpointType            | scenario
        "/projects/{id}/detail" | "missing id"
        "/projects/{id}/detail" | "soft-deleted project id"
        "/projects/slug/{slug}" | "unknown slug"
        "/projects/slug/{slug}" | "soft-deleted project slug"
    }

    @Unroll
    def "DETAIL | enforces visibility and authorization on #endpointType for draft and private-org projects"(String endpointType) {
        given: "a draft project under a public org and an active project under a private org with an org manager"
        String suffix = UUID.randomUUID().toString().take(8)
        def draftProject = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Draft Detail Proj ${suffix}")
                .withDescription("Draft project visible only to authorized members and admins.")
                .withStatus(DRAFT)
                .withSlug("draft-detail-${suffix}")
                .persist()

        def privateOrg = persistRestrictedOrg("private")
        def privateManager = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgManager(privateManager, privateOrg).persist()
        def privateProject = dataBuilder.project()
                .forOrg(privateOrg)
                .withTitle("Private Detail Proj ${suffix}")
                .withDescription("Active project under a private org for detail visibility checks.")
                .withStatus(ACTIVE)
                .withSlug("private-detail-${suffix}")
                .persist()

        String draftPath = endpointType == "id detail"
                ? "/projects/${draftProject.id()}/detail"
                : "/projects/slug/${draftProject.slug()}"
        String privatePath = endpointType == "id detail"
                ? "/projects/${privateProject.id()}/detail"
                : "/projects/slug/${privateProject.slug()}"

        when: "an anonymous visitor requests the draft project"
        client.exchange(HttpRequest.GET(draftPath), ProjectDetailView)

        then: "404 NOT_FOUND is returned"
        def anonDraftEx = thrown(HttpClientResponseException)
        anonDraftEx.status == HttpStatus.NOT_FOUND

        when: "an anonymous visitor requests the private-org project"
        client.exchange(HttpRequest.GET(privatePath), ProjectDetailView)

        then: "404 NOT_FOUND is returned"
        def anonPrivateEx = thrown(HttpClientResponseException)
        anonPrivateEx.status == HttpStatus.NOT_FOUND

        when: "an unauthorized authenticated user requests the draft project"
        client.exchange(asVolunteer(HttpRequest.GET(draftPath), TestPersonas.VICTOR_VOLUNTEER), ProjectDetailView)

        then: "404 NOT_FOUND is returned"
        def userDraftEx = thrown(HttpClientResponseException)
        userDraftEx.status == HttpStatus.NOT_FOUND

        when: "an unauthorized authenticated user requests the private-org project"
        client.exchange(asVolunteer(HttpRequest.GET(privatePath), TestPersonas.VICTOR_VOLUNTEER), ProjectDetailView)

        then: "404 NOT_FOUND is returned"
        def userPrivateEx = thrown(HttpClientResponseException)
        userPrivateEx.status == HttpStatus.NOT_FOUND

        when: "the owning org manager requests their draft project and private-org manager requests their private project"
        def draftManagerResp = client.exchange(
                asOrgManager(HttpRequest.GET(draftPath), TestPersonas.LAURA_LOCAL_MANAGER),
                ProjectDetailView
        )
        def privateManagerResp = client.exchange(
                authenticated(HttpRequest.GET(privatePath), privateManager.id().toString(), [privateManager.role().name()]),
                ProjectDetailView
        )

        then: "200 OK is returned for both managers"
        verifyAll(draftManagerResp.body()) {
            draftManagerResp.status == HttpStatus.OK
            id() == draftProject.id()
            status() == DRAFT
        }
        verifyAll(privateManagerResp.body()) {
            privateManagerResp.status == HttpStatus.OK
            id() == privateProject.id()
            organization().id() == privateOrg.id()
        }

        where:
        endpointType << ["id detail", "slug"]
    }

    private String resolveDetailEndpointPath(String endpoint, UUID id, String slug) {
        return switch (endpoint) {
            case "locations" -> "/projects/${id}/locations"
            case "detail" -> "/projects/${id}/detail"
            case "slug" -> "/projects/slug/${slug}"
            default -> throw new IllegalArgumentException("Unknown endpoint: ${endpoint}")
        }
    }

    private Map<String, Object> persistDetailTargetForState(String projectState) {
        if (projectState == "NON_EXISTENT") {
            return [id: UUID.randomUUID(), slug: "missing-slug-${UUID.randomUUID()}"]
        }
        String slug = "vis-detail-${projectState.toLowerCase()}-${UUID.randomUUID().toString().take(8)}"
        Project saved = persistProjectForVisibilityState(projectState, slug)
        return [id: saved.id(), slug: saved.slug()]
    }

    @Unroll
    def "DETAIL | #callerKey gets 404 with uniform body on #endpoint for #projectState project"() {
        given: "a missing baseline and a target project in state #projectState"
        UUID missingId = UUID.randomUUID()
        String missingSlug = "missing-slug-${UUID.randomUUID()}"
        String missingPath = resolveDetailEndpointPath(endpoint, missingId, missingSlug)
        String missingBody = fetchNotFoundBody(
                requestForVisibilityCaller(missingPath, callerKey),
                String,
                [(missingId.toString()): "<ID>", (missingSlug): "<SLUG>"]
        )
        Map target = persistDetailTargetForState(projectState)
        String targetPath = resolveDetailEndpointPath(endpoint, target.id as UUID, target.slug as String)

        when: "the caller requests #endpoint"
        client.exchange(requestForVisibilityCaller(targetPath, callerKey), Map)

        then: "404 Not Found is returned with the same body as a missing project"
        def ex = thrown(HttpClientResponseException)
        verifyAll {
            ex.status == HttpStatus.NOT_FOUND
            normalizeErrorBody(
                    ex.response.getBody(String).orElse(""),
                    [((target.id as UUID).toString()): "<ID>", (target.slug as String): "<SLUG>"]
            ) == missingBody
        }

        where:
        [endpoint, projectState, callerKey] << [
                ["locations", "detail", "slug"],
                [
                        "DRAFT", "PENDING", "PENDING_UPDATE", "FLAGGED", "REJECTED",
                        "SOFT_DELETED", "NON_EXISTENT", "RESTRICTED_ORG_PRIVATE",
                        "RESTRICTED_ORG_UNVERIFIED", "RESTRICTED_ORG_EXPIRED", "PERSONAL_WORKSPACE"
                ],
                ["anonymous", "VICTOR_VOLUNTEER", "URSULA_UTAH_ADMIN", "ETHAN_SIBLING_DIRECTOR"]
        ].combinations()
    }

    @Unroll
    def "DETAIL | allows #authorizedRole to view #endpoint of a draft project under a private org"() {
        given: "a private draft project in a covering region and an authorized viewer"
        String slug = "auth-detail-${UUID.randomUUID().toString().take(8)}"
        def ctx = persistPrivateDraftProjectWithLocation(slug)
        Project project = ctx.project as Project
        String path = resolveDetailEndpointPath(endpoint, project.id(), slug)
        def authedReq = requestForAuthorizedProjectRole(path, authorizedRole, ctx)

        when: "requesting #endpoint"
        def response = client.exchange(authedReq, Map)

        then: "200 OK is returned"
        response.status == HttpStatus.OK

        where:
        [endpoint, authorizedRole] << [
                ["locations", "detail", "slug"],
                [
                        "GLOBAL_ADMIN", "ORG_ADMIN", "ORG_MANAGER", "ORG_MEMBER",
                        "PROJECT_SPONSOR", "COVERING_REGION_DIRECTOR", "COVERING_REGION_AGENT"
                ]
        ].combinations()
    }

    @Unroll
    def "DETAIL | soft-deleted user receives 401 UNAUTHORIZED uniformly on #endpoint for #projectScenario project"() {
        given: "a soft-deleted user and a target project"
        User deletedUser = dataBuilder.user().asStandardUser().withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC)).persist()
        UUID targetId
        String targetSlug
        if (projectScenario == "blank") {
            targetId = null
            targetSlug = "   "
        } else if (projectScenario == "missing") {
            targetId = UUID.randomUUID()
            targetSlug = "missing-slug-${UUID.randomUUID()}"
        } else {
            def org = projectScenario == "activePublic"
                    ? dataBuilder.organization().asPublic().verified().persist()
                    : dataBuilder.organization().asPrivate().unverified().persist()
            targetSlug = "deleted-user-${projectScenario.toLowerCase()}-${UUID.randomUUID().toString().take(8)}"
            def proj = dataBuilder.project()
                    .forOrg(org)
                    .withSlug(targetSlug)
                    .withStatus(projectScenario == "activePublic" ? ACTIVE : DRAFT)
                    .persist()
            targetId = proj.id()
        }
        def principal = createPrincipal(deletedUser.id())

        when: "the soft-deleted user calls #endpoint directly on ProjectController"
        switch (endpoint) {
            case "locations" -> projectController.getProjectLocations(targetId, false, principal)
            case "detail" -> projectController.getProjectDetail(targetId, false, principal)
            case "slug" -> projectController.getProjectDetailBySlug(targetSlug, false, principal)
        }

        then: "401 Unauthorized is returned"
        def ex = thrown(HttpStatusException)
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        [endpoint, projectScenario] << (
                [["locations", "detail", "slug"], ["activePublic", "draftHidden", "missing"]].combinations()
                + [["slug", "blank"]]
        )
    }
}
