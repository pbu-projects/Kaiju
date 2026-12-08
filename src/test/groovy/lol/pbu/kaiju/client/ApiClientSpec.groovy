package lol.pbu.kaiju.client

import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.client.api.DefaultApi
import lol.pbu.kaiju.client.model.AdministrativeRegion
import lol.pbu.kaiju.client.model.AvailabilityUnit
import lol.pbu.kaiju.client.model.ContributionType
import lol.pbu.kaiju.client.model.Coordinates
import lol.pbu.kaiju.client.model.CreateProjectRequest
import lol.pbu.kaiju.client.model.CreateShiftSlotRequest
import lol.pbu.kaiju.client.model.CreateTagRequest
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
import lol.pbu.kaiju.client.model.Organization
import lol.pbu.kaiju.client.model.OrganizationUser
import lol.pbu.kaiju.client.model.PhysicalDemand
import lol.pbu.kaiju.client.model.Project
import lol.pbu.kaiju.client.model.ProjectBoundaryRequest
import lol.pbu.kaiju.client.model.ProjectContributionRequest
import lol.pbu.kaiju.client.model.ProjectLocationsView
import lol.pbu.kaiju.client.model.ProjectStatus
import lol.pbu.kaiju.client.model.ProjectType
import lol.pbu.kaiju.client.model.RegionUser
import lol.pbu.kaiju.client.model.ShiftSlotView
import lol.pbu.kaiju.client.model.UpdateProjectRequest
import lol.pbu.kaiju.client.model.UpdateShiftSlotRequest
import lol.pbu.kaiju.client.model.UpdateUserRoleRequest
import lol.pbu.kaiju.client.model.Tag
import lol.pbu.kaiju.client.model.UpdateTagRequest
import lol.pbu.kaiju.client.model.User
import lol.pbu.kaiju.client.model.UserRole
import lol.pbu.kaiju.controller.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.model.ProjectStatus as DomainProjectStatus

import java.time.ZoneOffset
import java.time.ZonedDateTime

@MicronautTest(transactional = false)
class ApiClientSpec extends BaseControllerSpec {

    @Inject
    DefaultApi defaultApi

    @Inject
    ClientAuthFilter clientAuthFilter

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
        CursoredPageAdministrativeRegion page = defaultApi.getAdministrativeRegions(null)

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

    def "can list and read organizations"() {
        given: "a logged in global admin"
        loginAs(TestPersonas.SARAH_ADMIN)

        when: "fetching paginated organizations"
        CursoredPageOrganization page = defaultApi.getOrganizations(null)

        then: "organizations list is not empty"
        verifyAll(page) {
            it != null
            content != null
            !content.isEmpty()
        }

        when: "fetching a specific seeded organization by id"
        Organization org = defaultApi.getOrganization(TestPersonas.NATIONAL_RELIEF_NETWORK_ID)

        then: "the specific organization is returned"
        verifyAll(org) {
            it != null
            id == TestPersonas.NATIONAL_RELIEF_NETWORK_ID
        }
    }

    def "can list and read users"() {
        given: "a logged in global admin"
        loginAs(TestPersonas.SARAH_ADMIN)

        when: "fetching paginated users"
        CursoredPageUser page = defaultApi.getUsers(null)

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
        CursoredPageTag tagsPage = defaultApi.getTags(null)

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
        CursoredPageTag tagsAfterDelete = defaultApi.getTags(null)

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
        CursoredPageProject projects = defaultApi.getProjects(null, null)

        then: "projects response is valid"
        projects != null

        when: "fetching shifts"
        CursoredPageShiftView shifts = defaultApi.getShifts(null, null)

        then: "shifts response is valid"
        shifts != null

        when: "fetching shifts anonymously"
        clientAuthFilter.clear()
        CursoredPageShiftView publicShifts = defaultApi.getShifts(null, null)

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
                .withAccessibilityNotes("Ramp access")
                .persist()
        def activeProj = dataBuilder.project()
                .forOrg(TestPersonas.DENVER_METRO_BRANCH_ID)
                .withTitle("Client Locations Proj ${UUID.randomUUID()}")
                .withDescription("Active project used to test generated getProjectLocations client.")
                .withStatus(DomainProjectStatus.ACTIVE)
                .atLocation(loc)
                .persist()
        dataBuilder.shift().forProject(activeProj).atLocation(loc).withCapacity(6).persist()

        when: "fetching project locations anonymously via generated client"
        ProjectLocationsView locationsView = defaultApi.getProjectLocations(activeProj.id(), false)

        then: "location details and shift remainingSpots are populated"
        verifyAll(locationsView) {
            it != null
            projectId == activeProj.id()
            locations.size() == 1
            locations[0].id == loc.id()
            locations[0].accessibilityNotes == "Ramp access"
            locations[0].shifts.size() == 1
            locations[0].shifts[0].capacity == 6
            locations[0].shifts[0].remainingSpots == 6
        }
    }

    def "can list locations and boundaries"() {
        given: "a logged in global admin"
        loginAs(TestPersonas.SARAH_ADMIN)

        when: "fetching locations"
        CursoredPageLocation locations = defaultApi.getLocations(null)

        then: "locations response is valid"
        locations != null

        when: "fetching boundaries"
        CursoredPageBoundary boundaries = defaultApi.getBoundaries(null)

        then: "boundaries response is valid"
        boundaries != null
    }

    def "can list audit logs"() {
        given: "a logged in global admin"
        loginAs(TestPersonas.SARAH_ADMIN)

        when: "fetching organization audit logs"
        CursoredPageOrganizationAuditLog orgLogs = defaultApi.getOrganizationAuditLogs(null)

        then: "organization audit logs response is valid"
        orgLogs != null

        when: "fetching project audit logs"
        CursoredPageProjectAuditLog projLogs = defaultApi.getProjectAuditLogs(null)

        then: "project audit logs response is valid"
        projLogs != null

        when: "fetching administrative region audit logs"
        CursoredPageAdministrativeRegionAuditLog regionLogs = defaultApi.getAdministrativeRegionAuditLogs(null, null)

        then: "administrative region audit logs response is valid"
        regionLogs != null
    }

    def "can list region users and organization users"() {
        given: "a logged in global admin"
        loginAs(TestPersonas.SARAH_ADMIN)

        when: "fetching region users"
        CursoredPageRegionUser regionUsers = defaultApi.getRegionUsers(null)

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
        CursoredPageOrganizationUser orgUsers = defaultApi.getOrganizationUsers(null)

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
                .withStatus(lol.pbu.kaiju.model.ProjectStatus.ACTIVE)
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
}
