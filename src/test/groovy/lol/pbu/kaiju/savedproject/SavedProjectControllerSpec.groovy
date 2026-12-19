package lol.pbu.kaiju.savedproject

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.uri.UriBuilder
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.project.AvailabilityUnit
import lol.pbu.kaiju.project.ContributionType
import lol.pbu.kaiju.project.PhysicalDemand
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.project.ProjectType
import lol.pbu.kaiju.shift.Shift
import lol.pbu.kaiju.user.User
import spock.lang.Unroll

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

@MicronautTest(transactional = false)
class SavedProjectControllerSpec extends BaseControllerSpec {

    private Map createSavedProjectFixture(Map opts = [:]) {
        String suffix = UUID.randomUUID().toString().take(8)
        String orgMode = opts.orgMode as String
        ProjectStatus status = (opts.status ?: ProjectStatus.ACTIVE) as ProjectStatus
        ProjectType projectType = (opts.projectType ?: ProjectType.STANDARD) as ProjectType
        boolean withLocation = opts.containsKey("withLocation") ? opts.withLocation as boolean : true
        boolean withUpcomingShift = opts.containsKey("withUpcomingShift") ? opts.withUpcomingShift as boolean : false
        boolean withOngoingShift = opts.containsKey("withOngoingShift") ? opts.withOngoingShift as boolean : false
        boolean withPastShift = opts.containsKey("withPastShift") ? opts.withPastShift as boolean : false
        boolean isVirtual = opts.containsKey("isVirtual") ? opts.isVirtual as boolean : false
        Integer shiftCapacity = opts.containsKey("shiftCapacity") ? opts.shiftCapacity as Integer : 10
        String city = (opts.city ?: "Denver") as String
        String timezone = opts.containsKey("timezone") ? opts.timezone as String : "America/Denver"

        def orgBuilder = dataBuilder.organization()
                .withName("Saved Org ${suffix}")
                .withWebsiteUrl("https://saved-${suffix}.example.org")
                .asPublic()
                .verified()
        if (orgMode != null) {
            orgBuilder.withRestrictedMode(orgMode)
        }
        Organization org = orgBuilder.persist()

        Location location = withLocation ? dataBuilder.location()
                .withName(opts.locationName ?: "Saved Site ${suffix}")
                .withAddress("100 Civic Way", city, "CO", "80202", "US")
                .withTimezone(timezone)
                .persist() : null

        def projectBuilder = dataBuilder.project()
                .forOrg(org)
                .withTitle(opts.title ?: "Saved Project ${suffix}")
                .withSlug(opts.slug ?: "saved-proj-${suffix}")
                .withImageUrl("https://example.org/saved-${suffix}.png")
                .withDescription("Project for saved projects controller tests.")
                .withType(projectType)
                .withStatus(status)
                .withMinAge(16)
                .withMaxGroupSize(6)
                .withPhysicalDemand(PhysicalDemand.MODERATE)
                .withContribution(ContributionType.IN_PERSON, AvailabilityUnit.SPOT, "Helper", "Help on site")
        if (location != null) {
            projectBuilder.atLocation(location)
        }
        Project project = projectBuilder.persist()

        Shift shift = null
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
        if (withUpcomingShift || withOngoingShift || withPastShift) {
            OffsetDateTime start
            OffsetDateTime end
            if (withPastShift) {
                start = now.minusDays(2)
                end = start.plusHours(3)
            } else if (withOngoingShift) {
                start = now.minusHours(1)
                end = now.plusHours(2)
            } else {
                start = now.plusDays(2)
                end = start.plusHours(3)
            }
            def shiftBuilder = dataBuilder.shift()
                    .forProject(project)
                    .withTimes(start, end)
                    .withCapacity(shiftCapacity)
            if (isVirtual || location == null) {
                shiftBuilder.asVirtual()
            } else {
                shiftBuilder.atLocation(location)
            }
            shift = shiftBuilder.persist()
        }

        return [org: org, location: location, project: project, shift: shift]
    }

    private HttpResponse<?> putSave(Object projectId, User caller) {
        MutableHttpRequest<?> request = HttpRequest.PUT("/users/me/saved-projects/${projectId}", null)
        if (caller != null) {
            asStandardUser(request, caller.id().toString())
        }
        return client.exchange(request)
    }

    private HttpResponse<?> deleteSave(Object projectId, User caller) {
        MutableHttpRequest<?> request = HttpRequest.DELETE("/users/me/saved-projects/${projectId}")
        if (caller != null) {
            asStandardUser(request, caller.id().toString())
        }
        return client.exchange(request)
    }

    private HttpResponse<Map> getSaved(Map query = [:], User caller) {
        UriBuilder builder = UriBuilder.of("/users/me/saved-projects")
        if (query.page != null) {
            builder.queryParam("page", query.page)
        }
        if (query.size != null) {
            builder.queryParam("size", query.size)
        }
        if (query.sort != null) {
            builder.queryParam("sort", query.sort)
        }
        if (query.mode != null) {
            builder.queryParam("mode", query.mode)
        }
        MutableHttpRequest<?> request = HttpRequest.GET(builder.build().toString())
        if (caller != null) {
            asStandardUser(request, caller.id().toString())
        }
        return client.exchange(request, Map)
    }

    private void updateSavedAt(UUID userId, UUID projectId, OffsetDateTime createdAt) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement("UPDATE saved_projects SET created_at = ? WHERE user_id = ? AND project_id = ?")) {
            stmt.setObject(1, createdAt)
            stmt.setObject(2, userId)
            stmt.setObject(3, projectId)
            stmt.executeUpdate()
        }
    }

    private void softDeleteProject(UUID projectId) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement("UPDATE projects SET deleted_at = NOW() WHERE id = ?")) {
            stmt.setObject(1, projectId)
            stmt.executeUpdate()
        }
    }

    private void updateOrgVisibility(UUID orgId, String mode) {
        String sql = switch (mode) {
            case "private" -> "UPDATE organizations SET is_public = FALSE WHERE id = ?"
            case "unverified" -> "UPDATE organizations SET verification_status = 'UNVERIFIED' WHERE id = ?"
            default -> throw new IllegalArgumentException("Unsupported mode: ${mode}")
        }
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setObject(1, orgId)
            stmt.executeUpdate()
        }
    }

    private int countSavedRows(UUID userId, UUID projectId) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement("SELECT COUNT(*) FROM saved_projects WHERE user_id = ? AND project_id = ?")) {
            stmt.setObject(1, userId)
            stmt.setObject(2, projectId)
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0
            }
        }
    }

    @Unroll
    def "rejects unauthenticated #method on saved projects with 401"() {
        given: "a random project ID"
        UUID projectId = UUID.randomUUID()

        when: "calling #method without authentication"
        switch (method) {
            case "GET":
                getSaved([:], null)
                break
            case "PUT":
                putSave(projectId, null)
                break
            case "DELETE":
                deleteSave(projectId, null)
                break
        }

        then: "401 Unauthorized is returned"
        HttpClientResponseException ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        method << ["GET", "PUT", "DELETE"]
    }

    @Unroll
    def "rejects soft-deleted user on #method saved projects with 401"() {
        given: "a soft-deleted user and an active public project"
        User deletedUser = dataBuilder.user()
                .asStandardUser()
                .withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC))
                .persist()
        Project project = createSavedProjectFixture().project as Project

        when: "the soft-deleted user calls #method"
        switch (method) {
            case "GET":
                getSaved([:], deletedUser)
                break
            case "PUT":
                putSave(project.id(), deletedUser)
                break
            case "DELETE":
                deleteSave(project.id(), deletedUser)
                break
        }

        then: "401 Unauthorized is returned"
        HttpClientResponseException ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        method << ["GET", "PUT", "DELETE"]
    }

    def "PUT saves a publicly visible project idempotently and appears once in GET"() {
        given: "a signed-in volunteer and a publicly visible project"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        Project project = createSavedProjectFixture(withUpcomingShift: true).project as Project

        when: "saving the same project twice"
        HttpResponse<?> first = putSave(project.id(), volunteer)
        HttpResponse<?> second = putSave(project.id(), volunteer)
        HttpResponse<Map> listResponse = getSaved([:], volunteer)

        then: "both PUT calls return 204 and GET lists the project once"
        Map body = listResponse.body()
        verifyAll {
            first.status == HttpStatus.NO_CONTENT
            second.status == HttpStatus.NO_CONTENT
            listResponse.status == HttpStatus.OK
            body.totalSize == 1
            body.content.size() == 1
            body.content[0].projectId == project.id().toString()
        }
    }

    def "DELETE removes a saved project and stays idempotent when absent"() {
        given: "a volunteer with one saved project"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        Project project = createSavedProjectFixture().project as Project
        putSave(project.id(), volunteer)

        when: "deleting the saved project, deleting it again, and deleting an unknown project ID"
        HttpResponse<?> firstDelete = deleteSave(project.id(), volunteer)
        HttpResponse<?> secondDelete = deleteSave(project.id(), volunteer)
        HttpResponse<?> missingDelete = deleteSave(UUID.randomUUID(), volunteer)
        HttpResponse<Map> listResponse = getSaved([:], volunteer)

        then: "all DELETE calls return 204 and no saved projects remain"
        verifyAll {
            firstDelete.status == HttpStatus.NO_CONTENT
            secondDelete.status == HttpStatus.NO_CONTENT
            missingDelete.status == HttpStatus.NO_CONTENT
            listResponse.body().totalSize == 0
            listResponse.body().content.isEmpty()
            countSavedRows(volunteer.id(), project.id()) == 0
        }
    }

    @Unroll
    def "DELETE returns 204 and removes saved row after project is #scenario"() {
        given: "a saved active project that is later hidden"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        Project project = createSavedProjectFixture().project as Project
        putSave(project.id(), volunteer)
        assert countSavedRows(volunteer.id(), project.id()) == 1

        and: "the project becomes #scenario"
        if (scenario == "soft-deleted") {
            softDeleteProject(project.id())
        } else {
            dataBuilder.updateProjectStatus(project.id(), ProjectStatus.DRAFT)
        }

        when: "the volunteer unsaves the project"
        HttpResponse<?> response = deleteSave(project.id(), volunteer)

        then: "204 No Content is returned and the saved_projects row is deleted"
        verifyAll {
            response.status == HttpStatus.NO_CONTENT
            countSavedRows(volunteer.id(), project.id()) == 0
        }

        where:
        scenario << ["soft-deleted", "unpublished to DRAFT"]
    }

    @Unroll
    def "PUT returns 404 when saving #scenario"() {
        given: "a volunteer and a target project ID matching #scenario"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        UUID targetProjectId
        if (scenario == "missing project") {
            targetProjectId = UUID.randomUUID()
        } else if (scenario == "soft-deleted project") {
            Project deleted = createSavedProjectFixture().project as Project
            softDeleteProject(deleted.id())
            targetProjectId = deleted.id()
        } else {
            targetProjectId = (createSavedProjectFixture(fixtureOpts).project as Project).id()
        }

        when: "attempting to save the project"
        putSave(targetProjectId, volunteer)

        then: "404 Not Found is returned"
        HttpClientResponseException ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.NOT_FOUND

        where:
        scenario                  | fixtureOpts
        "missing project"         | [:]
        "soft-deleted project"    | [:]
        "DRAFT project"           | [status: ProjectStatus.DRAFT]
        "PENDING project"         | [status: ProjectStatus.PENDING]
        "private organization"    | [orgMode: "private"]
        "unverified organization" | [orgMode: "unverified"]
        "pending_review org"      | [orgMode: "pending_review"]
        "suspended organization"  | [orgMode: "suspended"]
        "revoked organization"    | [orgMode: "revoked"]
        "expired organization"    | [orgMode: "expired"]
    }

    @Unroll
    def "PUT returns 404 for #scenario even when caller is org admin"() {
        given: "an org admin for an organization with a hidden project"
        User orgAdmin = dataBuilder.user().asStandardUser().persist()
        Map ctx = createSavedProjectFixture(fixtureOpts)
        Organization org = ctx.org as Organization
        Project project = ctx.project as Project
        dataBuilder.organizationUser().asOrgAdmin(orgAdmin, org).persist()

        when: "the org admin attempts to save their org's hidden project"
        putSave(project.id(), orgAdmin)

        then: "404 Not Found is returned"
        HttpClientResponseException ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.NOT_FOUND

        where:
        scenario                  | fixtureOpts
        "DRAFT project"           | [status: ProjectStatus.DRAFT]
        "private organization"    | [orgMode: "private"]
        "unverified organization" | [orgMode: "unverified"]
    }

    @Unroll
    def "saved project drops out of GET after becoming #scenario"() {
        given: "a volunteer who saved an active public project"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        Map ctx = createSavedProjectFixture()
        Organization org = ctx.org as Organization
        Project project = ctx.project as Project
        putSave(project.id(), volunteer)
        assert getSaved([:], volunteer).body().totalSize == 1

        when: "the project becomes #scenario and the volunteer lists saved projects"
        switch (scenario) {
            case "DRAFT":
                dataBuilder.updateProjectStatus(project.id(), ProjectStatus.DRAFT)
                break
            case "soft-deleted":
                softDeleteProject(project.id())
                break
            case "private org":
                updateOrgVisibility(org.id(), "private")
                break
            case "unverified org":
                updateOrgVisibility(org.id(), "unverified")
                break
        }
        HttpResponse<Map> listResponse = getSaved([:], volunteer)

        then: "the project no longer appears in GET /users/me/saved-projects"
        verifyAll {
            listResponse.status == HttpStatus.OK
            listResponse.body().totalSize == 0
            listResponse.body().content.isEmpty()
        }

        where:
        scenario << ["DRAFT", "soft-deleted", "private org", "unverified org"]
    }

    @Unroll
    def "GET returns card for #scenario project with no upcoming shifts"() {
        given: "a volunteer who saved a #scenario project"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        Map ctx = createSavedProjectFixture(fixtureOpts)
        Project project = ctx.project as Project
        Location location = ctx.location as Location
        putSave(project.id(), volunteer)

        when: "listing saved projects"
        HttpResponse<Map> listResponse = getSaved([:], volunteer)
        Map card = listResponse.body().content[0] as Map

        then: "the card is returned with expected location fallback and null shift fields"
        verifyAll(card) {
            listResponse.status == HttpStatus.OK
            listResponse.body().totalSize == 1
            projectId == project.id().toString()
            projectTitle == project.title()
            locationId == (location != null ? location.id().toString() : null)
            locationName == (location != null ? location.name() : null)
            locationCity == (location != null ? location.city() : null)
            locationTimezone == (location != null ? location.timezone() : null)
            nextShiftId == null
            nextShiftStart == null
            nextShiftEnd == null
            nextShiftCapacity == null
            remainingSpots == null
            totalLocationCount == (location != null ? 1 : 0)
            upcomingShiftCount == 0
        }

        where:
        scenario     | fixtureOpts
        "OPEN_DOOR"  | [projectType: ProjectType.OPEN_DOOR, withLocation: true, withUpcomingShift: false]
        "REGIONAL"   | [projectType: ProjectType.REGIONAL, withLocation: true, withUpcomingShift: false]
        "virtual"    | [withLocation: false, isVirtual: true, withUpcomingShift: false]
        "past-shift" | [withLocation: true, withPastShift: true]
    }

    def "GET returns null card location when hybrid project's next upcoming shift is virtual"() {
        given: "a volunteer who saved a project with a physical location whose next shift is virtual"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        Map ctx = createSavedProjectFixture(
                withLocation: true,
                withUpcomingShift: true,
                isVirtual: true,
                shiftCapacity: 12
        )
        Project project = ctx.project as Project
        Location location = ctx.location as Location
        Shift shift = ctx.shift as Shift
        assert location != null
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
        dataBuilder.shift()
                .forProject(project)
                .atLocation(location)
                .withTimes(now.plusDays(4), now.plusDays(4).plusHours(2))
                .withCapacity(8)
                .persist()
        putSave(project.id(), volunteer)

        when: "listing saved projects"
        HttpResponse<Map> listResponse = getSaved([:], volunteer)
        Map card = listResponse.body().content[0] as Map

        then: "card location fields are null while shift capacity and remaining spots are populated"
        verifyAll(card) {
            listResponse.status == HttpStatus.OK
            listResponse.body().totalSize == 1
            projectId == project.id().toString()
            locationId == null
            locationName == null
            locationCity == null
            locationTimezone == null
            nextShiftId == shift.id().toString()
            nextShiftStart != null
            OffsetDateTime.parse(nextShiftEnd as String).toInstant() == shift.endTime().toInstant()
            nextShiftCapacity == 12
            remainingSpots == 12
            totalLocationCount == 1
            upcomingShiftCount == 1
        }
    }

    def "GET keeps ongoing shift visible on saved project card and excludes ended shift"() {
        given: "a volunteer who saved a project with an ended shift and an ongoing shift"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        Map ctx = createSavedProjectFixture(
                city: "Aurora",
                timezone: "America/Denver",
                withOngoingShift: true,
                shiftCapacity: 9
        )
        Project project = ctx.project as Project
        Location location = ctx.location as Location
        Shift ongoingShift = ctx.shift as Shift
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
        dataBuilder.shift()
                .forProject(project)
                .atLocation(location)
                .withTimes(now.minusDays(2), now.minusDays(2).plusHours(2))
                .withCapacity(5)
                .persist()
        putSave(project.id(), volunteer)

        when: "listing saved projects"
        HttpResponse<Map> listResponse = getSaved([:], volunteer)
        Map card = listResponse.body().content[0] as Map

        then: "the ongoing shift is selected and ended shift is not counted"
        verifyAll(card) {
            listResponse.status == HttpStatus.OK
            listResponse.body().totalSize == 1
            projectId == project.id().toString()
            organization.id == (ctx.org as Organization).id().toString()
            organization.websiteUrl == (ctx.org as Organization).websiteUrl()
            organization.logoUrl == null
            locationId == location.id().toString()
            locationName == location.name()
            locationCity == "Aurora"
            locationTimezone == "America/Denver"
            nextShiftId == ongoingShift.id().toString()
            nextShiftStart != null
            OffsetDateTime.parse(nextShiftEnd as String).toInstant() == ongoingShift.endTime().toInstant()
            nextShiftCapacity == 9
            remainingSpots == 9
            totalLocationCount == 1
            upcomingShiftCount == 1
        }
    }

    def "GET returns single card with earliest shift capacity and remaining spots for multi-location multi-shift project"() {
        given: "a project with two locations, two contributions, two upcoming shifts, and active signups"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        User bookedVolunteer = dataBuilder.user().asVolunteer().persist()
        String suffix = UUID.randomUUID().toString().take(8)
        Organization org = dataBuilder.organization()
                .withName("Multi Org ${suffix}")
                .withWebsiteUrl("https://multi-${suffix}.example.org")
                .withLogoUrl("https://cdn.example.org/multi-org-logo-${suffix}.png")
                .asPublic()
                .verified()
                .persist()
        Location locA = dataBuilder.location()
                .withName("Alpha Center ${suffix}")
                .withAddress("100 First St", "Denver", "CO", "80202", "US")
                .withTimezone("America/Denver")
                .persist()
        Location locB = dataBuilder.location()
                .withName("Beta Center ${suffix}")
                .withAddress("200 Second St", "Chicago", "IL", "60601", "US")
                .withTimezone("America/Chicago")
                .persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Multi Shift Project ${suffix}")
                .withSlug("multi-${suffix}")
                .withImageUrl("https://example.org/multi-${suffix}.png")
                .withDescription("Multi-location and multi-shift project.")
                .withStatus(ProjectStatus.ACTIVE)
                .withMinAge(14)
                .withMaxGroupSize(5)
                .withPhysicalDemand(PhysicalDemand.LOW)
                .withContribution(ContributionType.IN_PERSON, AvailabilityUnit.SPOT, "Greeter", null)
                .withContribution(ContributionType.EVENT_SUPPORT, AvailabilityUnit.HOURS, "Setup", null)
                .atLocations([locA, locB])
                .persist()

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
        dataBuilder.shift()
                .forProject(project)
                .atLocation(locB)
                .withTimes(now.minusDays(2), now.minusDays(2).plusHours(2))
                .withCapacity(6)
                .persist()
        Shift earlierShift = dataBuilder.shift()
                .forProject(project)
                .atLocation(locB)
                .withTimes(now.plusDays(1), now.plusDays(1).plusHours(2))
                .withCapacity(10)
                .persist()
        dataBuilder.shift()
                .forProject(project)
                .atLocation(locB)
                .withTimes(now.plusDays(2), now.plusDays(2).plusHours(2))
                .withCapacity(15)
                .persist()
        dataBuilder.shift()
                .forProject(project)
                .atLocation(locA)
                .withTimes(now.plusDays(4), now.plusDays(4).plusHours(2))
                .withCapacity(20)
                .persist()

        HttpResponse<Map> signupResp = client.exchange(
                asStandardUser(
                        HttpRequest.POST("/shifts/${earlierShift.id()}/signups", [groupSize: 3]),
                        bookedVolunteer.id().toString()
                ),
                Map
        )
        dataBuilder.trackShiftSignup(UUID.fromString(signupResp.body().id as String))
        putSave(project.id(), volunteer)

        when: "listing saved projects"
        HttpResponse<Map> listResponse = getSaved([:], volunteer)
        Map body = listResponse.body()
        Map card = body.content[0] as Map

        then: "exactly one card is returned with the earliest shift details and remaining spots"
        verifyAll(card) {
            listResponse.status == HttpStatus.OK
            body.totalSize == 1
            body.content.size() == 1
            projectId == project.id().toString()
            projectTitle == project.title()
            slug == "multi-${suffix}"
            imageUrl == "https://example.org/multi-${suffix}.png"
            organization.id == org.id().toString()
            organization.name == org.name()
            organization.websiteUrl == "https://multi-${suffix}.example.org"
            organization.logoUrl == "https://cdn.example.org/multi-org-logo-${suffix}.png"
            locationId == locB.id().toString()
            locationName == locB.name()
            locationCity == "Chicago"
            locationTimezone == "America/Chicago"
            nextShiftId == earlierShift.id().toString()
            nextShiftStart != null
            OffsetDateTime.parse(nextShiftEnd as String).toInstant() == earlierShift.endTime().toInstant()
            nextShiftCapacity == 10
            remainingSpots == 7
            totalLocationCount == 2
            upcomingShiftCount == 2
            minAge == 14
            maxGroupSize == 5
            physicalDemand == "LOW"
            (contributions as List).size() == 2
            distanceMeters == null
            latitude == null
            longitude == null
        }
    }

    def "GET paginates newest saved first with ID tie-breaker and caps size above 100 to 100"() {
        given: "a volunteer with four saved projects, two sharing an identical created_at timestamp"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        Project oldestSaved = createSavedProjectFixture(title: "Oldest Saved").project as Project
        Project tiedA = createSavedProjectFixture(title: "Tied A").project as Project
        Project tiedB = createSavedProjectFixture(title: "Tied B").project as Project
        Project newestSaved = createSavedProjectFixture(title: "Newest Saved").project as Project

        [oldestSaved, tiedA, tiedB, newestSaved].each { putSave(it.id(), volunteer) }

        OffsetDateTime baseTime = OffsetDateTime.of(2026, 1, 1, 12, 0, 0, 0, ZoneOffset.UTC)
        updateSavedAt(volunteer.id(), oldestSaved.id(), baseTime)
        updateSavedAt(volunteer.id(), tiedA.id(), baseTime.plusHours(1))
        updateSavedAt(volunteer.id(), tiedB.id(), baseTime.plusHours(1))
        updateSavedAt(volunteer.id(), newestSaved.id(), baseTime.plusHours(2))

        def (Project tiedLowerId, Project tiedHigherId) = [tiedA, tiedB].sort { it.id().toString() }

        when: "requesting page 0 size 2, page 1 size 2, and oversized size 500"
        HttpResponse<Map> page0 = getSaved([page: 0, size: 2], volunteer)
        HttpResponse<Map> page1 = getSaved([page: 1, size: 2], volunteer)
        HttpResponse<Map> oversized = getSaved([page: 0, size: 500], volunteer)

        then: "projects are ordered newest saved first with p.id ASC tie-breaker and size is capped to 100"
        verifyAll {
            page0.status == HttpStatus.OK
            page0.body().totalSize == 4
            page0.body().pageable.number == 0
            page0.body().pageable.size == 2
            page0.body().content*.projectId == [newestSaved.id().toString(), tiedLowerId.id().toString()]
            page1.body().pageable.number == 1
            page1.body().content*.projectId == [tiedHigherId.id().toString(), oldestSaved.id().toString()]
            oversized.body().pageable.size == 100
            oversized.body().content*.projectId == [
                    newestSaved.id().toString(),
                    tiedLowerId.id().toString(),
                    tiedHigherId.id().toString(),
                    oldestSaved.id().toString()
            ]
        }
    }

    def "GET normalizes client sort and mode query parameters over HTTP"() {
        given: "a volunteer with two saved projects ordered deterministically"
        User volunteer = dataBuilder.user().asVolunteer().persist()
        Project olderSaved = createSavedProjectFixture(title: "Alpha Project").project as Project
        Project newerSaved = createSavedProjectFixture(title: "Zulu Project").project as Project
        putSave(olderSaved.id(), volunteer)
        putSave(newerSaved.id(), volunteer)
        OffsetDateTime baseTime = OffsetDateTime.of(2026, 2, 1, 12, 0, 0, 0, ZoneOffset.UTC)
        updateSavedAt(volunteer.id(), olderSaved.id(), baseTime)
        updateSavedAt(volunteer.id(), newerSaved.id(), baseTime.plusHours(1))

        when: "requesting saved projects with client sort and CURSOR_NEXT mode"
        HttpResponse<Map> response = getSaved([sort: "title,asc", mode: "CURSOR_NEXT"], volunteer)

        then: "200 OK is returned with OFFSET mode and newest-saved-first order preserved"
        verifyAll {
            response.status == HttpStatus.OK
            response.body().pageable.mode == "OFFSET"
            response.body().content*.projectId == [newerSaved.id().toString(), olderSaved.id().toString()]
        }
    }

    @Unroll
    def "rejects invalid projectId UUID on #method with 400 Bad Request"() {
        given: "a signed-in volunteer"
        User volunteer = dataBuilder.user().asVolunteer().persist()

        when: "sending a malformed UUID path variable on #method"
        if (method == "PUT") {
            putSave("not-a-uuid", volunteer)
        } else {
            deleteSave("not-a-uuid", volunteer)
        }

        then: "400 Bad Request is returned"
        HttpClientResponseException ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.BAD_REQUEST

        where:
        method << ["PUT", "DELETE"]
    }

    def "saved projects are isolated across users"() {
        given: "two volunteers with distinct saved projects"
        User userA = dataBuilder.user().asVolunteer().persist()
        User userB = dataBuilder.user().asVolunteer().persist()
        Project project1 = createSavedProjectFixture().project as Project
        Project project2 = createSavedProjectFixture().project as Project
        Project project3 = createSavedProjectFixture().project as Project

        putSave(project1.id(), userA)
        putSave(project2.id(), userA)
        putSave(project3.id(), userB)

        when: "user B removes project1 and both users list their saved projects"
        HttpResponse<?> deleteByB = deleteSave(project1.id(), userB)
        HttpResponse<Map> listA = getSaved([:], userA)
        HttpResponse<Map> listB = getSaved([:], userB)

        then: "each user sees only their own saved projects and user B cannot remove user A's save"
        verifyAll {
            deleteByB.status == HttpStatus.NO_CONTENT
            (listA.body().content*.projectId as Set) == [project1.id().toString(), project2.id().toString()] as Set
            listB.body().content*.projectId == [project3.id().toString()]
        }
    }
}
