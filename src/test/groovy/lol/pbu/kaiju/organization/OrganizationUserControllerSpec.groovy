package lol.pbu.kaiju.organization

import io.micronaut.core.type.Argument
import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

@MicronautTest(transactional = false)
class OrganizationUserControllerSpec extends BaseControllerSpec {

    @Inject
    OrganizationUserRepository organizationUserRepository

    @Inject
    OrganizationUserController organizationUserController

    /********** CREATE Tests **********/

    def "CREATE | should successfully save a valid organization user when called by org admin"() {
        given: "an organization with an existing lead org admin and a user to add as org admin"
        def org = dataBuilder.organization().withName("Lead Admin Present Org").asPublic().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(TestPersonas.LEO_LOCAL_ADMIN, org).persist()
        UUID userId = TestPersonas.VICTOR_VOLUNTEER.id
        UUID orgId = org.id()

        def request = new CreateOrganizationUserRequest(userId, orgId, OrganizationUserRole.ORG_ADMIN)

        when: "the organization user is added by org admin via HTTP POST"
        def response = client.exchange(
                asOrgAdmin(HttpRequest.POST("/organization-users", request), TestPersonas.LEO_LOCAL_ADMIN),
                OrganizationUser
        )
        OrganizationUser saved = track(response.body())

        then: "200 OK is returned and record is persisted"
        verifyAll {
            response.status == HttpStatus.OK
            saved.id().userId() == userId
            saved.id().organizationId() == orgId
            saved.role() == OrganizationUserRole.ORG_ADMIN
        }

        and: "it can be retrieved from the database"
        def result = organizationUserRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            result != null
            role() == OrganizationUserRole.ORG_ADMIN
        }
    }

    @Unroll
    def "CREATE | global admin auto-assigns LEAD_ORG_ADMIN when adding #requestedRole to a leadless organization"() {
        given: "an organization with no lead org admin yet"
        def org = dataBuilder.organization().withName("No Lead Org ${requestedRole}").asPublic().persist()
        dataBuilder.organizationUser().asOrgAdmin(TestPersonas.LEO_LOCAL_ADMIN, org).persist()
        def targetUser = dataBuilder.user().asStandardUser().persist()
        def request = new CreateOrganizationUserRequest(targetUser.id(), org.id(), requestedRole)

        when: "global admin adds the user via HTTP POST"
        def response = client.exchange(
                asGlobalAdmin(HttpRequest.POST("/organization-users", request), TestPersonas.SARAH_ADMIN),
                OrganizationUser
        )
        OrganizationUser saved = track(response.body())

        then: "the user is promoted to LEAD_ORG_ADMIN"
        verifyAll {
            response.status == HttpStatus.OK
            saved.role() == OrganizationUserRole.LEAD_ORG_ADMIN
        }

        where:
        requestedRole << [OrganizationUserRole.ORG_ADMIN, OrganizationUserRole.LEAD_ORG_ADMIN]
    }

    def "CREATE | returns 409 CONFLICT when adding LEAD_ORG_ADMIN to an organization that already has one"() {
        given: "an organization that already has a lead org admin"
        def org = dataBuilder.organization().withName("Existing Lead Org").asPublic().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(TestPersonas.LEO_LOCAL_ADMIN, org).persist()
        def targetUser = dataBuilder.user().asStandardUser().persist()
        def request = new CreateOrganizationUserRequest(targetUser.id(), org.id(), OrganizationUserRole.LEAD_ORG_ADMIN)

        when: "attempting to add a second LEAD_ORG_ADMIN"
        client.exchange(
                asOrgAdmin(HttpRequest.POST("/organization-users", request), TestPersonas.LEO_LOCAL_ADMIN),
                OrganizationUser
        )

        then: "409 CONFLICT is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.CONFLICT
    }

    def "CREATE | allows adding ORG_SPONSOR to an organization"() {
        given: "an organization with a lead org admin and a candidate sponsor"
        def org = dataBuilder.organization().withName("Sponsor Org").asPublic().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(TestPersonas.LEO_LOCAL_ADMIN, org).persist()
        def sponsor = dataBuilder.user().asStandardUser().persist()
        def request = new CreateOrganizationUserRequest(sponsor.id(), org.id(), OrganizationUserRole.ORG_SPONSOR)

        when: "adding the ORG_SPONSOR via HTTP POST"
        def response = client.exchange(
                asOrgAdmin(HttpRequest.POST("/organization-users", request), TestPersonas.LEO_LOCAL_ADMIN),
                OrganizationUser
        )
        OrganizationUser saved = track(response.body())

        then: "200 OK is returned with ORG_SPONSOR role"
        verifyAll {
            response.status == HttpStatus.OK
            saved.role() == OrganizationUserRole.ORG_SPONSOR
        }
    }

    def "CREATE | should throw 403 Forbidden when standard user attempts to add org user"() {
        given: "an unauthorized standard user"
        UUID orgId = TestPersonas.DENVER_METRO_BRANCH_ID
        UUID targetUserId = TestPersonas.VALERIE_VOLUNTEER.id

        def request = new CreateOrganizationUserRequest(targetUserId, orgId, OrganizationUserRole.ORG_ADMIN)

        when: "the standard user attempts to add org user via HTTP POST"
        client.exchange(
                asVolunteer(HttpRequest.POST("/organization-users", request), TestPersonas.VICTOR_VOLUNTEER),
                OrganizationUser
        )

        then: "a 403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "CREATE | should reject cross-org admin attempting to add user to another organization with 403 FORBIDDEN"() {
        given: "an org admin of Denver Metro Branch targeting Utah State Chapter"
        def request = new CreateOrganizationUserRequest(
                TestPersonas.VICTOR_VOLUNTEER.id,
                TestPersonas.UTAH_STATE_CHAPTER_ID,
                OrganizationUserRole.ORG_MEMBER
        )

        when: "the Denver org admin attempts to add a member to Utah State Chapter"
        client.exchange(
                asOrgAdmin(HttpRequest.POST("/organization-users", request), TestPersonas.LEO_LOCAL_ADMIN),
                OrganizationUser
        )

        then: "a 403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    @Unroll
    def "CREATE | should fail to save organization user with invalid data: #testCase"(String testCase, Map payload) {
        when: "an attempt is made to add with invalid data via HTTP POST"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/organization-users", payload)), OrganizationUser)

        then: "a 400 Bad Request exception is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        testCase            | payload
        "Null User ID"      | [userId: null, organizationId: UUID.randomUUID(), role: "ORG_ADMIN"]
        "Null Org ID"       | [userId: UUID.randomUUID(), organizationId: null, role: "ORG_ADMIN"]
        "Null Role"         | [userId: UUID.randomUUID(), organizationId: UUID.randomUUID(), role: null]
    }

    def "CREATE | should reject unauthenticated POST /organization-users with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to add org user"
        client.exchange(HttpRequest.POST("/organization-users", new CreateOrganizationUserRequest(UUID.randomUUID(), UUID.randomUUID(), OrganizationUserRole.ORG_ADMIN)))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    /********** READ Tests **********/

    def "READ | should retrieve an existing organization user by composite ID"() {
        given: "an existing user and organization"
        UUID userId = TestPersonas.LEO_LOCAL_ADMIN.id
        UUID orgId = TestPersonas.DENVER_METRO_BRANCH_ID

        when: "the organization user is requested via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/organization-users/${userId}/${orgId}")), OrganizationUser)
        OrganizationUser result = response.body()

        then: "200 OK is returned with the correct record"
        verifyAll {
            response.status == HttpStatus.OK
            result.id().userId() == userId
            result.id().organizationId() == orgId
            result.role() == OrganizationUserRole.ORG_ADMIN
        }
    }

    def "READ | should allow user to view their own organization membership"() {
        given: "a member of Denver Metro Branch"
        UUID userId = TestPersonas.LUKE_LOCAL_MEMBER.id
        UUID orgId = TestPersonas.DENVER_METRO_BRANCH_ID

        when: "the member reads their own membership record"
        def response = client.exchange(
                asOrgMember(HttpRequest.GET("/organization-users/${userId}/${orgId}"), TestPersonas.LUKE_LOCAL_MEMBER),
                OrganizationUser
        )
        OrganizationUser result = response.body()

        then: "200 OK is returned with their membership details"
        verifyAll {
            response.status == HttpStatus.OK
            result.id().userId() == userId
            result.id().organizationId() == orgId
            result.role() == OrganizationUserRole.ORG_MEMBER
        }
    }

    @Unroll
    def "READ | should reject #callerLabel viewing another user's organization membership with 403 FORBIDDEN"(String callerLabel, TestPersonas.Persona caller) {
        given: "a membership in Denver Metro Branch"
        UUID targetUserId = TestPersonas.LEO_LOCAL_ADMIN.id
        UUID orgId = TestPersonas.DENVER_METRO_BRANCH_ID

        when: "an unauthorized caller requests the membership"
        client.exchange(
                asPersona(HttpRequest.GET("/organization-users/${targetUserId}/${orgId}"), caller),
                OrganizationUser
        )

        then: "403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN

        where:
        callerLabel              | caller
        "unaffiliated volunteer" | TestPersonas.VICTOR_VOLUNTEER
        "cross-org admin"        | TestPersonas.URSULA_UTAH_ADMIN
    }

    def "READ | should return 404 for a non-existent composite ID"() {
        when: "a non-existent organization user is requested via HTTP GET"
        client.exchange(asGlobalAdmin(HttpRequest.GET("/organization-users/${UUID.randomUUID()}/${UUID.randomUUID()}")), OrganizationUser)

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "READ | should reject unauthenticated GET /organization-users/{userId}/{orgId} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to read an org user"
        client.exchange(HttpRequest.GET("/organization-users/${UUID.randomUUID()}/${UUID.randomUUID()}"))

        then: "a 401 UNAUTHORIZED status is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    /********** UPDATE Tests **********/

    def "UPDATE | should successfully update an existing organization user role when called by org admin"() {
        given: "an existing organization user and an org admin"
        UUID userId = TestPersonas.LUKE_LOCAL_MEMBER.id
        UUID orgId = TestPersonas.DENVER_METRO_BRANCH_ID

        def request = new UpdateOrganizationUserRequest(OrganizationUserRole.ORG_ADMIN)

        when: "the organization user is updated by org admin via HTTP PUT"
        def response = client.exchange(
                asOrgAdmin(HttpRequest.PUT("/organization-users/${userId}/${orgId}", request), TestPersonas.LEO_LOCAL_ADMIN),
                OrganizationUser
        )
        OrganizationUser updated = response.body()

        then: "the update is reflected in the response"
        verifyAll {
            response.status == HttpStatus.OK
            updated.role() == OrganizationUserRole.ORG_ADMIN
        }

        and: "persisted in the database"
        def role = organizationUserRepository.findById(new OrganizationUserId(userId, orgId)).orElse(null)?.role()
        role == OrganizationUserRole.ORG_ADMIN

        cleanup:
        organizationUserRepository.update(dataBuilder.organizationUser().asOrgMember(userId, orgId).build())
    }

    def "UPDATE | should throw 403 Forbidden when standard user attempts to update org user"() {
        given: "an unauthorized standard user"
        UUID userId = TestPersonas.LUKE_LOCAL_MEMBER.id
        UUID orgId = TestPersonas.DENVER_METRO_BRANCH_ID

        def request = new UpdateOrganizationUserRequest(OrganizationUserRole.ORG_ADMIN)

        when: "the standard user attempts to update org user via HTTP PUT"
        client.exchange(
                asVolunteer(HttpRequest.PUT("/organization-users/${userId}/${orgId}", request), TestPersonas.VICTOR_VOLUNTEER),
                OrganizationUser
        )

        then: "a 403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "UPDATE | should throw 403 Forbidden when cross-org admin attempts to update org user in another organization"() {
        given: "a Denver org admin targeting a Utah State Chapter membership"
        UUID userId = TestPersonas.URSULA_UTAH_ADMIN.id
        UUID orgId = TestPersonas.UTAH_STATE_CHAPTER_ID
        def request = new UpdateOrganizationUserRequest(OrganizationUserRole.ORG_MEMBER)

        when: "the Denver org admin attempts to update the Utah membership"
        client.exchange(
                asOrgAdmin(HttpRequest.PUT("/organization-users/${userId}/${orgId}", request), TestPersonas.LEO_LOCAL_ADMIN),
                OrganizationUser
        )

        then: "a 403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "UPDATE | should fail to update a non-existent organization user when called by admin"() {
        given: "a non-existent user and organization ID"
        def nonExistentUserId = UUID.randomUUID()
        def nonExistentOrgId = UUID.randomUUID()
        def request = new UpdateOrganizationUserRequest(OrganizationUserRole.ORG_ADMIN)

        when: "an update is attempted via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/organization-users/${nonExistentUserId}/${nonExistentOrgId}", request)), OrganizationUser)

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "UPDATE | should reject unauthenticated PUT /organization-users/{userId}/{orgId} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to update an organization user"
        client.exchange(HttpRequest.PUT("/organization-users/${UUID.randomUUID()}/${UUID.randomUUID()}", new UpdateOrganizationUserRequest(OrganizationUserRole.ORG_ADMIN)))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    /********** DELETE Tests **********/

    def "DELETE | should remove an existing organization user when called by org admin"() {
        given: "an existing organization user and an org admin"
        UUID userId = TestPersonas.VALERIE_VOLUNTEER.id
        UUID orgId = TestPersonas.DENVER_METRO_BRANCH_ID
        dataBuilder.organizationUser().asOrgMember(userId, orgId).persist()

        when: "the organization user is deleted by org admin via HTTP DELETE"
        def response = client.exchange(
                asOrgAdmin(HttpRequest.DELETE("/organization-users/${userId}/${orgId}"), TestPersonas.LEO_LOCAL_ADMIN)
        )

        then: "200 OK is returned and record is removed from the database"
        verifyAll {
            response.status == HttpStatus.OK
            !organizationUserRepository.findById(new OrganizationUserId(userId, orgId)).isPresent()
        }
    }

    def "DELETE | should throw 403 Forbidden when standard user attempts to delete org user"() {
        given: "an unauthorized standard user"
        UUID targetUserId = TestPersonas.LUKE_LOCAL_MEMBER.id
        UUID orgId = TestPersonas.DENVER_METRO_BRANCH_ID

        when: "the standard user attempts to delete org user via HTTP DELETE"
        client.exchange(
                asVolunteer(HttpRequest.DELETE("/organization-users/${targetUserId}/${orgId}"), TestPersonas.VICTOR_VOLUNTEER)
        )

        then: "a 403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "DELETE | should throw 403 Forbidden when cross-org admin attempts to delete org user in another organization"() {
        given: "a Denver org admin targeting a Utah State Chapter membership"
        UUID targetUserId = TestPersonas.URSULA_UTAH_ADMIN.id
        UUID orgId = TestPersonas.UTAH_STATE_CHAPTER_ID

        when: "the Denver org admin attempts to delete the Utah membership"
        client.exchange(
                asOrgAdmin(HttpRequest.DELETE("/organization-users/${targetUserId}/${orgId}"), TestPersonas.LEO_LOCAL_ADMIN)
        )

        then: "a 403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "DELETE | should fail to delete a non-existent organization user when called by admin"() {
        given: "random non-existent user and organization IDs"
        def nonExistentUserId = UUID.randomUUID()
        def nonExistentOrgId = UUID.randomUUID()

        when: "a delete is attempted via HTTP DELETE"
        client.exchange(asGlobalAdmin(HttpRequest.DELETE("/organization-users/${nonExistentUserId}/${nonExistentOrgId}")))

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "DELETE | should reject unauthenticated DELETE /organization-users/{userId}/{orgId} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to delete an organization user"
        client.exchange(HttpRequest.DELETE("/organization-users/${UUID.randomUUID()}/${UUID.randomUUID()}"))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    /********** LIST Tests **********/

    def "LIST | should retrieve organization users with pagination"() {
        when: "requesting organization users via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/organization-users?size=5")), Map)

        then: "the response is 200 OK with content list"
        Map body = response.body()
        verifyAll {
            response.status == HttpStatus.OK
            body.content instanceof List
        }
    }

    def "LIST | should fully drain all organization users sequentially using cursors"() {
        setup:
        Set<OrganizationUser> allOrgUsers = new LinkedHashSet<>()
        int pageSize = 5
        def pageable = CursoredPageable.from(pageSize, Sort.of(Sort.Order.asc("id.userId")))

        when: "iterating through pages"
        while (pageable != null) {
            CursoredPage<OrganizationUser> page = organizationUserController.getOrganizationUsers(pageable)
            allOrgUsers.addAll(page.content)
            pageable = page.hasNext() ? page.nextPageable() : null
        }

        then: "the collected size matches the DB count"
        def totalCount = organizationUserRepository.count()
        allOrgUsers.size() == totalCount
    }

    @Unroll
    def "UPDATE | returns 409 CONFLICT when attempting to demote LEAD_ORG_ADMIN to #targetRole"() {
        given: "an organization with a LEAD_ORG_ADMIN"
        def org = dataBuilder.organization().withName("Lead Protect Update Org ${targetRole}").asPublic().persist()
        def leadUser = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(leadUser, org).persist()

        when: "global admin tries to demote the LEAD_ORG_ADMIN"
        client.exchange(
                asGlobalAdmin(HttpRequest.PUT(
                        "/organization-users/${leadUser.id()}/${org.id()}",
                        new UpdateOrganizationUserRequest(targetRole)
                )),
                OrganizationUser
        )

        then: "409 CONFLICT is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.CONFLICT

        where:
        targetRole << [
                OrganizationUserRole.ORG_ADMIN,
                OrganizationUserRole.ORG_MANAGER,
                OrganizationUserRole.ORG_SPONSOR,
                OrganizationUserRole.ORG_MEMBER
        ]
    }

    def "DELETE | returns 409 CONFLICT when attempting to remove LEAD_ORG_ADMIN"() {
        given: "an organization with a LEAD_ORG_ADMIN"
        def org = dataBuilder.organization().withName("Lead Protect Delete Org").asPublic().persist()
        def leadUser = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(leadUser, org).persist()

        when: "global admin attempts to delete the LEAD_ORG_ADMIN"
        client.exchange(asGlobalAdmin(HttpRequest.DELETE("/organization-users/${leadUser.id()}/${org.id()}")))

        then: "409 CONFLICT is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.CONFLICT
    }

    def "MEMBERS | returns organization members for org admin and global admin"() {
        given: "an organization with multiple members"
        def org = dataBuilder.organization().withName("Members List Org").asPublic().persist()
        def lead = dataBuilder.user().asStandardUser().persist()
        def sponsor = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(lead, org).persist()
        dataBuilder.organizationUser().asOrgSponsor(sponsor, org).persist()

        when: "lead org admin fetches GET /organizations/{id}/members"
        def response = client.exchange(
                asStandardUser(HttpRequest.GET("/organizations/${org.id()}/members"), lead.id().toString()),
                Argument.listOf(OrganizationUser)
        )

        then: "200 OK is returned with both members"
        verifyAll {
            response.status == HttpStatus.OK
            response.body().size() == 2
        }
    }

    @Unroll
    def "MEMBERS | returns 403 FORBIDDEN when #callerRole requests GET /organizations/{id}/members"() {
        given: "an organization with a lead admin and non-admin member"
        def org = dataBuilder.organization().withName("Members Auth Org ${callerRole}").asPublic().persist()
        def lead = dataBuilder.user().asStandardUser().persist()
        def caller = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(lead, org).persist()
        if (callerRole != "outsider") {
            dataBuilder.organizationUser().withUser(caller).withOrganization(org)
                    .withRole(OrganizationUserRole.valueOf(callerRole)).persist()
        }

        when: "caller requests member list"
        client.exchange(
                asStandardUser(HttpRequest.GET("/organizations/${org.id()}/members"), caller.id().toString()),
                Argument.listOf(OrganizationUser)
        )

        then: "403 FORBIDDEN is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN

        where:
        callerRole << ["ORG_MANAGER", "ORG_SPONSOR", "ORG_MEMBER", "outsider"]
    }

    def "TRANSFER | transfers LEAD_ORG_ADMIN role from current lead to an existing member"() {
        given: "an organization with a lead admin and an org member"
        def org = dataBuilder.organization().withName("Transfer Lead Org").asPublic().persist()
        def currentLead = dataBuilder.user().asStandardUser().persist()
        def newLead = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(currentLead, org).persist()
        dataBuilder.organizationUser().asOrgMember(newLead, org).persist()

        when: "current lead transfers the role via POST /organizations/{id}/lead-admin/transfer"
        def response = client.exchange(
                asStandardUser(
                        HttpRequest.POST("/organizations/${org.id()}/lead-admin/transfer", new TransferLeadOrgAdminRequest(newLead.id())),
                        currentLead.id().toString()
                ),
                OrganizationUser
        )

        then: "new lead is LEAD_ORG_ADMIN and old lead is demoted to ORG_ADMIN"
        def oldLeadRecord = organizationUserRepository.findById(new OrganizationUserId(currentLead.id(), org.id())).orElseThrow()
        def newLeadRecord = organizationUserRepository.findById(new OrganizationUserId(newLead.id(), org.id())).orElseThrow()
        verifyAll {
            response.status == HttpStatus.OK
            response.body().role() == OrganizationUserRole.LEAD_ORG_ADMIN
            oldLeadRecord.role() == OrganizationUserRole.ORG_ADMIN
            newLeadRecord.role() == OrganizationUserRole.LEAD_ORG_ADMIN
        }
    }

    @Unroll
    def "TRANSFER | returns 403 FORBIDDEN when #callerRole attempts to transfer LEAD_ORG_ADMIN"() {
        given: "an organization with a lead admin, a caller, and a target member"
        def org = dataBuilder.organization().withName("Transfer Auth Org ${callerRole}").asPublic().persist()
        def lead = dataBuilder.user().asStandardUser().persist()
        def caller = dataBuilder.user().asStandardUser().persist()
        def target = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(lead, org).persist()
        dataBuilder.organizationUser().asOrgMember(target, org).persist()
        if (callerRole != "outsider") {
            dataBuilder.organizationUser().withUser(caller).withOrganization(org)
                    .withRole(OrganizationUserRole.valueOf(callerRole)).persist()
        }

        when: "non-lead caller attempts to transfer lead admin"
        client.exchange(
                asStandardUser(
                        HttpRequest.POST("/organizations/${org.id()}/lead-admin/transfer", new TransferLeadOrgAdminRequest(target.id())),
                        caller.id().toString()
                ),
                OrganizationUser
        )

        then: "403 FORBIDDEN is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN

        where:
        callerRole << ["ORG_ADMIN", "ORG_MANAGER", "ORG_SPONSOR", "ORG_MEMBER", "outsider"]
    }

    def "UPDATE | returns 409 CONFLICT when promoting a second member to LEAD_ORG_ADMIN"() {
        given: "an organization with a lead org admin and an org admin"
        def org = dataBuilder.organization().withName("Second Lead Update Org").asPublic().persist()
        def lead = dataBuilder.user().asStandardUser().persist()
        def otherAdmin = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(lead, org).persist()
        dataBuilder.organizationUser().asOrgAdmin(otherAdmin, org).persist()

        when: "attempting to promote the second admin to LEAD_ORG_ADMIN via HTTP PUT"
        client.exchange(
                asGlobalAdmin(HttpRequest.PUT(
                        "/organization-users/${otherAdmin.id()}/${org.id()}",
                        new UpdateOrganizationUserRequest(OrganizationUserRole.LEAD_ORG_ADMIN)
                )),
                OrganizationUser
        )

        then: "409 CONFLICT is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.CONFLICT
    }

    def "TRANSFER | rejects non-member target with 400 BAD_REQUEST"() {
        given: "an organization with a lead admin and an outsider"
        def org = dataBuilder.organization().withName("Transfer NonMember Org").asPublic().persist()
        def lead = dataBuilder.user().asStandardUser().persist()
        def outsider = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(lead, org).persist()

        when: "lead admin attempts to transfer lead role to outsider"
        client.exchange(
                asStandardUser(
                        HttpRequest.POST("/organizations/${org.id()}/lead-admin/transfer", new TransferLeadOrgAdminRequest(outsider.id())),
                        lead.id().toString()
                ),
                OrganizationUser
        )

        then: "400 BAD_REQUEST is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST
    }

    def "TRANSFER | is idempotent when transferring LEAD_ORG_ADMIN to the current lead"() {
        given: "an organization with a lead admin"
        def org = dataBuilder.organization().withName("Transfer Idempotent Org").asPublic().persist()
        def lead = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(lead, org).persist()

        when: "current lead transfers the role to themselves"
        def response = client.exchange(
                asStandardUser(
                        HttpRequest.POST("/organizations/${org.id()}/lead-admin/transfer", new TransferLeadOrgAdminRequest(lead.id())),
                        lead.id().toString()
                ),
                OrganizationUser
        )

        then: "200 OK is returned and the user remains LEAD_ORG_ADMIN"
        def persisted = organizationUserRepository.findById(new OrganizationUserId(lead.id(), org.id())).orElseThrow()
        verifyAll {
            response.status == HttpStatus.OK
            response.body().role() == OrganizationUserRole.LEAD_ORG_ADMIN
            persisted.role() == OrganizationUserRole.LEAD_ORG_ADMIN
        }
    }

    def "TRANSFER | bootstraps LEAD_ORG_ADMIN when an organization has no current lead"() {
        given: "an organization with only an ORG_MEMBER and no LEAD_ORG_ADMIN"
        def org = dataBuilder.organization().withName("Bootstrap Lead Org").asPublic().persist()
        def member = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgMember(member, org).persist()

        when: "global admin transfers lead role to the existing member"
        def response = client.exchange(
                asGlobalAdmin(HttpRequest.POST(
                        "/organizations/${org.id()}/lead-admin/transfer",
                        new TransferLeadOrgAdminRequest(member.id())
                )),
                OrganizationUser
        )

        then: "200 OK is returned and member becomes LEAD_ORG_ADMIN"
        def persisted = organizationUserRepository.findById(new OrganizationUserId(member.id(), org.id())).orElseThrow()
        verifyAll {
            response.status == HttpStatus.OK
            response.body().role() == OrganizationUserRole.LEAD_ORG_ADMIN
            persisted.role() == OrganizationUserRole.LEAD_ORG_ADMIN
        }
    }

    /********** Journey 2 & 3 RBAC Hardening Tests **********/

    @Unroll
    def "J2-2 | cross-org admin Ursula gets 403 and Sarah gets 200 for #operation on #orgSpec.label"() {
        given: "an ephemeral target user in #orgSpec.label"
        UUID orgId = orgSpec.id
        def targetUser = dataBuilder.user().asStandardUser().persist()
        if (operation != "POST add") {
            dataBuilder.organizationUser().asOrgMember(targetUser, orgId).persist()
        }

        def buildRequest = {
            switch (operation) {
                case "GET members" -> HttpRequest.GET("/organizations/${orgId}/members")
                case "GET another member" -> HttpRequest.GET("/organization-users/${targetUser.id()}/${orgId}")
                case "POST add" -> HttpRequest.POST(
                        "/organization-users",
                        new CreateOrganizationUserRequest(targetUser.id(), orgId, OrganizationUserRole.ORG_MEMBER)
                )
                case "PUT update" -> HttpRequest.PUT(
                        "/organization-users/${targetUser.id()}/${orgId}",
                        new UpdateOrganizationUserRequest(OrganizationUserRole.ORG_MANAGER)
                )
                case "DELETE remove" -> HttpRequest.DELETE("/organization-users/${targetUser.id()}/${orgId}")
            }
        }

        when: "Ursula Utah Admin attempts the operation on another organization"
        client.exchange(asOrgAdmin(buildRequest(), TestPersonas.URSULA_UTAH_ADMIN))

        then: "403 FORBIDDEN is returned"
        def forbidden = thrown(HttpClientResponseException)
        forbidden.status == HttpStatus.FORBIDDEN

        when: "Sarah Admin performs the same operation"
        def adminResponse = client.exchange(asGlobalAdmin(buildRequest(), TestPersonas.SARAH_ADMIN))
        if (operation == "POST add") {
            trackOrganizationUser(targetUser.id(), orgId)
        }

        then: "200 OK is returned"
        adminResponse.status == HttpStatus.OK

        where:
        [operation, orgSpec] << [
                ["GET members", "GET another member", "POST add", "PUT update", "DELETE remove"],
                [
                        [label: "Colorado State Chapter", id: TestPersonas.COLORADO_STATE_CHAPTER_ID],
                        [label: "Denver Metro Branch", id: TestPersonas.DENVER_METRO_BRANCH_ID]
                ]
        ].combinations()
    }

    @Unroll
    def "J3-1 | peer org admin Leo gets 403 when changing peer admin Lisa to #targetRole"() {
        given: "seeded peer org admins Leo and Lisa in Denver Metro Branch"
        UUID orgId = TestPersonas.DENVER_METRO_BRANCH_ID
        UUID peerId = TestPersonas.LISA_LOCAL_ADMIN.id

        when: "Leo attempts to demote Lisa"
        client.exchange(
                asOrgAdmin(
                        HttpRequest.PUT(
                                "/organization-users/${peerId}/${orgId}",
                                new UpdateOrganizationUserRequest(targetRole)
                        ),
                        TestPersonas.LEO_LOCAL_ADMIN
                ),
                OrganizationUser
        )

        then: "403 FORBIDDEN is returned and Lisa stays ORG_ADMIN"
        def e = thrown(HttpClientResponseException)
        verifyAll {
            e.status == HttpStatus.FORBIDDEN
            organizationUserRepository.findById(new OrganizationUserId(peerId, orgId)).orElseThrow().role() == OrganizationUserRole.ORG_ADMIN
        }

        where:
        targetRole << [
                OrganizationUserRole.ORG_ADMIN,
                OrganizationUserRole.ORG_MANAGER,
                OrganizationUserRole.ORG_SPONSOR,
                OrganizationUserRole.ORG_MEMBER
        ]
    }

    def "J3-1 | peer org admin Leo gets 403 when deleting peer admin Lisa"() {
        given: "seeded peer org admins Leo and Lisa in Denver Metro Branch"
        UUID orgId = TestPersonas.DENVER_METRO_BRANCH_ID
        UUID peerId = TestPersonas.LISA_LOCAL_ADMIN.id

        when: "Leo attempts to remove Lisa"
        client.exchange(
                asOrgAdmin(HttpRequest.DELETE("/organization-users/${peerId}/${orgId}"), TestPersonas.LEO_LOCAL_ADMIN)
        )

        then: "403 FORBIDDEN is returned and Lisa remains an ORG_ADMIN"
        def e = thrown(HttpClientResponseException)
        verifyAll {
            e.status == HttpStatus.FORBIDDEN
            organizationUserRepository.findById(new OrganizationUserId(peerId, orgId))
                    .map { it.role() == OrganizationUserRole.ORG_ADMIN }
                    .orElse(false)
        }
    }

    @Unroll
    def "J3-1 | regular org admin gets 403 when trying to #action on LEAD_ORG_ADMIN"() {
        given: "an org with a LEAD_ORG_ADMIN and a regular ORG_ADMIN"
        def org = dataBuilder.organization().withName("Peer Lead Guard ${action}").asPublic().persist()
        def lead = dataBuilder.user().asStandardUser().persist()
        def regularAdmin = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(lead, org).persist()
        dataBuilder.organizationUser().asOrgAdmin(regularAdmin, org).persist()

        def request = action == "DELETE"
                ? HttpRequest.DELETE("/organization-users/${lead.id()}/${org.id()}")
                : HttpRequest.PUT(
                        "/organization-users/${lead.id()}/${org.id()}",
                        new UpdateOrganizationUserRequest(OrganizationUserRole.valueOf(action))
                )

        when: "the regular ORG_ADMIN attempts to modify or delete the LEAD_ORG_ADMIN"
        client.exchange(asStandardUser(request, regularAdmin.id().toString()))

        then: "403 FORBIDDEN is returned and LEAD_ORG_ADMIN remains unchanged"
        def e = thrown(HttpClientResponseException)
        verifyAll {
            e.status == HttpStatus.FORBIDDEN
            organizationUserRepository.findById(new OrganizationUserId(lead.id(), org.id())).orElseThrow().role() == OrganizationUserRole.LEAD_ORG_ADMIN
        }

        where:
        action << ["ORG_ADMIN", "ORG_MANAGER", "ORG_SPONSOR", "ORG_MEMBER", "DELETE"]
    }

    @Unroll
    def "J3-1 | regular org admin gets 403 when escalating #targetLabel to LEAD_ORG_ADMIN via PUT"() {
        given: "an org with a regular ORG_ADMIN and a member"
        def org = dataBuilder.organization().withName("Put Escalation ${targetLabel}").asPublic().persist()
        def regularAdmin = dataBuilder.user().asStandardUser().persist()
        def member = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgAdmin(regularAdmin, org).persist()
        dataBuilder.organizationUser().asOrgMember(member, org).persist()

        UUID targetUserId = switch (targetLabel) {
            case "self" -> regularAdmin.id()
            case "member" -> member.id()
            default -> UUID.randomUUID()
        }

        when: "the regular ORG_ADMIN attempts to promote #targetLabel to LEAD_ORG_ADMIN"
        client.exchange(
                asStandardUser(
                        HttpRequest.PUT(
                                "/organization-users/${targetUserId}/${org.id()}",
                                new UpdateOrganizationUserRequest(OrganizationUserRole.LEAD_ORG_ADMIN)
                        ),
                        regularAdmin.id().toString()
                ),
                OrganizationUser
        )

        then: "403 FORBIDDEN is returned before existence checks and roles stay unchanged"
        def e = thrown(HttpClientResponseException)
        verifyAll {
            e.status == HttpStatus.FORBIDDEN
            organizationUserRepository.findById(new OrganizationUserId(regularAdmin.id(), org.id())).orElseThrow().role() == OrganizationUserRole.ORG_ADMIN
            organizationUserRepository.findById(new OrganizationUserId(member.id(), org.id())).orElseThrow().role() == OrganizationUserRole.ORG_MEMBER
        }

        where:
        targetLabel << ["self", "member", "missing user"]
    }

    @Unroll
    def "J3-1 | regular org admin #method for #targetRole (#orgStateSpec.label) stops at ORG_ADMIN"() {
        given: "an org #orgStateSpec.label with a regular ORG_ADMIN and a target user"
        def org = dataBuilder.organization()
                .withName("Role Ceiling ${orgStateSpec.label} ${method} ${targetRole}")
                .asPublic()
                .persist()
        def regularAdmin = dataBuilder.user().asStandardUser().persist()
        def targetUser = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgAdmin(regularAdmin, org).persist()
        if (orgStateSpec.withExistingLead) {
            def lead = dataBuilder.user().asStandardUser().persist()
            dataBuilder.organizationUser().asLeadOrgAdmin(lead, org).persist()
        }

        boolean isPost = method == "POST"
        OrganizationUserRole initialRole = targetRole == OrganizationUserRole.ORG_MEMBER
                ? OrganizationUserRole.ORG_SPONSOR
                : OrganizationUserRole.ORG_MEMBER
        if (!isPost) {
            dataBuilder.organizationUser().withUser(targetUser).withOrganization(org).withRole(initialRole).persist()
        }

        def rawRequest = isPost
                ? HttpRequest.POST("/organization-users", new CreateOrganizationUserRequest(targetUser.id(), org.id(), targetRole))
                : HttpRequest.PUT("/organization-users/${targetUser.id()}/${org.id()}", new UpdateOrganizationUserRequest(targetRole))
        def authRequest = asStandardUser(rawRequest, regularAdmin.id().toString())

        when: "the regular ORG_ADMIN sends #method to set #targetRole"
        HttpStatus actualStatus
        OrganizationUser body = null
        try {
            def response = client.exchange(authRequest, OrganizationUser)
            actualStatus = response.status
            body = response.body()
            if (isPost && body != null) {
                track(body)
            }
        } catch (HttpClientResponseException ex) {
            actualStatus = ex.status
        }

        then: "roles up to ORG_ADMIN return 200 without lead promotion and LEAD_ORG_ADMIN returns 403"
        def persisted = organizationUserRepository.findById(new OrganizationUserId(targetUser.id(), org.id())).orElse(null)
        verifyAll {
            actualStatus == expectedStatus
            if (expectedStatus == HttpStatus.OK) {
                body != null
                body.role() == targetRole
                persisted != null
                persisted.role() == targetRole
            } else if (isPost) {
                persisted == null
            } else {
                persisted != null
                persisted.role() == initialRole
            }
        }

        where:
        [orgStateSpec, method, targetRole] << [
                [
                        [label: "with existing lead", withExistingLead: true],
                        [label: "without existing lead", withExistingLead: false]
                ],
                ["POST", "PUT"],
                OrganizationUserRole.values().toList()
        ].combinations()
        expectedStatus = targetRole == OrganizationUserRole.LEAD_ORG_ADMIN ? HttpStatus.FORBIDDEN : HttpStatus.OK
    }

    def "J3-1 | regular org admin adding ORG_ADMIN to leadless org keeps ORG_ADMIN and cannot remove peer"() {
        given: "a leadless org with one regular ORG_ADMIN and a new candidate"
        def org = dataBuilder.organization().withName("Leadless Regular Admin Org").asPublic().persist()
        def regularAdmin = dataBuilder.user().asStandardUser().persist()
        def candidate = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgAdmin(regularAdmin, org).persist()

        when: "the regular ORG_ADMIN adds candidate as ORG_ADMIN"
        def response = client.exchange(
                asStandardUser(
                        HttpRequest.POST(
                                "/organization-users",
                                new CreateOrganizationUserRequest(candidate.id(), org.id(), OrganizationUserRole.ORG_ADMIN)
                        ),
                        regularAdmin.id().toString()
                ),
                OrganizationUser
        )
        OrganizationUser created = track(response.body())

        then: "candidate stays ORG_ADMIN instead of being promoted to LEAD_ORG_ADMIN"
        def persisted = organizationUserRepository.findById(new OrganizationUserId(candidate.id(), org.id())).orElseThrow()
        verifyAll {
            response.status == HttpStatus.OK
            created.role() == OrganizationUserRole.ORG_ADMIN
            persisted.role() == OrganizationUserRole.ORG_ADMIN
        }

        when: "the regular ORG_ADMIN tries to remove the new peer ORG_ADMIN"
        client.exchange(
                asStandardUser(
                        HttpRequest.DELETE("/organization-users/${candidate.id()}/${org.id()}"),
                        regularAdmin.id().toString()
                )
        )

        then: "403 FORBIDDEN is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    @Unroll
    def "J3-2 | #actorType can promote member to ORG_ADMIN and remove peer ORG_ADMIN"() {
        given: "an org with a lead admin, a member, and a peer ORG_ADMIN"
        def org = dataBuilder.organization().withName("Chain Manage ${actorType}").asPublic().persist()
        def lead = dataBuilder.user().asStandardUser().persist()
        def member = dataBuilder.user().asStandardUser().persist()
        def peerAdmin = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(lead, org).persist()
        dataBuilder.organizationUser().asOrgMember(member, org).persist()
        dataBuilder.organizationUser().asOrgAdmin(peerAdmin, org).persist()

        def callerRequest = { req ->
            actorType == "LEAD_ORG_ADMIN"
                    ? asStandardUser(req, lead.id().toString())
                    : asGlobalAdmin(req, TestPersonas.SARAH_ADMIN)
        }

        when: "#actorType promotes member to ORG_ADMIN and removes peer ORG_ADMIN"
        def promoteResp = client.exchange(
                callerRequest(HttpRequest.PUT(
                        "/organization-users/${member.id()}/${org.id()}",
                        new UpdateOrganizationUserRequest(OrganizationUserRole.ORG_ADMIN)
                )),
                OrganizationUser
        )
        def deleteResp = client.exchange(
                callerRequest(HttpRequest.DELETE("/organization-users/${peerAdmin.id()}/${org.id()}"))
        )

        then: "both calls return 200 OK and DB reflects both changes"
        verifyAll {
            promoteResp.status == HttpStatus.OK
            promoteResp.body().role() == OrganizationUserRole.ORG_ADMIN
            deleteResp.status == HttpStatus.OK
            organizationUserRepository.findById(new OrganizationUserId(member.id(), org.id())).orElseThrow().role() == OrganizationUserRole.ORG_ADMIN
            !organizationUserRepository.existsById(new OrganizationUserId(peerAdmin.id(), org.id()))
        }

        where:
        actorType << ["LEAD_ORG_ADMIN", "GLOBAL_ADMIN"]
    }

    @Unroll
    def "J3-2 | #actorType can demote regular ORG_ADMIN to #targetRole"() {
        given: "an org with a lead admin and a regular ORG_ADMIN"
        def org = dataBuilder.organization().withName("Chain Demote ${actorType} ${targetRole}").asPublic().persist()
        def lead = dataBuilder.user().asStandardUser().persist()
        def peerAdmin = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(lead, org).persist()
        dataBuilder.organizationUser().asOrgAdmin(peerAdmin, org).persist()

        def req = HttpRequest.PUT(
                "/organization-users/${peerAdmin.id()}/${org.id()}",
                new UpdateOrganizationUserRequest(targetRole)
        )
        def authReq = actorType == "LEAD_ORG_ADMIN"
                ? asStandardUser(req, lead.id().toString())
                : asGlobalAdmin(req, TestPersonas.SARAH_ADMIN)

        when: "#actorType demotes the regular ORG_ADMIN"
        def response = client.exchange(authReq, OrganizationUser)

        then: "200 OK is returned and persisted role is updated"
        verifyAll {
            response.status == HttpStatus.OK
            response.body().role() == targetRole
            organizationUserRepository.findById(new OrganizationUserId(peerAdmin.id(), org.id())).orElseThrow().role() == targetRole
        }

        where:
        [actorType, targetRole] << [
                ["LEAD_ORG_ADMIN", "GLOBAL_ADMIN"],
                [OrganizationUserRole.ORG_MANAGER, OrganizationUserRole.ORG_SPONSOR, OrganizationUserRole.ORG_MEMBER]
        ].combinations()
    }

    @Unroll
    def "J3-2 | regular ORG_ADMIN can add, update, and remove non-admin role #role"() {
        given: "an org with a regular ORG_ADMIN and a candidate user"
        def org = dataBuilder.organization().withName("NonAdmin Lifecycle ${role}").asPublic().persist()
        def regularAdmin = dataBuilder.user().asStandardUser().persist()
        def target = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgAdmin(regularAdmin, org).persist()
        OrganizationUserRole nextRole = role == OrganizationUserRole.ORG_MEMBER
                ? OrganizationUserRole.ORG_MANAGER
                : OrganizationUserRole.ORG_MEMBER

        when: "regular ORG_ADMIN adds target with role #role"
        def addResp = client.exchange(
                asStandardUser(
                        HttpRequest.POST("/organization-users", new CreateOrganizationUserRequest(target.id(), org.id(), role)),
                        regularAdmin.id().toString()
                ),
                OrganizationUser
        )
        track(addResp.body())

        and: "updates target to #nextRole"
        def updateResp = client.exchange(
                asStandardUser(
                        HttpRequest.PUT("/organization-users/${target.id()}/${org.id()}", new UpdateOrganizationUserRequest(nextRole)),
                        regularAdmin.id().toString()
                ),
                OrganizationUser
        )

        and: "removes target"
        def deleteResp = client.exchange(
                asStandardUser(
                        HttpRequest.DELETE("/organization-users/${target.id()}/${org.id()}"),
                        regularAdmin.id().toString()
                )
        )

        then: "all three calls return 200 OK and target is removed"
        verifyAll {
            addResp.status == HttpStatus.OK
            addResp.body().role() == role
            updateResp.status == HttpStatus.OK
            updateResp.body().role() == nextRole
            deleteResp.status == HttpStatus.OK
            !organizationUserRepository.existsById(new OrganizationUserId(target.id(), org.id()))
        }

        where:
        role << [OrganizationUserRole.ORG_MANAGER, OrganizationUserRole.ORG_SPONSOR, OrganizationUserRole.ORG_MEMBER]
    }

    @Unroll
    def "J3-3 | #actorType gets 409 CONFLICT when trying to #actionLabel the sole #adminType"() {
        given: "an org with one active admin of type #adminType"
        def org = dataBuilder.organization().withName("Sole Admin ${actorType} ${adminType} ${actionLabel}").asPublic().persist()
        def adminUser = dataBuilder.user().asStandardUser().persist()
        OrganizationUserRole initialRole = OrganizationUserRole.valueOf(adminType)
        dataBuilder.organizationUser().withUser(adminUser).withOrganization(org).withRole(initialRole).persist()

        def rawRequest = actionLabel == "DELETE"
                ? HttpRequest.DELETE("/organization-users/${adminUser.id()}/${org.id()}")
                : HttpRequest.PUT(
                        "/organization-users/${adminUser.id()}/${org.id()}",
                        new UpdateOrganizationUserRequest(OrganizationUserRole.valueOf(actionLabel))
                )
        def authRequest = actorType == "self"
                ? asStandardUser(rawRequest, adminUser.id().toString())
                : asGlobalAdmin(rawRequest, TestPersonas.SARAH_ADMIN)

        when: "attempting to demote or remove the last remaining admin"
        client.exchange(authRequest)

        then: "409 CONFLICT is returned and the admin remains intact"
        def e = thrown(HttpClientResponseException)
        verifyAll {
            e.status == HttpStatus.CONFLICT
            organizationUserRepository.findById(new OrganizationUserId(adminUser.id(), org.id())).orElseThrow().role() == initialRole
        }

        where:
        [actorType, adminType, actionLabel] << [
                ["self", "GLOBAL_ADMIN"],
                ["LEAD_ORG_ADMIN", "ORG_ADMIN"],
                ["ORG_MANAGER", "ORG_SPONSOR", "ORG_MEMBER", "DELETE"]
        ].combinations()
    }

    def "J3-3 | soft-deleted ORG_ADMIN row does not allow active sole ORG_ADMIN removal, but global admin can clean it up"() {
        given: "an org with 1 active ORG_ADMIN and 1 soft-deleted user holding an ORG_ADMIN row"
        def org = dataBuilder.organization().withName("Soft Deleted Admin Guard Org").asPublic().persist()
        def activeAdmin = dataBuilder.user().asStandardUser().persist()
        def deletedAdmin = dataBuilder.user().asStandardUser().withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC)).persist()
        dataBuilder.organizationUser().asOrgAdmin(activeAdmin, org).persist()
        dataBuilder.organizationUser().asOrgAdmin(deletedAdmin, org).persist()

        when: "attempting to demote the active ORG_ADMIN"
        client.exchange(
                asGlobalAdmin(
                        HttpRequest.PUT(
                                "/organization-users/${activeAdmin.id()}/${org.id()}",
                                new UpdateOrganizationUserRequest(OrganizationUserRole.ORG_MEMBER)
                        ),
                        TestPersonas.SARAH_ADMIN
                ),
                OrganizationUser
        )

        then: "409 CONFLICT is returned"
        def demoteEx = thrown(HttpClientResponseException)
        demoteEx.status == HttpStatus.CONFLICT

        when: "attempting to delete the active ORG_ADMIN"
        client.exchange(
                asGlobalAdmin(HttpRequest.DELETE("/organization-users/${activeAdmin.id()}/${org.id()}"), TestPersonas.SARAH_ADMIN)
        )

        then: "409 CONFLICT is returned"
        def deleteEx = thrown(HttpClientResponseException)
        deleteEx.status == HttpStatus.CONFLICT

        when: "Sarah Admin cleans up the leftover soft-deleted ORG_ADMIN row"
        def cleanupResp = client.exchange(
                asGlobalAdmin(HttpRequest.DELETE("/organization-users/${deletedAdmin.id()}/${org.id()}"), TestPersonas.SARAH_ADMIN)
        )

        then: "200 OK is returned and only the active ORG_ADMIN remains"
        verifyAll {
            cleanupResp.status == HttpStatus.OK
            !organizationUserRepository.existsById(new OrganizationUserId(deletedAdmin.id(), org.id()))
            organizationUserRepository.findById(new OrganizationUserId(activeAdmin.id(), org.id())).orElseThrow().role() == OrganizationUserRole.ORG_ADMIN
        }
    }

    @Unroll
    def "J3-4 | after lead transfer, #departureCase succeeds with 200 OK"() {
        given: "an org with a LEAD_ORG_ADMIN and another member"
        def org = dataBuilder.organization().withName("Transfer Depart ${departureCase}").asPublic().persist()
        def formerLead = dataBuilder.user().asStandardUser().persist()
        def newLead = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(formerLead, org).persist()
        dataBuilder.organizationUser().asOrgMember(newLead, org).persist()

        when: "former lead transfers leadership to the member"
        def transferResp = client.exchange(
                asStandardUser(
                        HttpRequest.POST("/organizations/${org.id()}/lead-admin/transfer", new TransferLeadOrgAdminRequest(newLead.id())),
                        formerLead.id().toString()
                ),
                OrganizationUser
        )

        then: "former lead is ORG_ADMIN and new lead is LEAD_ORG_ADMIN"
        verifyAll {
            transferResp.status == HttpStatus.OK
            organizationUserRepository.findById(new OrganizationUserId(formerLead.id(), org.id())).orElseThrow().role() == OrganizationUserRole.ORG_ADMIN
            organizationUserRepository.findById(new OrganizationUserId(newLead.id(), org.id())).orElseThrow().role() == OrganizationUserRole.LEAD_ORG_ADMIN
        }

        when: "executing departure action (#departureCase)"
        def departResp = switch (departureCase) {
            case "former lead self-demotes" -> client.exchange(
                    asStandardUser(
                            HttpRequest.PUT(
                                    "/organization-users/${formerLead.id()}/${org.id()}",
                                    new UpdateOrganizationUserRequest(OrganizationUserRole.ORG_MEMBER)
                            ),
                            formerLead.id().toString()
                    ),
                    OrganizationUser
            )
            case "former lead deletes self" -> client.exchange(
                    asStandardUser(
                            HttpRequest.DELETE("/organization-users/${formerLead.id()}/${org.id()}"),
                            formerLead.id().toString()
                    )
            )
            default -> client.exchange(
                    asStandardUser(
                            HttpRequest.DELETE("/organization-users/${formerLead.id()}/${org.id()}"),
                            newLead.id().toString()
                    )
            )
        }

        then: "200 OK is returned and the new lead remains LEAD_ORG_ADMIN"
        verifyAll {
            departResp.status == HttpStatus.OK
            organizationUserRepository.findById(new OrganizationUserId(newLead.id(), org.id())).orElseThrow().role() == OrganizationUserRole.LEAD_ORG_ADMIN
            if (departureCase == "former lead self-demotes") {
                organizationUserRepository.findById(new OrganizationUserId(formerLead.id(), org.id())).orElseThrow().role() == OrganizationUserRole.ORG_MEMBER
            } else {
                !organizationUserRepository.existsById(new OrganizationUserId(formerLead.id(), org.id()))
            }
        }

        where:
        departureCase << [
                "former lead self-demotes",
                "former lead deletes self",
                "new lead removes former lead"
        ]
    }
}
