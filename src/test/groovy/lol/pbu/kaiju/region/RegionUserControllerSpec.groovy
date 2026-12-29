package lol.pbu.kaiju.region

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
import spock.lang.Unroll

import java.util.UUID

@MicronautTest(transactional = false)
class RegionUserControllerSpec extends BaseControllerSpec {

    private static final String BASE_PATH = "/region-users"

    @Inject
    RegionUserRepository regionUserRepository

    @Inject
    RegionUserController regionUserController

    /********** CREATE Tests **********/

    def "CREATE | should successfully save a valid region user"() {
        given: "a new region user connection"
        def user = dataBuilder.user().asDirector().withEmail("regionuser@example.com").persist()
        def region = dataBuilder.region().withName("Test Region for User").persist()
        UUID userId = user.id()
        UUID regionId = region.id()

        def request = new CreateRegionUserRequest(userId, regionId, RegionUserRole.REGION_DIRECTOR)

        when: "the region user is added via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/region-users", request)), RegionUser)
        RegionUser saved = track(response.body())

        then: "200 OK is returned and record is persisted"
        verifyAll {
            response.status == HttpStatus.OK
            saved.id().userId() == userId
            saved.id().regionId() == regionId
            saved.role() == RegionUserRole.REGION_DIRECTOR
        }

        and: "it can be retrieved from the database"
        def result = regionUserRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            result != null
            role() == RegionUserRole.REGION_DIRECTOR
        }
    }

    @Unroll
    def "CREATE | should fail to save region user with invalid data: #testCase"(String testCase, Map payload) {
        when: "an attempt is made to add with invalid data via HTTP POST"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/region-users", payload)), RegionUser)

        then: "a 400 Bad Request exception is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        testCase        | payload
        "Null User ID"  | [userId: null, regionId: UUID.randomUUID(), role: "REGION_DIRECTOR"]
        "Null Region ID"| [userId: UUID.randomUUID(), regionId: null, role: "REGION_DIRECTOR"]
        "Null Role"     | [userId: UUID.randomUUID(), regionId: UUID.randomUUID(), role: null]
    }

    def "CREATE | should reject unauthenticated POST /region-users with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to add a region user"
        client.exchange(HttpRequest.POST(BASE_PATH, new CreateRegionUserRequest(UUID.randomUUID(), UUID.randomUUID(), RegionUserRole.REGION_DIRECTOR)))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "CREATE | should reject standard user attempting POST /region-users with 403 FORBIDDEN"() {
        given: "a region user creation request"
        def request = new CreateRegionUserRequest(UUID.randomUUID(), UUID.randomUUID(), RegionUserRole.REGION_AGENT)

        when: "a standard user attempts to create a region user"
        client.exchange(asStandardUser(HttpRequest.POST(BASE_PATH, request)), RegionUser)

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "CREATE | should reject regional agent without region:manage claim attempting POST /region-users with 403 FORBIDDEN"() {
        given: "a region user creation request"
        def request = new CreateRegionUserRequest(UUID.randomUUID(), UUID.randomUUID(), RegionUserRole.REGION_AGENT)

        when: "a regional agent without region:manage attempts to create a region user"
        client.exchange(asRegionAgent(HttpRequest.POST(BASE_PATH, request)), RegionUser)

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "CREATE | should allow regional director with region:manage claim to save a region user"() {
        given: "a target user, administrative region, and regional director assigned to that region"
        def targetUser = dataBuilder.user().asStandardUser().withEmail("director-create-user@example.com").persist()
        def targetRegion = dataBuilder.region().withName("Director Test Region Create").persist()
        def director = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).withEmail("director-create-actor@example.com").persist()
        UUID targetUserId = targetUser.id()
        UUID targetRegionId = targetRegion.id()
        UUID directorId = director.id()
        dataBuilder.regionUser().asRegionDirector(directorId, targetRegionId).persist()

        def request = new CreateRegionUserRequest(targetUserId, targetRegionId, RegionUserRole.REGION_AGENT)

        when: "the regional director creates the region user via HTTP POST"
        def response = client.exchange(asRegionDirector(HttpRequest.POST(BASE_PATH, request), directorId.toString()), RegionUser)
        RegionUser saved = track(response.body())

        then: "200 OK is returned and record is persisted"
        verifyAll {
            response.status == HttpStatus.OK
            saved.id().userId() == targetUserId
            saved.id().regionId() == targetRegionId
            saved.role() == RegionUserRole.REGION_AGENT
        }

        and: "it can be retrieved from the database"
        def result = regionUserRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            result != null
            role() == RegionUserRole.REGION_AGENT
        }
    }

    def "CREATE | should reject regional director assigned to a different region with 403 FORBIDDEN"() {
        given: "a target user, target region, and director assigned to another region"
        def targetUser = dataBuilder.user().asStandardUser().withEmail("cross-region-user@example.com").persist()
        def targetRegion = dataBuilder.region().withName("Cross Region Target").persist()
        def otherRegion = dataBuilder.region().withName("Director Assigned Region").persist()
        def director = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).withEmail("cross-region-director@example.com").persist()
        dataBuilder.regionUser().asRegionDirector(director.id(), otherRegion.id()).persist()

        def request = new CreateRegionUserRequest(targetUser.id(), targetRegion.id(), RegionUserRole.REGION_AGENT)

        when: "the director attempts to add a user to the unassigned target region"
        client.exchange(asRegionDirector(HttpRequest.POST(BASE_PATH, request), director.id().toString()), RegionUser)

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "CREATE | should return 404 NOT_FOUND when target region does not exist"() {
        given: "an active target user and a random missing region ID"
        def targetUser = dataBuilder.user().asStandardUser().withEmail("missing-region-user@example.com").persist()
        def request = new CreateRegionUserRequest(targetUser.id(), UUID.randomUUID(), RegionUserRole.REGION_AGENT)

        when: "a global admin attempts to assign the user to the missing region"
        client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, request)), RegionUser)

        then: "404 NOT_FOUND is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "CREATE | should return 409 CONFLICT when region user membership already exists"() {
        given: "an existing region user membership"
        def targetUser = dataBuilder.user().asStandardUser().withEmail("dup-region-user@example.com").persist()
        def targetRegion = dataBuilder.region().withName("Duplicate Membership Region").persist()
        dataBuilder.regionUser().asRegionAgent(targetUser, targetRegion).persist()
        def duplicateRequest = new CreateRegionUserRequest(targetUser.id(), targetRegion.id(), RegionUserRole.REGION_DIRECTOR)

        when: "a global admin attempts to create the same region user membership again"
        client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, duplicateRequest)), RegionUser)

        then: "409 CONFLICT is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.CONFLICT
    }

    /********** READ Tests **********/

    def "READ | should retrieve an existing region user by composite ID"() {
        given: "an existing user and region"
        def user = dataBuilder.user().asStandardUser().withEmail("regionuser-read@example.com").persist()
        def region = dataBuilder.region().withName("Test Region for User Read").persist()
        UUID userId = user.id()
        UUID regionId = region.id()
        dataBuilder.regionUser().asRegionDirector(userId, regionId).persist()

        when: "the region user is requested via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/region-users/${userId}/${regionId}")), RegionUser)
        RegionUser result = response.body()

        then: "200 OK is returned with correct data"
        verifyAll {
            response.status == HttpStatus.OK
            result.id().userId() == userId
            result.id().regionId() == regionId
            result.role() == RegionUserRole.REGION_DIRECTOR
        }
    }

    def "READ | should allow user to view their own region membership"() {
        given: "a region agent assigned to Denver County"
        UUID userId = TestPersonas.CONNIE_COUNTY_AGENT.id
        UUID regionId = TestPersonas.DENVER_COUNTY_REGION_ID

        when: "the agent requests their own region membership via HTTP GET"
        def response = client.exchange(
                asRegionAgent(HttpRequest.GET("${BASE_PATH}/${userId}/${regionId}"), TestPersonas.CONNIE_COUNTY_AGENT),
                RegionUser
        )
        RegionUser result = response.body()

        then: "200 OK is returned with her membership"
        verifyAll {
            response.status == HttpStatus.OK
            result.id().userId() == userId
            result.id().regionId() == regionId
            result.role() == RegionUserRole.REGION_AGENT
        }
    }

    @Unroll
    def "READ | should reject #callerLabel viewing another user's region membership with 403 FORBIDDEN"(String callerLabel, TestPersonas.Persona caller) {
        given: "a region user membership in Denver County"
        UUID targetUserId = TestPersonas.DANIEL_COUNTY_DIRECTOR.id
        UUID regionId = TestPersonas.DENVER_COUNTY_REGION_ID

        when: "an unauthorized caller attempts to read the membership"
        client.exchange(
                asPersona(HttpRequest.GET("${BASE_PATH}/${targetUserId}/${regionId}"), caller),
                RegionUser
        )

        then: "403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN

        where:
        callerLabel             | caller
        "outsider standard user"| TestPersonas.VICTOR_VOLUNTEER
        "same-region agent"     | TestPersonas.CONNIE_COUNTY_AGENT
    }

    def "READ | should reject demoted standard user with stale REGION_DIRECTOR row viewing another user's region membership with 403 FORBIDDEN"() {
        given: "a region with a demoted STANDARD_USER who still has a REGION_DIRECTOR row and a target member"
        def demotedUser = dataBuilder.user().asStandardUser().withEmail("demoted-region-dir@example.com").persist()
        def targetUser = dataBuilder.user().asStandardUser().withEmail("target-region-member@example.com").persist()
        def region = dataBuilder.region().withName("Stale Region Director Test").persist()
        dataBuilder.regionUser().asRegionDirector(demotedUser.id(), region.id()).persist()
        dataBuilder.regionUser().asRegionAgent(targetUser.id(), region.id()).persist()

        when: "the demoted user requests the target user's region membership via HTTP GET"
        client.exchange(
                asStandardUser(HttpRequest.GET("${BASE_PATH}/${targetUser.id()}/${region.id()}"), demotedUser.id().toString()),
                RegionUser
        )

        then: "403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "READ | should return 404 for a non-existent composite ID"() {
        when: "a non-existent region user is requested via HTTP GET"
        client.exchange(asGlobalAdmin(HttpRequest.GET("/region-users/${UUID.randomUUID()}/${UUID.randomUUID()}")), RegionUser)

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "READ | should reject unauthenticated GET /region-users/{userId}/{regionId} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to read a region user"
        client.exchange(HttpRequest.GET("/region-users/${UUID.randomUUID()}/${UUID.randomUUID()}"))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    /********** UPDATE Tests **********/

    def "UPDATE | should successfully update an existing region user role"() {
        given: "an existing region user"
        def user = dataBuilder.user().asDirector().withEmail("regionuser-update@example.com").persist()
        def region = dataBuilder.region().withName("Test Region for User Update").persist()
        UUID userId = user.id()
        UUID regionId = region.id()
        dataBuilder.regionUser().asRegionAgent(userId, regionId).persist()

        def request = new UpdateRegionUserRequest(RegionUserRole.REGION_DIRECTOR)

        when: "the region user is updated via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/region-users/${userId}/${regionId}", request)), RegionUser)
        RegionUser updated = response.body()

        then: "the update is reflected in the response"
        verifyAll {
            response.status == HttpStatus.OK
            updated.role() == RegionUserRole.REGION_DIRECTOR
        }

        and: "persisted in the database"
        def role = regionUserRepository.findById(new RegionUserId(userId, regionId)).orElse(null)?.role()
        role == RegionUserRole.REGION_DIRECTOR
    }

    def "UPDATE | should fail to update a non-existent region user"() {
        given: "a non-existent composite ID and request"
        def request = new UpdateRegionUserRequest(RegionUserRole.REGION_DIRECTOR)

        when: "an update is attempted via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/region-users/${UUID.randomUUID()}/${UUID.randomUUID()}", request)), RegionUser)

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "UPDATE | should reject unauthenticated PUT /region-users/{userId}/{regionId} with 401 UNAUTHORIZED"() {
        given: "an update request"
        def request = new UpdateRegionUserRequest(RegionUserRole.REGION_DIRECTOR)

        when: "an unauthenticated caller attempts to update a region user"
        client.exchange(HttpRequest.PUT("${BASE_PATH}/${UUID.randomUUID()}/${UUID.randomUUID()}", request))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "UPDATE | should reject standard user attempting PUT /region-users/{userId}/{regionId} with 403 FORBIDDEN"() {
        given: "an update request"
        def request = new UpdateRegionUserRequest(RegionUserRole.REGION_DIRECTOR)

        when: "a standard user attempts to update a region user"
        client.exchange(asStandardUser(HttpRequest.PUT("${BASE_PATH}/${UUID.randomUUID()}/${UUID.randomUUID()}", request)), RegionUser)

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "UPDATE | should reject regional agent without region:manage claim attempting PUT /region-users/{userId}/{regionId} with 403 FORBIDDEN"() {
        given: "an update request"
        def request = new UpdateRegionUserRequest(RegionUserRole.REGION_DIRECTOR)

        when: "a regional agent without region:manage attempts to update a region user"
        client.exchange(asRegionAgent(HttpRequest.PUT("${BASE_PATH}/${UUID.randomUUID()}/${UUID.randomUUID()}", request)), RegionUser)

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "UPDATE | should reject cross-region director attempting PUT /region-users/{userId}/{regionId} with 403 FORBIDDEN"() {
        given: "a Denver County membership and an El Paso County director"
        UUID targetUserId = TestPersonas.CONNIE_COUNTY_AGENT.id
        UUID regionId = TestPersonas.DENVER_COUNTY_REGION_ID
        def request = new UpdateRegionUserRequest(RegionUserRole.REGION_DIRECTOR)

        when: "the El Paso County director attempts to update the Denver County membership"
        client.exchange(
                asRegionDirector(HttpRequest.PUT("${BASE_PATH}/${targetUserId}/${regionId}", request), TestPersonas.ETHAN_SIBLING_DIRECTOR),
                RegionUser
        )

        then: "403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "UPDATE | should allow regional director with region:manage claim to update an existing region user role"() {
        given: "an existing region user association and regional director assigned to that region"
        def targetUser = dataBuilder.user().asDirector().withEmail("director-update-user@example.com").persist()
        def targetRegion = dataBuilder.region().withName("Director Test Region Update").persist()
        def director = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).withEmail("director-update-actor@example.com").persist()
        UUID targetUserId = targetUser.id()
        UUID targetRegionId = targetRegion.id()
        UUID directorId = director.id()
        dataBuilder.regionUser().asRegionAgent(targetUserId, targetRegionId).persist()
        dataBuilder.regionUser().asRegionDirector(directorId, targetRegionId).persist()

        def request = new UpdateRegionUserRequest(RegionUserRole.REGION_DIRECTOR)

        when: "the regional director updates the role via HTTP PUT"
        def response = client.exchange(asRegionDirector(HttpRequest.PUT("${BASE_PATH}/${targetUserId}/${targetRegionId}", request), directorId.toString()), RegionUser)
        RegionUser updated = response.body()

        then: "200 OK is returned and update is reflected in response"
        verifyAll {
            response.status == HttpStatus.OK
            updated.role() == RegionUserRole.REGION_DIRECTOR
        }

        and: "persisted in the database"
        def role = regionUserRepository.findById(new RegionUserId(targetUserId, targetRegionId)).orElse(null)?.role()
        role == RegionUserRole.REGION_DIRECTOR
    }

    /********** DELETE Tests **********/

    def "DELETE | should remove an existing region user"() {
        given: "an existing region user"
        def user = dataBuilder.user().asStandardUser().withEmail("regionuser-delete@example.com").persist()
        def region = dataBuilder.region().withName("Test Region for User Delete").persist()
        UUID userId = user.id()
        UUID regionId = region.id()
        dataBuilder.regionUser().asRegionAgent(userId, regionId).persist()

        when: "the region user is deleted via HTTP DELETE"
        def response = client.exchange(asGlobalAdmin(HttpRequest.DELETE("/region-users/${userId}/${regionId}")))

        then: "200 OK is returned and it no longer exists in repository"
        verifyAll {
            response.status == HttpStatus.OK
            !regionUserRepository.existsById(new RegionUserId(userId, regionId))
        }
    }

    def "DELETE | should fail to delete a non-existent region user"() {
        given: "random non-existent IDs"
        def nonExistentUserId = UUID.randomUUID()
        def nonExistentRegionId = UUID.randomUUID()

        when: "a delete is attempted via HTTP DELETE"
        client.exchange(asGlobalAdmin(HttpRequest.DELETE("/region-users/${nonExistentUserId}/${nonExistentRegionId}")))

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "DELETE | should reject unauthenticated DELETE /region-users/{userId}/{regionId} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to delete a region user"
        client.exchange(HttpRequest.DELETE("${BASE_PATH}/${UUID.randomUUID()}/${UUID.randomUUID()}"))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "DELETE | should reject standard user attempting DELETE /region-users/{userId}/{regionId} with 403 FORBIDDEN"() {
        when: "a standard user attempts to delete a region user"
        client.exchange(asStandardUser(HttpRequest.DELETE("${BASE_PATH}/${UUID.randomUUID()}/${UUID.randomUUID()}")))

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "DELETE | should reject regional agent without region:manage claim attempting DELETE /region-users/{userId}/{regionId} with 403 FORBIDDEN"() {
        when: "a regional agent without region:manage attempts to delete a region user"
        client.exchange(asRegionAgent(HttpRequest.DELETE("${BASE_PATH}/${UUID.randomUUID()}/${UUID.randomUUID()}")))

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "DELETE | should reject cross-region director attempting DELETE /region-users/{userId}/{regionId} with 403 FORBIDDEN"() {
        given: "a Denver County membership and an El Paso County director"
        UUID targetUserId = TestPersonas.CONNIE_COUNTY_AGENT.id
        UUID regionId = TestPersonas.DENVER_COUNTY_REGION_ID

        when: "the El Paso County director attempts to delete the Denver County membership"
        client.exchange(
                asRegionDirector(HttpRequest.DELETE("${BASE_PATH}/${targetUserId}/${regionId}"), TestPersonas.ETHAN_SIBLING_DIRECTOR)
        )

        then: "403 Forbidden is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "DELETE | should allow regional director with region:manage claim to remove an existing region user"() {
        given: "an existing region user association and regional director assigned to that region"
        def targetUser = dataBuilder.user().asStandardUser().withEmail("director-del-user@example.com").persist()
        def targetRegion = dataBuilder.region().withName("Director Test Region Delete").persist()
        def director = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).withEmail("director-del-actor@example.com").persist()
        UUID targetUserId = targetUser.id()
        UUID targetRegionId = targetRegion.id()
        UUID directorId = director.id()
        dataBuilder.regionUser().asRegionAgent(targetUserId, targetRegionId).persist()
        dataBuilder.regionUser().asRegionDirector(directorId, targetRegionId).persist()

        when: "the regional director deletes the region user via HTTP DELETE"
        def response = client.exchange(asRegionDirector(HttpRequest.DELETE("${BASE_PATH}/${targetUserId}/${targetRegionId}"), directorId.toString()))

        then: "200 OK is returned and record is removed from the repository"
        verifyAll {
            response.status == HttpStatus.OK
            !regionUserRepository.existsById(new RegionUserId(targetUserId, targetRegionId))
        }
    }

    @Unroll
    def "AUTH | should reject demoted standard user with stale REGION_DIRECTOR row on #method /region-users with 403 FORBIDDEN"() {
        given: "a region with a demoted STANDARD_USER who still has a REGION_DIRECTOR row and a target user"
        def demotedUser = dataBuilder.user().asStandardUser().withEmail("demoted-ru-${method.toLowerCase()}@example.com").persist()
        def targetUser = dataBuilder.user().asStandardUser().withEmail("target-ru-${method.toLowerCase()}@example.com").persist()
        def region = dataBuilder.region().withName("Demoted Director ${method}").persist()
        dataBuilder.regionUser().asRegionDirector(demotedUser.id(), region.id()).persist()
        if (method != "POST") {
            dataBuilder.regionUser().asRegionAgent(targetUser.id(), region.id()).persist()
        }

        def request = switch (method) {
            case "POST" -> HttpRequest.POST(BASE_PATH, new CreateRegionUserRequest(targetUser.id(), region.id(), RegionUserRole.REGION_AGENT))
            case "PUT" -> HttpRequest.PUT("${BASE_PATH}/${targetUser.id()}/${region.id()}", new UpdateRegionUserRequest(RegionUserRole.REGION_DIRECTOR))
            case "DELETE" -> HttpRequest.DELETE("${BASE_PATH}/${targetUser.id()}/${region.id()}")
        }

        when: "the demoted user sends the request with a stale director token"
        client.exchange(asRegionDirector(request, demotedUser.id().toString()))

        then: "403 FORBIDDEN is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN

        where:
        method << ["POST", "PUT", "DELETE"]
    }

    /********** LIST Tests **********/

    def "LIST | should retrieve region users with pagination"() {
        when: "requesting region users via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/region-users?size=5")), Map)

        then: "the response is 200 OK with content list"
        Map body = response.body()
        verifyAll {
            response.status == HttpStatus.OK
            body.content instanceof List
        }
    }

    def "LIST | should fully drain all region users sequentially using cursors"() {
        setup:
        Set<RegionUser> allRegionUsers = new LinkedHashSet<>()
        int pageSize = 5
        def pageable = CursoredPageable.from(pageSize, Sort.of(Sort.Order.asc("id.userId")))

        when: "iterating through pages"
        while (pageable != null) {
            CursoredPage<RegionUser> page = regionUserController.getRegionUsers(pageable)
            allRegionUsers.addAll(page.content)
            pageable = page.hasNext() ? page.nextPageable() : null
        }

        then: "the collected size matches the DB count"
        def totalCount = regionUserRepository.count()
        allRegionUsers.size() == totalCount
    }

    /********** Journey 4 RBAC Hardening Tests **********/

    @Unroll
    def "J4-1 | #actorType assigning REGION_DIRECTOR via #method to #targetSystemRole returns #expectedStatus"() {
        given: "a region, an eligible actor, and a target user with role #targetSystemRole"
        def region = dataBuilder.region().withName("J4-1 ${actorType} ${method} ${targetSystemRole}").persist()
        def targetUser = dataBuilder.user().withRole(targetSystemRole).persist()
        def directorActor = dataBuilder.user().asDirector().persist()
        dataBuilder.regionUser().asRegionDirector(directorActor, region).persist()
        if (method == "PUT") {
            dataBuilder.regionUser().asRegionAgent(targetUser, region).persist()
        }

        def rawRequest = method == "POST"
                ? HttpRequest.POST(BASE_PATH, new CreateRegionUserRequest(targetUser.id(), region.id(), RegionUserRole.REGION_DIRECTOR))
                : HttpRequest.PUT("${BASE_PATH}/${targetUser.id()}/${region.id()}", new UpdateRegionUserRequest(RegionUserRole.REGION_DIRECTOR))
        def authRequest = actorType == "GLOBAL_ADMIN"
                ? asGlobalAdmin(rawRequest, TestPersonas.SARAH_ADMIN)
                : asRegionDirector(rawRequest, directorActor.id().toString())

        when: "assigning REGION_DIRECTOR"
        HttpStatus actualStatus
        RegionUser body = null
        try {
            def response = client.exchange(authRequest, RegionUser)
            actualStatus = response.status
            body = response.body()
            if (method == "POST") {
                track(body)
            }
        } catch (HttpClientResponseException ex) {
            actualStatus = ex.status
        }

        then: "eligibility matches #expectedStatus and DB state is consistent"
        def persisted = regionUserRepository.findById(new RegionUserId(targetUser.id(), region.id())).orElse(null)
        verifyAll {
            actualStatus == expectedStatus
            if (expectedStatus == HttpStatus.OK) {
                body != null
                body.role() == RegionUserRole.REGION_DIRECTOR
                persisted != null
                persisted.role() == RegionUserRole.REGION_DIRECTOR
            } else if (method == "POST") {
                persisted == null
            } else {
                persisted != null
                persisted.role() == RegionUserRole.REGION_AGENT
            }
        }

        where:
        [actorType, method, targetSystemRole] << [
                ["GLOBAL_ADMIN", "REGION_DIRECTOR"],
                ["POST", "PUT"],
                UserRole.values().toList()
        ].combinations()
        expectedStatus = targetSystemRole.canBeRegionDirector() ? HttpStatus.OK : HttpStatus.BAD_REQUEST
    }

    @Unroll
    def "J4-1 | assigning REGION_AGENT to #targetSystemRole succeeds with 200 OK"() {
        given: "a region and a target user with role #targetSystemRole"
        def region = dataBuilder.region().withName("J4-1 Agent ${targetSystemRole}").persist()
        def targetUser = dataBuilder.user().withRole(targetSystemRole).persist()
        def request = new CreateRegionUserRequest(targetUser.id(), region.id(), RegionUserRole.REGION_AGENT)

        when: "Sarah Admin assigns REGION_AGENT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST(BASE_PATH, request), TestPersonas.SARAH_ADMIN), RegionUser)
        RegionUser saved = track(response.body())

        then: "200 OK is returned and REGION_AGENT is persisted"
        verifyAll {
            response.status == HttpStatus.OK
            saved.role() == RegionUserRole.REGION_AGENT
        }

        where:
        targetSystemRole << [UserRole.STANDARD_USER, UserRole.REGION_AGENT]
    }

    @Unroll
    def "J4-2 | peer director Daniel gets 403 when trying to #action on peer director Diana"() {
        given: "seeded peer directors Daniel and Diana in Denver County"
        UUID regionId = TestPersonas.DENVER_COUNTY_REGION_ID
        UUID dianaId = TestPersonas.DIANA_COUNTY_DIRECTOR.id
        def request = switch (action) {
            case "demote to REGION_AGENT" -> HttpRequest.PUT(
                    "${BASE_PATH}/${dianaId}/${regionId}",
                    new UpdateRegionUserRequest(RegionUserRole.REGION_AGENT)
            )
            case "no-op PUT REGION_DIRECTOR" -> HttpRequest.PUT(
                    "${BASE_PATH}/${dianaId}/${regionId}",
                    new UpdateRegionUserRequest(RegionUserRole.REGION_DIRECTOR)
            )
            default -> HttpRequest.DELETE("${BASE_PATH}/${dianaId}/${regionId}")
        }

        when: "Daniel attempts #action on Diana"
        client.exchange(asRegionDirector(request, TestPersonas.DANIEL_COUNTY_DIRECTOR))

        then: "403 FORBIDDEN is returned and Diana stays REGION_DIRECTOR"
        def e = thrown(HttpClientResponseException)
        verifyAll {
            e.status == HttpStatus.FORBIDDEN
            regionUserRepository.findById(new RegionUserId(dianaId, regionId)).orElseThrow().role() == RegionUserRole.REGION_DIRECTOR
        }

        where:
        action << ["demote to REGION_AGENT", "no-op PUT REGION_DIRECTOR", "DELETE"]
    }

    def "J4-2 | region director Daniel can add, update, and remove an ephemeral REGION_AGENT in Denver County"() {
        given: "an ephemeral agent user and Denver County"
        UUID regionId = TestPersonas.DENVER_COUNTY_REGION_ID
        def agentUser = dataBuilder.user().asAgent().persist()

        when: "Daniel adds the ephemeral REGION_AGENT"
        def addResp = client.exchange(
                asRegionDirector(
                        HttpRequest.POST(BASE_PATH, new CreateRegionUserRequest(agentUser.id(), regionId, RegionUserRole.REGION_AGENT)),
                        TestPersonas.DANIEL_COUNTY_DIRECTOR
                ),
                RegionUser
        )
        trackRegionUser(agentUser.id(), regionId)

        and: "updates the ephemeral REGION_AGENT"
        def updateResp = client.exchange(
                asRegionDirector(
                        HttpRequest.PUT("${BASE_PATH}/${agentUser.id()}/${regionId}", new UpdateRegionUserRequest(RegionUserRole.REGION_AGENT)),
                        TestPersonas.DANIEL_COUNTY_DIRECTOR
                ),
                RegionUser
        )

        and: "removes the ephemeral REGION_AGENT"
        def deleteResp = client.exchange(
                asRegionDirector(HttpRequest.DELETE("${BASE_PATH}/${agentUser.id()}/${regionId}"), TestPersonas.DANIEL_COUNTY_DIRECTOR)
        )

        then: "all three actions return 200 OK and the ephemeral assignment is removed"
        verifyAll {
            addResp.status == HttpStatus.OK
            addResp.body().role() == RegionUserRole.REGION_AGENT
            updateResp.status == HttpStatus.OK
            updateResp.body().role() == RegionUserRole.REGION_AGENT
            deleteResp.status == HttpStatus.OK
            !regionUserRepository.existsById(new RegionUserId(agentUser.id(), regionId))
        }
    }

    @Unroll
    def "J4-3 | #actorType gets 409 CONFLICT when trying to #action on sole active REGION_DIRECTOR"() {
        given: "an ephemeral region with one active REGION_DIRECTOR"
        def region = dataBuilder.region().withName("Sole Director ${actorType} ${action}").persist()
        def director = dataBuilder.user().asDirector().persist()
        dataBuilder.regionUser().asRegionDirector(director, region).persist()

        def rawRequest = action == "DELETE"
                ? HttpRequest.DELETE("${BASE_PATH}/${director.id()}/${region.id()}")
                : HttpRequest.PUT("${BASE_PATH}/${director.id()}/${region.id()}", new UpdateRegionUserRequest(RegionUserRole.REGION_AGENT))
        def authRequest = actorType == "self"
                ? asRegionDirector(rawRequest, director.id().toString())
                : asGlobalAdmin(rawRequest, TestPersonas.SARAH_ADMIN)

        when: "attempting to demote or delete the sole director"
        client.exchange(authRequest)

        then: "409 CONFLICT is returned and the director assignment remains"
        def e = thrown(HttpClientResponseException)
        verifyAll {
            e.status == HttpStatus.CONFLICT
            regionUserRepository.findById(new RegionUserId(director.id(), region.id())).orElseThrow().role() == RegionUserRole.REGION_DIRECTOR
        }

        where:
        [actorType, action] << [
                ["self", "GLOBAL_ADMIN"],
                ["PUT demote to REGION_AGENT", "DELETE"]
        ].combinations()
    }

    def "J4-3 | stale STANDARD_USER director row does not unlock sole active director, and global admin can clean it up"() {
        given: "a region with 1 active REGION_DIRECTOR and 1 stale STANDARD_USER with a legacy REGION_DIRECTOR row"
        def region = dataBuilder.region().withName("Stale Director Guard Region").persist()
        def activeDirector = dataBuilder.user().asDirector().persist()
        def staleUser = dataBuilder.user().asStandardUser().persist()
        dataBuilder.regionUser().asRegionDirector(activeDirector, region).persist()
        dataBuilder.regionUser().asRegionDirector(staleUser, region).persist()

        when: "attempting to demote or delete the active director"
        client.exchange(
                asGlobalAdmin(
                        HttpRequest.PUT(
                                "${BASE_PATH}/${activeDirector.id()}/${region.id()}",
                                new UpdateRegionUserRequest(RegionUserRole.REGION_AGENT)
                        ),
                        TestPersonas.SARAH_ADMIN
                ),
                RegionUser
        )

        then: "demote returns 409 CONFLICT"
        def demoteEx = thrown(HttpClientResponseException)
        demoteEx.status == HttpStatus.CONFLICT

        when: "attempting to delete the active director"
        client.exchange(
                asGlobalAdmin(HttpRequest.DELETE("${BASE_PATH}/${activeDirector.id()}/${region.id()}"), TestPersonas.SARAH_ADMIN)
        )

        then: "delete returns 409 CONFLICT"
        def deleteEx = thrown(HttpClientResponseException)
        deleteEx.status == HttpStatus.CONFLICT

        when: "global admin sends PUT REGION_DIRECTOR on the stale STANDARD_USER row"
        client.exchange(
                asGlobalAdmin(
                        HttpRequest.PUT(
                                "${BASE_PATH}/${staleUser.id()}/${region.id()}",
                                new UpdateRegionUserRequest(RegionUserRole.REGION_DIRECTOR)
                        ),
                        TestPersonas.SARAH_ADMIN
                ),
                RegionUser
        )

        then: "400 BAD_REQUEST is returned"
        def badEx = thrown(HttpClientResponseException)
        badEx.status == HttpStatus.BAD_REQUEST

        when: "global admin demotes the stale row to REGION_AGENT and then deletes it"
        def staleDemoteResp = client.exchange(
                asGlobalAdmin(
                        HttpRequest.PUT(
                                "${BASE_PATH}/${staleUser.id()}/${region.id()}",
                                new UpdateRegionUserRequest(RegionUserRole.REGION_AGENT)
                        ),
                        TestPersonas.SARAH_ADMIN
                ),
                RegionUser
        )
        def staleDeleteResp = client.exchange(
                asGlobalAdmin(HttpRequest.DELETE("${BASE_PATH}/${staleUser.id()}/${region.id()}"), TestPersonas.SARAH_ADMIN)
        )

        then: "both cleanup actions succeed and active director stays intact"
        verifyAll {
            staleDemoteResp.status == HttpStatus.OK
            staleDemoteResp.body().role() == RegionUserRole.REGION_AGENT
            staleDeleteResp.status == HttpStatus.OK
            !regionUserRepository.existsById(new RegionUserId(staleUser.id(), region.id()))
            regionUserRepository.findById(new RegionUserId(activeDirector.id(), region.id())).orElseThrow().role() == RegionUserRole.REGION_DIRECTOR
        }
    }

    @Unroll
    def "J4-4 | after appointing second director, #departureCase succeeds with 200 OK"() {
        given: "an ephemeral single-director region and an eligible second director"
        def region = dataBuilder.region().withName("Director Handoff ${departureCase}").persist()
        def outgoingDirector = dataBuilder.user().asDirector().persist()
        def incomingDirector = dataBuilder.user().asDirector().persist()
        dataBuilder.regionUser().asRegionDirector(outgoingDirector, region).persist()

        when: "Sarah Admin appoints the second eligible REGION_DIRECTOR"
        def appointResp = client.exchange(
                asGlobalAdmin(
                        HttpRequest.POST(BASE_PATH, new CreateRegionUserRequest(incomingDirector.id(), region.id(), RegionUserRole.REGION_DIRECTOR)),
                        TestPersonas.SARAH_ADMIN
                ),
                RegionUser
        )
        track(appointResp.body())

        and: "executing #departureCase"
        def departResp = switch (departureCase) {
            case "global admin demotes outgoing" -> client.exchange(
                    asGlobalAdmin(
                            HttpRequest.PUT("${BASE_PATH}/${outgoingDirector.id()}/${region.id()}", new UpdateRegionUserRequest(RegionUserRole.REGION_AGENT)),
                            TestPersonas.SARAH_ADMIN
                    ),
                    RegionUser
            )
            case "global admin deletes outgoing" -> client.exchange(
                    asGlobalAdmin(HttpRequest.DELETE("${BASE_PATH}/${outgoingDirector.id()}/${region.id()}"), TestPersonas.SARAH_ADMIN)
            )
            case "outgoing self-demotes" -> client.exchange(
                    asRegionDirector(
                            HttpRequest.PUT("${BASE_PATH}/${outgoingDirector.id()}/${region.id()}", new UpdateRegionUserRequest(RegionUserRole.REGION_AGENT)),
                            outgoingDirector.id().toString()
                    ),
                    RegionUser
            )
            default -> client.exchange(
                    asRegionDirector(
                            HttpRequest.DELETE("${BASE_PATH}/${outgoingDirector.id()}/${region.id()}"),
                            outgoingDirector.id().toString()
                    )
            )
        }

        then: "200 OK is returned and incoming director remains active"
        verifyAll {
            appointResp.status == HttpStatus.OK
            departResp.status == HttpStatus.OK
            regionUserRepository.findById(new RegionUserId(incomingDirector.id(), region.id())).orElseThrow().role() == RegionUserRole.REGION_DIRECTOR
            if (departureCase.contains("demotes")) {
                regionUserRepository.findById(new RegionUserId(outgoingDirector.id(), region.id())).orElseThrow().role() == RegionUserRole.REGION_AGENT
            } else {
                !regionUserRepository.existsById(new RegionUserId(outgoingDirector.id(), region.id()))
            }
        }

        where:
        departureCase << [
                "global admin demotes outgoing",
                "global admin deletes outgoing",
                "outgoing self-demotes",
                "outgoing deletes self"
        ]
    }

    @Unroll
    def "J4-4 | cross-region director Ethan gets 403 FORBIDDEN on #operation in Denver County"() {
        given: "an ephemeral member in Denver County"
        UUID regionId = TestPersonas.DENVER_COUNTY_REGION_ID
        def targetUser = dataBuilder.user().asAgent().persist()
        if (operation != "POST add") {
            dataBuilder.regionUser().asRegionAgent(targetUser, regionId).persist()
        }

        def request = switch (operation) {
            case "GET members" -> HttpRequest.GET("/administrative-regions/${regionId}/members")
            case "GET another member" -> HttpRequest.GET("${BASE_PATH}/${targetUser.id()}/${regionId}")
            case "POST add" -> HttpRequest.POST(BASE_PATH, new CreateRegionUserRequest(targetUser.id(), regionId, RegionUserRole.REGION_AGENT))
            case "PUT update" -> HttpRequest.PUT("${BASE_PATH}/${targetUser.id()}/${regionId}", new UpdateRegionUserRequest(RegionUserRole.REGION_AGENT))
            default -> HttpRequest.DELETE("${BASE_PATH}/${targetUser.id()}/${regionId}")
        }

        when: "Ethan Sibling Director calls #operation in Denver County"
        client.exchange(asRegionDirector(request, TestPersonas.ETHAN_SIBLING_DIRECTOR))

        then: "403 FORBIDDEN is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN

        where:
        operation << ["GET members", "GET another member", "POST add", "PUT update", "DELETE remove"]
    }
}
