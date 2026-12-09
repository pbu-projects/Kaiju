package lol.pbu.kaiju.controller

import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.domain.Organization
import lol.pbu.kaiju.dto.CreateOrganizationRequest
import lol.pbu.kaiju.dto.UpdateOrganizationRequest
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.model.VerificationStatus
import lol.pbu.kaiju.repository.OrganizationRepository
import net.datafaker.Faker
import spock.lang.Shared
import spock.lang.Unroll

import java.util.UUID

import static lol.pbu.kaiju.model.VerificationStatus.UNVERIFIED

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
        given: "a new valid organization request"
        def request = new CreateOrganizationRequest(
                "Test Org ${faker.company().name()}",
                "https://${faker.internet().domainName()}",
                null,
                true
        )

        when: "the organization is added via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/organizations", request)), Organization)
        Organization saved = track(response.body())

        then: "the organization is persisted with a generated ID"
        verifyAll {
            response.status == HttpStatus.OK
            saved.id() != null
            saved.name() == request.name()
            saved.websiteUrl() == request.websiteUrl()
        }

        and: "it can be retrieved from the database"
        def result = organizationRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            result != null
            id() == saved.id()
            name() == request.name()
            websiteUrl() == request.websiteUrl()
        }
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
        def org = track(organizationRepository.save(new Organization(null, "Test Organization Read", "https://example.com", null, true, UNVERIFIED, null, [])))
        UUID id = org.id()

        when: "the organization is requested by its ID via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/organizations/${id}")), Organization)

        then: "the correct organization is returned"
        verifyAll(response) {
            status == HttpStatus.OK
            body().id() == id
            body().name() == "Test Organization Read"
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
        def org = track(organizationRepository.save(new Organization(null, "Original Org Name", "https://example.com", null, true, UNVERIFIED, null, [])))
        UUID id = org.id()
        def newName = "Updated ${faker.company().name()}"
        def newUrl = "https://${faker.internet().domainName()}"
        def updateRequest = new UpdateOrganizationRequest(newName, newUrl, null, true)

        when: "the organization is updated via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/organizations/${id}", updateRequest)), Organization)
        Organization updated = response.body()

        then: "the returned organization contains the updated data"
        verifyAll {
            response.status == HttpStatus.OK
            updated.id() == id
            updated.name() == newName
            updated.websiteUrl() == newUrl
        }

        and: "the changes are persisted in the database"
        def dbResult = organizationRepository.findById(id).orElse(null)
        verifyAll(dbResult) {
            dbResult != null
            name() == newName
            websiteUrl() == newUrl
        }
    }

    def "UPDATE | should fail to update a non-existent organization"() {
        given: "a random non-existent ID and an update request"
        def nonExistentId = UUID.randomUUID()
        def updateRequest = new UpdateOrganizationRequest("Test Org", "https://example.com", null, true)

        when: "an update is attempted via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/organizations/${nonExistentId}", updateRequest)), Organization)

        then: "an exception is thrown indicating not found"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "UPDATE | should fail to update organization with invalid data: #testCase"(String testCase, Map payload) {
        given: "an existing organization"
        def org = track(organizationRepository.save(new Organization(null, "Valid Org For Update", "https://example.com", null, true, UNVERIFIED, null, [])))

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
    def "UPDATE | should prevent mass assignment vulnerabilities: #testCase"(String testCase, Map payload, boolean shouldNameChange, VerificationStatus expectedStatus) {
        given: "an existing organization"
        def org = track(organizationRepository.save(new Organization(null, "Original Name", "https://example.com", null, true, UNVERIFIED, null, [])))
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
        when: "an unauthenticated caller attempts to create an organization"
        def request = new CreateOrganizationRequest("Unauth Org", "https://example.com", null, true)
        client.exchange(HttpRequest.POST("/organizations", request), Organization)

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "SECURITY | should reject unauthenticated PUT /organizations/{id} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to update an organization"
        def request = new UpdateOrganizationRequest("Unauth Org", "https://example.com", null, true)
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
        def updated = new UpdateOrganizationRequest("Hacked Name", "https://hacked.com", null, true)

        when: "unauthorized user attempts to update the organization"
        client.exchange(asVolunteer(HttpRequest.PUT("/organizations/${org.id()}", updated), TestPersonas.VICTOR_VOLUNTEER), Organization)

        then: "a 403 Forbidden is thrown"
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

        def updated = new UpdateOrganizationRequest("Updated By Admin", "https://example.com", null, true)

        when: "org admin updates the organization via HTTP PUT"
        def response = client.exchange(asOrgAdmin(HttpRequest.PUT("/organizations/${org.id()}", updated), TestPersonas.LEO_LOCAL_ADMIN), Organization)

        then: "it succeeds"
        verifyAll(response) {
            status == HttpStatus.OK
            body().name() == "Updated By Admin"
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
}
