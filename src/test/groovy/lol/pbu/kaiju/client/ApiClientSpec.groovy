package lol.pbu.kaiju.client

import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.serde.ObjectMapper
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.audit.AdministrativeRegionAuditLog as DomainAdministrativeRegionAuditLog
import lol.pbu.kaiju.audit.AdministrativeRegionAuditLogRepository
import lol.pbu.kaiju.audit.AuditAction as DomainAuditAction
import lol.pbu.kaiju.audit.AuditService
import lol.pbu.kaiju.audit.ProjectAuditLog as DomainProjectAuditLog
import lol.pbu.kaiju.audit.ProjectAuditLogRepository
import lol.pbu.kaiju.audit.RegionAuditAction as DomainRegionAuditAction
import lol.pbu.kaiju.client.api.DefaultApi
import lol.pbu.kaiju.client.model.AdministrativeRegion
import lol.pbu.kaiju.client.model.AdministrativeRegionAuditLog
import lol.pbu.kaiju.client.model.AuditAction
import lol.pbu.kaiju.client.model.AvailabilityUnit
import lol.pbu.kaiju.client.model.ContactRoute
import lol.pbu.kaiju.client.model.ContactRoutingTarget
import lol.pbu.kaiju.client.model.ContributionType
import lol.pbu.kaiju.client.model.Coordinates
import lol.pbu.kaiju.client.model.CreateProjectRequest
import lol.pbu.kaiju.client.model.CreateShiftSignupRequest
import lol.pbu.kaiju.client.model.CreateShiftSlotRequest
import lol.pbu.kaiju.client.model.CreateTagRequest
import lol.pbu.kaiju.client.model.CursorMode
import lol.pbu.kaiju.client.model.CursoredPageAdministrativeRegion
import lol.pbu.kaiju.client.model.CursoredPageAdministrativeRegionAuditLog
import lol.pbu.kaiju.client.model.CursoredPageBoundary
import lol.pbu.kaiju.client.model.CursoredPageLocation
import lol.pbu.kaiju.client.model.CursoredPageOrganization
import lol.pbu.kaiju.client.model.CursoredPageOrganizationAuditLog
import lol.pbu.kaiju.client.model.CursoredPageOrganizationUser
import lol.pbu.kaiju.client.model.CursoredPageProject
import lol.pbu.kaiju.client.model.CursoredPageProjectAuditLog
import lol.pbu.kaiju.client.model.CursoredPageRegionUser
import lol.pbu.kaiju.client.model.CursoredPageShiftView
import lol.pbu.kaiju.client.model.CursoredPageTag
import lol.pbu.kaiju.client.model.CursoredPageUser
import lol.pbu.kaiju.client.model.Location
import lol.pbu.kaiju.client.model.Organization
import lol.pbu.kaiju.client.model.OrganizationUser
import lol.pbu.kaiju.client.model.PageOrganization
import lol.pbu.kaiju.client.model.PagePersonalPlanView
import lol.pbu.kaiju.client.model.PageProjectSearchCard
import lol.pbu.kaiju.client.model.PageRegionSummary
import lol.pbu.kaiju.client.model.Pageable
import lol.pbu.kaiju.client.model.PageableMode
import lol.pbu.kaiju.client.model.PersonalPlanView
import lol.pbu.kaiju.client.model.PhysicalDemand
import lol.pbu.kaiju.client.model.PlanScope
import lol.pbu.kaiju.client.model.Project
import lol.pbu.kaiju.client.model.ProjectAuditLog
import lol.pbu.kaiju.client.model.ProjectBoundaryRequest
import lol.pbu.kaiju.client.model.ProjectContributionRequest
import lol.pbu.kaiju.client.model.ProjectDetailView
import lol.pbu.kaiju.client.model.ProjectLocationsView
import lol.pbu.kaiju.client.model.ProjectSearchCard
import lol.pbu.kaiju.client.model.ProjectSearchSort
import lol.pbu.kaiju.client.model.ProjectStatus
import lol.pbu.kaiju.client.model.ProjectType
import lol.pbu.kaiju.client.model.RegionAuditAction
import lol.pbu.kaiju.client.model.RegionSummary
import lol.pbu.kaiju.client.model.RegionUser
import lol.pbu.kaiju.client.model.RejectProjectRequest
import lol.pbu.kaiju.client.model.ShiftSignupView
import lol.pbu.kaiju.client.model.ShiftSlotView
import lol.pbu.kaiju.client.model.SignupStatus
import lol.pbu.kaiju.client.model.Sort
import lol.pbu.kaiju.client.model.Tag
import lol.pbu.kaiju.client.model.UpdateProjectRequest
import lol.pbu.kaiju.client.model.UpdateShiftSlotRequest
import lol.pbu.kaiju.client.model.UpdateTagRequest
import lol.pbu.kaiju.client.model.UpdateUserRoleRequest
import lol.pbu.kaiju.client.model.User
import lol.pbu.kaiju.client.model.UserRole
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.location.Location as DomainLocation
import lol.pbu.kaiju.project.AvailabilityUnit as DomainAvailabilityUnit
import lol.pbu.kaiju.project.ContributionType as DomainContributionType
import lol.pbu.kaiju.project.PhysicalDemand as DomainPhysicalDemand
import lol.pbu.kaiju.project.ProjectStatus as DomainProjectStatus
import lol.pbu.kaiju.user.User as DomainUser
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime

@MicronautTest(transactional = false)
class ApiClientSpec extends BaseControllerSpec {

    @Inject
    DefaultApi defaultApi

    @Inject
    ClientAuthFilter clientAuthFilter

    @Inject
    AuditService auditService

    @Inject
    ProjectAuditLogRepository projectAuditLogRepository

    @Inject
    AdministrativeRegionAuditLogRepository administrativeRegionAuditLogRepository

    @Inject
    ObjectMapper objectMapper

    protected void loginAs(TestPersonas.Persona persona) {
        Map<String, Object> claims = [
                "sub"               : persona.id.toString(),
                "email"             : persona.email,
                "preferred_username": persona.displayName,
                "email_verified"    : true,
                "iss"               : TEST_ISSUER,
                "aud"               : TEST_AUDIENCE,
                "roles"             : [persona.systemRole.name()]
        ]
        clientAuthFilter.setToken(tokenGenerator.generateToken(claims).orElseThrow())
    }

    protected void loginAsUser(DomainUser user) {
        Map<String, Object> claims = [
                "sub"           : user.id().toString(),
                "email"         : user.email(),
                "email_verified": true,
                "iss"           : TEST_ISSUER,
                "aud"           : TEST_AUDIENCE,
                "roles"         : [user.role().name()]
        ]
        clientAuthFilter.setToken(tokenGenerator.generateToken(claims).orElseThrow())
    }

    def cleanup() {
        clientAuthFilter.clear()
    }

    def "can get current user profile"() {
        given: "a logged in global admin"
        loginAs(TestPersonas.SARAH_ADMIN)

        when: "calling current user endpoint"
        User user = defaultApi.getCurrentUser()

        then: "current user details match persona"
        verifyAll(user) {
            it != null
            id == TestPersonas.SARAH_ADMIN.id
            email == TestPersonas.SARAH_ADMIN.email
        }
    }

    def "can list and read administrative regions"() {
        given: "a logged in global admin"
        loginAs(TestPersonas.SARAH_ADMIN)

        when: "fetching paginated administrative regions"
        CursoredPageAdministrativeRegion page = defaultApi.getAdministrativeRegions(null, null, null, null, null, null)

        then: "regions list is not empty"
        verifyAll(page) {
            it != null
            content != null
            !content.isEmpty()
        }

        when: "fetching a specific seeded region by id"
        AdministrativeRegion region = defaultApi.getAdministrativeRegion(TestPersonas.COLORADO_STATE_REGION_ID)

        then: "the specific region is returned"
        verifyAll(region) {
            it != null
            id == TestPersonas.COLORADO_STATE_REGION_ID
        }
    }

    def "can read state, county, and city region summaries"() {
        given: "a logged in global admin and a page request"
        loginAs(TestPersonas.SARAH_ADMIN)
        Pageable regionPageable = new Pageable([], 0, 20, PageableMode.OFFSET, new Sort([]))

        when: "fetching state, county, and city region summaries via DefaultApi"
        PageRegionSummary statesPage = defaultApi.getStates(regionPageable)
        RegionSummary coSummary = defaultApi.findState("CO")
        PageRegionSummary countiesPage = defaultApi.getCounties("CO", regionPageable)
        PageRegionSummary citiesPage = defaultApi.getCities("CO", "Denver", regionPageable)

        then: "paginated region summaries are returned"
        verifyAll {
            statesPage != null
            statesPage.content.any { it.stateCode == "CO" && it.subdivisionCode == "US-CO" }
            coSummary != null
            coSummary.stateCode == "CO"
            coSummary.subdivisionCode == "US-CO"
            countiesPage != null
            countiesPage.content.any { it.name.contains("Denver County") }
            citiesPage != null
            citiesPage.content.any { it.name.contains("Denver") }
        }
    }

    def "can search country-neutral region summaries, children, and coordinate resolution"() {
        given: "a logged in global admin and a page request"
        loginAs(TestPersonas.SARAH_ADMIN)
        Pageable regionPageable = new Pageable([], 0, 20, PageableMode.OFFSET, new Sort([]))

        when: "calling searchRegionSummaries, getChildRegions, and resolveCoordinates via DefaultApi"
        PageRegionSummary summariesPage = defaultApi.searchRegionSummaries("US", 1, null, "US-CO", regionPageable)
        PageRegionSummary childrenPage = defaultApi.getChildRegions(TestPersonas.COLORADO_STATE_REGION_ID, 2, regionPageable)
        def resolved = defaultApi.resolveCoordinates(39.7450d, -104.9920d)

        then: "country-neutral summaries, children, and resolution fields are returned"
        verifyAll {
            summariesPage != null
            summariesPage.content.any { it.subdivisionCode == "US-CO" }
            childrenPage != null
            childrenPage.content.any { it.name.contains("Denver County") && it.subdivisionCode == "US-CO" }
            resolved != null
            resolved.countryCode == "US"
            resolved.subdivisionName == "Colorado"
            resolved.subdivisionCode == "US-CO"
            resolved.level2Name == "Denver County"
            resolved.localityName == "Denver"
        }
    }

    def "can list and read organizations"() {
        given: "a logged in global admin and an organization with distinct websiteUrl and logoUrl"
        loginAs(TestPersonas.SARAH_ADMIN)
        String suffix = UUID.randomUUID().toString().take(8)
        def brandedOrg = dataBuilder.organization()
                .withName("Client Branded Org ${suffix}")
                .withWebsiteUrl("https://client-org-${suffix}.example.org")
                .withLogoUrl("https://cdn.example.org/client-org-logo-${suffix}.png")
                .asPublic()
                .verified()
                .persist()

        when: "fetching paginated organizations"
        CursoredPageOrganization page = defaultApi.getOrganizations(null, null, null, null, null, null)

        then: "organizations list is not empty"
        verifyAll(page) {
            it != null
            content != null
            !content.isEmpty()
        }

        when: "fetching a specific seeded organization and branded organization by id and name search"
        Organization seededOrg = defaultApi.getOrganization(TestPersonas.NATIONAL_RELIEF_NETWORK_ID)
        Organization fetchedBranded = defaultApi.getOrganization(brandedOrg.id())
        PageOrganization searchPage = defaultApi.searchByName(
                brandedOrg.name(),
                new Pageable([], 0, 10, PageableMode.OFFSET, new Sort([])),
                true
        )

        then: "distinct websiteUrl and logoUrl are deserialized and null logoUrl stays null"
        verifyAll {
            seededOrg != null
            seededOrg.id == TestPersonas.NATIONAL_RELIEF_NETWORK_ID
            seededOrg.logoUrl == null
            fetchedBranded != null
            fetchedBranded.id == brandedOrg.id()
            fetchedBranded.websiteUrl == "https://client-org-${suffix}.example.org"
            fetchedBranded.logoUrl == "https://cdn.example.org/client-org-logo-${suffix}.png"
            searchPage != null
            searchPage.content.size() == 1
            searchPage.content[0].id == brandedOrg.id()
            searchPage.content[0].websiteUrl == "https://client-org-${suffix}.example.org"
            searchPage.content[0].logoUrl == "https://cdn.example.org/client-org-logo-${suffix}.png"
        }
    }

    def "can deserialize organization locations via getOrganization, getOrganizations, and searchByName"() {
        given: "a logged in global admin and an organization with two detailed locations"
        loginAs(TestPersonas.SARAH_ADMIN)
        String suffix = UUID.randomUUID().toString().take(8)
        def loc1 = dataBuilder.location()
                .withName("Client Org Loc 1 ${suffix}")
                .withAddress("101 Civic Way", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7392d)
                .withTimezone("America/Denver")
                .withAccessibilityNotes("Wheelchair ramp")
                .persist()
        def loc2 = dataBuilder.location()
                .withName("Client Org Loc 2 ${suffix}")
                .withAddress("202 Market St", "Denver", "CO", "80203", "US")
                .atPoint(-104.9850d, 39.7400d)
                .withTimezone("America/Denver")
                .withAccessibilityNotes("Elevator")
                .persist()
        def org = dataBuilder.organization()
                .withName("AAA Client Locations Org ${suffix}")
                .asPublic()
                .verified()
                .withLocation(loc1)
                .withLocation(loc2)
                .persist()

        when: "reading via getOrganization, getOrganizations, and searchByName"
        Organization fetched = defaultApi.getOrganization(org.id())
        CursoredPageOrganization listedPage = defaultApi.getOrganizations(null, 100, ["name,asc"], null, CursorMode.NEXT, true)
        Organization listed = listedPage.content.find { it.id == org.id() }
        PageOrganization searchPage = defaultApi.searchByName(
                org.name(),
                new Pageable([], 0, 10, PageableMode.OFFSET, new Sort([])),
                true
        )
        Organization searched = searchPage.content.find { it.id == org.id() }

        then: "all three endpoints deserialize the populated location list"
        [fetched, listed, searched].each { Organization item ->
            assertDeserializedLocations(item, [loc1, loc2])
        }
    }

    def "deserializes embedded organization inside project with null locations"() {
        given: "a logged in global admin and an organization linked to a location"
        loginAs(TestPersonas.SARAH_ADMIN)
        String suffix = UUID.randomUUID().toString().take(8)
        def loc = dataBuilder.location()
                .withName("Client Embedded Loc ${suffix}")
                .withAddress("300 Pine St", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7392d)
                .persist()
        def org = dataBuilder.organization()
                .withName("Client Embedded Org ${suffix}")
                .asPublic()
                .verified()
                .withLocation(loc)
                .persist()
        def createRequest = new CreateProjectRequest(
                org.id(),
                "Client Embedded Proj ${suffix}",
                "Project description long enough for client creation validation.",
                ProjectType.STANDARD,
                [
                        new ProjectBoundaryRequest(
                                "Denver Boundary",
                                [
                                        new Coordinates().longitude(-105.0d).latitude(39.0d),
                                        new Coordinates().longitude(-104.0d).latitude(39.0d),
                                        new Coordinates().longitude(-104.0d).latitude(40.0d),
                                        new Coordinates().longitude(-105.0d).latitude(39.0d)
                                ]
                        )
                ]
        )
                .status(ProjectStatus.ACTIVE)

        when: "creating and reading the project via DefaultApi"
        Project created = defaultApi.addProject(createRequest)
        if (created?.id != null) {
            trackProject(created.id)
        }
        Project fetched = defaultApi.getProject(created.id)

        then: "both embedded organization objects deserialize cleanly with locations omitted (null)"
        verifyAll {
            created.organization != null
            created.organization.id == org.id()
            created.organization.locations == null
            fetched.organization != null
            fetched.organization.id == org.id()
            fetched.organization.locations == null
        }
    }

    def "can list and read users"() {
        given: "a logged in global admin"
        loginAs(TestPersonas.SARAH_ADMIN)

        when: "fetching paginated users"
        CursoredPageUser page = defaultApi.getUsers(null, null, null, null, null, null)

        then: "users list is not empty"
        verifyAll(page) {
            it != null
            content != null
            !content.isEmpty()
        }

        when: "fetching a specific user by id"
        User user = defaultApi.getUser(TestPersonas.SARAH_ADMIN.id)

        then: "the user is returned"
        verifyAll(user) {
            it != null
            id == TestPersonas.SARAH_ADMIN.id
        }

        when: "updating user role"
        def targetUser = dataBuilder.user().asVolunteer().persist()
        UpdateUserRoleRequest roleRequest = new UpdateUserRoleRequest(UserRole.REGION_AGENT)
        User updatedUser = defaultApi.updateUserRole(targetUser.id(), roleRequest)

        then: "user role is updated"
        verifyAll(updatedUser) {
            it != null
            id == targetUser.id()
            role == UserRole.REGION_AGENT
        }
    }

    def "can create update and delete tags"() {
        given: "a logged in global admin"
        loginAs(TestPersonas.SARAH_ADMIN)
        String suffix = UUID.randomUUID().toString().take(8)
        String tagName = "client-tag-test-${suffix}"
        String updatedTagName = "client-tag-updated-${suffix}"
        CreateTagRequest createRequest = new CreateTagRequest(tagName)
        Tag createdTag = null
        boolean tagDeleted = false

        when: "creating a new tag"
        createdTag = defaultApi.addTag(createRequest)
        if (createdTag?.id != null) {
            trackTag(createdTag.id)
        }

        then: "the tag is created with valid id"
        verifyAll(createdTag) {
            it != null
            id != null
            name == tagName
        }

        when: "listing tags"
        CursoredPageTag tagsPage = defaultApi.getTags(null, null, null, null, null, null)

        then: "the created tag appears in list"
        verifyAll(tagsPage) {
            it != null
            content.any { it.name == tagName }
        }

        when: "updating the tag"
        UpdateTagRequest updateRequest = new UpdateTagRequest(updatedTagName)
        Tag updatedTag = defaultApi.updateTag(createdTag.id, updateRequest)

        then: "the tag name is updated"
        verifyAll(updatedTag) {
            it != null
            name == updatedTagName
        }

        when: "deleting the tag"
        defaultApi.deleteTag(createdTag.id)
        tagDeleted = true
        CursoredPageTag tagsAfterDelete = defaultApi.getTags(null, null, null, null, null, null)

        then: "the deleted tag is gone"
        verifyAll(tagsAfterDelete) {
            it != null
            !content.any { it.id == createdTag.id }
        }

        cleanup:
        if (createdTag?.id != null && !tagDeleted) {
            defaultApi.deleteTag(createdTag.id)
        }
    }

    def "can list projects and shifts"() {
        given: "a logged in global admin"
        loginAs(TestPersonas.SARAH_ADMIN)

        when: "fetching projects"
        CursoredPageProject projects = defaultApi.getProjects(null, null, null, null, null, null, null)

        then: "projects response is valid"
        projects != null

        when: "fetching shifts"
        CursoredPageShiftView shifts = defaultApi.getShifts(null, null, null, null, null, null, null)

        then: "shifts response is valid"
        shifts != null

        when: "fetching shifts anonymously"
        clientAuthFilter.clear()
        CursoredPageShiftView publicShifts = defaultApi.getShifts(null, null, null, null, null, null, null)

        then: "public shifts response is valid"
        verifyAll(publicShifts) {
            it != null
            content != null
        }
    }

    def "can fetch public project locations and schedules anonymously"() {
        given: "an active project with one location, accessibility notes, and one shift"
        clientAuthFilter.clear()
        def loc = dataBuilder.location()
                .withName("Client Location")
                .withAddress("123 Client St", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7392d)
                .withTimezone("America/Denver")
                .withAccessibilityNotes("Ramp access")
                .persist()
        def activeProj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Client Locations Proj ${UUID.randomUUID()}")
                .withDescription("Active project used to test generated getProjectLocations client.")
                .withStatus(DomainProjectStatus.ACTIVE)
                .atLocation(loc)
                .persist()
        def physicalShift = dataBuilder.shift().forProject(activeProj).atLocation(loc).withCapacity(6).persist()
        def virtualShift = dataBuilder.shift().forProject(activeProj).asVirtual().withTimezone("America/Denver").withCapacity(4).persist()

        when: "fetching project locations and shift view anonymously via generated client"
        ProjectLocationsView locationsView = defaultApi.getProjectLocations(activeProj.id(), false)
        def physicalShiftView = defaultApi.getShift(physicalShift.id())
        def virtualShiftView = defaultApi.getShift(virtualShift.id())

        then: "location details, shift remainingSpots, and shift timezones are populated"
        verifyAll(locationsView) {
            it != null
            projectId == activeProj.id()
            locations.size() == 1
            locations[0].id == loc.id()
            locations[0].accessibilityNotes == "Ramp access"
            locations[0].shifts.size() == 1
            locations[0].shifts[0].capacity == 6
            locations[0].shifts[0].remainingSpots == 6
            locations[0].shifts[0].timezone == "America/Denver"
            virtualShifts.size() == 1
            virtualShifts[0].id == virtualShift.id()
            virtualShifts[0].timezone == "America/Denver"
            physicalShiftView.timezone == "America/Denver"
            virtualShiftView.timezone == "America/Denver"
        }
    }

    def "can list locations and boundaries"() {
        given: "a logged in global admin"
        loginAs(TestPersonas.SARAH_ADMIN)

        when: "fetching locations"
        CursoredPageLocation locations = defaultApi.getLocations(null, null, null, null, null, null)

        then: "locations response is valid"
        locations != null

        when: "fetching boundaries"
        CursoredPageBoundary boundaries = defaultApi.getBoundaries(null, null, null, null, null, null)

        then: "boundaries response is valid"
        boundaries != null
    }

    def "can list audit logs"() {
        given: "a logged in global admin"
        loginAs(TestPersonas.SARAH_ADMIN)

        when: "fetching organization audit logs"
        CursoredPageOrganizationAuditLog orgLogs = defaultApi.getOrganizationAuditLogs(null, null, null, null, null, null)

        then: "organization audit logs response is valid"
        orgLogs != null

        when: "fetching project audit logs"
        CursoredPageProjectAuditLog projLogs = defaultApi.getProjectAuditLogs(null, null, null, null, null, null)

        then: "project audit logs response is valid"
        projLogs != null

        when: "fetching administrative region audit logs"
        CursoredPageAdministrativeRegionAuditLog regionLogs = defaultApi.getAdministrativeRegionAuditLogs(null, null, null, null, null, null, null)

        then: "administrative region audit logs response is valid"
        regionLogs != null
    }

    def "can deserialize ESCALATED project audit log with null actor"() {
        given: "a persisted ESCALATED project audit log with null actor"
        loginAs(TestPersonas.SARAH_ADMIN)
        def project = dataBuilder.project()
                .withTitle("Client Escalation Audit ${UUID.randomUUID().toString().take(6)}")
                .withDescription("Project for testing ESCALATED audit log deserialization.")
                .persist()
        DomainProjectAuditLog saved = auditService.recordSystemProjectAudit(
                project,
                DomainAuditAction.ESCALATED,
                "Escalated from TIER_1 to HQ"
        )

        when: "fetching the audit log by ID and in the audit log list via DefaultApi"
        ProjectAuditLog byId = defaultApi.getProjectAuditLog(saved.id())
        CursoredPageProjectAuditLog page = defaultApi.getProjectAuditLogs(null, null, null, null, null, null)

        then: "ESCALATED action and null actor deserialize cleanly"
        verifyAll(byId) {
            it != null
            id == saved.id()
            action == AuditAction.ESCALATED
            actor == null
            reason == "Escalated from TIER_1 to HQ"
            project?.id == project.id()
        }
        verifyAll(page) {
            it != null
            content != null
        }

        cleanup:
        if (saved?.id() != null) {
            projectAuditLogRepository.removeById(saved.id())
        }
    }

    def "can deserialize BOUNDARY_INGEST region audit log with null actor"() {
        given: "a persisted BOUNDARY_INGEST region audit log with null actor"
        loginAs(TestPersonas.SARAH_ADMIN)
        String metadataJson = '{"scope":"US_STATES","stateCode":"CO","geoid":"08","level":1,"outcome":"UPDATED"}'
        DomainAdministrativeRegionAuditLog saved = administrativeRegionAuditLogRepository.save(
                new DomainAdministrativeRegionAuditLog(
                        null,
                        TestPersonas.COLORADO_STATE_REGION_ID,
                        null,
                        DomainRegionAuditAction.BOUNDARY_INGEST,
                        metadataJson,
                        OffsetDateTime.now(ZoneOffset.UTC)
                )
        )

        when: "fetching the audit log by ID and filtered by regionId via DefaultApi"
        AdministrativeRegionAuditLog byId = defaultApi.getAdministrativeRegionAuditLog(saved.id())
        CursoredPageAdministrativeRegionAuditLog page = defaultApi.getAdministrativeRegionAuditLogs(
                null, null, null, null, null, null, saved.regionId()
        )

        then: "BOUNDARY_INGEST action and null actor deserialize cleanly"
        verifyAll(byId) {
            it != null
            id == saved.id()
            regionId == saved.regionId()
            action == RegionAuditAction.BOUNDARY_INGEST
            actor == null
            objectMapper.readValue(metadata, Map) == objectMapper.readValue(metadataJson, Map)
        }
        verifyAll(page) {
            it != null
            content != null
            content.any { it.id == saved.id() && it.actor == null && it.action == RegionAuditAction.BOUNDARY_INGEST }
        }

        cleanup:
        if (saved?.id() != null) {
            administrativeRegionAuditLogRepository.removeById(saved.id())
        }
    }

    def "can list region users and organization users"() {
        given: "a logged in global admin"
        loginAs(TestPersonas.SARAH_ADMIN)

        when: "fetching region users"
        CursoredPageRegionUser regionUsers = defaultApi.getRegionUsers(null, null, null, null, null, null)

        then: "region users response is valid"
        regionUsers != null

        when: "fetching a specific region user"
        RegionUser regionUser = defaultApi.getRegionUser(TestPersonas.RACHEL_STATE_DIRECTOR.id, TestPersonas.COLORADO_STATE_REGION_ID)

        then: "region user details are returned"
        verifyAll(regionUser) {
            it != null
            id.userId == TestPersonas.RACHEL_STATE_DIRECTOR.id
            id.regionId == TestPersonas.COLORADO_STATE_REGION_ID
        }

        when: "fetching organization users"
        CursoredPageOrganizationUser orgUsers = defaultApi.getOrganizationUsers(null, null, null, null, null, null)

        then: "organization users response is valid"
        orgUsers != null

        when: "fetching a specific organization user"
        OrganizationUser orgUser = defaultApi.getOrganizationUser(TestPersonas.NATHAN_NATIONAL_ADMIN.id, TestPersonas.NATIONAL_RELIEF_NETWORK_ID)

        then: "organization user details are returned"
        verifyAll(orgUser) {
            it != null
            id.userId == TestPersonas.NATHAN_NATIONAL_ADMIN.id
            id.organizationId == TestPersonas.NATIONAL_RELIEF_NETWORK_ID
        }
    }

    def "updateProject sends empty locations list over the wire and clears persisted locations"() {
        given: "an active project with a persisted location and a logged-in global admin"
        loginAs(TestPersonas.SARAH_ADMIN)
        def org = dataBuilder.organization().withName("Client Clear Loc Org").asPublic().verified().persist()
        def loc = dataBuilder.location()
                .withName("Client Cleared Loc")
                .withAddressLine("1600 Stout St")
                .withCity("Denver")
                .withStateProvince("CO")
                .withPostalCode("80202")
                .withCountryCode("US")
                .atPoint(-104.9903, 39.7392)
                .persist()
        def saved = dataBuilder.project()
                .forOrg(org)
                .withTitle("Client Physical Project")
                .withDescription("Description with at least twenty characters here.")
                .withStatus(DomainProjectStatus.ACTIVE)
                .atLocation(loc)
                .persist()

        and: "a generated UpdateProjectRequest with an explicit empty locations list"
        def boundary = new ProjectBoundaryRequest(
                "Client Boundary",
                [
                        new Coordinates(-105.0d, 39.0d),
                        new Coordinates(-104.0d, 39.0d),
                        new Coordinates(-104.0d, 40.0d),
                        new Coordinates(-105.0d, 39.0d)
                ]
        )
        UpdateProjectRequest request = new UpdateProjectRequest(
                "Client Cleared Title",
                "Updated description with at least twenty characters.",
                ProjectType.STANDARD,
                [boundary]
        )
                .organizationId(org.id())
                .locations([])

        when: "updating the project via the generated DefaultApi client"
        Project updated = defaultApi.updateProject(saved.id(), request)
        Project fetched = defaultApi.getProject(saved.id())

        then: "locations are cleared on the server and status transitions to PENDING"
        verifyAll(updated) {
            status == ProjectStatus.PENDING
            locations != null
            locations.isEmpty()
        }
        verifyAll(fetched) {
            status == ProjectStatus.PENDING
            locations != null
            locations.isEmpty()
        }
    }

    def "can create and update a project with contributions and constraints via DefaultApi"() {
        given: "a logged-in global admin and a verified organization"
        loginAs(TestPersonas.SARAH_ADMIN)
        def org = dataBuilder.organization().withName("Client Contrib Org").asPublic().verified().persist()
        String suffix = UUID.randomUUID().toString().take(8)
        def boundary = new ProjectBoundaryRequest(
                "Client Boundary",
                [
                        new Coordinates(-105.0d, 39.0d),
                        new Coordinates(-104.0d, 39.0d),
                        new Coordinates(-104.0d, 40.0d),
                        new Coordinates(-105.0d, 39.0d)
                ]
        )
        CreateProjectRequest createRequest = new CreateProjectRequest(
                org.id(),
                "Client Contrib Project ${suffix}",
                "Description with at least twenty characters here.",
                ProjectType.STANDARD,
                [boundary]
        )
                .status(ProjectStatus.DRAFT)
                .imageUrl("https://example.org/banner-${suffix}.png")
                .minAge(14)
                .maxGroupSize(8)
                .physicalDemand(PhysicalDemand.MODERATE)
                .preparationNotes("Wear sturdy shoes.")
                .contributions([
                        new ProjectContributionRequest(ContributionType.IN_PERSON)
                                .availabilityUnit(AvailabilityUnit.SPOT)
                                .title("Trail Crew")
                                .description("Clear branches"),
                        new ProjectContributionRequest(ContributionType.REMOTE)
                                .availabilityUnit(AvailabilityUnit.HOURS)
                                .title("Route Mapping")
                ])

        when: "creating the project via DefaultApi"
        Project created = defaultApi.addProject(createRequest)
        if (created?.id != null) {
            trackProject(created.id)
        }

        then: "constraints, auto-generated slug, and contributions are returned"
        verifyAll(created) {
            id != null
            slug == "client-contrib-project-${suffix}"
            imageUrl == "https://example.org/banner-${suffix}.png"
            minAge == 14
            maxGroupSize == 8
            physicalDemand == PhysicalDemand.MODERATE
            preparationNotes == "Wear sturdy shoes."
            contributions != null
            contributions.size() == 2
        }

        when: "updating constraints and contributions via DefaultApi"
        UpdateProjectRequest updateRequest = new UpdateProjectRequest(
                "Client Contrib Updated ${suffix}",
                "Updated description with at least twenty characters.",
                ProjectType.STANDARD,
                [boundary]
        )
                .organizationId(org.id())
                .slug("custom-client-${suffix}")
                .minAge(16)
                .maxGroupSize(12)
                .physicalDemand(PhysicalDemand.HIGH)
                .preparationNotes("Bring work gloves.")
                .contributions([
                        new ProjectContributionRequest(ContributionType.DONATION)
                                .availabilityUnit(AvailabilityUnit.ITEM)
                                .title("Shovels")
                ])
        Project updated = defaultApi.updateProject(created.id, updateRequest)

        then: "updated slug, constraints, and contributions are returned"
        verifyAll(updated) {
            slug == "custom-client-${suffix}"
            minAge == 16
            maxGroupSize == 12
            physicalDemand == PhysicalDemand.HIGH
            preparationNotes == "Bring work gloves."
            contributions != null
            contributions.size() == 1
            contributions[0].contributionType == ContributionType.DONATION
            contributions[0].availabilityUnit == AvailabilityUnit.ITEM
            contributions[0].title == "Shovels"
        }
    }

    def "can create, list, update, and delete shift slots via DefaultApi"() {
        given: "an active project with a shift and a logged-in global admin"
        loginAs(TestPersonas.SARAH_ADMIN)
        def org = dataBuilder.organization().withName("Client Slot Org").asPublic().verified().persist()
        def proj = dataBuilder.project()
                .forOrg(org)
                .withTitle("Client Slot Project ${UUID.randomUUID()}")
                .withDescription("Active project used to test generated shift slot client endpoints.")
                .withStatus(DomainProjectStatus.ACTIVE)
                .persist()
        def shiftStart = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withNano(0)
        def shiftEnd = shiftStart.plusHours(4)
        def shift = dataBuilder.shift()
                .forProject(proj)
                .asVirtual()
                .withTimes(shiftStart.toOffsetDateTime(), shiftEnd.toOffsetDateTime())
                .withCapacity(10)
                .persist()

        when: "adding a shift slot via DefaultApi"
        ShiftSlotView created = defaultApi.addShiftSlot(
                shift.id(),
                new CreateShiftSlotRequest(shiftStart, shiftStart.plusHours(1))
                        .title("Check-in Desk")
                        .capacity(4)
                        .contributionType(ContributionType.IN_PERSON)
        )
        if (created?.id != null) {
            dataBuilder.trackShiftSlot(created.id)
        }

        then: "created slot view matches the request"
        verifyAll(created) {
            id != null
            shiftId == shift.id()
            title == "Check-in Desk"
            capacity == 4
            remainingSpots == 4
            contributionType == ContributionType.IN_PERSON
        }

        when: "listing shift slots and fetching project locations"
        List<ShiftSlotView> slots = defaultApi.getShiftSlots(shift.id())
        ProjectLocationsView locations = defaultApi.getProjectLocations(proj.id(), false)

        then: "the created slot appears in both responses"
        verifyAll {
            slots.size() == 1
            slots[0].id == created.id
            locations.virtualShifts.size() == 1
            locations.virtualShifts[0].slots.size() == 1
            locations.virtualShifts[0].slots[0].id == created.id
        }

        when: "updating the slot via DefaultApi"
        ShiftSlotView updated = defaultApi.updateShiftSlot(
                shift.id(),
                created.id,
                new UpdateShiftSlotRequest(shiftStart.plusMinutes(30), shiftStart.plusHours(2))
                        .title("Updated Desk")
                        .capacity(6)
                        .contributionType(ContributionType.EVENT_SUPPORT)
        )

        then: "updated fields are returned"
        verifyAll(updated) {
            id == created.id
            title == "Updated Desk"
            capacity == 6
            remainingSpots == 6
            contributionType == ContributionType.EVENT_SUPPORT
        }

        when: "deleting the slot via DefaultApi"
        defaultApi.deleteShiftSlot(shift.id(), created.id)

        then: "slot list is now empty"
        defaultApi.getShiftSlots(shift.id()).isEmpty()
    }

    def "can search projects by location with filters and enriched card fields via DefaultApi"() {
        given: "a verified public org with matching and non-matching active projects near Denver"
        clientAuthFilter.clear()
        String suffix = UUID.randomUUID().toString().take(8)
        double lon = -104.9903d
        double lat = 39.7392d
        def org = dataBuilder.organization()
                .withName("Client Search Org ${suffix}")
                .withWebsiteUrl("https://search-${suffix}.example.org")
                .withLogoUrl("https://cdn.example.org/search-org-logo-${suffix}.png")
                .asPublic()
                .verified()
                .persist()
        def loc = dataBuilder.location()
                .withName("Civic Center Park ${suffix}")
                .withAddress("101 W 14th Ave", "Denver", "CO", "80204", "US")
                .atPoint(lon, lat)
                .persist()
        def volunteer = dataBuilder.user().asVolunteer().persist()

        String slug = "park-cleanup-${suffix}"
        String imageUrl = "https://example.org/park-${suffix}.png"
        def matchingProject = dataBuilder.project()
                .forOrg(org)
                .withTitle("Park Cleanup ${suffix}")
                .withDescription("Help clean up trails and flower beds in the park.")
                .withStatus(DomainProjectStatus.ACTIVE)
                .withSlug(slug)
                .withImageUrl(imageUrl)
                .withMinAge(14)
                .withMaxGroupSize(6)
                .withPhysicalDemand(DomainPhysicalDemand.MODERATE)
                .withContribution(DomainContributionType.IN_PERSON, DomainAvailabilityUnit.SPOT, "Grounds Crew", "Pick up litter")
                .atLocation(loc)
                .persist()
        def upcomingStart = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).withNano(0)
        def shift = dataBuilder.shift()
                .forProject(matchingProject)
                .atLocation(loc)
                .withTimes(upcomingStart, upcomingStart.plusHours(3))
                .withCapacity(5)
                .persist()
        dataBuilder.addShiftSignup(shift, volunteer)

        dataBuilder.project()
                .forOrg(org)
                .withTitle("Heavy Lift ${suffix}")
                .withDescription("Heavy construction project that should be filtered out.")
                .withStatus(DomainProjectStatus.ACTIVE)
                .withMinAge(21)
                .withMaxGroupSize(2)
                .withPhysicalDemand(DomainPhysicalDemand.HIGH)
                .withContribution(DomainContributionType.EVENT_SUPPORT, DomainAvailabilityUnit.SPOT, "Setup", null)
                .atLocation(loc)
                .persist()

        when: "searching by location with filters and coordinates enabled"
        PageProjectSearchCard page = defaultApi.searchByLocation1(
                lon,
                lat,
                5000.0d,
                ContributionType.IN_PERSON,
                16,
                4,
                PhysicalDemand.MODERATE,
                "Park Cleanup ${suffix}",
                upcomingStart.toLocalDate().minusDays(1),
                upcomingStart.toLocalDate().plusDays(1),
                ProjectSearchSort.SOONEST,
                true,
                0,
                20
        )

        then: "only the matching project is returned with all enriched card fields"
        ProjectSearchCard card = page?.content?.find { it.projectId == matchingProject.id() }
        verifyAll {
            page != null
            page.content.size() == 1
            card != null
            card.projectId == matchingProject.id()
            card.projectTitle == "Park Cleanup ${suffix}"
            card.slug == slug
            card.imageUrl == imageUrl
            card.organization != null
            card.organization.id == org.id()
            card.organization.name == org.name()
            card.organization.websiteUrl == "https://search-${suffix}.example.org"
            card.organization.logoUrl == "https://cdn.example.org/search-org-logo-${suffix}.png"
            card.contributions.size() == 1
            card.contributions[0].contributionType == ContributionType.IN_PERSON
            card.contributions[0].availabilityUnit == AvailabilityUnit.SPOT
            card.contributions[0].title == "Grounds Crew"
            card.contributions[0].description == "Pick up litter"
            card.minAge == 14
            card.maxGroupSize == 6
            card.physicalDemand == PhysicalDemand.MODERATE
            card.locationId == loc.id()
            card.locationName == loc.name()
            card.locationCity == loc.city()
            card.locationTimezone == loc.timezone()
            card.nextShiftId == shift.id()
            card.nextShiftStart != null
            card.nextShiftEnd.toInstant() == shift.endTime().toInstant()
            card.nextShiftCapacity == 5
            card.remainingSpots == 4
            card.totalLocationCount == 1
            card.upcomingShiftCount == 1
            card.distanceMeters != null
            card.latitude != null
            card.longitude != null
        }
    }

    def "can search remote projects with filters via DefaultApi"() {
        given: "a remote project, a virtual-shift project, and a local-only project"
        clientAuthFilter.clear()
        String suffix = UUID.randomUUID().toString().take(8)
        def org = dataBuilder.organization()
                .withName("Client Remote Org ${suffix}")
                .withWebsiteUrl("https://remote-${suffix}.example.org")
                .withLogoUrl("https://cdn.example.org/remote-org-logo-${suffix}.png")
                .asPublic()
                .verified()
                .persist()
        def loc = dataBuilder.location()
                .withName("Local Only Site ${suffix}")
                .withAddress("200 Main St", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7392d)
                .persist()
        def volunteer = dataBuilder.user().asVolunteer().persist()

        String remoteSlug = "remote-support-${suffix}"
        String remoteImage = "https://example.org/remote-${suffix}.png"
        def remoteProject = dataBuilder.project()
                .forOrg(org)
                .withTitle("Remote Support ${suffix}")
                .withDescription("Provide remote phone outreach from anywhere.")
                .withStatus(DomainProjectStatus.ACTIVE)
                .withSlug(remoteSlug)
                .withImageUrl(remoteImage)
                .withMinAge(16)
                .withMaxGroupSize(8)
                .withPhysicalDemand(DomainPhysicalDemand.LOW)
                .withContribution(DomainContributionType.REMOTE, DomainAvailabilityUnit.HOURS, "Phone Outreach", "Call volunteers")
                .persist()
        def virtualStart = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).withNano(0)
        def virtualShift = dataBuilder.shift()
                .forProject(remoteProject)
                .asVirtual()
                .withTimes(virtualStart, virtualStart.plusHours(2))
                .withCapacity(6)
                .persist()
        dataBuilder.addShiftSignup(virtualShift, volunteer)

        def localOnly = dataBuilder.project()
                .forOrg(org)
                .withTitle("Local Only ${suffix}")
                .withDescription("In-person local project that should not appear in remote search.")
                .withStatus(DomainProjectStatus.ACTIVE)
                .withMinAge(12)
                .withMaxGroupSize(10)
                .withPhysicalDemand(DomainPhysicalDemand.LOW)
                .withContribution(DomainContributionType.IN_PERSON, DomainAvailabilityUnit.SPOT, "Trail Work", null)
                .atLocation(loc)
                .persist()

        when: "searching remote projects with filters"
        PageProjectSearchCard page = defaultApi.searchRemote(
                ContributionType.REMOTE,
                18,
                5,
                PhysicalDemand.LOW,
                "Remote Support ${suffix}",
                virtualStart.toLocalDate().minusDays(1),
                virtualStart.toLocalDate().plusDays(1),
                ProjectSearchSort.SOONEST,
                0,
                50
        )

        then: "remote project is returned with enriched card fields and local-only is excluded"
        ProjectSearchCard card = page?.content?.find { it.projectId == remoteProject.id() }
        verifyAll {
            page != null
            card != null
            !page.content.any { it.projectId == localOnly.id() }
            card.projectTitle == "Remote Support ${suffix}"
            card.slug == remoteSlug
            card.imageUrl == remoteImage
            card.locationId == null
            card.locationName == null
            card.locationCity == null
            card.locationTimezone == null
            card.organization.id == org.id()
            card.organization.name == org.name()
            card.organization.websiteUrl == "https://remote-${suffix}.example.org"
            card.organization.logoUrl == "https://cdn.example.org/remote-org-logo-${suffix}.png"
            card.contributions.size() == 1
            card.contributions[0].contributionType == ContributionType.REMOTE
            card.minAge == 16
            card.maxGroupSize == 8
            card.physicalDemand == PhysicalDemand.LOW
            card.nextShiftId == virtualShift.id()
            card.nextShiftStart != null
            card.nextShiftEnd.toInstant() == virtualShift.endTime().toInstant()
            card.nextShiftCapacity == 6
            card.remainingSpots == 5
            card.totalLocationCount == 0
            card.upcomingShiftCount == 1
        }
    }

    def "can fetch project detail by id and by slug anonymously via DefaultApi"() {
        given: "an active project with slug, org, contributions, physical location shift, and virtual shift"
        clientAuthFilter.clear()
        String suffix = UUID.randomUUID().toString().take(8)
        def org = dataBuilder.organization()
                .withName("Client Detail Org ${suffix}")
                .withWebsiteUrl("https://detail-${suffix}.example.org")
                .withLogoUrl("https://cdn.example.org/detail-org-logo-${suffix}.png")
                .asPublic()
                .verified()
                .persist()
        def loc = dataBuilder.location()
                .withName("Detail Hub ${suffix}")
                .withAddress("450 Civic Plaza", "Denver", "CO", "80203", "US")
                .atPoint(-104.985d, 39.735d)
                .withAccessibilityNotes("Step-free entry")
                .persist()
        def volunteer = dataBuilder.user().asVolunteer().persist()

        String slug = "community-hub-${suffix}"
        String imageUrl = "https://example.org/hub-${suffix}.png"
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Community Hub ${suffix}")
                .withDescription("Coordinate both on-site supply sorting and virtual hotline support.")
                .withStatus(DomainProjectStatus.ACTIVE)
                .withSlug(slug)
                .withImageUrl(imageUrl)
                .withMinAge(15)
                .withMaxGroupSize(10)
                .withPhysicalDemand(DomainPhysicalDemand.LOW)
                .withPreparationNotes("Bring water bottle.")
                .withContribution(DomainContributionType.IN_PERSON, DomainAvailabilityUnit.SPOT, "Supply Sorter", null)
                .withContribution(DomainContributionType.REMOTE, DomainAvailabilityUnit.HOURS, "Hotline", null)
                .atLocation(loc)
                .persist()

        def futureStart = OffsetDateTime.now(ZoneOffset.UTC).plusDays(4).withNano(0)
        def physicalShift = dataBuilder.shift()
                .forProject(project)
                .atLocation(loc)
                .withTimes(futureStart, futureStart.plusHours(2))
                .withCapacity(8)
                .persist()
        def virtualShift = dataBuilder.shift()
                .forProject(project)
                .asVirtual()
                .withTimes(futureStart.plusDays(1), futureStart.plusDays(1).plusHours(2))
                .withCapacity(5)
                .persist()
        dataBuilder.addShiftSignup(physicalShift, volunteer)

        when: "fetching project detail by id and by uppercase slug"
        ProjectDetailView byId = defaultApi.getProjectDetail(project.id(), false)
        ProjectDetailView bySlug = defaultApi.getProjectDetailBySlug(slug.toUpperCase(), false)

        then: "both responses return full ProjectDetailView fields"
        [byId, bySlug].each { ProjectDetailView detail ->
            verifyAll(detail) {
                it != null
                id == project.id()
                title == "Community Hub ${suffix}"
                description == "Coordinate both on-site supply sorting and virtual hotline support."
                projectType == ProjectType.STANDARD
                status == ProjectStatus.ACTIVE
                it.slug == slug
                it.imageUrl == imageUrl
                canonicalPath == "/projects/${project.id()}/${slug}"
                organization != null
                organization.id == org.id()
                organization.name == org.name()
                organization.websiteUrl == "https://detail-${suffix}.example.org"
                organization.logoUrl == "https://cdn.example.org/detail-org-logo-${suffix}.png"
                minAge == 15
                maxGroupSize == 10
                physicalDemand == PhysicalDemand.LOW
                preparationNotes == "Bring water bottle."
                contributions.size() == 2
                contributions.collect { it.contributionType } as Set == [ContributionType.IN_PERSON, ContributionType.REMOTE] as Set
                locations.size() == 1
                locations[0].id == loc.id()
                locations[0].accessibilityNotes == "Step-free entry"
                locations[0].shifts.size() == 1
                locations[0].shifts[0].id == physicalShift.id()
                locations[0].shifts[0].remainingSpots == 7
                virtualShifts.size() == 1
                virtualShifts[0].id == virtualShift.id()
                virtualShifts[0].isVirtual
                virtualShifts[0].remainingSpots == 5
                createdAt != null
            }
        }
    }

    def "can save, list, and remove saved projects via DefaultApi"() {
        given: "a logged-in volunteer and a publicly visible project"
        String suffix = UUID.randomUUID().toString().take(8)
        DomainUser volunteer = dataBuilder.user().asVolunteer().persist()
        def org = dataBuilder.organization()
                .withName("Client Saved Org ${suffix}")
                .withWebsiteUrl("https://saved-${suffix}.example.org")
                .withLogoUrl("https://cdn.example.org/saved-org-logo-${suffix}.png")
                .asPublic()
                .verified()
                .persist()
        def loc = dataBuilder.location()
                .withName("Client Saved Site ${suffix}")
                .withAddress("300 Elm St", "Denver", "CO", "80202", "US")
                .persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Client Saved Project ${suffix}")
                .withSlug("client-saved-${suffix}")
                .withDescription("Project for DefaultApi saved project tests.")
                .withStatus(DomainProjectStatus.ACTIVE)
                .atLocation(loc)
                .persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).withNano(0)
        def shift = dataBuilder.shift()
                .forProject(project)
                .atLocation(loc)
                .withTimes(start, start.plusHours(2))
                .withCapacity(6)
                .persist()
        loginAsUser(volunteer)
        Pageable pageable = new Pageable([], 0, 20, PageableMode.OFFSET, new Sort([]))

        when: "saving the project and listing saved projects"
        HttpResponse<Void> saveResp = defaultApi.saveProject(project.id())
        PageProjectSearchCard savedPage = defaultApi.getSavedProjects(pageable)

        then: "save returns 204 and the project card appears in the page"
        verifyAll {
            saveResp.status == HttpStatus.NO_CONTENT
            savedPage != null
            savedPage.totalSize == 1L
            savedPage.content.size() == 1
            savedPage.content[0].projectId == project.id()
            savedPage.content[0].projectTitle == project.title()
            savedPage.content[0].organization != null
            savedPage.content[0].organization.id == org.id()
            savedPage.content[0].organization.websiteUrl == "https://saved-${suffix}.example.org"
            savedPage.content[0].organization.logoUrl == "https://cdn.example.org/saved-org-logo-${suffix}.png"
            savedPage.content[0].locationCity == loc.city()
            savedPage.content[0].locationTimezone == loc.timezone()
            savedPage.content[0].nextShiftId == shift.id()
            savedPage.content[0].nextShiftEnd.toInstant() == shift.endTime().toInstant()
            savedPage.content[0].nextShiftCapacity == 6
            savedPage.content[0].totalLocationCount == 1
            savedPage.content[0].upcomingShiftCount == 1
        }

        when: "removing the saved project and listing again"
        HttpResponse<Void> removeResp = defaultApi.removeSavedProject(project.id())
        PageProjectSearchCard afterRemove = defaultApi.getSavedProjects(pageable)

        then: "remove returns 204 and the saved list is empty"
        verifyAll {
            removeResp.status == HttpStatus.NO_CONTENT
            afterRemove != null
            afterRemove.totalSize == 0L
            afterRemove.content.isEmpty()
        }
    }

    def "can list and cancel personal plans via DefaultApi"() {
        given: "a logged-in volunteer who signs up for an upcoming shift"
        String suffix = UUID.randomUUID().toString().take(8)
        DomainUser volunteer = dataBuilder.user().asVolunteer().persist()
        def org = dataBuilder.organization()
                .withName("Client Plan Org ${suffix}")
                .asPublic()
                .verified()
                .persist()
        def loc = dataBuilder.location()
                .withName("Client Plan Site ${suffix}")
                .withAddress("400 Pine St", "Denver", "CO", "80202", "US")
                .persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Client Plan Project ${suffix}")
                .withSlug("client-plan-${suffix}")
                .withDescription("Project for DefaultApi personal plan tests.")
                .withStatus(DomainProjectStatus.ACTIVE)
                .atLocation(loc)
                .persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).withNano(0)
        def shift = dataBuilder.shift()
                .forProject(project)
                .atLocation(loc)
                .withTimes(start, start.plusHours(2))
                .withCapacity(5)
                .persist()

        loginAsUser(volunteer)
        ShiftSignupView created = defaultApi.createSignup(
                shift.id(),
                new CreateShiftSignupRequest().groupSize(1),
                null
        )
        dataBuilder.trackShiftSignup(created.id)
        Pageable pageable = new Pageable([], 0, 20, PageableMode.OFFSET, new Sort([]))

        when: "listing UPCOMING personal plans"
        PagePersonalPlanView upcoming = defaultApi.getPersonalPlans(PlanScope.UPCOMING, pageable)

        then: "the signup is returned in UPCOMING plans"
        verifyAll {
            upcoming != null
            upcoming.totalSize == 1L
            upcoming.content.size() == 1
            upcoming.content[0].id == created.id
            upcoming.content[0].status == SignupStatus.REGISTERED
            upcoming.content[0].projectId == project.id()
            upcoming.content[0].shiftId == shift.id()
            upcoming.content[0].venueName == loc.name()
            upcoming.content[0].timezone == loc.timezone()
        }

        when: "cancelling the personal plan and listing UPCOMING and PAST plans"
        PersonalPlanView cancelled = defaultApi.cancelPersonalPlan(created.id)
        PagePersonalPlanView upcomingAfter = defaultApi.getPersonalPlans(PlanScope.UPCOMING, pageable)
        PagePersonalPlanView pastAfter = defaultApi.getPersonalPlans(PlanScope.PAST, pageable)

        then: "cancel returns CANCELLED status and the plan moves from UPCOMING to PAST"
        verifyAll {
            cancelled != null
            cancelled.id == created.id
            cancelled.status == SignupStatus.CANCELLED
            cancelled.cancelledAt != null
            upcomingAfter.totalSize == 0L
            pastAfter.totalSize == 1L
            pastAfter.content[0].id == created.id
            pastAfter.content[0].status == SignupStatus.CANCELLED
        }
    }

    def "can reject a pending project and route contact via DefaultApi"() {
        given: "a pending project and an active Denver regional specialist"
        loginAs(TestPersonas.SARAH_ADMIN)
        def org = dataBuilder.organization()
                .withName("Client Reject Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .unverified()
                .persist()
        def pending = dataBuilder.project()
                .forOrg(org)
                .withTitle("Client Reject Project ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Project used to test rejectProject and contact routing in DefaultApi.")
                .withStatus(DomainProjectStatus.PENDING)
                .persist()

        when: "rejecting the project with a reason via DefaultApi"
        Project rejected = defaultApi.rejectProject(pending.id(), new RejectProjectRequest("Needs clearer safety plan"))

        then: "project is REJECTED with rejectionReason"
        verifyAll(rejected) {
            id == pending.id()
            status == ProjectStatus.REJECTED
            rejectionReason == "Needs clearer safety plan"
        }

        when: "routing contact anonymously without coordinates and with Denver coordinates"
        clientAuthFilter.clear()
        ContactRoute hqRoute = defaultApi.routeContact(null, null)
        ContactRoute regionalRoute = defaultApi.routeContact(39.7392d, -104.9903d)

        then: "both routes return expected targets"
        verifyAll {
            hqRoute.target == ContactRoutingTarget.HQ
            hqRoute.regionId == null
            regionalRoute.target == ContactRoutingTarget.REGIONAL_SPECIALIST
            regionalRoute.regionId != null
            regionalRoute.insideRegion == true
        }
    }

    @Unroll
    def "DefaultApi pages projects with multi-sort, comma titles, and requestTotal=#requestTotal"(boolean requestTotal) {
        given: "two active projects with the same comma-containing title and distinct createdAt timestamps"
        clientAuthFilter.clear()
        String suffix = UUID.randomUUID().toString().take(8)
        String exactTitle = "Client Page, Comma ${suffix}"
        OffsetDateTime baseTime = OffsetDateTime.now(ZoneOffset.UTC).withNano(0)
        def org = dataBuilder.organization()
                .withName("Client Page Org ${suffix}")
                .asPublic()
                .verified()
                .persist()
        def firstProj = dataBuilder.project()
                .forOrg(org)
                .withTitle(exactTitle)
                .withDescription("First project for DefaultApi pagination test.")
                .withStatus(DomainProjectStatus.ACTIVE)
                .withCreatedAt(baseTime.minusMinutes(10))
                .persist()
        def secondProj = dataBuilder.project()
                .forOrg(org)
                .withTitle(exactTitle)
                .withDescription("Second project for DefaultApi pagination test.")
                .withStatus(DomainProjectStatus.ACTIVE)
                .withCreatedAt(baseTime.minusMinutes(5))
                .persist()

        when: "fetching page 1 and advancing forward then backward via returned cursors"
        CursoredPageProject page1 = defaultApi.getProjects(
                null,
                1,
                ["title,asc", "createdAt,asc"],
                null,
                CursorMode.NEXT,
                requestTotal,
                exactTitle
        )
        List<String> nextCursor = ((page1.cursors[0] as Map).elements as List).collect { it.toString() }
        CursoredPageProject page2 = defaultApi.getProjects(
                null,
                1,
                ["title,asc", "createdAt,asc"],
                nextCursor,
                CursorMode.NEXT,
                requestTotal,
                exactTitle
        )
        List<String> prevCursor = ((page2.cursors[0] as Map).elements as List).collect { it.toString() }
        CursoredPageProject backToPage1 = defaultApi.getProjects(
                null,
                1,
                ["title,asc", "createdAt,asc"],
                prevCursor,
                CursorMode.PREVIOUS,
                requestTotal,
                exactTitle
        )

        then: "comma titles, all CursoredPage metadata fields, and cursors round-trip cleanly"
        verifyAll {
            page1.content*.id == [firstProj.id()]
            page1.pageable.size == 1
            page1.pageNumber == 0
            page1.offset == 0L
            page1.size == 1
            page1.empty == false
            page1.numberOfElements == 1
            page1.cursors.size() == 1
            requestTotal ? page1.totalSize == 2L : page1.totalSize == -1L
            requestTotal ? page1.totalPages == 2 : page1.totalPages == -1
            page2.content*.id == [secondProj.id()]
            backToPage1.content*.id == [firstProj.id()]
        }

        where:
        requestTotal << [true, false]
    }

    @Unroll
    def "DefaultApi navigates #sortDescription cursors cleanly with mode=#cursorMode"(
            String sortDescription,
            List<String> sortOrders,
            CursorMode cursorMode
    ) {
        given: "two active projects matching an exact comma title with distinct createdAt timestamps"
        clientAuthFilter.clear()
        String suffix = UUID.randomUUID().toString().take(8)
        String exactTitle = "Client Offset, ${suffix}"
        OffsetDateTime baseTime = OffsetDateTime.now(ZoneOffset.UTC).withNano(0)
        def org = dataBuilder.organization()
                .withName("Client Offset Org ${suffix}")
                .asPublic()
                .verified()
                .persist()
        def earlier = dataBuilder.project()
                .forOrg(org)
                .withTitle(exactTitle)
                .withDescription("Earlier project for DefaultApi cursor test.")
                .withStatus(DomainProjectStatus.ACTIVE)
                .withCreatedAt(baseTime.minusMinutes(10))
                .persist()
        def later = dataBuilder.project()
                .forOrg(org)
                .withTitle(exactTitle)
                .withDescription("Later project for DefaultApi cursor test.")
                .withStatus(DomainProjectStatus.ACTIVE)
                .withCreatedAt(baseTime.minusMinutes(5))
                .persist()

        when: "fetching the initial page for #cursorMode and stepping with the returned cursor"
        CursoredPageProject startPage = defaultApi.getProjects(
                null,
                1,
                sortOrders,
                null,
                cursorMode,
                false,
                exactTitle
        )
        List<String> cursorElements = ((startPage.cursors[0] as Map).elements as List).collect { it.toString() }
        CursoredPageProject steppedPage = defaultApi.getProjects(
                null,
                1,
                sortOrders,
                cursorElements,
                cursorMode,
                false,
                exactTitle
        )

        then: "both pages succeed with ISO-8601 offset timestamps in cursor and distinct ordered projects"
        UUID expectedFirst = cursorMode == CursorMode.NEXT ? earlier.id() : later.id()
        UUID expectedSecond = cursorMode == CursorMode.NEXT ? later.id() : earlier.id()
        int tsIndex = sortOrders.size() - 1
        String tsCursor = cursorElements[tsIndex]
        verifyAll {
            tsCursor ==~ /\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})/
            OffsetDateTime.parse(tsCursor).toInstant() ==
                    (cursorMode == CursorMode.NEXT ? earlier.createdAt() : later.createdAt()).toInstant()
            startPage.content*.id == [expectedFirst]
            steppedPage.content*.id == [expectedSecond]
        }

        where:
        [sortDescription, sortOrders, cursorMode] << [
                [["createdAt,asc", ["createdAt,asc"]], ["title,asc + createdAt,asc", ["title,asc", "createdAt,asc"]]],
                [CursorMode.NEXT, CursorMode.PREVIOUS]
        ].combinations().collect { pair ->
            [pair[0][0], pair[0][1], pair[1]]
        }
    }

    def "DefaultApi pages secured tags endpoint with size, sort, and cursor round-trip"() {
        given: "a logged-in global admin and two tags"
        loginAs(TestPersonas.SARAH_ADMIN)
        String suffix = UUID.randomUUID().toString().take(8)
        dataBuilder.tag().withName("aaa-client-tag-${suffix}").persist()
        dataBuilder.tag().withName("zzz-client-tag-${suffix}").persist()

        when: "fetching the first page ascending and stepping forward then backward"
        CursoredPageTag page1 = defaultApi.getTags(null, 1, ["name,asc"], null, CursorMode.NEXT, true)
        List<String> cursor1 = ((page1.cursors[0] as Map).elements as List).collect { it.toString() }
        CursoredPageTag page2 = defaultApi.getTags(null, 1, ["name,asc"], cursor1, CursorMode.NEXT, true)
        List<String> cursor2 = ((page2.cursors[0] as Map).elements as List).collect { it.toString() }
        CursoredPageTag prevPage = defaultApi.getTags(null, 1, ["name,asc"], cursor2, CursorMode.PREVIOUS, true)

        then: "DefaultApi pages cleanly across secured tags"
        verifyAll {
            page1.content.size() == 1
            page1.content[0].id != null
            page2.content.size() == 1
            page2.content[0].id != page1.content[0].id
            prevPage.content.size() == 1
            prevPage.content[0].id == page1.content[0].id
            page1.totalSize >= 2L
        }
    }

    private void assertDeserializedLocations(Organization org, List<DomainLocation> expectedLocations) {
        verifyAll {
            org != null
            org?.locations != null
            org?.locations?.size() == expectedLocations.size()
            org?.locations*.id as Set == expectedLocations*.id() as Set
        }
        expectedLocations.each { DomainLocation expected ->
            Location actual = org.locations.find { it.id == expected.id() }
            Double actualX = actual?.geom?.x
            Double actualY = actual?.geom?.y
            verifyAll {
                actual != null
                actual?.name == expected.name()
                actual?.accessibilityNotes == expected.accessibilityNotes()
                actual?.geom != null
                actualX != null && Math.abs(actualX - expected.geom().x) < 1e-6
                actualY != null && Math.abs(actualY - expected.geom().y) < 1e-6
            }
        }
    }
}
