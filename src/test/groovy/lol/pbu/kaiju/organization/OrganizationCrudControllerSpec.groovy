package lol.pbu.kaiju.organization

import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.audit.AuditAction
import lol.pbu.kaiju.audit.AuditService
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.location.LocationRepository
import lol.pbu.kaiju.project.CreateProjectRequest
import lol.pbu.kaiju.project.ProjectBoundaryRequest
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.project.ProjectType
import lol.pbu.kaiju.project.RejectProjectRequest
import lol.pbu.kaiju.project.UpdateProjectRequest
import lol.pbu.kaiju.shared.Coordinates
import lol.pbu.kaiju.shift.CreateShiftRequest
import lol.pbu.kaiju.shift.UpdateShiftRequest
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRole
import net.datafaker.Faker
import spock.lang.Shared
import spock.lang.Unroll

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

import static lol.pbu.kaiju.organization.VerificationStatus.UNVERIFIED

@MicronautTest(transactional = false)
class OrganizationCrudControllerSpec extends BaseControllerSpec {

    @Inject
    OrganizationRepository organizationRepository

    @Inject
    OrganizationController organizationController

    @Inject
    OrganizationService organizationService

    @Inject
    LocationRepository locationRepository

    @Inject
    AuditService auditService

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

    /********** Issue #196: Parent Permissions, Hierarchy Cycles, and 404 Visibility **********/

    private MutableHttpRequest<?> requestForParentRole(
            MutableHttpRequest<?> request,
            String roleKey,
            Organization parentOrg,
            Organization childOrg = null
    ) {
        switch (roleKey) {
            case "GLOBAL_ADMIN":
                return asGlobalAdmin(request, TestPersonas.SARAH_ADMIN)
            case "LEAD_ORG_ADMIN":
                User lead = dataBuilder.user().asStandardUser().persist()
                dataBuilder.organizationUser().asLeadOrgAdmin(lead, parentOrg).persist()
                if (childOrg != null) {
                    dataBuilder.organizationUser().asOrgAdmin(lead, childOrg).persist()
                }
                return asStandardUser(request, lead.id().toString())
            case "ORG_ADMIN":
                User admin = dataBuilder.user().asStandardUser().persist()
                dataBuilder.organizationUser().asOrgAdmin(admin, parentOrg).persist()
                if (childOrg != null) {
                    dataBuilder.organizationUser().asOrgAdmin(admin, childOrg).persist()
                }
                return asStandardUser(request, admin.id().toString())
            case "ORG_MANAGER":
                User mgr = dataBuilder.user().asStandardUser().persist()
                dataBuilder.organizationUser().asOrgManager(mgr, parentOrg).persist()
                if (childOrg != null) {
                    dataBuilder.organizationUser().asOrgAdmin(mgr, childOrg).persist()
                }
                return asStandardUser(request, mgr.id().toString())
            case "ORG_SPONSOR":
                User sponsor = dataBuilder.user().asStandardUser().persist()
                dataBuilder.organizationUser().asOrgSponsor(sponsor, parentOrg).persist()
                if (childOrg != null) {
                    dataBuilder.organizationUser().asOrgAdmin(sponsor, childOrg).persist()
                }
                return asStandardUser(request, sponsor.id().toString())
            case "ORG_MEMBER":
                User member = dataBuilder.user().asStandardUser().persist()
                dataBuilder.organizationUser().asOrgMember(member, parentOrg).persist()
                if (childOrg != null) {
                    dataBuilder.organizationUser().asOrgAdmin(member, childOrg).persist()
                }
                return asStandardUser(request, member.id().toString())
            case "REGION_DIRECTOR":
                if (childOrg != null) {
                    dataBuilder.organizationUser().asOrgAdmin(TestPersonas.RACHEL_STATE_DIRECTOR.id, childOrg.id()).persist()
                }
                return asRegionDirector(request, TestPersonas.RACHEL_STATE_DIRECTOR)
            case "REGION_AGENT":
                if (childOrg != null) {
                    dataBuilder.organizationUser().asOrgAdmin(TestPersonas.SAMUEL_STATE_AGENT.id, childOrg.id()).persist()
                }
                return asRegionAgent(request, TestPersonas.SAMUEL_STATE_AGENT)
            case "OUTSIDER_ORG_ADMIN":
                if (childOrg != null) {
                    dataBuilder.organizationUser().asOrgAdmin(TestPersonas.URSULA_UTAH_ADMIN.id, childOrg.id()).persist()
                }
                return asOrgAdmin(request, TestPersonas.URSULA_UTAH_ADMIN)
            case "VOLUNTEER":
                if (childOrg != null) {
                    dataBuilder.organizationUser().asOrgAdmin(TestPersonas.VICTOR_VOLUNTEER.id, childOrg.id()).persist()
                }
                return asVolunteer(request, TestPersonas.VICTOR_VOLUNTEER)
            default:
                throw new IllegalArgumentException("Unknown roleKey: ${roleKey}")
        }
    }

    private boolean hasAnyOrganizationCycle() {
        String sql = """
            WITH RECURSIVE walk (id, parent_id, path, has_cycle) AS (
                SELECT id, parent_id, ARRAY[id], FALSE
                FROM organizations
                WHERE parent_id IS NOT NULL
                UNION ALL
                SELECT o.id, o.parent_id, w.path || o.id, o.id = ANY(w.path)
                FROM organizations o
                JOIN walk w ON o.id = w.parent_id
                WHERE NOT w.has_cycle
            )
            SELECT EXISTS (SELECT 1 FROM walk WHERE has_cycle)
        """
        try (Connection conn = rawDataSource.connection;
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            return rs.next() && rs.getBoolean(1)
        }
    }

    private long countChildOrganizations(UUID parentId) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM organizations WHERE parent_id = ?")) {
            ps.setObject(1, parentId)
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L
            }
        }
    }

    private static HttpStatus expectedParentOracleStatus(String callerKey, String parentTarget) {
        if (callerKey != "SARAH_ADMIN") {
            return HttpStatus.FORBIDDEN
        }
        return parentTarget == "randomNonExistentUuid" ? HttpStatus.BAD_REQUEST : HttpStatus.OK
    }

    private String fetchForbiddenBody(HttpRequest<?> request, Map<String, String> replacements = [:]) {
        try {
            def resp = client.exchange(request, Organization)
            throw new AssertionError("Expected 403 FORBIDDEN for ${request.path} but got ${resp.status}")
        } catch (HttpClientResponseException ex) {
            assert ex.status == HttpStatus.FORBIDDEN : "Expected 403 FORBIDDEN for ${request.path} but got ${ex.status}"
            return normalizeErrorBody(ex.response.getBody(String).orElse(""), replacements)
        }
    }

    @Unroll
    def "PARENT AUTH | #operation under parent returns #expectedStatus for #parentRole"() {
        given: "a parent organization and a child organization when reparenting"
        Organization parentOrg = dataBuilder.organization()
                .withName("Parent Gate ${parentRole} ${UUID.randomUUID().toString().take(6)}")
                .asPublic()
                .verified()
                .persist()
        Organization childOrg = operation == "reparent"
                ? dataBuilder.organization()
                        .withName("Child Gate ${parentRole} ${UUID.randomUUID().toString().take(6)}")
                        .asPublic()
                        .unverified()
                        .persist()
                : null

        def baseRequest = operation == "create"
                ? HttpRequest.POST("/organizations", new CreateOrganizationRequest(
                        "New Branch ${UUID.randomUUID().toString().take(6)}",
                        "https://example.org",
                        null,
                        parentOrg.id(),
                        true
                ))
                : HttpRequest.PUT("/organizations/${childOrg.id()}", new UpdateOrganizationRequest(
                        childOrg.name(),
                        childOrg.websiteUrl(),
                        null,
                        parentOrg.id(),
                        childOrg.isPublic()
                ))
        def authedRequest = requestForParentRole(baseRequest, parentRole, parentOrg, childOrg)

        when: "submitting the #operation request"
        HttpStatus actualStatus
        Organization body = null
        try {
            def resp = client.exchange(authedRequest, Organization)
            actualStatus = resp.status
            body = resp.body()
            if (operation == "create" && body != null) {
                track(body)
            }
        } catch (HttpClientResponseException ex) {
            actualStatus = ex.status
        }

        then: "status and persisted parent match permission rules"
        verifyAll {
            actualStatus == expectedStatus
            if (expectedStatus == HttpStatus.OK) {
                body != null
                body?.parentId() == parentOrg.id()
                organizationRepository.findById(body.id()).orElseThrow().parentId() == parentOrg.id()
            } else if (operation == "create") {
                countChildOrganizations(parentOrg.id()) == 0L
            } else if (childOrg != null) {
                organizationRepository.findById(childOrg.id()).orElseThrow().parentId() == null
            }
        }

        where:
        [operation, parentRole] << [
                ["create", "reparent"],
                [
                        "GLOBAL_ADMIN",
                        "LEAD_ORG_ADMIN",
                        "ORG_ADMIN",
                        "ORG_MANAGER",
                        "ORG_SPONSOR",
                        "ORG_MEMBER",
                        "REGION_DIRECTOR",
                        "REGION_AGENT",
                        "OUTSIDER_ORG_ADMIN",
                        "VOLUNTEER"
                ]
        ].combinations()
        expectedStatus = (parentRole in ["GLOBAL_ADMIN", "LEAD_ORG_ADMIN", "ORG_ADMIN"])
                ? HttpStatus.OK
                : HttpStatus.FORBIDDEN
    }

    @Unroll
    def "PARENT AUTH | rejects #scenario with 403 FORBIDDEN"() {
        given: "a parent org and a child org with boundary roles"
        def parentOrg = dataBuilder.organization().withName("Parent Boundary ${scenario.take(8)}").persist()
        def childOrg = dataBuilder.organization().withName("Child Boundary ${scenario.take(8)}").persist()
        def actor = dataBuilder.user().asStandardUser().persist()
        if (scenario == "parent-only admin reparenting unrelated child") {
            dataBuilder.organizationUser().asOrgAdmin(actor, parentOrg).persist()
        } else {
            dataBuilder.organizationUser().asOrgAdmin(actor, childOrg).persist()
            dataBuilder.organizationUser().asOrgManager(actor, parentOrg).persist()
        }
        def payload = new UpdateOrganizationRequest(childOrg.name(), childOrg.websiteUrl(), null, parentOrg.id(), true)

        when: "attempting to link child under parent"
        client.exchange(asStandardUser(HttpRequest.PUT("/organizations/${childOrg.id()}", payload), actor.id().toString()), Organization)

        then: "403 Forbidden is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.FORBIDDEN

        where:
        scenario << [
                "parent-only admin reparenting unrelated child",
                "child admin with only ORG_MANAGER on parent"
        ]
    }

    @Unroll
    def "PARENT AUTH | checks parent permission before bad URL, duplicate slug, and cycle checks on #operation"() {
        given: "an existing org with a slug and a three-level tree A -> B -> C"
        String takenSlug = "taken-slug-${UUID.randomUUID().toString().take(8)}"
        dataBuilder.organization().withName("Slug Holder").withSlug(takenSlug).persist()
        def orgA = dataBuilder.organization().withName("Tree Root A").persist()
        def orgB = dataBuilder.organization().withName("Tree Child B").withParent(orgA).persist()
        def orgC = dataBuilder.organization().withName("Tree Grandchild C").withParent(orgB).persist()
        def childAdmin = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgAdmin(childAdmin, orgA).persist()

        def request = operation == "create"
                ? asVolunteer(HttpRequest.POST("/organizations", new CreateOrganizationRequest(
                        "Bad Create",
                        "https://localhost/bad",
                        null,
                        orgC.id(),
                        true,
                        takenSlug,
                        null,
                        null,
                        null,
                        OrganizationType.PARTNER
                )), TestPersonas.VICTOR_VOLUNTEER)
                : asStandardUser(HttpRequest.PUT("/organizations/${orgA.id()}", new UpdateOrganizationRequest(
                        "Tree Root A",
                        "https://localhost/bad",
                        null,
                        orgC.id(),
                        true,
                        takenSlug,
                        null,
                        null,
                        null
                )), childAdmin.id().toString())

        when: "submitting #operation with unauthorized parent, invalid URL, and taken slug"
        client.exchange(request, Organization)

        then: "403 Forbidden is returned before field validation, slug conflict, or cycle checks"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.FORBIDDEN

        where:
        operation << ["create", "update"]
    }

    @Unroll
    def "PARENT ORACLE | #operation returns #expectedStatus for #callerKey targeting #parentTarget"() {
        given: "a target private org, a personal workspace, and a child org for updates"
        def privateTarget = dataBuilder.organization().withName("Oracle Private").asPrivate().unverified().persist()
        def workspaceTarget = dataBuilder.organization().withName("Oracle Workspace").asPersonalWorkspace().persist()
        UUID candidateParentId = switch (parentTarget) {
            case "realPrivateOrg" -> privateTarget.id()
            case "realPersonalWorkspace" -> workspaceTarget.id()
            default -> UUID.randomUUID()
        }
        def childOrg = operation == "update"
                ? dataBuilder.organization().withName("Oracle Child ${UUID.randomUUID().toString().take(6)}").persist()
                : null

        def buildRequest = { UUID parentUuid ->
            def rawReq = operation == "create"
                    ? HttpRequest.POST("/organizations", new CreateOrganizationRequest(
                            "Oracle New ${UUID.randomUUID().toString().take(6)}",
                            "https://example.org",
                            null,
                            parentUuid,
                            true
                    ))
                    : HttpRequest.PUT("/organizations/${childOrg.id()}", new UpdateOrganizationRequest(
                            childOrg.name(),
                            childOrg.websiteUrl(),
                            null,
                            parentUuid,
                            true
                    ))
            return switch (callerKey) {
                case "VICTOR_VOLUNTEER" -> asVolunteer(rawReq, TestPersonas.VICTOR_VOLUNTEER)
                case "URSULA_UTAH_ADMIN" -> asOrgAdmin(rawReq, TestPersonas.URSULA_UTAH_ADMIN)
                case "NOAH_NATIONAL_MANAGER" -> asOrgManager(rawReq, TestPersonas.NOAH_NATIONAL_MANAGER)
                case "RACHEL_STATE_DIRECTOR" -> asRegionDirector(rawReq, TestPersonas.RACHEL_STATE_DIRECTOR)
                default -> asGlobalAdmin(rawReq, TestPersonas.SARAH_ADMIN)
            }
        }
        if (childOrg != null && callerKey != "SARAH_ADMIN") {
            UUID actorId = TestPersonas."${callerKey}".id
            dataBuilder.organizationUser().asOrgAdmin(actorId, childOrg.id()).persist()
        }
        Map<String, String> idMask = childOrg != null ? [(childOrg.id().toString()): "<ID>"] : [:]
        String missingParentForbiddenBody = expectedStatus == HttpStatus.FORBIDDEN
                ? fetchForbiddenBody(buildRequest(UUID.randomUUID()), idMask)
                : ""

        when: "calling #operation with #parentTarget"
        HttpStatus actualStatus
        String bodyText = ""
        try {
            def resp = client.exchange(buildRequest(candidateParentId), Organization)
            actualStatus = resp.status
            if (operation == "create" && resp.body() != null) {
                track(resp.body())
            }
        } catch (HttpClientResponseException ex) {
            actualStatus = ex.status
            bodyText = normalizeErrorBody(ex.response.getBody(String).orElse(""), idMask)
        }

        then: "non-admins get identical 403 status and body across real and missing parents, while global admin gets 200 or 400"
        verifyAll {
            actualStatus == expectedStatus
            expectedStatus != HttpStatus.FORBIDDEN || bodyText == missingParentForbiddenBody
            callerKey != "SARAH_ADMIN" || parentTarget != "randomNonExistentUuid" || bodyText.contains("Parent organization does not exist")
        }

        where:
        [operation, parentTarget, callerKey] << [
                ["create", "update"],
                ["realPrivateOrg", "realPersonalWorkspace", "randomNonExistentUuid"],
                ["VICTOR_VOLUNTEER", "URSULA_UTAH_ADMIN", "NOAH_NATIONAL_MANAGER", "RACHEL_STATE_DIRECTOR", "SARAH_ADMIN"]
        ].combinations()
        expectedStatus = expectedParentOracleStatus(callerKey, parentTarget)
    }

    @Unroll
    def "PARENT AUTH | #childRole can keep unchanged parent during routine edit"() {
        given: "a parent org and a child org with a #childRole"
        def parentOrg = dataBuilder.organization().withName("Kept Parent ${childRole}").persist()
        def childOrg = dataBuilder.organization().withName("Branch ${childRole}").withParent(parentOrg).persist()
        User actor = dataBuilder.user().asStandardUser().persist()
        switch (childRole) {
            case "LEAD_ORG_ADMIN" -> dataBuilder.organizationUser().asLeadOrgAdmin(actor, childOrg).persist()
            case "ORG_ADMIN" -> dataBuilder.organizationUser().asOrgAdmin(actor, childOrg).persist()
            case "ORG_MANAGER" -> dataBuilder.organizationUser().asOrgManager(actor, childOrg).persist()
        }

        when: "editing child name while keeping parentId unchanged"
        def resp = client.exchange(
                asStandardUser(HttpRequest.PUT("/organizations/${childOrg.id()}", new UpdateOrganizationRequest(
                        "Renamed ${childRole}",
                        childOrg.websiteUrl(),
                        null,
                        parentOrg.id(),
                        true
                )), actor.id().toString()),
                Organization
        )

        then: "200 OK is returned and parentId stays intact"
        verifyAll {
            resp.status == HttpStatus.OK
            resp.body().name() == "Renamed ${childRole}"
            resp.body().parentId() == parentOrg.id()
        }

        where:
        childRole << ["LEAD_ORG_ADMIN", "ORG_ADMIN", "ORG_MANAGER"]
    }

    @Unroll
    def "PARENT AUTH | #childRole can detach child organization to root with null parentId"() {
        given: "a parent org and a child org with a #childRole"
        def parentOrg = dataBuilder.organization().withName("Detach Parent ${childRole}").persist()
        def childOrg = dataBuilder.organization().withName("Detach Branch ${childRole}").withParent(parentOrg).persist()
        def request = HttpRequest.PUT("/organizations/${childOrg.id()}", new UpdateOrganizationRequest(
                "Detached ${childRole}",
                childOrg.websiteUrl(),
                null,
                null,
                true
        ))
        def authedRequest
        if (childRole == "GLOBAL_ADMIN") {
            authedRequest = asGlobalAdmin(request)
        } else {
            User actor = dataBuilder.user().asStandardUser().persist()
            switch (childRole) {
                case "LEAD_ORG_ADMIN" -> dataBuilder.organizationUser().asLeadOrgAdmin(actor, childOrg).persist()
                case "ORG_ADMIN" -> dataBuilder.organizationUser().asOrgAdmin(actor, childOrg).persist()
                case "ORG_MANAGER" -> dataBuilder.organizationUser().asOrgManager(actor, childOrg).persist()
            }
            authedRequest = asStandardUser(request, actor.id().toString())
        }

        when: "detaching child to root with null parentId"
        def resp = client.exchange(authedRequest, Organization)

        then: "200 OK is returned and parentId is cleared in DB"
        verifyAll {
            resp.status == HttpStatus.OK
            resp.body().parentId() == null
            organizationRepository.findById(childOrg.id()).orElseThrow().parentId() == null
        }

        where:
        childRole << ["GLOBAL_ADMIN", "LEAD_ORG_ADMIN", "ORG_ADMIN", "ORG_MANAGER"]
    }

    @Unroll
    def "SECURITY | rejects unauthenticated #method with parentId with 401 UNAUTHORIZED"() {
        given: "an existing parent organization"
        def parentOrg = dataBuilder.organization().withName("Unauth Parent ${method}").persist()
        def request = method == "POST"
                ? HttpRequest.POST("/organizations", new CreateOrganizationRequest(
                        "Unauth Child", "https://example.org", null, parentOrg.id(), true
                ))
                : HttpRequest.PUT("/organizations/${parentOrg.id()}", new UpdateOrganizationRequest(
                        "Unauth Update", "https://example.org", null, parentOrg.id(), true
                ))

        when: "calling #method without auth"
        client.exchange(request, Organization)

        then: "401 Unauthorized is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        method << ["POST", "PUT"]
    }

    @Unroll
    def "HIERARCHY | rejects #hopCount-hop organization cycle for #callerType via HTTP PUT"() {
        given: "a chain of #hopCount organizations"
        List<Organization> chain = []
        Organization previous = null
        (1..hopCount).each { int idx ->
            previous = dataBuilder.organization()
                    .withName("Org Hop ${hopCount}-${idx} ${UUID.randomUUID().toString().take(6)}")
                    .withParent(previous)
                    .persist()
            chain.add(previous)
        }
        Organization root = chain.first()
        Organization leaf = chain.last()

        def baseRequest = HttpRequest.PUT("/organizations/${root.id()}", new UpdateOrganizationRequest(
                root.name(), root.websiteUrl(), null, leaf.id(), root.isPublic()
        ))
        def authedRequest
        if (callerType == "globalAdmin") {
            authedRequest = asGlobalAdmin(baseRequest)
        } else {
            User sharedAdmin = dataBuilder.user().asStandardUser().persist()
            dataBuilder.organizationUser().asOrgAdmin(sharedAdmin, root).persist()
            if (leaf.id() != root.id()) {
                dataBuilder.organizationUser().asOrgAdmin(sharedAdmin, leaf).persist()
            }
            authedRequest = asStandardUser(baseRequest, sharedAdmin.id().toString())
        }

        when: "attempting to point the root org under the leaf org"
        client.exchange(authedRequest, Organization)

        then: "400 Bad Request is returned and root parent remains null"
        def ex = thrown(HttpClientResponseException)
        verifyAll {
            ex.status == HttpStatus.BAD_REQUEST
            organizationRepository.findById(root.id()).orElseThrow().parentId() == null
        }

        where:
        [hopCount, callerType] << [[1, 2, 3, 4], ["globalAdmin", "sharedOrgAdmin"]].combinations()
    }

    private void verifyConcurrentHttpReparentRound(int round) {
        def orgA = dataBuilder.organization().withName("Race Org A ${round}").persist()
        def orgB = dataBuilder.organization().withName("Race Org B ${round}").persist()
        def reqA = asGlobalAdmin(HttpRequest.PUT("/organizations/${orgA.id()}", new UpdateOrganizationRequest(
                orgA.name(), orgA.websiteUrl(), null, orgB.id(), true
        )))
        def reqB = asGlobalAdmin(HttpRequest.PUT("/organizations/${orgB.id()}", new UpdateOrganizationRequest(
                orgB.name(), orgB.websiteUrl(), null, orgA.id(), true
        )))
        List<HttpStatus> statuses = runConcurrentStatusPair(
                { client.exchange(reqA, Organization).status },
                { client.exchange(reqB, Organization).status }
        )
        verifyAll {
            statuses.count { it == HttpStatus.OK } == 1
            statuses.count { it == HttpStatus.BAD_REQUEST } == 1
            !hasAnyOrganizationCycle()
        }
    }

    def "HIERARCHY | concurrent opposing organization reparents never commit a cycle"() {
        expect: "across 10 rounds of opposing concurrent reparents, at most one succeeds and zero cycles exist"
        (1..10).each { int round ->
            verifyConcurrentHttpReparentRound(round)
        }
    }

    @Unroll
    def "HIERARCHY | allows moving an organization to #targetDescription"() {
        given: "a parent with two siblings and a child under the first sibling"
        def root = dataBuilder.organization().withName("Root Org ${targetKey}").persist()
        def sibling1 = dataBuilder.organization().withName("Sibling 1 ${targetKey}").withParent(root).persist()
        def sibling2 = dataBuilder.organization().withName("Sibling 2 ${targetKey}").withParent(root).persist()
        def child = dataBuilder.organization().withName("Moving Child ${targetKey}").withParent(sibling1).persist()
        UUID newParentId = targetKey == "sibling" ? sibling2.id() : null

        when: "updating the child organization's parentId"
        def resp = client.exchange(
                asGlobalAdmin(HttpRequest.PUT("/organizations/${child.id()}", new UpdateOrganizationRequest(
                        child.name(), child.websiteUrl(), null, newParentId, true
                ))),
                Organization
        )

        then: "200 OK is returned and parentId matches the target"
        verifyAll {
            resp.status == HttpStatus.OK
            resp.body().parentId() == newParentId
            organizationRepository.findById(child.id()).orElseThrow().parentId() == newParentId
        }

        where:
        targetKey | targetDescription
        "sibling" | "a non-descendant sibling"
        "root"    | "root (null parent)"
    }

    @Unroll
    def "READ | hidden or missing organization (#orgState) returns 404 with uniform body for #outsiderPersona.displayName"() {
        given: "a missing UUID baseline and a target organization in state #orgState"
        UUID missingId = UUID.randomUUID()
        String missingBody = fetchNotFoundBody(
                asPersona(HttpRequest.GET("/organizations/${missingId}"), outsiderPersona),
                String,
                [(missingId.toString()): "<ID>"]
        )

        UUID targetId
        if (orgState == "nonExistent") {
            targetId = UUID.randomUUID()
        } else if (orgState == "PERSONAL_WORKSPACE") {
            targetId = dataBuilder.organization().withName("Hidden Workspace ${UUID.randomUUID().toString().take(6)}").asPersonalWorkspace().persist().id()
        } else {
            targetId = persistRestrictedOrg(orgState).id()
        }

        when: "the outsider requests GET /organizations/{id}"
        client.exchange(asPersona(HttpRequest.GET("/organizations/${targetId}"), outsiderPersona), Organization)

        then: "404 Not Found is returned with the same body as a missing UUID"
        def ex = thrown(HttpClientResponseException)
        verifyAll {
            ex.status == HttpStatus.NOT_FOUND
            normalizeErrorBody(ex.response.getBody(String).orElse(""), [(targetId.toString()): "<ID>"]) == missingBody
        }

        where:
        [orgState, outsiderPersona] << [
                ["private", "UNVERIFIED", "PENDING_REVIEW", "SUSPENDED", "REVOKED", "expired", "PERSONAL_WORKSPACE", "nonExistent"],
                [TestPersonas.VICTOR_VOLUNTEER, TestPersonas.URSULA_UTAH_ADMIN, TestPersonas.RACHEL_STATE_DIRECTOR, TestPersonas.SAMUEL_STATE_AGENT]
        ].combinations()
    }

    @Unroll
    def "READ | allows #authorizedRole to view a private unverified organization"() {
        given: "a private unverified organization and a viewer with #authorizedRole"
        def org = dataBuilder.organization().withName("Private Viewer Org").asPrivate().unverified().persist()
        MutableHttpRequest<?> request = HttpRequest.GET("/organizations/${org.id()}")
        MutableHttpRequest<?> authedRequest
        if (authorizedRole == "GLOBAL_ADMIN") {
            authedRequest = asGlobalAdmin(request)
        } else {
            User viewer = dataBuilder.user().asStandardUser().persist()
            switch (authorizedRole) {
                case "LEAD_ORG_ADMIN" -> dataBuilder.organizationUser().asLeadOrgAdmin(viewer, org).persist()
                case "ORG_ADMIN" -> dataBuilder.organizationUser().asOrgAdmin(viewer, org).persist()
                case "ORG_MANAGER" -> dataBuilder.organizationUser().asOrgManager(viewer, org).persist()
                case "ORG_SPONSOR" -> dataBuilder.organizationUser().asOrgSponsor(viewer, org).persist()
                case "ORG_MEMBER" -> dataBuilder.organizationUser().asOrgMember(viewer, org).persist()
            }
            authedRequest = asStandardUser(request, viewer.id().toString())
        }

        when: "requesting GET /organizations/{id}"
        def response = client.exchange(authedRequest, Organization)

        then: "200 OK is returned"
        verifyAll {
            response.status == HttpStatus.OK
            response.body().id() == org.id()
        }

        where:
        authorizedRole << ["GLOBAL_ADMIN", "LEAD_ORG_ADMIN", "ORG_ADMIN", "ORG_MANAGER", "ORG_SPONSOR", "ORG_MEMBER"]
    }

    @Unroll
    def "READ | hides private organization with 404 and uniform body from #outsiderRole"() {
        given: "a private org linked to Denver region, an active project with an external sponsor, and a missing baseline"
        def org = dataBuilder.organization().withName("Private Sponsor Region Org ${outsiderRole.take(6)}").asPrivate().unverified().persist()
        dataBuilder.linkOrganizationToRegion(org.id(), TestPersonas.DENVER_COUNTY_REGION_ID)
        def project = dataBuilder.project().forOrg(org).withStatus(ProjectStatus.ACTIVE).persist()
        User sponsor = dataBuilder.user().asStandardUser().persist()
        assignProjectSponsor(sponsor.id(), project.id())

        UUID missingId = UUID.randomUUID()
        def missingRequest = outsiderRole == "regional director"
                ? asRegionDirector(HttpRequest.GET("/organizations/${missingId}"), TestPersonas.DANIEL_COUNTY_DIRECTOR)
                : asStandardUser(HttpRequest.GET("/organizations/${missingId}"), sponsor.id().toString())
        String missingBody = fetchNotFoundBody(missingRequest, String, [(missingId.toString()): "<ID>"])

        def request = outsiderRole == "regional director"
                ? asRegionDirector(HttpRequest.GET("/organizations/${org.id()}"), TestPersonas.DANIEL_COUNTY_DIRECTOR)
                : asStandardUser(HttpRequest.GET("/organizations/${org.id()}"), sponsor.id().toString())

        when: "the #outsiderRole requests GET /organizations/{id}"
        client.exchange(request, Organization)

        then: "404 Not Found is returned with the same body as a missing UUID"
        def ex = thrown(HttpClientResponseException)
        verifyAll {
            ex.status == HttpStatus.NOT_FOUND
            normalizeErrorBody(ex.response.getBody(String).orElse(""), [(org.id().toString()): "<ID>"]) == missingBody
        }

        where:
        outsiderRole << ["regional director", "non-member project sponsor"]
    }

    @Unroll
    def "READ | soft-deleted user receives 401 UNAUTHORIZED uniformly for #orgScenario organization"() {
        given: "a soft-deleted user and a target organization ID"
        User deletedUser = dataBuilder.user().asStandardUser().withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC)).persist()
        UUID targetId = switch (orgScenario) {
            case "public" -> dataBuilder.organization().asPublic().verified().persist().id()
            case "private" -> dataBuilder.organization().asPrivate().unverified().persist().id()
            default -> UUID.randomUUID()
        }

        when: "the soft-deleted user requests GET /organizations/{id}"
        client.exchange(asStandardUser(HttpRequest.GET("/organizations/${targetId}"), deletedUser.id().toString()), Organization)

        then: "401 Unauthorized is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        orgScenario << ["public", "private", "missing"]
    }

    @Unroll
    def "READ | direct getOrganization call rejects soft-deleted user with 401 UNAUTHORIZED for #orgScenario organization"() {
        given: "a soft-deleted user and a target organization ID"
        User deletedUser = dataBuilder.user().asStandardUser().withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC)).persist()
        UUID targetId = switch (orgScenario) {
            case "public" -> dataBuilder.organization().asPublic().verified().persist().id()
            case "private" -> dataBuilder.organization().asPrivate().unverified().persist().id()
            default -> UUID.randomUUID()
        }

        when: "calling OrganizationController.getOrganization directly with the soft-deleted user's principal"
        organizationController.getOrganization(targetId, createPrincipal(deletedUser.id()))

        then: "401 Unauthorized is returned"
        def ex = thrown(HttpStatusException)
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        orgScenario << ["public", "private", "missing"]
    }

    private Location persistOrgLocation(String label, double lon = -104.9903d, double lat = 39.7392d) {
        return dataBuilder.location()
                .withName("${label} Site")
                .withAddress("100 ${label} St", "Denver", "CO", "80202", "US")
                .atPoint(lon, lat)
                .withTimezone("America/Denver")
                .withAccessibilityNotes("${label} accessible")
                .persist()
    }

    private long countOrganizationLocationsByOrg(UUID organizationId) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM organization_locations WHERE organization_id = ?")) {
            ps.setObject(1, organizationId)
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L
            }
        }
    }

    private UUID findAuditLogIdForOrg(UUID organizationId) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT id FROM organization_audit_logs WHERE organization_id = ? ORDER BY created_at DESC LIMIT 1"
             )) {
            ps.setObject(1, organizationId)
            try (ResultSet rs = ps.executeQuery()) {
                assert rs.next() : "Expected audit log row for org ${organizationId}"
                return rs.getObject(1, UUID)
            }
        }
    }

    @Unroll
    def "READ | GET /organizations/{id} returns hydrated locations for #locationCount linked locations"() {
        given: "an organization with #locationCount persisted locations"
        def admin = dataBuilder.user().asAdmin().persist()
        List<Location> expectedLocations = locationCount > 0
                ? (1..locationCount).collect { int idx ->
                    persistOrgLocation("ReadLoc${idx}", -104.99d + idx * 0.01d, 39.73d + idx * 0.01d)
                }
                : []
        Organization org = track(organizationService.createOrganization(
                Organization.forCreation("Read Locations Org ${locationCount}", "https://example.org", null, null, true)
                        .withLocations(expectedLocations),
                admin.id()
        ))

        when: "requesting GET /organizations/{id}"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/organizations/${org.id()}")), Organization)
        Organization body = response.body()

        then: "returned organization includes all linked locations with full fields"
        verifyAll {
            response.status == HttpStatus.OK
            body.locations() != null
            body.locations().size() == locationCount
            body.locations()*.id() as Set == expectedLocations*.id() as Set
            expectedLocations.every { Location expected ->
                Location actual = body.locations().find { it.id() == expected.id() }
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
        }

        where:
        locationCount << [0, 1, 2]
    }

    def "LIST | cursor drain with size 2 across orgs with 0, 1, and 3 locations keeps all orgs and locations"() {
        given: "three public verified organizations with 0, 1, and 3 locations"
        def loc1 = persistOrgLocation("Drain1", -104.991d, 39.731d)
        def loc2 = persistOrgLocation("Drain2", -104.992d, 39.732d)
        def loc3 = persistOrgLocation("Drain3", -104.993d, 39.733d)
        def orgZero = dataBuilder.organization().withName("AAA Drain Zero ${UUID.randomUUID().toString().take(6)}").asPublic().verified().persist()
        def orgOne = dataBuilder.organization().withName("AAA Drain One ${UUID.randomUUID().toString().take(6)}").asPublic().verified()
                .withLocation(loc1).persist()
        def orgThree = dataBuilder.organization().withName("AAA Drain Three ${UUID.randomUUID().toString().take(6)}").asPublic().verified()
                .withLocation(loc1).withLocation(loc2).withLocation(loc3).persist()

        List<Organization> collected = []
        List<Long> pageTotals = []
        def pageable = CursoredPageable.from(2, Sort.of(Sort.Order.asc("name")))

        when: "draining all pages via nextPageable()"
        while (pageable != null) {
            CursoredPage<Organization> page = organizationController.getOrganizations(pageable)
            collected.addAll(page.content)
            pageTotals.add(page.totalSize)
            pageable = page.hasNext() ? page.nextPageable() : null
        }

        then: "no orgs are duplicated or dropped, totalSize is accurate, and every org has hydrated locations"
        long expectedTotal = organizationRepository.count()
        Organization fetchedZero = collected.find { it.id() == orgZero.id() }
        Organization fetchedOne = collected.find { it.id() == orgOne.id() }
        Organization fetchedThree = collected.find { it.id() == orgThree.id() }
        verifyAll {
            collected.size() == expectedTotal
            collected*.id().toSet().size() == expectedTotal
            pageTotals.every { it == expectedTotal }
            fetchedZero != null && fetchedZero.locations() == []
            fetchedOne != null && fetchedOne.locations()*.id() == [loc1.id()]
            fetchedThree != null && (fetchedThree.locations()*.id() as Set) == ([loc1.id(), loc2.id(), loc3.id()] as Set)
            fetchedThree.locations().every { it.name() != null && it.addressLine() != null && it.accessibilityNotes() != null }
        }
    }

    def "UPDATE | PUT /organizations/{id} via HTTP keeps existing organization_locations intact"() {
        given: "an organization with two linked locations"
        def admin = dataBuilder.user().asAdmin().persist()
        def loc1 = persistOrgLocation("HttpPut1", -104.991d, 39.731d)
        def loc2 = persistOrgLocation("HttpPut2", -104.992d, 39.732d)
        Organization org = track(organizationService.createOrganization(
                Organization.forCreation("Http Put Loc Org", "https://example.org", null, null, true)
                        .withLocations([loc1, loc2]),
                admin.id()
        ))
        def updateRequest = new UpdateOrganizationRequest("Http Put Loc Org Renamed", "https://updated.example.org", null, null, true)

        when: "updating the organization via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/organizations/${org.id()}", updateRequest)), Organization)

        then: "existing locations remain linked and are returned"
        Organization fetched = organizationRepository.findById(org.id()).orElseThrow()
        verifyAll {
            response.status == HttpStatus.OK
            response.body().name() == "Http Put Loc Org Renamed"
            response.body().locations()*.id() as Set == [loc1.id(), loc2.id()] as Set
            fetched.locations()*.id() as Set == [loc1.id(), loc2.id()] as Set
        }
    }

    def "DELETE | DELETE /organizations/{id} removes join rows while keeping shared locations"() {
        given: "an organization linked to two locations"
        def admin = dataBuilder.user().asAdmin().persist()
        def loc1 = persistOrgLocation("DelKeep1", -104.991d, 39.731d)
        def loc2 = persistOrgLocation("DelKeep2", -104.992d, 39.732d)
        Organization org = track(organizationService.createOrganization(
                Organization.forCreation("Delete Cascade Loc Org", "https://example.org", null, null, true)
                        .withLocations([loc1, loc2]),
                admin.id()
        ))

        when: "deleting the organization via HTTP DELETE"
        def response = client.exchange(asGlobalAdmin(HttpRequest.DELETE("/organizations/${org.id()}")))

        then: "join rows cascade out while the shared location rows stay in the database"
        verifyAll {
            response.status == HttpStatus.OK
            !organizationRepository.existsById(org.id())
            countOrganizationLocationsByOrg(org.id()) == 0L
            locationRepository.existsById(loc1.id())
            locationRepository.existsById(loc2.id())
        }
    }

    @Unroll
    def "READ | visibility matrix for #callerPersona viewing #orgState returns expected access and locations"() {
        given: "a Denver location and an organization in state #orgState linked to that location"
        def denverLoc = persistOrgLocation("VisMatrix", -104.9903d, 39.7392d)
        def orgBuilder = dataBuilder.organization()
                .withName("Vis Matrix ${orgState} ${callerPersona} ${UUID.randomUUID().toString().take(6)}")
                .withLocation(denverLoc)
        switch (orgState) {
            case "public_verified" -> orgBuilder.asPublic().verified()
            case "private_verified" -> orgBuilder.asPrivate().verified()
            case "public_unverified" -> orgBuilder.asPublic().unverified()
            case "personal_workspace" -> orgBuilder.asPersonalWorkspace()
            default -> throw new IllegalArgumentException(orgState)
        }
        Organization org = orgBuilder.persist()

        MutableHttpRequest<?> baseReq = HttpRequest.GET("/organizations/${org.id()}")
        MutableHttpRequest<?> request
        switch (callerPersona) {
            case "globalAdmin" -> request = asGlobalAdmin(baseReq)
            case "orgAdmin" -> {
                User user = dataBuilder.user().asStandardUser().persist()
                dataBuilder.organizationUser().asOrgAdmin(user, org).persist()
                request = asStandardUser(baseReq, user.id().toString())
            }
            case "orgMember" -> {
                User user = dataBuilder.user().asStandardUser().persist()
                dataBuilder.organizationUser().asOrgMember(user, org).persist()
                request = asStandardUser(baseReq, user.id().toString())
            }
            case "outsiderStandardUser" -> request = asVolunteer(baseReq, TestPersonas.VICTOR_VOLUNTEER)
            case "regionDirectorInJurisdiction" -> request = asRegionDirector(baseReq, TestPersonas.DANIEL_COUNTY_DIRECTOR)
            case "regionDirectorOutsideJurisdiction" -> request = asRegionDirector(baseReq, TestPersonas.ETHAN_SIBLING_DIRECTOR)
            default -> throw new IllegalArgumentException(callerPersona)
        }
        boolean shouldSee = orgState == "public_verified" || callerPersona in ["globalAdmin", "orgAdmin", "orgMember"]

        when: "requesting GET /organizations/{id}"
        HttpStatus actualStatus
        Organization body = null
        try {
            def resp = client.exchange(request, Organization)
            actualStatus = resp.status
            body = resp.body()
        } catch (HttpClientResponseException ex) {
            actualStatus = ex.status
        }

        then: "authorized viewers receive 200 with hydrated locations and unauthorized viewers receive 404"
        verifyAll {
            actualStatus == (shouldSee ? HttpStatus.OK : HttpStatus.NOT_FOUND)
            !shouldSee || (body?.locations()*.id() == [denverLoc.id()])
        }

        where:
        [callerPersona, orgState] << [
                [
                        "globalAdmin",
                        "orgAdmin",
                        "orgMember",
                        "outsiderStandardUser",
                        "regionDirectorInJurisdiction",
                        "regionDirectorOutsideJurisdiction"
                ],
                ["public_verified", "private_verified", "public_unverified", "personal_workspace"]
        ].combinations()
    }

    @Unroll
    def "VERIFICATION | #reviewerPersona verifying #orgPrivacy sees locations only when allowed to view org"() {
        given: "an unverified partner organization in Denver with a linked location"
        def denverLoc = persistOrgLocation("VerifyPrivacy", -104.9903d, 39.7392d)
        def org = dataBuilder.organization()
                .withName("Verify Privacy ${reviewerPersona} ${orgPrivacy} ${UUID.randomUUID().toString().take(6)}")
                .withPublic(orgPrivacy == "public_partner")
                .unverified()
                .withLocation(denverLoc)
                .persist()
        def payload = new UpdateOrganizationVerificationRequest(VerificationStatus.VERIFIED, "Jurisdiction review")
        def baseReq = HttpRequest.PUT("/organizations/${org.id()}/verification", payload)
        def request = switch (reviewerPersona) {
            case "globalAdmin" -> asGlobalAdmin(baseReq)
            case "regionDirectorInJurisdiction" -> asRegionDirector(baseReq, TestPersonas.DANIEL_COUNTY_DIRECTOR)
            case "regionAgentInJurisdiction" -> asRegionAgent(baseReq, TestPersonas.CONNIE_COUNTY_AGENT)
            default -> throw new IllegalArgumentException(reviewerPersona)
        }
        boolean expectLocationsVisible = orgPrivacy == "public_partner" || reviewerPersona == "globalAdmin"

        when: "verifying the organization via HTTP PUT"
        def response = client.exchange(request, Map)
        Map body = response.body()

        then: "locations are included when the reviewer can view the org and omitted on private orgs for regional reviewers"
        verifyAll {
            response.status == HttpStatus.OK
            body.verificationStatus == "VERIFIED"
            if (expectLocationsVisible) {
                body.containsKey("locations")
                (body.locations as List)*.id == [denverLoc.id().toString()]
            } else {
                !body.containsKey("locations")
            }
        }

        where:
        [reviewerPersona, orgPrivacy] << [
                ["globalAdmin", "regionDirectorInJurisdiction", "regionAgentInJurisdiction"],
                ["public_partner", "private_partner"]
        ].combinations()
    }

    @Unroll
    def "EMBEDDED ORG | #endpoint omits locations on the embedded organization JSON object"() {
        given: "a public verified organization with a linked location, a project, a shift, and an audit log"
        def admin = dataBuilder.user().asAdmin().persist()
        def orgLoc = persistOrgLocation("EmbeddedOrg", -104.9903d, 39.7392d)
        Organization org = track(organizationService.createOrganization(
                Organization.forCreation("Embedded Org ${endpoint} ${UUID.randomUUID().toString().take(6)}", "https://example.org", null, null, true)
                        .withLocations([orgLoc]),
                admin.id()
        ))
        client.exchange(
                asGlobalAdmin(HttpRequest.PUT(
                        "/organizations/${org.id()}/verification",
                        new UpdateOrganizationVerificationRequest(VerificationStatus.VERIFIED, "Ready for project")
                )),
                Organization
        )
        UUID auditLogId = findAuditLogIdForOrg(org.id())
        def boundaryReq = new ProjectBoundaryRequest(
                "Denver Boundary",
                [
                        new Coordinates(-105.0, 39.0),
                        new Coordinates(-104.0, 39.0),
                        new Coordinates(-104.0, 40.0),
                        new Coordinates(-105.0, 39.0)
                ]
        )

        def seededProject = null
        def seededShift = null
        UUID projectAuditLogId = null
        if (endpoint in [
                "GET /projects",
                "GET /projects (public)",
                "PUT /projects/{id}",
                "GET /projects/{id}",
                "PUT /projects/{id}/status",
                "POST /projects/{id}/reject",
                "POST /shifts",
                "GET /shifts",
                "GET /shifts (public)",
                "PUT /shifts/{id}",
                "GET /shifts/{id}",
                "GET /project-audit-logs",
                "GET /project-audit-logs/{id}"
        ]) {
            ProjectStatus seededProjectStatus = endpoint in ["PUT /projects/{id}/status", "POST /projects/{id}/reject"]
                    ? ProjectStatus.PENDING
                    : ProjectStatus.ACTIVE
            seededProject = dataBuilder.project()
                    .forOrg(org)
                    .withTitle("Embedded Proj ${UUID.randomUUID().toString().take(6)}")
                    .withDescription("Project description long enough to satisfy validation rules.")
                    .withStatus(seededProjectStatus)
                    .atLocation(orgLoc)
                    .persist()
            if (endpoint in ["GET /shifts", "GET /shifts (public)", "PUT /shifts/{id}", "GET /shifts/{id}"]) {
                seededShift = dataBuilder.shift().forProject(seededProject).atLocation(orgLoc).persist()
            }
            if (endpoint in ["GET /project-audit-logs", "GET /project-audit-logs/{id}"]) {
                projectAuditLogId = auditService.recordProjectAudit(seededProject, admin, AuditAction.CREATED).id()
            }
        }

        when: "calling #endpoint"
        Map responseBody = switch (endpoint) {
            case "POST /projects" -> {
                def createReq = new CreateProjectRequest(
                        org.id(),
                        null,
                        "Created Embedded Proj ${UUID.randomUUID().toString().take(6)}",
                        "Project description long enough to satisfy validation rules.",
                        ProjectType.STANDARD,
                        ProjectStatus.ACTIVE,
                        [],
                        [boundaryReq]
                )
                def resp = client.exchange(asGlobalAdmin(HttpRequest.POST("/projects", createReq)), Map)
                trackProject(UUID.fromString(resp.body().id as String))
                resp.body()
            }
            case "GET /projects", "GET /projects (public)" -> {
                String encodedTitle = URLEncoder.encode(seededProject.title(), StandardCharsets.UTF_8)
                def request = HttpRequest.GET("/projects?title=${encodedTitle}")
                client.exchange(endpoint == "GET /projects" ? asGlobalAdmin(request) : request, Map).body()
            }
            case "PUT /projects/{id}" -> {
                def updateReq = new UpdateProjectRequest(
                        org.id(),
                        null,
                        "Updated Embedded Proj ${UUID.randomUUID().toString().take(6)}",
                        "Updated project description long enough to satisfy validation rules.",
                        ProjectType.STANDARD,
                        [],
                        [boundaryReq]
                )
                client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${seededProject.id()}", updateReq)), Map).body()
            }
            case "GET /projects/{id}" ->
                    client.exchange(asGlobalAdmin(HttpRequest.GET("/projects/${seededProject.id()}")), Map).body()
            case "PUT /projects/{id}/status" ->
                    client.exchange(asGlobalAdmin(HttpRequest.PUT("/projects/${seededProject.id()}/status", "")), Map).body()
            case "POST /projects/{id}/reject" ->
                    client.exchange(
                            asGlobalAdmin(HttpRequest.POST("/projects/${seededProject.id()}/reject", new RejectProjectRequest("Needs updated safety notes"))),
                            Map
                    ).body()
            case "POST /shifts" -> {
                OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2)
                def createShiftReq = new CreateShiftRequest(
                        seededProject.id(),
                        false,
                        orgLoc.id(),
                        start,
                        start.plusHours(2),
                        []
                )
                def resp = client.exchange(asGlobalAdmin(HttpRequest.POST("/shifts", createShiftReq)), Map)
                trackShift(UUID.fromString(resp.body().id as String))
                resp.body()
            }
            case "GET /shifts", "GET /shifts (public)" -> {
                def request = HttpRequest.GET("/shifts?projectId=${seededProject.id()}")
                client.exchange(endpoint == "GET /shifts" ? asGlobalAdmin(request) : request, Map).body()
            }
            case "PUT /shifts/{id}" -> {
                OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3)
                def updateShiftReq = new UpdateShiftRequest(
                        false,
                        orgLoc.id(),
                        start,
                        start.plusHours(3),
                        []
                )
                client.exchange(asGlobalAdmin(HttpRequest.PUT("/shifts/${seededShift.id()}", updateShiftReq)), Map).body()
            }
            case "GET /shifts/{id}" ->
                    client.exchange(asGlobalAdmin(HttpRequest.GET("/shifts/${seededShift.id()}")), Map).body()
            case "GET /organization-audit-logs" ->
                    client.exchange(asGlobalAdmin(HttpRequest.GET("/organization-audit-logs?sort=createdAt,desc&size=50")), Map).body()
            case "GET /organization-audit-logs/{id}" ->
                    client.exchange(asGlobalAdmin(HttpRequest.GET("/organization-audit-logs/${auditLogId}")), Map).body()
            case "GET /project-audit-logs" ->
                    client.exchange(asGlobalAdmin(HttpRequest.GET("/project-audit-logs?sort=createdAt,desc&size=50")), Map).body()
            case "GET /project-audit-logs/{id}" ->
                    client.exchange(asGlobalAdmin(HttpRequest.GET("/project-audit-logs/${projectAuditLogId}")), Map).body()
            default -> throw new IllegalArgumentException(endpoint)
        }
        Map embeddedOrg = switch (endpoint) {
            case "GET /projects", "GET /projects (public)" -> {
                Map entry = (responseBody.content as List<Map>).find { it.id == seededProject.id().toString() }
                entry?.organization as Map
            }
            case "GET /shifts", "GET /shifts (public)" -> {
                Map entry = (responseBody.content as List<Map>).find { it.id == seededShift.id().toString() }
                (entry?.project as Map)?.organization as Map
            }
            case "POST /shifts", "PUT /shifts/{id}", "GET /shifts/{id}", "GET /project-audit-logs/{id}" ->
                    (responseBody.project as Map)?.organization as Map
            case "GET /organization-audit-logs" -> {
                Map entry = (responseBody.content as List<Map>).find { it.id == auditLogId.toString() }
                entry?.organization as Map
            }
            case "GET /project-audit-logs" -> {
                Map entry = (responseBody.content as List<Map>).find { it.id == projectAuditLogId.toString() }
                (entry?.project as Map)?.organization as Map
            }
            default -> responseBody.organization as Map
        }

        then: "embedded organization matches the org ID and omits locations"
        verifyAll {
            embeddedOrg != null
            embeddedOrg.id == org.id().toString()
            !embeddedOrg.containsKey("locations")
        }

        where:
        endpoint << [
                "POST /projects",
                "GET /projects",
                "GET /projects (public)",
                "PUT /projects/{id}",
                "GET /projects/{id}",
                "PUT /projects/{id}/status",
                "POST /projects/{id}/reject",
                "POST /shifts",
                "GET /shifts",
                "GET /shifts (public)",
                "PUT /shifts/{id}",
                "GET /shifts/{id}",
                "GET /organization-audit-logs",
                "GET /organization-audit-logs/{id}",
                "GET /project-audit-logs",
                "GET /project-audit-logs/{id}"
        ]
    }
}
