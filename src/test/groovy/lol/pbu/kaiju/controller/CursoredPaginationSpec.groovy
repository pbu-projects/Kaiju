package lol.pbu.kaiju.controller

import io.micronaut.core.convert.ConversionContext
import io.micronaut.data.exceptions.DataAccessException
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import jakarta.inject.Inject
import lol.pbu.kaiju.config.CursoredPageableRequestArgumentBinder
import lol.pbu.kaiju.config.PaginationDataAccessExceptionHandler
import lol.pbu.kaiju.config.PaginationExceptionHandler
import lol.pbu.kaiju.model.ProjectStatus
import spock.lang.Unroll

class CursoredPaginationSpec extends BaseControllerSpec {

    @Inject
    CursoredPageableRequestArgumentBinder binder

    @Inject
    PaginationExceptionHandler paginationExceptionHandler

    @Inject
    PaginationDataAccessExceptionHandler paginationDataAccessExceptionHandler

    def "binder returns empty result when no pagination parameters are present"() {
        when: "binding a request without pagination parameters"
        def result = binder.bind(ConversionContext.of(CursoredPageable), HttpRequest.GET("/projects"))

        then: "no CursoredPageable is bound"
        result.getValue().isEmpty()
    }

    def "binder parses valid size, page, 1-token and 2-token sort, cursor, mode, and requestTotal"() {
        given: "a request with valid pagination parameters"
        def request = HttpRequest.GET(
                "/projects?size=15&page=2&sort=title&sort=createdAt,desc&cursor=alpha&cursor=beta&mode=cursor_previous&requestTotal=FALSE"
        )

        when: "binding the request"
        def bound = binder.bind(ConversionContext.of(CursoredPageable), request).get()

        then: "all fields match the query parameters"
        verifyAll(bound) {
            size == 15
            number == 2
            mode == Pageable.Mode.CURSOR_PREVIOUS
            !requestTotal()
            cursor().isPresent()
            cursor().get().elements() == ["alpha", "beta"]
            sort.orderBy.size() == 2
            sort.orderBy[0].property == "title"
            sort.orderBy[0].direction == Sort.Order.Direction.ASC
            sort.orderBy[1].property == "createdAt"
            sort.orderBy[1].direction == Sort.Order.Direction.DESC
        }
    }

    def "binder accepts number parameter and case-insensitive mode and requestTotal"() {
        given: "a request using number, uppercase mode, and true requestTotal"
        def request = HttpRequest.GET("/projects?number=3&mode=CURSOR_NEXT&requestTotal=True&sort=id,ASC")

        when: "binding the request"
        def bound = binder.bind(ConversionContext.of(CursoredPageable), request).get()

        then: "all fields are bound accurately"
        verifyAll(bound) {
            number == 3
            size == 20
            mode == Pageable.Mode.CURSOR_NEXT
            requestTotal()
            sort.orderBy.size() == 1
            sort.orderBy[0].property == "id"
            sort.orderBy[0].direction == Sort.Order.Direction.ASC
        }
    }

    def "binder prefers page over number and still validates number"() {
        when: "binding a request with both page and number"
        def bound = binder.bind(ConversionContext.of(CursoredPageable), HttpRequest.GET("/projects?page=2&number=5")).get()

        then: "page takes precedence over number"
        bound.number == 2

        when: "binding a request with valid page and invalid number"
        binder.bind(ConversionContext.of(CursoredPageable), HttpRequest.GET("/projects?page=2&number=-1"))

        then: "HttpStatusException 400 is thrown"
        def ex = thrown(HttpStatusException)
        verifyAll(ex) {
            status == HttpStatus.BAD_REQUEST
            message.startsWith("Invalid page number")
        }
    }

    @Unroll
    def "binder rejects invalid parameter '#query' with 400 Bad Request"(String query, String expectedMessage) {
        given: "a request with an invalid pagination parameter"
        def request = HttpRequest.GET("/projects?${query}")

        when: "binding the request"
        binder.bind(ConversionContext.of(CursoredPageable), request)

        then: "HttpStatusException 400 is thrown"
        def ex = thrown(HttpStatusException)
        verifyAll(ex) {
            status == HttpStatus.BAD_REQUEST
            message.startsWith(expectedMessage)
        }

        where:
        query              | expectedMessage
        "sort=,"           | "Invalid sort property"
        "sort="            | "Invalid sort parameter"
        "sort=title,"      | "Invalid sort direction"
        "sort=title,bogus" | "Invalid sort direction"
        "sort=title,asc,desc" | "Invalid sort parameter"
        "size=abc"         | "Invalid page size"
        "size=0"           | "Invalid page size"
        "size=-1"          | "Invalid page size"
        "page=abc"         | "Invalid page number"
        "page=-1"          | "Invalid page number"
        "number=abc"       | "Invalid page number"
        "number=-1"        | "Invalid page number"
        "mode=OFFSET"      | "Invalid pagination mode"
        "mode=bogus"       | "Invalid pagination mode"
        "mode="            | "Invalid pagination mode"
        "requestTotal=maybe" | "Invalid requestTotal value"
        "requestTotal="    | "Invalid requestTotal value"
        "cursor="          | "Invalid cursor"
        "cursor=ok&cursor=" | "Invalid cursor"
    }

    def "HTTP endpoints support valid size, page, 1-token and 2-token sort, cursor, mode, and requestTotal"() {
        given: "two public active projects"
        def org = dataBuilder.organization()
                .withName("Paginated Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
                .persist()
        dataBuilder.project()
                .forOrg(org)
                .withTitle("Alpha Paginated Proj ${UUID.randomUUID().toString().take(6)}")
                .withDescription("First paginated project.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        dataBuilder.project()
                .forOrg(org)
                .withTitle("Beta Paginated Proj ${UUID.randomUUID().toString().take(6)}")
                .withDescription("Second paginated project.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()

        when: "fetching page 1 with size=1, 1-token sort, mode=CURSOR_NEXT, requestTotal=false"
        def firstResp = client.exchange(
                HttpRequest.GET("/projects?size=1&page=0&sort=title&mode=CURSOR_NEXT&requestTotal=false"),
                Map
        )

        then: "200 OK is returned with one item and totalSize omitted (-1)"
        verifyAll {
            firstResp.status == HttpStatus.OK
            (firstResp.body().content as List).size() == 1
            firstResp.body().pageable.size == 1
            firstResp.body().pageable.number == 0
            firstResp.body().pageable.mode == "CURSOR_NEXT"
            firstResp.body().pageable.requestTotal == false
            firstResp.body().totalSize == -1
        }

        when: "fetching the next page using a 2-element cursor and 2-token sort"
        def firstItem = (firstResp.body().content as List).first()
        String cursorQuery = [firstItem.title, firstItem.id]
                .collect { "cursor=${URLEncoder.encode(it.toString(), 'UTF-8')}" }
                .join("&")
        def nextResp = client.exchange(
                HttpRequest.GET("/projects?size=1&sort=title,asc&${cursorQuery}&mode=cursor_next&requestTotal=true"),
                Map
        )

        then: "200 OK is returned with totalSize included and next item"
        verifyAll {
            nextResp.status == HttpStatus.OK
            nextResp.body().content instanceof List
            (nextResp.body().content as List).size() == 1
            (nextResp.body().content as List).first().id != firstItem.id
            nextResp.body().pageable.requestTotal == true
            nextResp.body().totalSize >= 2
        }
    }

    @Unroll
    def "HTTP GET #endpoint returns 400 Bad Request for invalid query '#query' (admin=#useAdmin)"(
            String endpoint,
            String query,
            boolean useAdmin
    ) {
        given: "an HTTP request to #endpoint with invalid pagination parameter"
        def rawRequest = HttpRequest.GET("${endpoint}?${query}")
        def request = useAdmin ? asGlobalAdmin(rawRequest) : rawRequest

        when: "calling the endpoint"
        client.exchange(request, Map)

        then: "400 Bad Request is returned instead of 500"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.BAD_REQUEST

        where:
        endpoint    | query                                     | useAdmin
        "/projects" | "sort=,"                                  | false
        "/projects" | "sort="                                   | false
        "/projects" | "sort=title,"                             | false
        "/projects" | "sort=title,bogus"                        | false
        "/projects" | "sort=title,asc,desc"                     | false
        "/projects" | "sort=unknownField"                       | false
        "/projects" | "sort=unknownField"                       | true
        "/projects" | "size=abc"                                | false
        "/projects" | "size=0"                                  | false
        "/projects" | "size=-1"                                 | false
        "/projects" | "page=abc"                                | false
        "/projects" | "page=-1"                                 | false
        "/projects" | "number=-1"                               | false
        "/projects" | "mode=OFFSET"                             | false
        "/projects" | "requestTotal=maybe"                      | false
        "/projects" | "cursor="                                 | false
        "/projects" | "sort=id&cursor=not-a-uuid"               | false
        "/projects" | "sort=id&cursor=not-a-uuid"               | true
        "/projects" | "sort=title&cursor=single-element-cursor" | false
        "/projects" | "sort=createdAt&cursor=not-a-timestamp&cursor=00000000-0000-0000-0000-000000000000" | false
        "/shifts"   | "sort=unknownField"                       | false
        "/shifts"   | "sort=unknownField"                       | true
        "/shifts"   | "cursor=not-a-uuid"                       | false
        "/shifts"   | "sort=startTime&cursor=only-one"          | false
        "/shifts"   | "sort=startTime&cursor=not-a-timestamp&cursor=00000000-0000-0000-0000-000000000000" | false
        "/shifts"   | "sort=endTime&cursor=not-a-timestamp&cursor=00000000-0000-0000-0000-000000000000" | false
        "/shifts"   | "sort=capacity&cursor=not-an-int&cursor=00000000-0000-0000-0000-000000000000" | false
        "/users"    | "sort=unknownField"                       | true
        "/users"    | "sort=id&cursor=not-a-uuid"               | true
        "/users"    | "sort=email&cursor=only-one"              | true
    }

    def "PaginationExceptionHandler rethrows unrelated IllegalArgumentException and DataAccessException"() {
        when: "handling an unrelated IllegalArgumentException"
        paginationExceptionHandler.handle(HttpRequest.GET("/projects"), new IllegalArgumentException("unrelated failure"))

        then: "the original exception is rethrown"
        def ex = thrown(IllegalArgumentException)
        ex.message == "unrelated failure"

        when: "handling an IllegalArgumentException with null message"
        paginationExceptionHandler.handle(HttpRequest.GET("/projects"), new IllegalArgumentException((String) null))

        then: "the original exception is rethrown"
        def nullEx = thrown(IllegalArgumentException)
        nullEx.message == null

        when: "handling an unrelated DataAccessException"
        paginationDataAccessExceptionHandler.handle(
                HttpRequest.GET("/projects"),
                new DataAccessException("unrelated db error")
        )

        then: "the original DataAccessException is rethrown"
        def dbEx = thrown(DataAccessException)
        dbEx.message == "unrelated db error"

        when: "handling a DataAccessException wrapping an unrelated IllegalArgumentException"
        paginationDataAccessExceptionHandler.handle(
                HttpRequest.GET("/projects"),
                new DataAccessException("wrapped", new IllegalArgumentException("unrelated failure"))
        )

        then: "the outer DataAccessException is rethrown"
        def wrappedIllegalArgEx = thrown(DataAccessException)
        wrappedIllegalArgEx.message == "wrapped"

        when: "handling a DataAccessException wrapping an unrelated DataAccessException"
        paginationDataAccessExceptionHandler.handle(
                HttpRequest.GET("/projects"),
                new DataAccessException("outer", new DataAccessException("constraint error"))
        )

        then: "the outer DataAccessException is rethrown"
        def wrappedDbEx = thrown(DataAccessException)
        wrappedDbEx.message == "outer"

        when: "handling a DataAccessException wrapping a DataAccessException with null message"
        paginationDataAccessExceptionHandler.handle(
                HttpRequest.GET("/projects"),
                new DataAccessException("outer-null", new DataAccessException((String) null))
        )

        then: "the outer DataAccessException is rethrown"
        def wrappedNullDbEx = thrown(DataAccessException)
        wrappedNullDbEx.message == "outer-null"
    }

    @Unroll
    def "PaginationDataAccessExceptionHandler returns 400 without SQL for wrapped '#causeMessage'"(String causeMessage) {
        given: "a DataAccessException whose message contains SQL and wraps a cursor conversion error"
        def outer = new DataAccessException(
                "Error executing SQL Query [SELECT * FROM project]: bad value",
                new DataAccessException(causeMessage)
        )

        when: "handling the exception"
        def response = paginationDataAccessExceptionHandler.handle(HttpRequest.GET("/projects"), outer)

        then: "400 Bad Request is returned with a safe generic message and no SQL"
        verifyAll(response) {
            status == HttpStatus.BAD_REQUEST
            body().message == "Invalid cursor value"
            !body().message.contains("SELECT")
        }

        where:
        causeMessage << [
                "Cannot convert type [String] to [Integer]",
                "Invalid UUID: not-a-uuid",
                "Invalid time: not-a-timestamp"
        ]
    }
}
