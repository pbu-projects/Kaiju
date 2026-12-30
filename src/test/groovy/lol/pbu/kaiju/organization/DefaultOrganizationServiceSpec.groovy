package lol.pbu.kaiju.organization

import io.micronaut.data.exceptions.DataAccessException
import io.micronaut.data.jdbc.runtime.JdbcOperations
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.boundary.BoundaryRepository
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.location.LocationRepository
import lol.pbu.kaiju.location.LocationService
import lol.pbu.kaiju.moderation.ModerationService
import lol.pbu.kaiju.security.AuthorizationService
import lol.pbu.kaiju.security.PermissionQueryRepository
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRepository
import lol.pbu.kaiju.user.UserRole
import org.locationtech.jts.geom.GeometryFactory
import spock.lang.Unroll

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

@MicronautTest(transactional = false)
class DefaultOrganizationServiceSpec extends BaseControllerSpec {

    @Inject
    OrganizationService organizationService

    @Inject
    OrganizationRepository organizationRepository

    @Inject
    OrganizationUserRepository organizationUserRepository

    @Inject
    ModerationService moderationService

    @Inject
    LocationRepository locationRepository

    @Inject
    LocationService locationService

    @Unroll
    def "createOrganization fails with #expectedStatus when #scenario"() {
        given: "an admin user"
        def admin = dataBuilder.user().asAdmin().persist()
        UUID actorId = useMissingCreator ? UUID.randomUUID() : admin.id()
        UUID parentId = useMissingParent ? UUID.randomUUID() : null

        when: "creating the organization"
        organizationService.createOrganization(
                Organization.forCreation(orgName, rawWebsiteUrl, rawLogoUrl, parentId, true),
                actorId
        )

        then: "the expected error is thrown"
        HttpStatusException ex = thrown()
        verifyAll(ex) {
            status == expectedStatus
            expectedMessage == null || message == expectedMessage
        }

        where:
        scenario                               | orgName               | rawWebsiteUrl          | rawLogoUrl             | useMissingCreator | useMissingParent || expectedStatus          | expectedMessage
        "creator user is missing"              | "Missing Creator Org" | null                   | null                   | true              | false            || HttpStatus.UNAUTHORIZED | null
        "creator missing even with bad URLs"   | "Bad URL Unauth Org"  | "javascript:alert(1)"  | "http://localhost/a"   | true              | false            || HttpStatus.UNAUTHORIZED | null
        "parent org does not exist"            | "Orphan Child Org"    | null                   | null                   | false             | true             || HttpStatus.BAD_REQUEST  | "Parent organization does not exist"
    }

    def "createOrganization saves a child org with null locations and unverified status"() {
        given: "an admin user and a parent organization"
        def admin = dataBuilder.user().asAdmin().persist()
        def parentOrg = dataBuilder.organization().withName("Parent Org").asPublic().persist()

        when: "creating an organization with null locations and a valid parent ID"
        Organization created = track(organizationService.createOrganization(
                new Organization(null, "Child With Null Locations", null, null, parentOrg.id(), true, VerificationStatus.UNVERIFIED, null, null),
                admin.id()
        ))

        then: "organization is saved with parent ID and unverified status"
        verifyAll(created) {
            id() != null
            parentId() == parentOrg.id()
            verificationStatus() == VerificationStatus.UNVERIFIED
        }
    }

    def "lists saved organizations in pages"() {
        given: "a saved organization"
        dataBuilder.organization().withName("Queryable Org").asPublic().persist()

        when: "listing organizations"
        def page = organizationService.getOrganizations(CursoredPageable.from(10, Sort.UNSORTED))

        then: "the page contains organizations"
        !page.content.isEmpty()
    }

    def "finds a saved organization by its ID"() {
        given: "a saved organization"
        def saved = dataBuilder.organization().withName("Queryable Org").asPublic().persist()

        when: "looking up the organization by ID"
        def found = organizationService.getOrganizationById(saved.id())

        then: "the saved organization is returned"
        verifyAll {
            found.isPresent()
            found.get().id() == saved.id()
        }
    }

    @Unroll
    def "updateOrganization fails with #expectedStatus when #scenario"() {
        given: "an admin user and an existing organization"
        def admin = dataBuilder.user().asAdmin().persist()
        def existing = dataBuilder.organization().withName("Existing Org").asPublic().persist()
        UUID targetId = missingOrg ? UUID.randomUUID() : existing.id()
        UUID parentId = selfParent ? existing.id() : (missingParent ? UUID.randomUUID() : null)

        when: "updating the organization"
        organizationService.updateOrganization(
                targetId,
                Organization.forUpdate(targetId, "Updated Name", rawWebsiteUrl, rawLogoUrl, parentId, true),
                admin.id()
        )

        then: "the expected error is thrown"
        HttpStatusException ex = thrown()
        ex.status == expectedStatus

        where:
        scenario                             | missingOrg | selfParent | missingParent | rawWebsiteUrl         | rawLogoUrl           || expectedStatus
        "organization is missing"            | true       | false      | false         | null                  | null                 || HttpStatus.NOT_FOUND
        "org missing even with bad URLs"     | true       | false      | false         | "javascript:alert(1)" | "http://localhost/x" || HttpStatus.NOT_FOUND
        "parent is the org itself"           | false      | true       | false         | null                  | null                 || HttpStatus.BAD_REQUEST
        "parent org does not exist"          | false      | false      | true          | null                  | null                 || HttpStatus.BAD_REQUEST
    }

    def "createOrganization and updateOrganization normalize distinct websiteUrl and logoUrl and clear blank logoUrl"() {
        given: "an admin user"
        def admin = dataBuilder.user().asAdmin().persist()

        when: "creating an organization with padded uppercase URLs"
        Organization created = track(organizationService.createOrganization(
                Organization.forCreation(
                        "Normalized URLs Org",
                        "  HTTPS://Example.Org/home  ",
                        "  HTTPS://Cdn.Example.Org/Logo.PNG  ",
                        null,
                        true
                ),
                admin.id()
        ))

        then: "both distinct normalized URLs are persisted"
        verifyAll(created) {
            websiteUrl() == "https://Example.Org/home"
            logoUrl() == "https://Cdn.Example.Org/Logo.PNG"
        }

        when: "updating with blank logoUrl and a new websiteUrl"
        Organization updated = organizationService.updateOrganization(
                created.id(),
                Organization.forUpdate(
                        created.id(),
                        "Normalized URLs Org",
                        "  HTTPS://Updated.Example.Org  ",
                        "   ",
                        null,
                        true
                ),
                admin.id()
        )

        then: "websiteUrl is normalized and logoUrl is cleared to null"
        verifyAll(updated) {
            websiteUrl() == "https://Updated.Example.Org"
            logoUrl() == null
        }
    }

    @Unroll
    def "#operation fails with BAD_REQUEST for #field with #badLabel"() {
        given: "an admin user and an existing organization when updating"
        def admin = dataBuilder.user().asAdmin().persist()
        def existing = operation == "update"
                ? dataBuilder.organization().withName("Service URL Guard Org").asPublic().persist()
                : null
        String badUrl = badUrlOverride
        if (badUrl == null) {
            if (field == "websiteUrl") {
                badUrl = "https://example.org/" + ("a" * 236)
            } else {
                badUrl = "https://example.org/" + ("a" * 481)
            }
        }
        String websiteUrl = field == "websiteUrl" ? badUrl : "https://example.org"
        String logoUrl = field == "logoUrl" ? badUrl : "https://cdn.example.org/logo.png"

        when: "invoking #operation on OrganizationService"
        if (operation == "create") {
            organizationService.createOrganization(
                    Organization.forCreation("Bad URL Org", websiteUrl, logoUrl, null, true),
                    admin.id()
            )
        } else {
            organizationService.updateOrganization(
                    existing.id(),
                    Organization.forUpdate(existing.id(), "Bad URL Org", websiteUrl, logoUrl, null, true),
                    admin.id()
            )
        }

        then: "BAD_REQUEST is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.BAD_REQUEST

        where:
        [operation, field, badSpec] << [
                ["create", "update"],
                ["logoUrl", "websiteUrl"],
                [
                        [label: "plain http scheme", url: "http://example.org/logo.png"],
                        [label: "uppercase http scheme", url: "HTTP://Example.org/logo.png"],
                        [label: "relative path", url: "/logo.png"],
                        [label: "javascript scheme", url: "javascript:alert(1)"],
                        [label: "ftp scheme", url: "ftp://example.org/logo.png"],
                        [label: "userinfo", url: "https://user:pass@example.org/logo.png"],
                        [label: "localhost", url: "https://localhost/logo.png"],
                        [label: ".local host", url: "https://printer.local/logo.png"],
                        [label: "private IPv4", url: "https://10.0.0.1/logo.png"],
                        [label: "loopback IPv6", url: "https://[::1]/logo.png"],
                        [label: "over max length", url: null]
                ]
        ].combinations()
        badLabel = badSpec.label
        badUrlOverride = badSpec.url
    }

    def "updateOrganization reparents an organization to another existing parent"() {
        given: "an admin user, a child org, and two parent orgs"
        def admin = dataBuilder.user().asAdmin().persist()
        def firstParent = dataBuilder.organization().withName("First Parent Org").asPublic().persist()
        def secondParent = dataBuilder.organization().withName("Second Parent Org").asPublic().persist()
        def child = dataBuilder.organization().withName("Child Org").withParent(firstParent).asPublic().persist()

        when: "updating the organization with a new parent ID"
        Organization updated = organizationService.updateOrganization(
                child.id(),
                Organization.forUpdate(child.id(), "Reparented Org", "https://example.org", secondParent.id(), true),
                admin.id()
        )

        then: "name and parent ID are updated"
        verifyAll(updated) {
            name() == "Reparented Org"
            parentId() == secondParent.id()
        }
    }

    def "createOrganization keeps null parentId for root organizations with non-null locations"() {
        given: "an admin user"
        def admin = dataBuilder.user().asAdmin().persist()

        when: "creating a root organization with null parentId and non-null locations"
        Organization rootOrg = track(organizationService.createOrganization(
                Organization.forCreation("Root Org", null, null, true),
                admin.id()
        ))

        then: "root organization is created with null parentId"
        verifyAll(rootOrg) {
            id() != null
            parentId() == null
        }
    }

    def "updateOrganization keeps null parentId when updating a root organization"() {
        given: "an admin user and a root organization"
        def admin = dataBuilder.user().asAdmin().persist()
        Organization rootOrg = dataBuilder.organization().withName("Root Org").asPublic().persist()

        when: "updating the root organization with null parentId"
        Organization updatedRoot = organizationService.updateOrganization(
                rootOrg.id(),
                Organization.forUpdate(rootOrg.id(), "Root Org Updated", null, null, true),
                admin.id()
        )

        then: "name updates and parentId stays null"
        verifyAll(updatedRoot) {
            name() == "Root Org Updated"
            parentId() == null
        }
    }

    @Unroll
    def "updateVerificationStatus fails with #expectedStatus when #scenario"() {
        given: "an admin user and an existing verified organization"
        def admin = dataBuilder.user().asAdmin().persist()
        def verifiedOrg = dataBuilder.organization().withName("Verified Org").asPublic().verified().persist()
        UUID targetId = missingOrg ? UUID.randomUUID() : verifiedOrg.id()

        when: "updating verification status"
        moderationService.updateOrganizationVerificationStatus(targetId, targetStatus, reason, admin.id())

        then: "the expected error is thrown"
        HttpStatusException ex = thrown()
        ex.status == expectedStatus

        where:
        scenario                     | missingOrg | targetStatus                  | reason              || expectedStatus
        "organization is missing"    | true       | VerificationStatus.VERIFIED   | "Missing"           || HttpStatus.NOT_FOUND
        "transition is not allowed"  | false      | VerificationStatus.UNVERIFIED | "Invalid downgrade" || HttpStatus.BAD_REQUEST
    }

    def "updateVerificationStatus transitions an unverified organization to verified"() {
        given: "an admin user and an unverified organization"
        def admin = dataBuilder.user().asAdmin().persist()
        def org = dataBuilder.organization().withName("Unverified Org").asPublic().unverified().persist()

        when: "updating verification status to VERIFIED"
        Organization verified = moderationService.updateOrganizationVerificationStatus(org.id(), VerificationStatus.VERIFIED, "Verified ok", admin.id())

        then: "status is updated to VERIFIED"
        verified.verificationStatus() == VerificationStatus.VERIFIED
    }

    def "deleteOrganization throws NOT_FOUND when the organization is missing"() {
        given: "an admin user"
        def admin = dataBuilder.user().asAdmin().persist()

        when: "deleting a non-existent organization"
        organizationService.deleteOrganization(UUID.randomUUID(), admin.id())

        then: "NOT_FOUND is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.NOT_FOUND
    }

    def "deleteOrganization removes an existing organization"() {
        given: "an admin user and an existing organization"
        def admin = dataBuilder.user().asAdmin().persist()
        def org = dataBuilder.organization().withName("Disposable Org").asPublic().persist()

        when: "deleting the organization"
        organizationService.deleteOrganization(org.id(), admin.id())

        then: "the organization no longer exists"
        !organizationRepository.existsById(org.id())
    }

    def "createOrganization assigns creator as LEAD_ORG_ADMIN so they can update and delete immediately"() {
        given: "a standard user creating a new organization"
        def creator = dataBuilder.user().asStandardUser().persist()

        when: "creating the organization"
        Organization created = track(organizationService.createOrganization(
                Organization.forCreation(
                        "Creator Owned Org",
                        "https://creator.example.org",
                        null,
                        null,
                        true,
                        new OrganizationProfile(
                                "  Creator-Owned-Org  ",
                                "Community kitchen",
                                "team@creator.example.org",
                                "555-0100"
                        ),
                        OrganizationType.PARTNER
                ),
                creator.id()
        ))

        then: "creator is persisted as LEAD_ORG_ADMIN and profile fields are normalized"
        def membership = organizationUserRepository.findById(new OrganizationUserId(creator.id(), created.id())).orElse(null)
        verifyAll {
            created.slug() == "creator-owned-org"
            created.description() == "Community kitchen"
            created.contactEmail() == "team@creator.example.org"
            created.contactPhone() == "555-0100"
            created.organizationType() == OrganizationType.PARTNER
            membership != null
            membership.role() == OrganizationUserRole.LEAD_ORG_ADMIN
        }

        when: "creator immediately updates and deletes the organization"
        Organization updated = organizationService.updateOrganization(
                created.id(),
                Organization.forUpdate(
                        created.id(),
                        "Creator Updated Org",
                        "https://creator.example.org",
                        null,
                        null,
                        true,
                        new OrganizationProfile(
                                "creator-owned-org",
                                "Updated description",
                                "team@creator.example.org",
                                "555-0199"
                        )
                ),
                creator.id()
        )
        organizationService.deleteOrganization(created.id(), creator.id())

        then: "both operations succeed"
        verifyAll {
            updated.name() == "Creator Updated Org"
            updated.description() == "Updated description"
            !organizationRepository.existsById(created.id())
        }
    }

    @Unroll
    def "createOrganization rejects invalid slug '#badSlug' with BAD_REQUEST"() {
        given: "an admin user"
        def admin = dataBuilder.user().asAdmin().persist()

        when: "creating an org with an invalid slug"
        organizationService.createOrganization(
                Organization.forCreation(
                        "Bad Slug Org",
                        null,
                        null,
                        null,
                        true,
                        new OrganizationProfile(badSlug, null, null, null),
                        OrganizationType.PARTNER
                ),
                admin.id()
        )

        then: "BAD_REQUEST is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.BAD_REQUEST

        where:
        badSlug << ["-leading-hyphen", "trailing-hyphen-", "double--hyphen", "has space", "bad_underscore", "a" * 121]
    }

    def "createOrganization and updateOrganization enforce case-insensitive slug uniqueness"() {
        given: "an admin and two organizations"
        def admin = dataBuilder.user().asAdmin().persist()
        Organization first = track(organizationService.createOrganization(
                Organization.forCreation(
                        "First Slug Org",
                        null,
                        null,
                        null,
                        true,
                        new OrganizationProfile("shared-slug", null, null, null),
                        OrganizationType.PARTNER
                ),
                admin.id()
        ))
        Organization second = track(organizationService.createOrganization(
                Organization.forCreation(
                        "Second Slug Org",
                        null,
                        null,
                        null,
                        true,
                        new OrganizationProfile("second-slug", null, null, null),
                        OrganizationType.PARTNER
                ),
                admin.id()
        ))

        when: "creating a third org with the same slug in uppercase"
        organizationService.createOrganization(
                Organization.forCreation(
                        "Third Slug Org",
                        null,
                        null,
                        null,
                        true,
                        new OrganizationProfile("SHARED-SLUG", null, null, null),
                        OrganizationType.PARTNER
                ),
                admin.id()
        )

        then: "CONFLICT is thrown"
        HttpStatusException createEx = thrown()
        createEx.status == HttpStatus.CONFLICT

        when: "updating second org to first org's slug"
        organizationService.updateOrganization(
                second.id(),
                Organization.forUpdate(
                        second.id(),
                        "Second Slug Org",
                        null,
                        null,
                        null,
                        true,
                        new OrganizationProfile("shared-slug", null, null, null)
                ),
                admin.id()
        )

        then: "CONFLICT is thrown"
        HttpStatusException updateEx = thrown()
        updateEx.status == HttpStatus.CONFLICT

        when: "updating first org keeping its own slug"
        Organization kept = organizationService.updateOrganization(
                first.id(),
                Organization.forUpdate(
                        first.id(),
                        "First Slug Renamed",
                        null,
                        null,
                        null,
                        true,
                        new OrganizationProfile("SHARED-SLUG", null, null, null)
                ),
                admin.id()
        )

        then: "update succeeds and keeps normalized slug"
        verifyAll(kept) {
            name() == "First Slug Renamed"
            slug() == "shared-slug"
        }
    }

    def "personal workspaces must stay private and cannot be verified"() {
        given: "a creator user"
        def creator = dataBuilder.user().asStandardUser().persist()

        when: "attempting to create a public or null-visibility personal workspace"
        organizationService.createOrganization(
                Organization.forCreation(
                        "Public Workspace",
                        null,
                        null,
                        null,
                        true,
                        OrganizationProfile.EMPTY,
                        OrganizationType.PERSONAL_WORKSPACE
                ),
                creator.id()
        )

        then: "BAD_REQUEST is thrown"
        HttpStatusException publicCreateEx = thrown()
        publicCreateEx.status == HttpStatus.BAD_REQUEST

        when: "attempting to create a personal workspace with null isPublic"
        organizationService.createOrganization(
                Organization.forCreation(
                        "Null Visibility Workspace",
                        null,
                        null,
                        null,
                        null,
                        OrganizationProfile.EMPTY,
                        OrganizationType.PERSONAL_WORKSPACE
                ),
                creator.id()
        )

        then: "BAD_REQUEST is thrown"
        HttpStatusException nullCreateEx = thrown()
        nullCreateEx.status == HttpStatus.BAD_REQUEST

        when: "creating a private personal workspace"
        Organization workspace = track(organizationService.createOrganization(
                Organization.forCreation(
                        "Private Workspace",
                        null,
                        null,
                        null,
                        false,
                        OrganizationProfile.EMPTY,
                        OrganizationType.PERSONAL_WORKSPACE
                ),
                creator.id()
        ))

        then: "it is created as PERSONAL_WORKSPACE and private"
        verifyAll(workspace) {
            organizationType() == OrganizationType.PERSONAL_WORKSPACE
            isPublic() == false
        }

        when: "attempting to flip the personal workspace to public"
        organizationService.updateOrganization(
                workspace.id(),
                Organization.forUpdate(workspace.id(), "Private Workspace", null, null, null, true),
                creator.id()
        )

        then: "BAD_REQUEST is thrown"
        HttpStatusException publicUpdateEx = thrown()
        publicUpdateEx.status == HttpStatus.BAD_REQUEST

        when: "attempting to update the personal workspace with null isPublic"
        organizationService.updateOrganization(
                workspace.id(),
                Organization.forUpdate(workspace.id(), "Private Workspace", null, null, null, null),
                creator.id()
        )

        then: "BAD_REQUEST is thrown"
        HttpStatusException nullUpdateEx = thrown()
        nullUpdateEx.status == HttpStatus.BAD_REQUEST

        when: "global admin attempts to verify the personal workspace"
        def admin = dataBuilder.user().asAdmin().persist()
        moderationService.updateOrganizationVerificationStatus(workspace.id(), VerificationStatus.VERIFIED, "Should fail", admin.id())

        then: "BAD_REQUEST is thrown"
        HttpStatusException verifyEx = thrown()
        verifyEx.status == HttpStatus.BAD_REQUEST
    }

    @Unroll
    def "saveOrConflict maps SQLState 23505 to 409 CONFLICT on #operation and rethrows other SQLStates"() {
        given: "a unit-tested DefaultOrganizationService whose repository throws DataAccessException with #sqlState"
        OrganizationRepository mockOrgRepo = Mock(OrganizationRepository)
        OrganizationUserRepository mockOrgUserRepo = Mock(OrganizationUserRepository)
        OrganizationEndorsementRepository mockEndorseRepo = Mock(OrganizationEndorsementRepository)
        UserRepository mockUserRepo = Mock(UserRepository)
        AuthorizationService unitAuth = new AuthorizationService(
                Mock(PermissionQueryRepository),
                mockUserRepo,
                Mock(LocationRepository),
                Mock(BoundaryRepository),
                new GeometryFactory()
        )
        DefaultOrganizationService unitService = new DefaultOrganizationService(
                mockOrgRepo,
                mockOrgUserRepo,
                mockEndorseRepo,
                mockUserRepo,
                unitAuth,
                Mock(LocationRepository),
                Mock(JdbcOperations)
        )

        UUID actorId = UUID.randomUUID()
        UUID targetUserId = UUID.randomUUID()
        UUID orgId = UUID.randomUUID()
        UUID endorsingOrgId = UUID.randomUUID()
        User admin = new User(actorId, "admin@example.com", UserRole.GLOBAL_ADMIN, OffsetDateTime.now(ZoneOffset.UTC))
        User targetUser = new User(targetUserId, "target@example.com", UserRole.STANDARD_USER, OffsetDateTime.now(ZoneOffset.UTC))
        Organization partnerOrg = new Organization(orgId, "Partner Org", null, null, null, true, VerificationStatus.VERIFIED, null, [])
        Organization endorsingOrg = new Organization(endorsingOrgId, "Endorsing Org", null, null, null, true, VerificationStatus.VERIFIED, null, [])
        DataAccessException dbEx = new DataAccessException("constraint failure", new SQLException("constraint", sqlState))

        mockUserRepo.findById(actorId) >> Optional.of(admin)
        mockUserRepo.findById(targetUserId) >> Optional.of(targetUser)
        mockOrgRepo.lockByIdForUpdate(orgId) >> Optional.of(orgId)
        mockOrgRepo.findById(orgId) >> Optional.of(partnerOrg)
        mockOrgRepo.findById(endorsingOrgId) >> Optional.of(endorsingOrg)
        mockOrgRepo.save(_ as Organization) >> { throw dbEx }
        mockOrgRepo.update(_ as Organization) >> { throw dbEx }
        mockOrgUserRepo.existsById(_ as OrganizationUserId) >> false
        mockOrgUserRepo.findById(new OrganizationUserId(targetUserId, orgId)) >> Optional.of(new OrganizationUser(new OrganizationUserId(targetUserId, orgId), OrganizationUserRole.ORG_MEMBER))
        mockOrgUserRepo.findFirstByIdOrganizationIdAndRole(orgId, OrganizationUserRole.LEAD_ORG_ADMIN) >> Optional.empty()
        mockOrgUserRepo.save(_ as OrganizationUser) >> { throw dbEx }
        mockOrgUserRepo.updateRole(targetUserId, orgId, _ as OrganizationUserRole) >> { throw dbEx }
        mockEndorseRepo.findByEndorsingOrganizationIdAndEndorsedOrganizationId(endorsingOrgId, orgId) >> Optional.empty()
        mockEndorseRepo.save(_ as OrganizationEndorsement) >> { throw dbEx }

        when: "executing #operation"
        switch (operation) {
            case "createOrganization" -> unitService.createOrganization(
                    Organization.forCreation("Slug Race", null, null, null, true, new OrganizationProfile("slug-race", null, null, null), OrganizationType.PARTNER),
                    actorId
            )
            case "updateOrganization" -> unitService.updateOrganization(
                    orgId,
                    Organization.forUpdate(orgId, "Slug Race", null, null, null, true, new OrganizationProfile("slug-race", null, null, null)),
                    actorId
            )
            case "addOrganizationUser" -> unitService.addOrganizationUser(
                    new CreateOrganizationUserRequest(targetUserId, orgId, OrganizationUserRole.ORG_MEMBER),
                    actorId
            )
            case "updateOrganizationUser" -> unitService.updateOrganizationUser(
                    targetUserId,
                    orgId,
                    new UpdateOrganizationUserRequest(OrganizationUserRole.LEAD_ORG_ADMIN),
                    actorId
            )
            case "transferLeadOrgAdmin" -> unitService.transferLeadOrgAdmin(orgId, targetUserId, actorId)
            case "requestEndorsement" -> unitService.requestEndorsement(orgId, endorsingOrgId, "Please endorse", actorId)
        }

        then: "23505 converts to 409 CONFLICT and other SQLStates rethrow DataAccessException"
        Throwable ex = thrown()
        verifyAll {
            sqlState != "23505" || (ex instanceof HttpStatusException && (ex as HttpStatusException).status == HttpStatus.CONFLICT)
            sqlState == "23505" || ex.is(dbEx)
        }

        where:
        [operation, sqlState] << [
                [
                        "createOrganization",
                        "updateOrganization",
                        "addOrganizationUser",
                        "updateOrganizationUser",
                        "transferLeadOrgAdmin",
                        "requestEndorsement"
                ],
                ["23505", "23503"]
        ].combinations()
    }

    @Unroll
    def "#operation throws #expectedStatus when updateRole updates 0 rows"() {
        given: "a unit-tested DefaultOrganizationService whose updateRole returns 0 rows"
        OrganizationRepository mockOrgRepo = Mock(OrganizationRepository)
        OrganizationUserRepository mockOrgUserRepo = Mock(OrganizationUserRepository)
        UserRepository mockUserRepo = Mock(UserRepository)
        AuthorizationService unitAuth = new AuthorizationService(
                Mock(PermissionQueryRepository),
                mockUserRepo,
                Mock(LocationRepository),
                Mock(BoundaryRepository),
                new GeometryFactory()
        )
        DefaultOrganizationService unitService = new DefaultOrganizationService(
                mockOrgRepo,
                mockOrgUserRepo,
                Mock(OrganizationEndorsementRepository),
                mockUserRepo,
                unitAuth,
                Mock(LocationRepository),
                Mock(JdbcOperations)
        )

        UUID actorId = UUID.randomUUID()
        UUID targetUserId = UUID.randomUUID()
        UUID orgId = UUID.randomUUID()
        User admin = new User(actorId, "admin@example.com", UserRole.GLOBAL_ADMIN, OffsetDateTime.now(ZoneOffset.UTC))
        User targetUser = new User(targetUserId, "target@example.com", UserRole.STANDARD_USER, OffsetDateTime.now(ZoneOffset.UTC))

        mockUserRepo.findById(actorId) >> Optional.of(admin)
        mockUserRepo.findById(targetUserId) >> Optional.of(targetUser)
        mockOrgRepo.lockByIdForUpdate(orgId) >> Optional.of(orgId)
        mockOrgUserRepo.findById(new OrganizationUserId(targetUserId, orgId)) >> Optional.of(
                new OrganizationUser(new OrganizationUserId(targetUserId, orgId), OrganizationUserRole.ORG_MEMBER)
        )
        mockOrgUserRepo.findFirstByIdOrganizationIdAndRole(orgId, OrganizationUserRole.LEAD_ORG_ADMIN) >> Optional.empty()
        mockOrgUserRepo.updateRole(targetUserId, orgId, _ as OrganizationUserRole) >> 0L

        when: "executing #operation"
        if (operation == "transferLeadOrgAdmin") {
            unitService.transferLeadOrgAdmin(orgId, targetUserId, actorId)
        } else {
            unitService.updateOrganizationUser(
                    targetUserId,
                    orgId,
                    new UpdateOrganizationUserRequest(OrganizationUserRole.ORG_ADMIN),
                    actorId
            )
        }

        then: "expected HttpStatusException is thrown"
        HttpStatusException ex = thrown()
        verifyAll(ex) {
            status == expectedStatus
            message == expectedMessage
        }

        where:
        operation                || expectedStatus       | expectedMessage
        "transferLeadOrgAdmin"   || HttpStatus.CONFLICT  | "Target member is no longer part of this organization"
        "updateOrganizationUser" || HttpStatus.NOT_FOUND | "Organization user not found"
    }

    @Unroll
    def "HIERARCHY | updateOrganization rejects #hopCount-hop cycle with 400 BAD_REQUEST"() {
        given: "a global admin and a #hopCount-hop organization chain"
        def admin = dataBuilder.user().asAdmin().persist()
        List<Organization> chain = []
        Organization previous = null
        (1..hopCount).each { int idx ->
            previous = dataBuilder.organization()
                    .withName("Svc Hop ${hopCount}-${idx} ${UUID.randomUUID().toString().take(6)}")
                    .withParent(previous)
                    .persist()
            chain.add(previous)
        }
        Organization root = chain.first()
        Organization leaf = chain.last()

        when: "reparenting root under leaf"
        organizationService.updateOrganization(
                root.id(),
                Organization.forUpdate(root.id(), root.name(), root.websiteUrl(), leaf.id(), root.isPublic()),
                admin.id()
        )

        then: "400 Bad Request is thrown and root parent remains null"
        HttpStatusException ex = thrown()
        verifyAll {
            ex.status == HttpStatus.BAD_REQUEST
            organizationRepository.findById(root.id()).orElseThrow().parentId() == null
        }

        where:
        hopCount << [1, 2, 3, 4]
    }

    def "HIERARCHY | isAncestor handles missing parents and pre-existing cycles cleanly"() {
        given: "two organizations linked into a corrupt 2-node cycle via raw SQL and an unrelated org"
        def admin = dataBuilder.user().asAdmin().persist()
        def cycleA = dataBuilder.organization().withName("Cycle A").persist()
        def cycleB = dataBuilder.organization().withName("Cycle B").withParent(cycleA).persist()
        def unrelated = dataBuilder.organization().withName("Unrelated Org").persist()
        try (Connection conn = rawDataSource.connection;
             PreparedStatement ps = conn.prepareStatement("UPDATE organizations SET parent_id = ? WHERE id = ?")) {
            ps.setObject(1, cycleB.id())
            ps.setObject(2, cycleA.id())
            ps.executeUpdate()
        }

        when: "checking isAncestor for a missing parent and across the pre-existing cycle"
        boolean missingParentResult = organizationRepository.isAncestor(cycleA.id(), UUID.randomUUID())
        boolean cycleWalkResult = organizationRepository.isAncestor(unrelated.id(), cycleA.id())
        Organization updated = organizationService.updateOrganization(
                cycleA.id(),
                Organization.forUpdate(cycleA.id(), "Cycle A Routine Edit", cycleA.websiteUrl(), cycleB.id(), cycleA.isPublic()),
                admin.id()
        )

        then: "queries terminate cleanly and routine edit keeping existing parent succeeds"
        verifyAll {
            !missingParentResult
            !cycleWalkResult
            updated.name() == "Cycle A Routine Edit"
            updated.parentId() == cycleB.id()
        }
    }

    private static final String ORGANIZATION_CYCLE_SQL = """
        WITH RECURSIVE walk (id, parent_id, path, has_cycle) AS (
            SELECT id, parent_id, ARRAY[id], FALSE FROM organizations WHERE parent_id IS NOT NULL
            UNION ALL
            SELECT o.id, o.parent_id, w.path || o.id, o.id = ANY(w.path)
            FROM organizations o JOIN walk w ON o.id = w.parent_id WHERE NOT w.has_cycle
        )
        SELECT EXISTS (SELECT 1 FROM walk WHERE has_cycle)
    """

    private void verifyOpposingReparentRound(int round, UUID adminId) {
        def orgA = dataBuilder.organization().withName("Svc Race A ${round}").persist()
        def orgB = dataBuilder.organization().withName("Svc Race B ${round}").persist()
        List<HttpStatus> statuses = runConcurrentStatusPair(
                {
                    organizationService.updateOrganization(
                            orgA.id(),
                            Organization.forUpdate(orgA.id(), orgA.name(), orgA.websiteUrl(), orgB.id(), true),
                            adminId
                    )
                    return HttpStatus.OK
                },
                {
                    organizationService.updateOrganization(
                            orgB.id(),
                            Organization.forUpdate(orgB.id(), orgB.name(), orgB.websiteUrl(), orgA.id(), true),
                            adminId
                    )
                    return HttpStatus.OK
                }
        )
        boolean hasCycle = queryBoolean(ORGANIZATION_CYCLE_SQL)
        verifyAll {
            statuses.count { it == HttpStatus.OK } == 1
            statuses.count { it == HttpStatus.BAD_REQUEST } == 1
            !hasCycle
        }
    }

    def "HIERARCHY | concurrent updateOrganization calls never create a cycle"() {
        given: "a global admin"
        def admin = dataBuilder.user().asAdmin().persist()

        expect: "across 10 concurrent rounds, opposing reparents leave zero cycles in PostgreSQL"
        (1..10).each { int round ->
            verifyOpposingReparentRound(round, admin.id())
        }
    }

    def "getEndorsementsForOrganization throws 404 for hidden org"() {
        given: "a private unverified org and an outsider"
        def privateOrg = dataBuilder.organization().withName("Hidden Endorsements").asPrivate().unverified().persist()
        def outsider = dataBuilder.user().asStandardUser().persist()

        when: "outsider requests endorsements for the private org"
        organizationService.getEndorsementsForOrganization(privateOrg.id(), outsider.id())

        then: "404 NOT_FOUND with Organization not found is thrown"
        HttpStatusException hiddenEx = thrown()
        verifyAll(hiddenEx) {
            status == HttpStatus.NOT_FOUND
            message == "Organization not found"
        }
    }

    @Unroll
    def "getEndorsementsForOrganization throws 401 for deleted actor on #orgScenario org"() {
        given: "a deleted user and a target organization ID"
        def deletedUser = dataBuilder.user().asStandardUser().withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC)).persist()
        UUID targetId = switch (orgScenario) {
            case "public" -> dataBuilder.organization().withName("Public Endorsements").asPublic().verified().persist().id()
            case "private" -> dataBuilder.organization().withName("Private Endorsements").asPrivate().unverified().persist().id()
            default -> UUID.randomUUID()
        }

        when: "deleted user requests endorsements for the organization"
        organizationService.getEndorsementsForOrganization(targetId, deletedUser.id())

        then: "401 UNAUTHORIZED is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        orgScenario << ["public", "private", "missing"]
    }

    @Unroll
    def "J3-3 | concurrent #operation calls never remove or demote the last active ORG_ADMIN"() {
        expect: "across 10 concurrent rounds, only one admin leaves and one remains active"
        (1..10).each { int round ->
            def org = dataBuilder.organization().withName("Svc Sole Admin Race ${operation} ${round}").asPublic().persist()
            def adminA = dataBuilder.user().asStandardUser().persist()
            def adminB = dataBuilder.user().asStandardUser().persist()
            dataBuilder.organizationUser().asOrgAdmin(adminA, org).persist()
            dataBuilder.organizationUser().asOrgAdmin(adminB, org).persist()

            List<HttpStatus> statuses = runConcurrentStatusPair(
                    {
                        if (operation == "deleteOrganizationUser") {
                            organizationService.deleteOrganizationUser(adminA.id(), org.id(), adminA.id())
                        } else {
                            organizationService.updateOrganizationUser(
                                    adminA.id(),
                                    org.id(),
                                    new UpdateOrganizationUserRequest(OrganizationUserRole.ORG_MEMBER),
                                    adminA.id()
                            )
                        }
                        return HttpStatus.OK
                    },
                    {
                        if (operation == "deleteOrganizationUser") {
                            organizationService.deleteOrganizationUser(adminB.id(), org.id(), adminB.id())
                        } else {
                            organizationService.updateOrganizationUser(
                                    adminB.id(),
                                    org.id(),
                                    new UpdateOrganizationUserRequest(OrganizationUserRole.ORG_MEMBER),
                                    adminB.id()
                            )
                        }
                        return HttpStatus.OK
                    }
            )
            int remainingAdmins = organizationUserRepository.findByIdOrganizationId(org.id())
                    .count { it.role() == OrganizationUserRole.ORG_ADMIN }
            verifyAll {
                statuses.count { it == HttpStatus.OK } == 1
                statuses.count { it == HttpStatus.CONFLICT } == 1
                remainingAdmins == 1
            }
        }

        where:
        operation << ["deleteOrganizationUser", "updateOrganizationUser"]
    }

    def "concurrent transferLeadOrgAdmin calls allow only one transfer and reject the second with 403"() {
        expect: "across 10 concurrent rounds, only one transfer succeeds and the loser sees 403 FORBIDDEN"
        (1..10).each { int round ->
            def org = dataBuilder.organization().withName("Svc Lead Transfer Race ${round}").asPublic().persist()
            def leadA = dataBuilder.user().asStandardUser().persist()
            def memberB = dataBuilder.user().asStandardUser().persist()
            def memberC = dataBuilder.user().asStandardUser().persist()
            dataBuilder.organizationUser().asLeadOrgAdmin(leadA, org).persist()
            dataBuilder.organizationUser().asOrgMember(memberB, org).persist()
            dataBuilder.organizationUser().asOrgMember(memberC, org).persist()

            List<HttpStatus> statuses = runConcurrentStatusPair(
                    {
                        organizationService.transferLeadOrgAdmin(org.id(), memberB.id(), leadA.id())
                        return HttpStatus.OK
                    },
                    {
                        organizationService.transferLeadOrgAdmin(org.id(), memberC.id(), leadA.id())
                        return HttpStatus.OK
                    }
            )
            List<OrganizationUser> members = organizationUserRepository.findByIdOrganizationId(org.id())
            List<OrganizationUser> leads = members.findAll { it.role() == OrganizationUserRole.LEAD_ORG_ADMIN }
            UUID winningLeadId = leads.size() == 1 ? leads.first().id().userId() : null
            UUID losingMemberId = winningLeadId == memberB.id() ? memberC.id() : memberB.id()
            verifyAll {
                statuses.count { it == HttpStatus.OK } == 1
                statuses.count { it == HttpStatus.FORBIDDEN } == 1
                leads.size() == 1
                winningLeadId in [memberB.id(), memberC.id()]
                members.find { it.id().userId() == leadA.id() }?.role() == OrganizationUserRole.ORG_ADMIN
                members.find { it.id().userId() == losingMemberId }?.role() == OrganizationUserRole.ORG_MEMBER
            }
        }
    }

    private List<UUID> findOrganizationLocationIds(UUID organizationId) {
        List<UUID> ids = []
        try (Connection conn = rawDataSource.connection;
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT location_id FROM organization_locations WHERE organization_id = ? ORDER BY location_id::text"
             )) {
            ps.setObject(1, organizationId)
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getObject(1, UUID))
                }
            }
        }
        return ids
    }

    private long countLocationLinks(UUID locationId) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT COUNT(*) FROM organization_locations WHERE location_id = ?"
             )) {
            ps.setObject(1, locationId)
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L
            }
        }
    }

    private long countOrganizationsByName(String name) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT COUNT(*) FROM organizations WHERE name = ?"
             )) {
            ps.setString(1, name)
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L
            }
        }
    }

    private Location persistDetailedLocation(String label, double lon, double lat) {
        return dataBuilder.location()
                .withName("${label} Site")
                .withAddress("100 ${label} Ave", "Denver", "CO", "80202", "US")
                .atPoint(lon, lat)
                .withTimezone("America/Denver")
                .withAccessibilityNotes("${label} step-free entrance")
                .persist()
    }

    @Unroll
    def "createOrganization saves and hydrates locations for #scenario"() {
        given: "an admin user and two persisted locations"
        def admin = dataBuilder.user().asAdmin().persist()
        Location loc1 = persistDetailedLocation("Primary", -104.9903d, 39.7392d)
        Location loc2 = persistDetailedLocation("Secondary", -104.9850d, 39.7400d)

        List<Location> inputLocations = switch (scenario) {
            case "null" -> null
            case "empty list" -> List.of()
            case "single full location" -> [loc1]
            case "multiple ID stubs" -> [Location.forId(loc1.id()), Location.forId(loc2.id())]
            case "altered field stub" -> [new Location(
                    loc1.id(),
                    "Tampered Name",
                    "999 Fake St",
                    "Nowhere",
                    "XX",
                    "00000",
                    "ZZ",
                    null,
                    "UTC",
                    "Tampered notes"
            )]
            case "duplicate location IDs" -> [loc1, loc1, loc2]
            default -> throw new IllegalArgumentException(scenario)
        }
        List<Location> expectedLocations = switch (scenario) {
            case "null", "empty list" -> []
            case "single full location", "altered field stub" -> [loc1]
            default -> [loc1, loc2]
        }
        List<UUID> expectedIds = expectedLocations*.id()

        when: "creating the organization with #scenario"
        Organization created = track(organizationService.createOrganization(
                Organization.forCreation("Loc Create ${scenario} ${UUID.randomUUID().toString().take(6)}", null, null, null, true)
                        .withLocations(inputLocations),
                admin.id()
        ))

        then: "join rows match deduplicated IDs, DB locations stay intact, and findById hydrates full DB fields"
        Organization fetched = organizationRepository.findById(created.id()).orElseThrow()
        Location dbLoc1 = locationRepository.findById(loc1.id()).orElseThrow()
        List<UUID> persistedIds = findOrganizationLocationIds(created.id())
        verifyAll {
            persistedIds.size() == expectedIds.size()
            persistedIds as Set == expectedIds as Set
            created.locations()*.id() == expectedIds
            expectedLocations.every { Location expected ->
                Location createdLoc = created.locations().find { it.id() == expected.id() }
                createdLoc != null &&
                        createdLoc.geom() != null &&
                        Math.abs(createdLoc.geom().x - expected.geom().x) < 1e-6 &&
                        Math.abs(createdLoc.geom().y - expected.geom().y) < 1e-6
            }
            fetched.locations() != null
            fetched.locations().size() == expectedIds.size()
            fetched.locations()*.id() as Set == expectedIds as Set
            expectedLocations.every { Location expected ->
                Location actual = fetched.locations().find { it.id() == expected.id() }
                actual != null &&
                        actual.name() == expected.name() &&
                        actual.addressLine() == expected.addressLine() &&
                        actual.city() == expected.city() &&
                        actual.accessibilityNotes() == expected.accessibilityNotes() &&
                        actual.timezone() == expected.timezone() &&
                        actual.geom() != null &&
                        Math.abs(actual.geom().x - expected.geom().x) < 1e-6 &&
                        Math.abs(actual.geom().y - expected.geom().y) < 1e-6
            }
            dbLoc1.name() == loc1.name()
            dbLoc1.addressLine() == loc1.addressLine()
            dbLoc1.accessibilityNotes() == loc1.accessibilityNotes()
        }

        where:
        scenario << [
                "null",
                "empty list",
                "single full location",
                "multiple ID stubs",
                "altered field stub",
                "duplicate location IDs"
        ]
    }

    @Unroll
    def "createOrganization rejects #scenario with BAD_REQUEST and rolls back"() {
        given: "an admin user, a valid location, and an invalid location input"
        def admin = dataBuilder.user().asAdmin().persist()
        Location validLoc = persistDetailedLocation("RollbackValid", -104.9903d, 39.7392d)
        Location unsavedLoc = Location.forCreation("Unsaved Site", "1 Main St", "Denver", "CO", "80202", "US", null)
        List<Location> badLocations = switch (scenario) {
            case "null element" -> [null]
            case "unsaved location with null id" -> [unsavedLoc]
            case "non-existent location ID" -> [Location.forId(UUID.randomUUID())]
            case "valid and non-existent location IDs" -> [validLoc, Location.forId(UUID.randomUUID())]
            default -> throw new IllegalArgumentException(scenario)
        }
        String orgName = "Rollback Org ${scenario} ${UUID.randomUUID().toString().take(8)}"

        when: "creating the organization"
        organizationService.createOrganization(
                Organization.forCreation(orgName, null, null, null, true).withLocations(badLocations),
                admin.id()
        )

        then: "BAD_REQUEST is thrown and neither org nor join rows are saved"
        HttpStatusException ex = thrown()
        verifyAll {
            ex.status == HttpStatus.BAD_REQUEST
            countOrganizationsByName(orgName) == 0L
            countLocationLinks(validLoc.id()) == 0L
        }

        where:
        scenario << [
                "null element",
                "unsaved location with null id",
                "non-existent location ID",
                "valid and non-existent location IDs"
        ]
    }

    @Unroll
    def "createOrganization fails with #expectedStatus before location lookup when #scenario"() {
        given: "a caller and an optional parent org"
        def caller = dataBuilder.user().asStandardUser().persist()
        def parentOrg = hasParent ? dataBuilder.organization().withName("Auth Precedence Parent").asPublic().persist() : null
        UUID actorId = missingCreator ? UUID.randomUUID() : caller.id()

        when: "creating an organization with a non-existent location ID"
        organizationService.createOrganization(
                Organization.forCreation("Auth Precedence Org", null, null, parentOrg?.id(), true)
                        .withLocations([Location.forId(UUID.randomUUID())]),
                actorId
        )

        then: "auth fails with #expectedStatus before location lookup"
        HttpStatusException ex = thrown()
        verifyAll(ex) {
            status == expectedStatus
            message != "One or more referenced locations do not exist"
        }

        where:
        scenario                        | missingCreator | hasParent || expectedStatus
        "creator user is missing"       | true           | false     || HttpStatus.UNAUTHORIZED
        "non-admin links under parent"  | false          | true      || HttpStatus.FORBIDDEN
    }

    def "createOrganization rolls back organization_locations on duplicate slug conflict"() {
        given: "an admin, an existing org with a slug, and a valid location"
        def admin = dataBuilder.user().asAdmin().persist()
        String slug = "dup-loc-slug-${UUID.randomUUID().toString().take(8)}"
        dataBuilder.organization().withName("Existing Slug Holder").withSlug(slug).persist()
        Location loc = persistDetailedLocation("SlugConflict", -104.9903d, 39.7392d)

        when: "creating a second organization with the same slug and valid location"
        organizationService.createOrganization(
                Organization.forCreation(
                        "Duplicate Slug With Loc",
                        null,
                        null,
                        null,
                        true,
                        new OrganizationProfile(slug, null, null, null),
                        OrganizationType.PARTNER
                ).withLocations([loc]),
                admin.id()
        )

        then: "CONFLICT is thrown and zero join rows remain"
        HttpStatusException ex = thrown()
        verifyAll {
            ex.status == HttpStatus.CONFLICT
            countLocationLinks(loc.id()) == 0L
        }
    }

    def "updateOrganization with null locations keeps existing organization_locations intact"() {
        given: "an admin and an organization linked to two locations"
        def admin = dataBuilder.user().asAdmin().persist()
        Location locA = persistDetailedLocation("KeepA", -104.9903d, 39.7392d)
        Location locB = persistDetailedLocation("KeepB", -104.9850d, 39.7400d)
        Organization created = track(organizationService.createOrganization(
                Organization.forCreation("Keep Locs Org", null, null, null, true).withLocations([locA, locB]),
                admin.id()
        ))

        when: "updating the organization name with null locations"
        Organization updated = organizationService.updateOrganization(
                created.id(),
                Organization.forUpdate(created.id(), "Keep Locs Renamed", null, null, null, true),
                admin.id()
        )

        then: "name updates while existing links stay intact and hydrated"
        Organization fetched = organizationRepository.findById(created.id()).orElseThrow()
        List<UUID> persistedIds = findOrganizationLocationIds(created.id())
        verifyAll {
            updated.name() == "Keep Locs Renamed"
            updated.locations()*.id() as Set == [locA.id(), locB.id()] as Set
            persistedIds.size() == 2
            persistedIds as Set == [locA.id(), locB.id()] as Set
            fetched.locations()*.id() as Set == [locA.id(), locB.id()] as Set
        }
    }

    @Unroll
    def "updateOrganization #scenario without changing shared location rows"() {
        given: "an admin, two locations, and an organization starting with #initialKeys"
        def admin = dataBuilder.user().asAdmin().persist()
        Location locA = persistDetailedLocation("UpdA", -104.9903d, 39.7392d)
        Location locB = persistDetailedLocation("UpdB", -104.9850d, 39.7400d)
        Map<String, Location> byKey = [A: locA, B: locB]
        List<Location> initialLocs = initialKeys.collect { byKey[it] }
        Organization created = track(organizationService.createOrganization(
                Organization.forCreation("Update Locs ${scenario} ${UUID.randomUUID().toString().take(6)}", null, null, null, true)
                        .withLocations(initialLocs),
                admin.id()
        ))

        List<Location> requestLocs = switch (requestMode) {
            case "B" -> [locB]
            case "A,B" -> [locA, locB]
            case "B,B" -> [locB, locB]
            case "alteredB" -> [new Location(locB.id(), "Altered", "999 Fake", "Fake", "XX", "00000", "ZZ", null, "UTC", "Altered")]
            case "empty" -> List.of()
            case "A" -> [locA]
            case "A,A" -> [locA, locA]
            case "B,A" -> [locB, locA]
            default -> throw new IllegalArgumentException(requestMode)
        }
        List<Location> expectedLocs = expectedKeys.collect { byKey[it] }
        List<UUID> expectedIds = expectedLocs*.id()

        when: "updating the organization locations"
        Organization updated = organizationService.updateOrganization(
                created.id(),
                Organization.forUpdate(created.id(), created.name(), null, null, null, true).withLocations(requestLocs),
                admin.id()
        )

        then: "join table matches expected IDs, shared locations stay unmodified, and findById hydrates DB values"
        Organization fetched = organizationRepository.findById(created.id()).orElseThrow()
        Location dbLocA = locationRepository.findById(locA.id()).orElseThrow()
        Location dbLocB = locationRepository.findById(locB.id()).orElseThrow()
        List<UUID> persistedIds = findOrganizationLocationIds(created.id())
        verifyAll {
            updated.locations()*.id() == expectedIds
            persistedIds.size() == expectedIds.size()
            persistedIds as Set == expectedIds as Set
            fetched.locations()*.id() as Set == expectedIds as Set
            expectedLocs.every { Location expected ->
                Location actual = updated.locations().find { it.id() == expected.id() }
                Location fetchedLoc = fetched.locations().find { it.id() == expected.id() }
                actual != null &&
                        actual.name() == expected.name() &&
                        actual.addressLine() == expected.addressLine() &&
                        actual.accessibilityNotes() == expected.accessibilityNotes() &&
                        actual.geom() != null &&
                        Math.abs(actual.geom().x - expected.geom().x) < 1e-6 &&
                        Math.abs(actual.geom().y - expected.geom().y) < 1e-6 &&
                        fetchedLoc != null &&
                        fetchedLoc.geom() != null &&
                        Math.abs(fetchedLoc.geom().x - expected.geom().x) < 1e-6 &&
                        Math.abs(fetchedLoc.geom().y - expected.geom().y) < 1e-6
            }
            dbLocA.name() == locA.name()
            dbLocB.name() == locB.name()
            dbLocB.addressLine() == locB.addressLine()
        }

        where:
        scenario                     | initialKeys | requestMode | expectedKeys
        "swaps locA to locB"         | ["A"]       | "B"         | ["B"]
        "expands locA to locA, locB" | ["A"]       | "A,B"       | ["A", "B"]
        "deduplicates locB, locB"    | ["A"]       | "B,B"       | ["B"]
        "ignores altered stub on B"  | ["A"]       | "alteredB"  | ["B"]
        "clears with empty list"     | ["A"]       | "empty"     | []
        "no-op with same ID"         | ["A"]       | "A"         | ["A"]
        "no-op with duplicate ID"    | ["A"]       | "A,A"       | ["A"]
        "no-op with reordered IDs"   | ["A", "B"]  | "B,A"       | ["B", "A"]
    }

    @Unroll
    def "updateOrganization rejects #scenario with BAD_REQUEST and keeps existing links"() {
        given: "an admin and an organization linked to one valid location"
        def admin = dataBuilder.user().asAdmin().persist()
        Location existingLoc = persistDetailedLocation("KeepOnError", -104.9903d, 39.7392d)
        Organization created = track(organizationService.createOrganization(
                Organization.forCreation("Error Rollback Org ${UUID.randomUUID().toString().take(6)}", null, null, null, true)
                        .withLocations([existingLoc]),
                admin.id()
        ))
        Location unsavedLoc = Location.forCreation("Unsaved Site", "1 Main St", "Denver", "CO", "80202", "US", null)
        List<Location> badLocations = switch (scenario) {
            case "null element" -> [null]
            case "unsaved location with null id" -> [unsavedLoc]
            case "non-existent location ID" -> [Location.forId(UUID.randomUUID())]
            case "valid and non-existent location IDs" -> [existingLoc, Location.forId(UUID.randomUUID())]
            default -> throw new IllegalArgumentException(scenario)
        }

        when: "updating the organization with invalid locations"
        organizationService.updateOrganization(
                created.id(),
                Organization.forUpdate(created.id(), created.name(), null, null, null, true).withLocations(badLocations),
                admin.id()
        )

        then: "BAD_REQUEST is thrown and existing link remains intact"
        HttpStatusException ex = thrown()
        verifyAll {
            ex.status == HttpStatus.BAD_REQUEST
            findOrganizationLocationIds(created.id()) == [existingLoc.id()]
        }

        where:
        scenario << [
                "null element",
                "unsaved location with null id",
                "non-existent location ID",
                "valid and non-existent location IDs"
        ]
    }

    @Unroll
    def "updateOrganization fails with #expectedStatus before location lookup when #scenario"() {
        given: "an existing organization when testing unauthorized caller"
        def actor = dataBuilder.user().asStandardUser().persist()
        def admin = dataBuilder.user().asAdmin().persist()
        UUID orgId = missingOrg
                ? UUID.randomUUID()
                : track(organizationService.createOrganization(
                        Organization.forCreation("Update Auth Precedence", null, null, null, true),
                        admin.id()
                )).id()
        UUID callerId = missingOrg ? admin.id() : actor.id()

        when: "updating with a non-existent location ID"
        organizationService.updateOrganization(
                orgId,
                Organization.forUpdate(orgId, "Updated Name", null, null, null, true)
                        .withLocations([Location.forId(UUID.randomUUID())]),
                callerId
        )

        then: "expected error is thrown before location lookup"
        HttpStatusException ex = thrown()
        verifyAll(ex) {
            status == expectedStatus
            message != "One or more referenced locations do not exist"
        }

        where:
        scenario                       | missingOrg || expectedStatus
        "caller is not authorized"     | false      || HttpStatus.FORBIDDEN
        "organization does not exist"  | true       || HttpStatus.NOT_FOUND
    }

    @Unroll
    def "concurrent deleteLocation racing with #operation handles FK safely without 500"() {
        given: "a global admin"
        def admin = dataBuilder.user().asAdmin().persist()

        expect: "across 10 concurrent rounds, either link wins then delete cascades or delete wins and link gets 400"
        (1..10).each { int round ->
            Location loc = persistDetailedLocation("Race${operation}${round}", -104.9903d, 39.7392d)
            Organization existingOrg = operation == "updateOrganization"
                    ? track(organizationService.createOrganization(
                            Organization.forCreation("Race Update Org ${round}", null, null, null, true),
                            admin.id()
                    ))
                    : null
            String createName = "Race Create Org ${round} ${UUID.randomUUID().toString().take(6)}"

            List<HttpStatus> statuses = runConcurrentStatusPair(
                    {
                        locationService.deleteLocation(loc.id(), admin.id())
                        return HttpStatus.OK
                    },
                    {
                        if (operation == "createOrganization") {
                            Organization created = organizationService.createOrganization(
                                    Organization.forCreation(createName, null, null, null, true)
                                            .withLocations([Location.forId(loc.id())]),
                                    admin.id()
                            )
                            track(created)
                        } else {
                            organizationService.updateOrganization(
                                    existingOrg.id(),
                                    Organization.forUpdate(existingOrg.id(), existingOrg.name(), null, null, null, true)
                                            .withLocations([Location.forId(loc.id())]),
                                    admin.id()
                            )
                        }
                        return HttpStatus.OK
                    }
            )
            verifyAll {
                statuses[0] == HttpStatus.OK
                statuses[1] in [HttpStatus.OK, HttpStatus.BAD_REQUEST]
                locationRepository.findById(loc.id()).isEmpty()
                countLocationLinks(loc.id()) == 0L
            }
        }

        where:
        operation << ["createOrganization", "updateOrganization"]
    }

    def "concurrent updateOrganization location replacements commit cleanly without deadlock"() {
        given: "a global admin"
        def admin = dataBuilder.user().asAdmin().persist()

        expect: "across 10 concurrent rounds, one committed location replacement wins cleanly"
        (1..10).each { int round ->
            Location locA = persistDetailedLocation("ConcA${round}", -104.9903d, 39.7392d)
            Location locB = persistDetailedLocation("ConcB${round}", -104.9850d, 39.7400d)
            Location locC = persistDetailedLocation("ConcC${round}", -104.9800d, 39.7410d)
            Organization org = track(organizationService.createOrganization(
                    Organization.forCreation("Conc Replace Org ${round}", null, null, null, true)
                            .withLocations([locA]),
                    admin.id()
            ))

            List<HttpStatus> statuses = runConcurrentStatusPair(
                    {
                        organizationService.updateOrganization(
                                org.id(),
                                Organization.forUpdate(org.id(), org.name(), null, null, null, true)
                                        .withLocations([locB]),
                                admin.id()
                        )
                        return HttpStatus.OK
                    },
                    {
                        organizationService.updateOrganization(
                                org.id(),
                                Organization.forUpdate(org.id(), org.name(), null, null, null, true)
                                        .withLocations([locC]),
                                admin.id()
                        )
                        return HttpStatus.OK
                    }
            )
            List<UUID> finalLocationIds = findOrganizationLocationIds(org.id())
            verifyAll {
                statuses == [HttpStatus.OK, HttpStatus.OK]
                finalLocationIds in [[locB.id()], [locC.id()]]
            }
        }
    }
}
