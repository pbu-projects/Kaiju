package lol.pbu.kaiju.tag

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import net.datafaker.Faker
import spock.lang.Shared
import spock.lang.Unroll

import java.util.UUID

@MicronautTest(transactional = false)
class TagControllerSpec extends BaseControllerSpec {

    private static final String BASE_PATH = "/tags"

    @Inject
    TagRepository tagRepository

    @Shared
    Faker faker = new Faker()

    def setup() {
        dataBuilder.tag().withName("test-tag-a").persist()
        dataBuilder.tag().withName("test-tag-b").persist()
    }

    /********** CREATE Tests **********/

    def "CREATE | should successfully save a valid tag"() {
        given: "a valid create tag request"
        String tagName = "tag-${faker.lorem().word()}-${UUID.randomUUID().toString().substring(0, 8)}"
        def request = new CreateTagRequest(tagName)

        when: "the tag is added via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/tags", request)), Tag)
        Tag saved = track(response.body())

        then: "the tag is persisted with 200 OK and generated ID"
        verifyAll {
            response.status == HttpStatus.OK
            saved.id() != null
            saved.name() == tagName
        }

        and: "it can be retrieved from the database"
        def result = tagRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            it != null
            id() == saved.id()
            name() == saved.name()
        }
    }

    @Unroll
    def "CREATE | should fail to save tag with invalid data: #testCase"(String testCase, Map payload) {
        when: "an attempt is made to add a tag with invalid data via HTTP POST"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/tags", payload)), Tag)

        then: "a 400 Bad Request exception is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        testCase        | payload
        "Null Name"     | [name: null]
        "Blank Name"    | [name: "   "]
        "Name Too Long" | [name: "A" * 51]
    }

    def "CREATE | should reject unauthenticated POST /tags with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to create a tag"
        client.exchange(HttpRequest.POST("/tags", new CreateTagRequest("unauth-tag")), Tag)

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "CREATE | should allow regional director with region:manage claim to create a tag"() {
        given: "a valid create tag request"
        String tagName = "director-tag-${UUID.randomUUID().toString().substring(0, 8)}"
        def request = new CreateTagRequest(tagName)

        when: "the tag is added by a regional director via HTTP POST"
        def response = client.exchange(asRegionDirector(HttpRequest.POST(BASE_PATH, request)), Tag)
        Tag saved = track(response.body())

        then: "the tag is persisted with 200 OK and generated ID"
        verifyAll {
            response.status == HttpStatus.OK
            saved.id() != null
            saved.name() == tagName
        }

        and: "it can be retrieved from the database"
        def result = tagRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            it != null
            id() == saved.id()
            name() == saved.name()
        }
    }

    def "CREATE | should reject standard user attempting POST /tags with 403 FORBIDDEN"() {
        given: "a valid tag request"
        def request = new CreateTagRequest("standard-user-tag")

        when: "a standard user attempts to create a tag via HTTP POST"
        client.exchange(asStandardUser(HttpRequest.POST(BASE_PATH, request)), Tag)

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "CREATE | should reject regional agent without region:manage claim attempting POST /tags with 403 FORBIDDEN"() {
        given: "a valid tag request"
        def request = new CreateTagRequest("agent-tag")

        when: "a regional agent attempts to create a tag via HTTP POST"
        client.exchange(asRegionAgent(HttpRequest.POST(BASE_PATH, request)), Tag)

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    /********** READ Tests **********/

    def "READ | should retrieve an existing tag by ID"() {
        given: "an existing tag"
        def tag = dataBuilder.tag().withName("test-tag-read-${faker.number().digits(5)}").persist()
        UUID id = tag.id()

        when: "the tag is requested by its ID via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/tags/${id}")), Tag)

        then: "200 OK is returned with the correct tag"
        verifyAll(response) {
            status == HttpStatus.OK
            body().id() == id
            body().name() == tag.name()
        }
    }

    def "READ | should return 404 for a non-existent tag ID"() {
        when: "a non-existent tag is requested via HTTP GET"
        client.exchange(asGlobalAdmin(HttpRequest.GET("/tags/${UUID.randomUUID()}")), Tag)

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "READ | should reject unauthenticated GET /tags/{id} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to get a tag"
        client.exchange(HttpRequest.GET("/tags/${UUID.randomUUID()}"), Tag)

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    /********** UPDATE Tests **********/

    def "UPDATE | should successfully update an existing tag"() {
        given: "an existing tag"
        def tag = dataBuilder.tag().withName("original-tag-${faker.number().digits(5)}").persist()
        UUID id = tag.id()
        def newName = "updated-${faker.lorem().word()}-${UUID.randomUUID().toString().substring(0, 8)}"
        def updateRequest = new UpdateTagRequest(newName)

        when: "the tag is updated via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/tags/${id}", updateRequest)), Tag)
        Tag updated = response.body()

        then: "200 OK is returned with updated data"
        verifyAll {
            response.status == HttpStatus.OK
            updated.id() == id
            updated.name() == newName
        }

        and: "the changes are persisted in the database"
        def dbResult = tagRepository.findById(id).orElse(null)
        verifyAll(dbResult) {
            it != null
            name() == newName
        }
    }

    def "UPDATE | should fail to update a non-existent tag"() {
        given: "a random non-existent ID and an update request"
        def nonExistentId = UUID.randomUUID()
        def updateRequest = new UpdateTagRequest("new-tag")

        when: "an update is attempted via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/tags/${nonExistentId}", updateRequest)), Tag)

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "UPDATE | should fail to update tag with invalid data: #testCase"(String testCase, Map payload) {
        given: "an existing tag"
        def tag = dataBuilder.tag().withName("tag-for-invalid-update").persist()
        UUID id = tag.id()

        when: "an update with invalid data is attempted via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/tags/${id}", payload)), Tag)

        then: "a 400 BAD REQUEST status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        testCase        | payload
        "Blank Name"    | [name: "   "]
        "Name Too Long" | [name: "A" * 51]
    }

    def "UPDATE | should reject unauthenticated PUT /tags/{id} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to update a tag"
        client.exchange(HttpRequest.PUT("/tags/${UUID.randomUUID()}", new UpdateTagRequest("test")), Tag)

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "UPDATE | should allow regional director with region:manage claim to update an existing tag"() {
        given: "an existing tag"
        def tag = dataBuilder.tag().withName("original-tag-${faker.number().digits(5)}").persist()
        UUID id = tag.id()
        def newName = "director-updated-${UUID.randomUUID().toString().substring(0, 8)}"
        def updateRequest = new UpdateTagRequest(newName)

        when: "the tag is updated by a regional director via HTTP PUT"
        def response = client.exchange(asRegionDirector(HttpRequest.PUT("${BASE_PATH}/${id}", updateRequest)), Tag)
        Tag updated = response.body()

        then: "200 OK is returned with updated data"
        verifyAll {
            response.status == HttpStatus.OK
            updated.id() == id
            updated.name() == newName
        }

        and: "the changes are persisted in the database"
        def dbResult = tagRepository.findById(id).orElse(null)
        verifyAll(dbResult) {
            it != null
            name() == newName
        }
    }

    def "UPDATE | should reject standard user attempting PUT /tags/{id} with 403 FORBIDDEN"() {
        given: "an update request and target tag ID"
        def updateRequest = new UpdateTagRequest("unauthorized-update")
        UUID id = UUID.randomUUID()

        when: "a standard user attempts to update a tag via HTTP PUT"
        client.exchange(asStandardUser(HttpRequest.PUT("${BASE_PATH}/${id}", updateRequest)), Tag)

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "UPDATE | should reject regional agent without region:manage claim attempting PUT /tags/{id} with 403 FORBIDDEN"() {
        given: "an update request and target tag ID"
        def updateRequest = new UpdateTagRequest("unauthorized-update")
        UUID id = UUID.randomUUID()

        when: "a regional agent attempts to update a tag via HTTP PUT"
        client.exchange(asRegionAgent(HttpRequest.PUT("${BASE_PATH}/${id}", updateRequest)), Tag)

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    /********** DELETE Tests **********/

    def "DELETE | should remove an existing tag"() {
        given: "a new tag to be deleted"
        def saved = dataBuilder.tag().withName("temporary-tag-to-delete").persist()
        UUID id = saved.id()
        assert tagRepository.existsById(id)

        when: "the tag is deleted via HTTP DELETE"
        def response = client.exchange(asGlobalAdmin(HttpRequest.DELETE("/tags/${id}")))

        then: "the response is 200 OK"
        response.status == HttpStatus.OK

        and: "the tag no longer exists in the repository or database"
        verifyAll {
            !tagRepository.findById(id).isPresent()
            !tagRepository.existsById(id)
        }
    }

    def "DELETE | should fail to delete a non-existent tag"() {
        given: "a random non-existent ID"
        def nonExistentId = UUID.randomUUID()

        when: "a delete is attempted via HTTP DELETE"
        client.exchange(asGlobalAdmin(HttpRequest.DELETE("/tags/${nonExistentId}")))

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "DELETE | should reject unauthenticated DELETE /tags/{id} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to delete a tag"
        client.exchange(HttpRequest.DELETE("/tags/${UUID.randomUUID()}"))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "DELETE | should allow regional director with region:manage claim to remove an existing tag"() {
        given: "a new tag to be deleted"
        def saved = dataBuilder.tag().withName("director-delete-tag").persist()
        UUID id = saved.id()
        assert tagRepository.existsById(id)

        when: "the tag is deleted by a regional director via HTTP DELETE"
        def response = client.exchange(asRegionDirector(HttpRequest.DELETE("${BASE_PATH}/${id}")))

        then: "the response is 200 OK"
        response.status == HttpStatus.OK

        and: "the tag no longer exists in the repository or database"
        verifyAll {
            !tagRepository.findById(id).isPresent()
            !tagRepository.existsById(id)
        }
    }

    def "DELETE | should reject standard user attempting DELETE /tags/{id} with 403 FORBIDDEN"() {
        when: "a standard user attempts to delete a tag via HTTP DELETE"
        client.exchange(asStandardUser(HttpRequest.DELETE("${BASE_PATH}/${UUID.randomUUID()}")))

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "DELETE | should reject regional agent without region:manage claim attempting DELETE /tags/{id} with 403 FORBIDDEN"() {
        when: "a regional agent attempts to delete a tag via HTTP DELETE"
        client.exchange(asRegionAgent(HttpRequest.DELETE("${BASE_PATH}/${UUID.randomUUID()}")))

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    /********** LIST Tests **********/

    def "LIST | should retrieve tags with pagination"() {
        when: "requesting tags via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/tags?size=5")), Map)

        then: "the response is 200 OK with content list"
        Map body = response.body()
        verifyAll {
            response.status == HttpStatus.OK
            body.content instanceof List
            body.content.size() >= 2
        }
    }

    def "LIST | should reject unauthenticated GET /tags with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to list tags"
        client.exchange(HttpRequest.GET("/tags"))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    @Unroll
    def "CONFLICT | #method by #callerLabel with duplicate tag name returns 409 without SQL leak"(
            String method,
            String callerLabel
    ) {
        given: "an existing tag and a second tag for PUT updates"
        String existingName = "dup-tag-${UUID.randomUUID().toString().take(8)}"
        dataBuilder.tag().withName(existingName).persist()
        Tag second = method == "PUT"
                ? dataBuilder.tag().withName("other-tag-${UUID.randomUUID().toString().take(8)}").persist()
                : null
        def baseRequest = method == "POST"
                ? HttpRequest.POST(BASE_PATH, new CreateTagRequest(existingName))
                : HttpRequest.PUT("${BASE_PATH}/${second.id()}", new UpdateTagRequest(existingName))
        def request = callerLabel == "globalAdmin"
                ? asGlobalAdmin(baseRequest)
                : asRegionDirector(baseRequest)

        when: "submitting a duplicate tag name"
        client.exchange(request, Tag)

        then: "409 Conflict is returned with a safe message and no constraint or SQL details"
        def e = thrown(HttpClientResponseException)
        String rawBody = e.response.getBody(String).orElse("")
        String message = e.response.getBody(Map).orElse([:]).message?.toString()
        verifyAll {
            e.status == HttpStatus.CONFLICT
            message == "Resource already exists"
            !rawBody.contains("tags_name_key")
            !rawBody.contains("INSERT")
            !rawBody.contains("UPDATE")
        }

        where:
        [method, callerLabel] << [
                ["POST", "PUT"],
                ["globalAdmin", "regionDirector"]
        ].combinations()
    }

    @Unroll
    def "SECURITY | #method by #callerLabel with duplicate tag name returns 403 before database write"(
            String method,
            String callerLabel
    ) {
        given: "an existing tag and a second tag for PUT updates"
        String existingName = "auth-dup-tag-${UUID.randomUUID().toString().take(8)}"
        dataBuilder.tag().withName(existingName).persist()
        Tag second = method == "PUT"
                ? dataBuilder.tag().withName("auth-other-tag-${UUID.randomUUID().toString().take(8)}").persist()
                : null
        def baseRequest = method == "POST"
                ? HttpRequest.POST(BASE_PATH, new CreateTagRequest(existingName))
                : HttpRequest.PUT("${BASE_PATH}/${second.id()}", new UpdateTagRequest(existingName))
        def request = callerLabel == "standardUser"
                ? asStandardUser(baseRequest)
                : asRegionAgent(baseRequest)

        when: "an unauthorized caller submits a duplicate tag name"
        client.exchange(request, Tag)

        then: "403 Forbidden is returned with no existence oracle"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN

        where:
        [method, callerLabel] << [
                ["POST", "PUT"],
                ["standardUser", "regionAgent"]
        ].combinations()
    }
}
