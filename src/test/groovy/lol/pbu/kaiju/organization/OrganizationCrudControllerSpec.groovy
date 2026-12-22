package lol.pbu.kaiju.organization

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
import lol.pbu.kaiju.user.UserRole
import net.datafaker.Faker
import spock.lang.Shared
import spock.lang.Unroll

import java.util.UUID

import static lol.pbu.kaiju.organization.VerificationStatus.UNVERIFIED

@MicronautTest(transactional = false)
class OrganizationCrudControllerSpec extends BaseControllerSpec {

    @Inject
    OrganizationRepository organizationRepository

    @Inject
    OrganizationController organizationController

    @Shared
    Faker faker = new Faker()

    /********** CREATE Tests **********/

    def "CREATE | should successfully save a valid organization"() {
        given: "a new valid organization request with distinct websiteUrl and logoUrl"
        def domain = faker.internet().domainName()
        def request = new CreateOrganizationRequest(
                "Test Org ${faker.company().name()}",
                "https://${domain}",
                "https://cdn.${domain}/logo.png",
                null,
                true
        )

        when: "the organization is added via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/organizations", request)), Organization)
        Organization saved = track(response.body())

        then: "the organization is persisted with a generated ID and both URLs"
        verifyAll {
            response.status == HttpStatus.OK
            saved.id() != null
            saved.name() == request.name()
            saved.websiteUrl() == request.websiteUrl()
            saved.logoUrl() == request.logoUrl()
        }

        and: "it can be retrieved from the database"
        def result = organizationRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            result != null
            id() == saved.id()
            name() == request.name()
            websiteUrl() == request.websiteUrl()
            logoUrl() == request.logoUrl()
        }
    }

    @Unroll
    def "CREATE | handles logoUrl normalization for #scenario"() {
        given: "a valid create payload with #scenario"
        Map payload = [
                name      : "Logo Norm Org ${UUID.randomUUID().toString().take(8)}".toString(),
                websiteUrl: rawWebsiteUrl,
                logoUrl   : rawLogoUrl,
                isPublic  : true
        ]

        when: "creating the organization via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/organizations", payload)), Organization)
        Organization saved = track(response.body())

        then: "the expected normalized URLs are returned and stored"
        def dbOrg = organizationRepository.findById(saved.id()).orElseThrow()
        verifyAll {
            response.status == HttpStatus.OK
            saved.websiteUrl() == expectedWebsiteUrl
            saved.logoUrl() == expectedLogoUrl
            dbOrg.websiteUrl() == expectedWebsiteUrl
            dbOrg.logoUrl() == expectedLogoUrl
        }

        where:
        scenario                     | rawWebsiteUrl                   | rawLogoUrl                                || expectedWebsiteUrl         | expectedLogoUrl
        "uppercase padded URLs"      | "  HTTPS://Example.Org/home  "   | "  HTTPS://Cdn.Example.Org/Logo.PNG  "    || "https://Example.Org/home" | "https://Cdn.Example.Org/Logo.PNG"
        "null logoUrl"               | "https://example.org"           | null                                      || "https://example.org"      | null
        "blank logoUrl"              | "https://example.org"           | "   "                                     || "https://example.org"      | null
    }

    @Unroll
    def "CREATE | should fail to save organization with invalid data: #testCase"(String testCase, Map payload) {
        when: "an attempt is made to add an organization with invalid data via HTTP POST"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/organizations", payload)), Organization)

        then: "a 400 Bad Request exception is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        testCase               | payload
        "Null Name"            | [name: null, websiteUrl: "https://example.com", isPublic: true]
        "Blank Name"           | [name: "   ", websiteUrl: "https://example.com", isPublic: true]
        "Name Too Long"        | [name: "A" * 256, websiteUrl: "https://example.com", isPublic: true]
        "Website URL Too Long" | [name: "Valid Name", websiteUrl: "A" * 256, isPublic: true]
        "Null isPublic"        | [name: "Valid Name", websiteUrl: "https://example.com", isPublic: null]
    }

    /********** READ Tests **********/

    def "READ | should retrieve an existing organization by ID"() {
        given: "an existing organization"
        def org = track(organizationRepository.save(new Organization(null, "Test Organization Read", "https://example.com", "https://cdn.example.com/logo.png", null, true, UNVERIFIED, null, [])))
        UUID id = org.id()

        when: "the organization is requested by its ID via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/organizations/${id}")), Organization)

        then: "the correct organization is returned"
        verifyAll(response) {
            status == HttpStatus.OK
            body().id() == id
            body().name() == "Test Organization Read"
            body().websiteUrl() == "https://example.com"
            body().logoUrl() == "https://cdn.example.com/logo.png"
        }
    }

    def "READ | should return 404 for a non-existent organization ID"() {
        when: "a non-existent organization is requested via HTTP GET"
        client.exchange(asGlobalAdmin(HttpRequest.GET("/organizations/${UUID.randomUUID()}")), Organization)

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    /********** UPDATE Tests **********/

    def "UPDATE | should successfully update an existing organization"() {
        given: "an existing organization"
        def org = track(organizationRepository.save(new Organization(null, "Original Org Name", "https://example.com", "https://cdn.example.com/old.png", null, true, UNVERIFIED, null, [])))
        UUID id = org.id()
        def newName = "Updated ${faker.company().name()}"
        def newDomain = faker.internet().domainName()
        def newUrl = "https://${newDomain}"
        def newLogoUrl = "https://cdn.${newDomain}/brand.png"
        def updateRequest = new UpdateOrganizationRequest(newName, newUrl, newLogoUrl, null, true)

        when: "the organization is updated via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/organizations/${id}", updateRequest)), Organization)
        Organization updated = response.body()

        then: "the returned organization contains the updated data"
        verifyAll {
            response.status == HttpStatus.OK
            updated.id() == id
            updated.name() == newName
            updated.websiteUrl() == newUrl
            updated.logoUrl() == newLogoUrl
        }

        and: "the changes are persisted in the database"
        def dbResult = organizationRepository.findById(id).orElse(null)
        verifyAll(dbResult) {
            dbResult != null
            name() == newName
            websiteUrl() == newUrl
            logoUrl() == newLogoUrl
        }
    }

    @Unroll
    def "UPDATE | clears logoUrl when updated with #caseName"() {
        given: "an existing organization with a logoUrl"
        def org = track(organizationRepository.save(new Organization(
                null,
                "Clear Logo Org",
                "https://example.com",
                "https://cdn.example.com/logo.png",
                null,
                true,
                UNVERIFIED,
                null,
                []
        )))
        Map payload = [
                name      : "Clear Logo Org",
                websiteUrl: "https://example.com",
                logoUrl   : clearedValue,
                isPublic  : true
        ]

        when: "updating the organization via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/organizations/${org.id()}", payload)), Organization)
        Organization updated = response.body()

        then: "logoUrl is cleared to null while websiteUrl remains intact"
        def dbResult = organizationRepository.findById(org.id()).orElseThrow()
        verifyAll {
            response.status == HttpStatus.OK
            updated.websiteUrl() == "https://example.com"
            updated.logoUrl() == null
            dbResult.websiteUrl() == "https://example.com"
            dbResult.logoUrl() == null
        }

        where:
        caseName        | clearedValue
        "null value"    | null
        "blank spaces"  | "   "
    }

    def "UPDATE | should fail to update a non-existent organization"() {
        given: "a random non-existent ID and an update request"
        def nonExistentId = UUID.randomUUID()
        def updateRequest = new UpdateOrganizationRequest("Test Org", "https://example.com", null, null, true)

        when: "an update is attempted via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/organizations/${nonExistentId}", updateRequest)), Organization)

        then: "an exception is thrown indicating not found"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "UPDATE | returns 404 before URL validation for unknown organization with invalid local URL"() {
        given: "a non-existent organization ID and an update request with a private/localhost URL"
        def nonExistentId = UUID.randomUUID()
        def updateRequest = new UpdateOrganizationRequest(
                "Test Org",
                "https://localhost/home",
                "https://127.0.0.1/logo.png",
                null,
                true
        )

        when: "an update is attempted via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/organizations/${nonExistentId}", updateRequest)), Organization)

        then: "404 NOT_FOUND is returned rather than 400 BAD_REQUEST"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "UPDATE | should fail to update organization with invalid data: #testCase"(String testCase, Map payload) {
        given: "an existing organization"
        def org = track(organizationRepository.save(new Organization(null, "Valid Org For Update", "https://example.com", null, null, true, UNVERIFIED, null, [])))

        when: "an update with invalid data is attempted via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/organizations/${org.id()}", payload)), Organization)

        then: "a 400 Bad Request exception is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        testCase               | payload
        "Blank Name"           | [name: "   ", websiteUrl: "https://example.com", isPublic: true]
        "Name Too Long"        | [name: "A" * 256, websiteUrl: "https://example.com", isPublic: true]
        "Website URL Too Long" | [name: "Valid Name", websiteUrl: "A" * 256, isPublic: true]
        "Null isPublic"        | [name: "Valid Name", websiteUrl: "https://example.com", isPublic: null]
    }

    @Unroll
    def "#operation | rejects invalid #field URL '#badLabel' with 400 BAD_REQUEST"() {
        given: "an existing organization for update operations"
        def existingOrg = operation == "update"
                ? track(organizationRepository.save(new Organization(null, "URL Matrix Org", "https://example.org", null, null, true, UNVERIFIED, null, [])))
                : null
        String badUrl = badUrlOverride
        if (badUrl == null) {
            if (field == "websiteUrl") {
                badUrl = "https://example.org/" + ("a" * 236)
            } else {
                badUrl = "https://example.org/" + ("a" * 481)
            }
        }
        Map payload = [
                name      : "URL Validation Org",
                websiteUrl: field == "websiteUrl" ? badUrl : "https://example.org",
                logoUrl   : field == "logoUrl" ? badUrl : "https://cdn.example.org/logo.png",
                isPublic  : true
        ]

        when: "submitting the #operation request"
        def request = operation == "create"
                ? HttpRequest.POST("/organizations", payload)
                : HttpRequest.PUT("/organizations/${existingOrg.id()}", payload)
        client.exchange(asGlobalAdmin(request), Organization)

        then: "400 BAD_REQUEST is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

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

    @Unroll
    def "UPDATE | should prevent mass assignment vulnerabilities: #testCase"(String testCase, Map payload, boolean shouldNameChange, VerificationStatus expectedStatus) {
        given: "an existing organization"
        def org = track(organizationRepository.save(new Organization(null, "Original Name", "https://example.com", null, null, true, UNVERIFIED, null, [])))
        UUID id = org.id()

        when: "an update is submitted via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/organizations/${id}", payload)), Organization)
        Organization updated = response.body()

        then: "the safe fields are updated correctly and sensitive fields are NOT updated"
        verifyAll(updated) {
            name() == (shouldNameChange ? payload.name : "Original Name")
            verificationStatus() == expectedStatus
        }

        where:
        testCase                           | payload                                                                                                   || shouldNameChange | expectedStatus
        "Change safe field only"           | [name: "New Name", websiteUrl: "https://example.com", isPublic: true]                                     || true             | UNVERIFIED
        "Attempt to escalate verification" | [name: "Original Name", websiteUrl: "https://example.com", isPublic: true, verificationStatus: "VERIFIED"] || false            | UNVERIFIED
        "Change safe and attempt escalate" | [name: "Hacked Name", websiteUrl: "https://example.com", isPublic: true, verificationStatus: "VERIFIED"]   || true             | UNVERIFIED
        "Attempt to set REVOKED"           | [name: "Original Name", websiteUrl: "https://example.com", isPublic: true, verificationStatus: "REVOKED"]  || false            | UNVERIFIED
    }

    /********** DELETE Tests **********/

    def "DELETE | should remove an existing organization"() {
        given: "a new organization to be deleted"
        def request = new CreateOrganizationRequest(
                "Temporary Org to Delete",
                "https://example.org",
                null,
                null,
                true
        )
        def createResponse = client.exchange(asGlobalAdmin(HttpRequest.POST("/organizations", request)), Organization)
        UUID id = createResponse.body().id()
        assert organizationRepository.existsById(id)

        when: "the organization is deleted via HTTP DELETE"
        def response = client.exchange(asGlobalAdmin(HttpRequest.DELETE("/organizations/${id}")))

        then: "the organization no longer exists in the repository or database"
        verifyAll {
            response.status == HttpStatus.OK
            !organizationRepository.findById(id).isPresent()
            !organizationRepository.existsById(id)
        }
    }

    def "DELETE | should fail to delete a non-existent organization"() {
        given: "a random non-existent ID"
        def nonExistentId = UUID.randomUUID()

        when: "a delete is attempted via HTTP DELETE"
        client.exchange(asGlobalAdmin(HttpRequest.DELETE("/organizations/${nonExistentId}")))

        then: "an exception is thrown indicating not found"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    /********** LIST Tests **********/

    def "LIST | should fully drain all organizations sequentially using cursors"() {
        setup:
        (1..3).each { i ->
            dataBuilder.organization().withName("Drain Test Org ${i}").asPublic().verified().persist()
        }
        Set<Organization> allOrgs = new LinkedHashSet<>()
        int pageSize = 5
        def pageable = CursoredPageable.from(pageSize, Sort.of(Sort.Order.asc("name")))

        when: "iterating through pages until no more data remains"
        while (pageable != null) {
            CursoredPage<Organization> page = organizationController.getOrganizations(pageable)
            allOrgs.addAll(page.content)
            pageable = page.hasNext() ? page.nextPageable() : null
        }

        then: "the collected set contains all organizations from the database"
        def totalCount = organizationRepository.count()
        verifyAll {
            allOrgs.size() == totalCount
            allOrgs.size() >= 2
        }
    }

    def "LIST | should retrieve organizations with pagination via HTTP GET"() {
        setup:
        (1..3).each { i ->
            dataBuilder.organization().withName("Page Test Org ${i}").asPublic().verified().persist()
        }

        when: "requesting organizations via HTTP GET as global admin"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/organizations?size=5")), Map)

        then: "the response is 200 OK with content list"
        Map body = response.body()
        verifyAll {
            response.status == HttpStatus.OK
            body.content instanceof List
            body.content.size() >= 2
        }
    }

    def "LIST | should retrieve organizations with pagination and sorting via HTTP GET"() {
        setup:
        (1..3).each { i ->
            dataBuilder.organization().withName("Sort Test Org ${i}").asPublic().verified().persist()
        }

        when: "requesting organizations via HTTP GET as global admin with sort"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/organizations?size=5&sort=name,asc")), Map)

        then: "the response is 200 OK with content list"
        Map body = response.body()
        verifyAll {
            response.status == HttpStatus.OK
            body.content instanceof List
            body.content.size() >= 2
        }
    }

    /********** AUTHORIZATION & SECURITY Tests **********/

    def "SECURITY | should reject unauthenticated GET /organizations with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to list organizations"
        client.exchange(HttpRequest.GET("/organizations"))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "SECURITY | should reject unauthenticated POST /organizations with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to create an organization even with an invalid local URL"
        def request = new CreateOrganizationRequest("Unauth Org", "http://localhost/home", "http://127.0.0.1/logo.png", null, true)
        client.exchange(HttpRequest.POST("/organizations", request), Organization)

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "SECURITY | should reject unauthenticated PUT /organizations/{id} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to update an organization"
        def request = new UpdateOrganizationRequest("Unauth Org", "https://example.com", null, null, true)
        client.exchange(HttpRequest.PUT("/organizations/${UUID.randomUUID()}", request), Organization)

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "SECURITY | should reject unauthenticated DELETE /organizations/{id} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to delete an organization"
        client.exchange(HttpRequest.DELETE("/organizations/${UUID.randomUUID()}"))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "SECURITY | should return 403 FORBIDDEN when standard user without system admin claim accesses GET /organizations"() {
        given: "a standard user"
        when: "standard user attempts GET /organizations"
        client.exchange(asVolunteer(HttpRequest.GET("/organizations"), TestPersonas.VICTOR_VOLUNTEER))

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "SECURITY | should return 403 FORBIDDEN when standard user without org admin authority updates organization"() {
        given: "an organization and a standard unauthorized user"
        def org = dataBuilder.organization().withName("Auth Org ${faker.company().name()}").withWebsiteUrl("https://example.com").unverified().persist()
        def updated = new UpdateOrganizationRequest("Hacked Name", "https://localhost/hacked", "https://127.0.0.1/logo.png", null, true)

        when: "unauthorized user attempts to update the organization"
        client.exchange(asVolunteer(HttpRequest.PUT("/organizations/${org.id()}", updated), TestPersonas.VICTOR_VOLUNTEER), Organization)

        then: "a 403 Forbidden is thrown before URL validation"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "SECURITY | should return 403 FORBIDDEN when standard user without org admin authority deletes organization"() {
        given: "an organization and a standard unauthorized user"
        def org = dataBuilder.organization().withName("Delete Auth Org ${faker.company().name()}").withWebsiteUrl("https://example.com").unverified().persist()

        when: "unauthorized user attempts to delete the organization"
        client.exchange(asVolunteer(HttpRequest.DELETE("/organizations/${org.id()}"), TestPersonas.VICTOR_VOLUNTEER))

        then: "a 403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "AUTHORIZATION | allows organization admin to update their organization"() {
        given: "an organization and an ORG_ADMIN for that organization"
        def org = dataBuilder.organization().withName("Allowed Org ${faker.company().name()}").withWebsiteUrl("https://example.com").unverified().persist()
        dataBuilder.organizationUser().asOrgAdmin(TestPersonas.LEO_LOCAL_ADMIN.id, org.id()).persist()

        def updated = new UpdateOrganizationRequest("Updated By Admin", "https://example.com", "https://cdn.example.com/admin-logo.png", null, true)

        when: "org admin updates the organization via HTTP PUT"
        def response = client.exchange(asOrgAdmin(HttpRequest.PUT("/organizations/${org.id()}", updated), TestPersonas.LEO_LOCAL_ADMIN), Organization)

        then: "it succeeds"
        verifyAll(response) {
            status == HttpStatus.OK
            body().name() == "Updated By Admin"
            body().websiteUrl() == "https://example.com"
            body().logoUrl() == "https://cdn.example.com/admin-logo.png"
        }
    }

    def "AUTHORIZATION | allows organization admin to delete their organization"() {
        given: "an organization and an ORG_ADMIN for that organization"
        def org = dataBuilder.organization().withName("Allowed Org ${faker.company().name()}").withWebsiteUrl("https://example.com").unverified().persist()
        dataBuilder.organizationUser().asOrgAdmin(TestPersonas.LEO_LOCAL_ADMIN.id, org.id()).persist()

        when: "org admin deletes the organization via HTTP DELETE"
        def delResponse = client.exchange(asOrgAdmin(HttpRequest.DELETE("/organizations/${org.id()}"), TestPersonas.LEO_LOCAL_ADMIN))

        then: "it is removed"
        verifyAll {
            delResponse.status == HttpStatus.OK
            !organizationRepository.findById(org.id()).isPresent()
        }
    }

    /********** PROFILE, SLUG, WORKSPACE & VERIFICATION Tests **********/

    def "CREATE and UPDATE | persists profile fields and rejects duplicate or invalid slugs"() {
        given: "a create request with profile fields and slug"
        def expectedSlug = "helper-hub-${UUID.randomUUID().toString().take(8)}"
        def createRequest = new CreateOrganizationRequest(
                "Helper Hub Org",
                "https://helperhub.example.org",
                "https://cdn.helperhub.example.org/logo.png",
                null,
                true,
                "  ${expectedSlug.toUpperCase()}  ",
                "Local community support hub.",
                "hello@helperhub.example.org",
                "303-555-0142",
                OrganizationType.PARTNER
        )

        when: "creating the organization via HTTP POST"
        def createResp = client.exchange(asGlobalAdmin(HttpRequest.POST("/organizations", createRequest)), Organization)
        Organization created = track(createResp.body())

        then: "profile fields are normalized and saved"
        verifyAll(created) {
            createResp.status == HttpStatus.OK
            slug() == expectedSlug
            description() == "Local community support hub."
            contactEmail() == "hello@helperhub.example.org"
            contactPhone() == "303-555-0142"
            organizationType() == OrganizationType.PARTNER
        }

        when: "creating another organization with the same slug"
        def duplicateRequest = new CreateOrganizationRequest(
                "Another Hub Org",
                "https://another.example.org",
                null,
                null,
                true,
                expectedSlug,
                null,
                null,
                null,
                OrganizationType.PARTNER
        )
        client.exchange(asGlobalAdmin(HttpRequest.POST("/organizations", duplicateRequest)), Organization)

        then: "409 CONFLICT is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.CONFLICT
    }

    def "WORKSPACE | personal workspaces are excluded from public partner searches"() {
        given: "a verified public-marked personal workspace in Denver region and location"
        def denverLoc = dataBuilder.location()
                .withName("Workspace Loc")
                .withAddress("100 Main St", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903, 39.7392)
                .persist()
        String uniqueName = "HiddenPersonalWorkspace ${UUID.randomUUID().toString().take(8)}"
        def workspace = dataBuilder.organization()
                .withName(uniqueName)
                .asPersonalWorkspace()
                .withPublic(true)
                .verified()
                .withLocation(denverLoc)
                .persist()
        dataBuilder.linkOrganizationToRegion(workspace.id(), TestPersonas.DENVER_COUNTY_REGION_ID)

        when: "searching by name, location, and region"
        def byName = client.exchange(asVolunteer(HttpRequest.GET("/organizations/search-by-name?name=${URLEncoder.encode(uniqueName, 'UTF-8')}")), Map).body()
        def byLoc = client.exchange(asVolunteer(HttpRequest.GET("/organizations/search-by-location?longitude=-104.9903&latitude=39.7392&radiusMeters=5000")), Map).body()
        def byRegion = client.exchange(asVolunteer(HttpRequest.GET("/organizations/search-by-region?regionId=${TestPersonas.DENVER_COUNTY_REGION_ID}")), Map).body()

        then: "the personal workspace is excluded from all three searches"
        verifyAll {
            (byName.content as List).every { it.id != workspace.id().toString() }
            (byLoc.content as List).every { it.id != workspace.id().toString() }
            (byRegion.content as List).every { it.id != workspace.id().toString() }
        }
    }

    @Unroll
    def "VERIFICATION | #callerLabel receives #expectedStatus when verifying a #jurisdictionMode organization"() {
        given: "an unverified partner organization in Denver"
        def org = dataBuilder.organization()
                .withName("Verify Target ${callerLabel} ${jurisdictionMode}")
                .asPublic()
                .unverified()
                .persist()

        if (jurisdictionMode == "region-linked") {
            dataBuilder.linkOrganizationToRegion(org.id(), TestPersonas.DENVER_COUNTY_REGION_ID)
        } else if (jurisdictionMode == "location-intersecting") {
            def denverLoc = dataBuilder.location()
                    .withName("Denver Verify Loc")
                    .withAddress("100 Civic Center", "Denver", "CO", "80202", "US")
                    .atPoint(-104.9903, 39.7392)
                    .persist()
            dataBuilder.linkOrganizationToLocation(org, denverLoc)
        }

        def demotedUser = null
        if (callerKey == "demotedReviewer") {
            demotedUser = dataBuilder.user().withRole(UserRole.STANDARD_USER).persist()
            dataBuilder.regionUser().asRegionDirector(demotedUser.id(), TestPersonas.DENVER_COUNTY_REGION_ID).persist()
        }

        def payload = new UpdateOrganizationVerificationRequest(VerificationStatus.VERIFIED, "Reviewed and approved")
        def baseRequest = HttpRequest.PUT("/organizations/${org.id()}/verification", payload)
        def request = switch (callerKey) {
            case "globalAdmin" -> asGlobalAdmin(baseRequest)
            case "inRegionDirector" -> asRegionDirector(baseRequest, TestPersonas.DANIEL_COUNTY_DIRECTOR)
            case "inRegionAgent" -> asRegionAgent(baseRequest, TestPersonas.CONNIE_COUNTY_AGENT)
            case "crossRegionDirector" -> asRegionDirector(baseRequest, TestPersonas.ETHAN_SIBLING_DIRECTOR)
            case "demotedReviewer" -> asStandardUser(baseRequest, demotedUser.id().toString())
            case "standardUser" -> asVolunteer(baseRequest, TestPersonas.VICTOR_VOLUNTEER)
            default -> baseRequest
        }

        when: "calling PUT /organizations/{id}/verification"
        HttpStatus actualStatus
        Organization body = null
        try {
            def resp = client.exchange(request, Organization)
            actualStatus = resp.status
            body = resp.body()
        } catch (HttpClientResponseException e) {
            actualStatus = e.status
        }

        then: "expected HTTP status and verification state match"
        verifyAll {
            actualStatus == expectedStatus
            expectedStatus != HttpStatus.OK || body?.verificationStatus() == VerificationStatus.VERIFIED
        }

        where:
        callerLabel             | callerKey             | jurisdictionMode        || expectedStatus
        "global admin"          | "globalAdmin"         | "unlinked"              || HttpStatus.OK
        "in-region director"    | "inRegionDirector"    | "region-linked"         || HttpStatus.OK
        "in-region agent"       | "inRegionAgent"       | "location-intersecting" || HttpStatus.OK
        "cross-region director" | "crossRegionDirector" | "region-linked"         || HttpStatus.FORBIDDEN
        "demoted standard user" | "demotedReviewer"     | "region-linked"         || HttpStatus.FORBIDDEN
        "standard user"         | "standardUser"        | "region-linked"         || HttpStatus.FORBIDDEN
        "unauthenticated"       | "unauthenticated"     | "region-linked"         || HttpStatus.UNAUTHORIZED
    }

    @Unroll
    def "VERIFICATION | #callerLabel receives #expectedStatus when verifying a missing organization ID"() {
        given: "a missing organization ID"
        UUID missingOrgId = UUID.randomUUID()
        def payload = new UpdateOrganizationVerificationRequest(VerificationStatus.VERIFIED, "Missing org")
        def baseRequest = HttpRequest.PUT("/organizations/${missingOrgId}/verification", payload)
        def request = switch (callerKey) {
            case "globalAdmin" -> asGlobalAdmin(baseRequest)
            case "regionDirector" -> asRegionDirector(baseRequest, TestPersonas.DANIEL_COUNTY_DIRECTOR)
            default -> asRegionAgent(baseRequest, TestPersonas.CONNIE_COUNTY_AGENT)
        }

        when: "calling PUT /organizations/{id}/verification"
        client.exchange(request, Organization)

        then: "expected error status is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == expectedStatus

        where:
        callerLabel       | callerKey        || expectedStatus
        "global admin"    | "globalAdmin"    || HttpStatus.NOT_FOUND
        "region director" | "regionDirector" || HttpStatus.FORBIDDEN
        "region agent"    | "regionAgent"    || HttpStatus.FORBIDDEN
    }

    def "WORKSPACE | HTTP create, update, and verify reject public or verified personal workspaces with 400 BAD_REQUEST"() {
        when: "creating a public personal workspace via HTTP POST"
        client.exchange(
                asGlobalAdmin(HttpRequest.POST(
                        "/organizations",
                        new CreateOrganizationRequest(
                                "Public HTTP Workspace",
                                null,
                                null,
                                null,
                                true,
                                null,
                                null,
                                null,
                                null,
                                OrganizationType.PERSONAL_WORKSPACE
                        )
                )),
                Organization
        )

        then: "400 BAD_REQUEST is returned"
        def createEx = thrown(HttpClientResponseException)
        createEx.status == HttpStatus.BAD_REQUEST

        when: "creating a private personal workspace and attempting to make it public or verify it"
        Organization workspace = track(client.exchange(
                asGlobalAdmin(HttpRequest.POST(
                        "/organizations",
                        new CreateOrganizationRequest(
                                "Private HTTP Workspace",
                                null,
                                null,
                                null,
                                false,
                                null,
                                null,
                                null,
                                null,
                                OrganizationType.PERSONAL_WORKSPACE
                        )
                )),
                Organization
        ).body())
        client.exchange(
                asGlobalAdmin(HttpRequest.PUT(
                        "/organizations/${workspace.id()}",
                        new UpdateOrganizationRequest("Private HTTP Workspace", null, null, null, true)
                )),
                Organization
        )

        then: "400 BAD_REQUEST is returned on update"
        def updateEx = thrown(HttpClientResponseException)
        updateEx.status == HttpStatus.BAD_REQUEST

        when: "global admin attempts to verify the personal workspace via HTTP PUT"
        client.exchange(
                asGlobalAdmin(HttpRequest.PUT(
                        "/organizations/${workspace.id()}/verification",
                        new UpdateOrganizationVerificationRequest(VerificationStatus.VERIFIED, "Cannot verify")
                )),
                Organization
        )

        then: "400 BAD_REQUEST is returned"
        def verifyEx = thrown(HttpClientResponseException)
        verifyEx.status == HttpStatus.BAD_REQUEST
    }

    @Unroll
    def "DELETE | #callerLabel gets 409 Conflict when organization is referenced by #referenceType"(
            String callerLabel,
            String referenceType
    ) {
        given: "an organization with an org admin and a referencing #referenceType"
        def targetOrg = dataBuilder.organization()
                .withName("Referenced Org ${UUID.randomUUID().toString().take(8)}")
                .persist()
        dataBuilder.organizationUser().asOrgAdmin(TestPersonas.LEO_LOCAL_ADMIN.id, targetOrg.id()).persist()
        if (referenceType == "child organization") {
            dataBuilder.organization()
                    .withName("Child Org ${UUID.randomUUID().toString().take(8)}")
                    .withParent(targetOrg)
                    .persist()
        } else if (referenceType == "active project") {
            dataBuilder.project().forOrg(targetOrg).persist()
        } else {
            dataBuilder.project().forOrg(targetOrg).deleted().persist()
        }
        def baseRequest = HttpRequest.DELETE("/organizations/${targetOrg.id()}")
        def request = callerLabel == "globalAdmin"
                ? asGlobalAdmin(baseRequest)
                : asOrgAdmin(baseRequest, TestPersonas.LEO_LOCAL_ADMIN)

        when: "deleting the referenced organization"
        client.exchange(request)

        then: "409 Conflict is returned without SQL leak and the organization remains in DB"
        def e = thrown(HttpClientResponseException)
        String rawBody = e.response.getBody(String).orElse("")
        String message = e.response.getBody(Map).orElse([:]).message?.toString()
        verifyAll {
            e.status == HttpStatus.CONFLICT
            message == "Resource cannot be deleted because it is referenced by other records"
            !rawBody.contains("projects")
            !rawBody.contains("organizations")
            !rawBody.contains("DELETE")
            organizationRepository.existsById(targetOrg.id())
        }

        where:
        [callerLabel, referenceType] << [
                ["globalAdmin", "orgAdmin"],
                ["child organization", "active project", "soft-deleted project"]
        ].combinations()
    }

    @Unroll
    def "DELETE | #callerLabel gets 403 Forbidden deleting a referenced organization"(String callerLabel) {
        given: "an organization referenced by an active project"
        def targetOrg = dataBuilder.organization()
                .withName("Protected Org ${UUID.randomUUID().toString().take(8)}")
                .persist()
        dataBuilder.project().forOrg(targetOrg).persist()
        def baseRequest = HttpRequest.DELETE("/organizations/${targetOrg.id()}")
        def request = callerLabel == "standardUser"
                ? asVolunteer(baseRequest, TestPersonas.VICTOR_VOLUNTEER)
                : asOrgAdmin(baseRequest, TestPersonas.URSULA_UTAH_ADMIN)

        when: "an unauthorized caller attempts to delete the referenced organization"
        client.exchange(request)

        then: "403 Forbidden is returned and the organization still exists"
        def e = thrown(HttpClientResponseException)
        verifyAll {
            e.status == HttpStatus.FORBIDDEN
            organizationRepository.existsById(targetOrg.id())
        }

        where:
        callerLabel << ["standardUser", "otherOrgAdmin"]
    }
}
