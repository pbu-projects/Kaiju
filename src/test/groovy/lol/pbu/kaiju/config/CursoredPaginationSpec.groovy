package lol.pbu.kaiju.config

import io.micronaut.core.convert.ConversionContext
import io.micronaut.core.type.Argument
import io.micronaut.data.exceptions.DataAccessException
import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.json.JsonMapper
import jakarta.inject.Inject
import lol.pbu.kaiju.audit.AdministrativeRegionAuditLog
import lol.pbu.kaiju.audit.AdministrativeRegionAuditLogRepository
import lol.pbu.kaiju.audit.AuditAction
import lol.pbu.kaiju.audit.OrganizationAuditLog
import lol.pbu.kaiju.audit.OrganizationAuditLogRepository
import lol.pbu.kaiju.audit.ProjectAuditLog
import lol.pbu.kaiju.audit.ProjectAuditLogRepository
import lol.pbu.kaiju.audit.RegionAuditAction
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.organization.OrganizationUserRole
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.region.RegionUserRole
import lol.pbu.kaiju.user.UserRole
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.PrecisionModel
import spock.lang.Unroll

import java.nio.charset.StandardCharsets
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

class CursoredPaginationSpec extends BaseControllerSpec {

    private static final List<Map<String, Object>> ALL_CURSORED_ENDPOINTS = [
            [path: "/projects", sortField: "title", admin: false],
            [path: "/shifts", sortField: "id", admin: false],
            [path: "/boundaries", sortField: "name", admin: true],
            [path: "/locations", sortField: "name", admin: true],
            [path: "/tags", sortField: "name", admin: true],
            [path: "/administrative-regions", sortField: "name", admin: true],
            [path: "/organizations", sortField: "name", admin: true],
            [path: "/organization-users", sortField: "id.userId", admin: true],
            [path: "/region-users", sortField: "id.userId", admin: true],
            [path: "/users", sortField: "email", admin: true],
            [path: "/administrative-region-audit-logs", sortField: "createdAt", admin: true],
            [path: "/organization-audit-logs", sortField: "id", admin: true],
            [path: "/project-audit-logs", sortField: "id", admin: true]
    ].asImmutable()

    @Inject
    CursoredPageableRequestArgumentBinder binder

    @Inject
    IllegalArgumentExceptionHandler illegalArgumentExceptionHandler

    @Inject
    DataAccessExceptionHandler dataAccessExceptionHandler

    @Inject
    AdministrativeRegionAuditLogRepository regionAuditLogRepository

    @Inject
    OrganizationAuditLogRepository organizationAuditLogRepository

    @Inject
    ProjectAuditLogRepository projectAuditLogRepository

    @Inject
    JsonMapper jsonMapper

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

    def "binder caps size at 100"() {
        when: "binding a request with size=250"
        def bound = binder.bind(ConversionContext.of(CursoredPageable), HttpRequest.GET("/projects?size=250")).get()

        then: "bound size is capped at 100"
        bound.size == 100
    }

    def "binder prefers page over number"() {
        when: "binding a request with both page and number"
        def bound = binder.bind(ConversionContext.of(CursoredPageable), HttpRequest.GET("/projects?page=2&number=5")).get()

        then: "page takes precedence over number"
        bound.number == 2
    }

    def "binder still validates number when page is valid"() {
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
        query                                                                             | expectedMessage
        "sort=,"                                                                          | "Invalid sort property"
        "sort="                                                                           | "Invalid sort parameter"
        "sort=title,"                                                                     | "Invalid sort direction"
        "sort=title,bogus"                                                                | "Invalid sort direction"
        "sort=title,asc,desc"                                                             | "Invalid sort parameter"
        "sort=title,asc&sort=title,asc"                                                   | "Duplicate sort property"
        "sort=title,asc&sort=title,desc"                                                  | "Duplicate sort property"
        "sort=id&sort=title&sort=status&sort=projectType&sort=description&sort=createdAt" | "Too many sort parameters"
        "size=abc"                                                                        | "Invalid page size"
        "size=0"                                                                          | "Invalid page size"
        "size=-1"                                                                         | "Invalid page size"
        "size=5&size=10"                                                                  | "Invalid page size"
        "size=5&size=abc"                                                                 | "Invalid page size"
        "page=abc"                                                                        | "Invalid page number"
        "page=-1"                                                                         | "Invalid page number"
        "page=0&page=1"                                                                   | "Invalid page number"
        "number=abc"                                                                      | "Invalid page number"
        "number=-1"                                                                       | "Invalid page number"
        "number=0&number=1"                                                               | "Invalid page number"
        "mode=OFFSET"                                                                     | "Invalid pagination mode"
        "mode=bogus"                                                                      | "Invalid pagination mode"
        "mode="                                                                           | "Invalid pagination mode"
        "mode=CURSOR_NEXT&mode=CURSOR_PREVIOUS"                                           | "Invalid pagination mode"
        "mode=CURSOR_NEXT&mode=bogus"                                                     | "Invalid pagination mode"
        "requestTotal=maybe"                                                              | "Invalid requestTotal value"
        "requestTotal="                                                                   | "Invalid requestTotal value"
        "requestTotal=true&requestTotal=false"                                            | "Invalid requestTotal value"
        "cursor="                                                                         | "Invalid cursor"
        "cursor=ok&cursor="                                                               | "Invalid cursor"
        "cursor=a&cursor=b&cursor=c&cursor=d&cursor=e&cursor=f&cursor=g&cursor=h"         | "Invalid cursor"
    }

    @Unroll
    def "HTTP GET #endpoint uses default page size 20 when no pagination params are sent"(String endpoint, boolean useAdmin) {
        given: "seeded records for all cursored endpoints"
        seedAllEndpointFixtures()

        when: "calling #endpoint without pagination parameters"
        def resp = client.exchange(requestFor(endpoint, useAdmin), Map)

        then: "200 OK is returned with default size 20 and all required CursoredPage fields"
        verifyAll(resp) {
            status == HttpStatus.OK
            body().pageable.size == 20
            body().pageNumber == 0
            body().offset == 0
            body().size == 20
            body().empty == false
            body().numberOfElements == (body().content as List).size()
            (body().totalSize as long) >= (body().numberOfElements as long)
            (body().totalPages as int) >= 1
            (body().content as List).size() <= 20
            !(body().content as List).isEmpty()
            (body().cursors as List).size() == (body().content as List).size()
        }

        where:
        endpoint << ALL_CURSORED_ENDPOINTS*.path
        useAdmin << ALL_CURSORED_ENDPOINTS*.admin
    }

    @Unroll
    def "HTTP GET #endpoint honors size=#requestedSize with effective pageable size #expectedSize"(
            String endpoint,
            boolean useAdmin,
            int requestedSize,
            int expectedSize
    ) {
        given: "at least two records for #endpoint"
        seedAllEndpointFixtures()

        when: "requesting size=#requestedSize"
        def resp = client.exchange(requestFor("${endpoint}?size=${requestedSize}", useAdmin), Map)

        then: "pageable size matches #expectedSize and content stays within bounds"
        verifyAll(resp) {
            status == HttpStatus.OK
            body().pageable.size == expectedSize
            !(body().content as List).isEmpty()
            (body().content as List).size() <= expectedSize
        }

        where:
        [ep, sizeCase] << [
                ALL_CURSORED_ENDPOINTS,
                [[requested: 1, expected: 1], [requested: 250, expected: 100]]
        ].combinations()
        endpoint = ep.path
        useAdmin = ep.admin
        requestedSize = sizeCase.requested
        expectedSize = sizeCase.expected
    }

    @Unroll
    def "HTTP GET #endpoint honors requestTotal=#requestTotal (size=#pageSize)"(
            String endpoint,
            boolean useAdmin,
            int pageSize,
            boolean requestTotal
    ) {
        given: "at least two records for each cursored endpoint"
        seedAllEndpointFixtures()

        when: "requesting with size=#pageSize and requestTotal=#requestTotal"
        def resp = client.exchange(
                requestFor("${endpoint}?size=${pageSize}&requestTotal=${requestTotal}", useAdmin),
                Map
        )

        then: "pageable.requestTotal, totalSize, and totalPages match"
        verifyAll(resp) {
            status == HttpStatus.OK
            body().pageable.requestTotal == requestTotal
            requestTotal ? (body().totalSize as long) >= 2L : (body().totalSize as long) == -1L
            requestTotal ? (body().totalPages as int) >= 1 : (body().totalPages as int) == -1
        }

        where:
        [ep, pageSize, requestTotal] << [ALL_CURSORED_ENDPOINTS, [1, 20], [true, false]].combinations()
        endpoint = ep.path
        useAdmin = ep.admin
    }

    @Unroll
    def "CursoredPageSerializer serializes #scenario totalPages and cursors cleanly"(
            String scenario,
            CursoredPage<String> page,
            long expectedTotalSize,
            int expectedTotalPages,
            boolean expectedEmpty,
            int expectedCursorCount
    ) {
        when: "serializing the CursoredPage with JsonMapper"
        String json = jsonMapper.writeValueAsString(Argument.of(CursoredPage, String), page)
        Map parsed = jsonMapper.readValue(json, Map)

        then: "serialized metadata and cursors match expectations"
        verifyAll(parsed) {
            (totalSize as long) == expectedTotalSize
            (totalPages as int) == expectedTotalPages
            empty == expectedEmpty
            (cursors as List).size() == expectedCursorCount
        }

        where:
        scenario                     | page                                                                                      | expectedTotalSize | expectedTotalPages | expectedEmpty | expectedCursorCount
        "empty page without total"   | CursoredPage.empty()                                                                      | -1L               | -1                 | true          | 0
        "unpaged with zero total"    | CursoredPage.of([], Pageable.unpaged(), [], 0L)                                           | 0L                | 0                  | true          | 0
        "unpaged with nonzero total" | CursoredPage.of(["a"], Pageable.unpaged(), [Pageable.Cursor.of("a")], 5L)                 | 5L                | 1                  | false         | 1
    }

    @Unroll
    def "HTTP GET #endpoint sorts by #sortField in #direction order"(
            String endpoint,
            String sortField,
            boolean useAdmin,
            String direction
    ) {
        given: "at least two records with distinct sort values"
        Map<String, Object> fixtures = seedAllEndpointFixtures()
        Map<String, List<Object>> pairByDirection = (fixtures.orderedPairs as Map<String, Map<String, List<Object>>>)[endpoint]
        List<Object> expectedPair = pairByDirection[direction]

        when: "fetching page sorted by #sortField,#direction"
        def resp = client.exchange(requestFor("${endpoint}?size=100&sort=${sortField},${direction}", useAdmin), Map)
        List<Object> returnedKeys = (resp.body().content as List<Map>).collect { extractRecordKey(it) }
        int firstIndex = returnedKeys.indexOf(expectedPair[0])
        int secondIndex = returnedKeys.indexOf(expectedPair[1])

        then: "seeded pair is ordered according to #direction"
        verifyAll {
            resp.status == HttpStatus.OK
            firstIndex >= 0
            secondIndex >= 0
            firstIndex < secondIndex
        }

        where:
        [ep, direction] << [ALL_CURSORED_ENDPOINTS, ["asc", "desc"]].combinations()
        endpoint = ep.path
        sortField = ep.sortField
        useAdmin = ep.admin
    }

    @Unroll
    def "HTTP GET #endpoint navigates forward using returned cursors"(
            String endpoint,
            String sortField,
            boolean useAdmin
    ) {
        given: "at least two records for #endpoint"
        seedAllEndpointFixtures()

        when: "fetching page 1 and advancing with response.body().cursors"
        def page1 = client.exchange(requestFor("${endpoint}?size=1&sort=${sortField},asc", useAdmin), Map)
        List<Map> cursors1 = page1.body().cursors as List<Map>
        String cursorQuery = buildCursorQuery(cursors1.first().elements as List)
        def page2 = client.exchange(
                requestFor("${endpoint}?size=1&sort=${sortField},asc&${cursorQuery}&mode=CURSOR_NEXT", useAdmin),
                Map
        )

        then: "page 2 returns the next distinct record"
        verifyAll {
            page1.status == HttpStatus.OK
            cursors1.size() == 1
            !(cursors1.first().elements as List).isEmpty()
            page2.status == HttpStatus.OK
            (page2.body().content as List).size() == 1
            extractRecordKey((page2.body().content as List).first() as Map) !=
                    extractRecordKey((page1.body().content as List).first() as Map)
        }

        where:
        endpoint << ALL_CURSORED_ENDPOINTS*.path
        sortField << ALL_CURSORED_ENDPOINTS*.sortField
        useAdmin << ALL_CURSORED_ENDPOINTS*.admin
    }

    @Unroll
    def "HTTP GET #endpoint navigates backward using returned cursors"(
            String endpoint,
            String sortField,
            boolean useAdmin
    ) {
        given: "at least two records for #endpoint"
        seedAllEndpointFixtures()

        when: "stepping to page 2 and then back with mode=CURSOR_PREVIOUS"
        def page1 = client.exchange(requestFor("${endpoint}?size=1&sort=${sortField},asc", useAdmin), Map)
        String cursor1Query = buildCursorQuery((page1.body().cursors as List<Map>).first().elements as List)
        def page2 = client.exchange(
                requestFor("${endpoint}?size=1&sort=${sortField},asc&${cursor1Query}&mode=CURSOR_NEXT", useAdmin),
                Map
        )
        String cursor2Query = buildCursorQuery((page2.body().cursors as List<Map>).first().elements as List)
        def backPage = client.exchange(
                requestFor("${endpoint}?size=1&sort=${sortField},asc&${cursor2Query}&mode=cursor_previous", useAdmin),
                Map
        )

        then: "page 2 advanced to a distinct record and backward navigation returns page 1's record"
        verifyAll {
            page2.status == HttpStatus.OK
            (page2.body().content as List).size() == 1
            extractRecordKey((page2.body().content as List).first() as Map) !=
                    extractRecordKey((page1.body().content as List).first() as Map)
            backPage.status == HttpStatus.OK
            (backPage.body().content as List).size() == 1
            extractRecordKey((backPage.body().content as List).first() as Map) ==
                    extractRecordKey((page1.body().content as List).first() as Map)
        }

        where:
        endpoint << ALL_CURSORED_ENDPOINTS*.path
        sortField << ALL_CURSORED_ENDPOINTS*.sortField
        useAdmin << ALL_CURSORED_ENDPOINTS*.admin
    }

    @Unroll
    def "HTTP GET #endpoint with mode=CURSOR_PREVIOUS and no cursor returns the last page in forward order"(
            String endpoint,
            String sortField,
            boolean useAdmin
    ) {
        given: "at least two records for #endpoint"
        seedAllEndpointFixtures()

        when: "fetching the last item descending vs CURSOR_PREVIOUS with no cursor"
        def descFirst = client.exchange(requestFor("${endpoint}?size=1&sort=${sortField},desc", useAdmin), Map)
        def prevNoCursor = client.exchange(
                requestFor("${endpoint}?size=1&sort=${sortField},asc&mode=CURSOR_PREVIOUS", useAdmin),
                Map
        )

        then: "both return the same final record"
        verifyAll {
            prevNoCursor.status == HttpStatus.OK
            (prevNoCursor.body().content as List).size() == 1
            extractRecordKey((prevNoCursor.body().content as List).first() as Map) ==
                    extractRecordKey((descFirst.body().content as List).first() as Map)
        }

        where:
        endpoint << ["/projects", "/tags", "/boundaries"]
        sortField << ["title", "name", "name"]
        useAdmin << [false, true, true]
    }

    @Unroll
    def "HTTP GET #endpoint round-trips #cursorType cursors with expected element count #expectedElements"(
            String endpoint,
            String sortField,
            boolean useAdmin,
            String cursorType,
            int expectedElements
    ) {
        given: "seeded records covering #cursorType values"
        seedAllEndpointFixtures()

        when: "fetching page 1 and stepping with returned cursor"
        def page1 = client.exchange(requestFor("${endpoint}?size=1&sort=${sortField},asc", useAdmin), Map)
        List elements1 = (page1.body().cursors as List<Map>).first().elements as List
        String cursor1Query = buildCursorQuery(elements1)
        def page2 = client.exchange(
                requestFor("${endpoint}?size=1&sort=${sortField},asc&${cursor1Query}&mode=CURSOR_NEXT", useAdmin),
                Map
        )
        List elements2 = (page2.body().cursors as List<Map>).first().elements as List

        then: "cursors have the expected arity and return a distinct second record"
        verifyAll {
            page1.status == HttpStatus.OK
            elements1.size() == expectedElements
            page2.status == HttpStatus.OK
            elements2.size() == expectedElements
            extractRecordKey((page2.body().content as List).first() as Map) !=
                    extractRecordKey((page1.body().content as List).first() as Map)
        }

        where:
        endpoint                            | sortField   | useAdmin | cursorType               | expectedElements
        "/projects"                         | "title"     | false    | "String"                 | 2
        "/projects"                         | "createdAt" | false    | "OffsetDateTime"         | 2
        "/shifts"                           | "id"        | false    | "UUID"                   | 1
        "/shifts"                           | "capacity"  | false    | "Integer"                | 2
        "/shifts"                           | "isVirtual" | false    | "Boolean"                | 2
        "/administrative-regions"           | "level"     | true     | "Integer"                | 2
        "/organizations"                    | "isPublic"  | true     | "Boolean"                | 2
        "/administrative-region-audit-logs" | "createdAt" | true     | "OffsetDateTime"         | 2
        "/organization-users"               | "id.userId" | true     | "Composite-ID default"   | 2
        "/organization-users"               | "role"      | true     | "Composite-ID 3-element" | 3
        "/region-users"                     | "id.userId" | true     | "Composite-ID default"   | 2
        "/region-users"                     | "role"      | true     | "Composite-ID 3-element" | 3
    }

    @Unroll
    def "HTTP GET /projects supports cursor navigation for admin=#useAdmin and filtered=#filtered"(
            boolean useAdmin,
            boolean filtered
    ) {
        given: "two active public projects matching an exact title when filtered"
        def fixtures = seedAllEndpointFixtures()
        String exactTitle = fixtures.filteredProjectTitle as String
        String sortAndFilter = filtered
                ? "sort=createdAt,asc&title=${URLEncoder.encode(exactTitle, StandardCharsets.UTF_8)}"
                : "sort=title,asc"

        when: "paging forward using returned cursors"
        def page1 = client.exchange(
                requestFor("/projects?size=1&${sortAndFilter}", useAdmin),
                Map
        )
        String cursorQuery = buildCursorQuery((page1.body().cursors as List<Map>).first().elements as List)
        def page2 = client.exchange(
                requestFor("/projects?size=1&${sortAndFilter}&${cursorQuery}&mode=CURSOR_NEXT", useAdmin),
                Map
        )

        then: "two distinct matching projects are returned"
        verifyAll {
            page1.status == HttpStatus.OK
            page2.status == HttpStatus.OK
            (page1.body().content as List).size() == 1
            (page2.body().content as List).size() == 1
            ((page2.body().content as List).first() as Map).id !=
                    ((page1.body().content as List).first() as Map).id
            !filtered || ((page1.body().content as List).first() as Map).title == exactTitle
            !filtered || ((page2.body().content as List).first() as Map).title == exactTitle
        }

        where:
        [useAdmin, filtered] << [[false, true], [false, true]].combinations()
    }

    @Unroll
    def "HTTP GET /shifts supports cursor navigation for admin=#useAdmin and filtered=#filtered"(
            boolean useAdmin,
            boolean filtered
    ) {
        given: "two active shifts belonging to the same project"
        def fixtures = seedAllEndpointFixtures()
        UUID projectId = fixtures.primaryProjectId as UUID
        String filterParam = filtered ? "&projectId=${projectId}" : ""

        when: "paging forward using returned cursors"
        def page1 = client.exchange(
                requestFor("/shifts?size=1&sort=startTime,asc${filterParam}", useAdmin),
                Map
        )
        String cursorQuery = buildCursorQuery((page1.body().cursors as List<Map>).first().elements as List)
        def page2 = client.exchange(
                requestFor("/shifts?size=1&sort=startTime,asc${filterParam}&${cursorQuery}&mode=CURSOR_NEXT", useAdmin),
                Map
        )

        then: "two distinct shifts are returned"
        verifyAll {
            page1.status == HttpStatus.OK
            page2.status == HttpStatus.OK
            (page1.body().content as List).size() == 1
            (page2.body().content as List).size() == 1
            ((page2.body().content as List).first() as Map).id !=
                    ((page1.body().content as List).first() as Map).id
            !filtered || (((page1.body().content as List).first() as Map).project as Map).id == projectId.toString()
            !filtered || (((page2.body().content as List).first() as Map).project as Map).id == projectId.toString()
        }

        where:
        [useAdmin, filtered] << [[false, true], [false, true]].combinations()
    }

    @Unroll
    def "HTTP GET /administrative-region-audit-logs supports cursor navigation with filtered=#filtered"(boolean filtered) {
        given: "two administrative region audit logs for the same region"
        def fixtures = seedAllEndpointFixtures()
        UUID regionId = fixtures.primaryRegionId as UUID
        String filterParam = filtered ? "&regionId=${regionId}" : ""

        when: "paging forward using returned cursors"
        def page1 = client.exchange(
                asGlobalAdmin(HttpRequest.GET("/administrative-region-audit-logs?size=1&sort=createdAt,asc${filterParam}")),
                Map
        )
        String cursorQuery = buildCursorQuery((page1.body().cursors as List<Map>).first().elements as List)
        def page2 = client.exchange(
                asGlobalAdmin(HttpRequest.GET(
                        "/administrative-region-audit-logs?size=1&sort=createdAt,asc${filterParam}&${cursorQuery}&mode=CURSOR_NEXT"
                )),
                Map
        )

        then: "two distinct audit logs are returned"
        verifyAll {
            page1.status == HttpStatus.OK
            page2.status == HttpStatus.OK
            (page1.body().content as List).size() == 1
            (page2.body().content as List).size() == 1
            ((page2.body().content as List).first() as Map).id !=
                    ((page1.body().content as List).first() as Map).id
            !filtered || ((page1.body().content as List).first() as Map).regionId == regionId.toString()
            !filtered || ((page2.body().content as List).first() as Map).regionId == regionId.toString()
        }

        where:
        filtered << [false, true]
    }

    def "HTTP GET /projects returns empty content and cursors when paging past the final matching record"() {
        given: "two active projects matching an exact title"
        def fixtures = seedAllEndpointFixtures()
        String encodedTitle = URLEncoder.encode(fixtures.filteredProjectTitle as String, StandardCharsets.UTF_8)

        when: "fetching all matching items and stepping past the final cursor"
        def fullPage = client.exchange(
                HttpRequest.GET("/projects?size=2&sort=createdAt,asc&title=${encodedTitle}"),
                Map
        )
        String lastCursorQuery = buildCursorQuery((fullPage.body().cursors as List<Map>).last().elements as List)
        def pastEnd = client.exchange(
                HttpRequest.GET("/projects?size=1&sort=createdAt,asc&title=${encodedTitle}&${lastCursorQuery}&mode=CURSOR_NEXT"),
                Map
        )

        then: "200 OK is returned with empty content and empty cursors"
        verifyAll(pastEnd) {
            status == HttpStatus.OK
            (body().content as List).isEmpty()
            (body().cursors as List).isEmpty()
        }
    }

    @Unroll
    def "HTTP GET #endpoint rejects disallowed sort '#query' with 400 Bad Request (admin=#useAdmin)"(
            String endpoint,
            String query,
            boolean useAdmin
    ) {
        given: "a request to #endpoint with disallowed or unknown sort"
        def request = requestFor("${endpoint}?${query}", useAdmin)

        when: "calling the endpoint"
        client.exchange(request, Map)

        then: "400 Bad Request is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.BAD_REQUEST

        where:
        endpoint                            | query                                   | useAdmin
        "/projects"                         | "sort=unknownField"                     | false
        "/projects"                         | "sort=unknownField"                     | true
        "/projects"                         | "sort=title,asc&sort=organization,asc"  | false
        "/shifts"                           | "sort=unknownField"                     | false
        "/shifts"                           | "sort=project,asc"                      | true
        "/boundaries"                       | "sort=geom"                             | true
        "/boundaries"                       | "sort=name,asc&sort=geom,desc"          | true
        "/locations"                        | "sort=geom"                             | true
        "/locations"                        | "sort=accessibilityNotes"               | true
        "/locations"                        | "sort=name,asc&sort=geom,desc"          | true
        "/tags"                             | "sort=unknownField"                     | true
        "/tags"                             | "sort=name,asc&sort=unknownField,desc"  | true
        "/administrative-regions"           | "sort=geom"                             | true
        "/administrative-regions"           | "sort=name,asc&sort=geom,desc"          | true
        "/organizations"                    | "sort=locations"                        | true
        "/organizations"                    | "sort=contactEmail"                     | true
        "/organizations"                    | "sort=name,asc&sort=locations,desc"     | true
        "/organization-users"               | "sort=id"                               | true
        "/organization-users"               | "sort=role,asc&sort=id,desc"            | true
        "/region-users"                     | "sort=id"                               | true
        "/region-users"                     | "sort=role,asc&sort=id,desc"            | true
        "/users"                            | "sort=unknownField"                     | true
        "/users"                            | "sort=email,asc&sort=issuer,desc"       | true
        "/administrative-region-audit-logs" | "sort=metadata"                         | true
        "/administrative-region-audit-logs" | "sort=actor"                            | true
        "/administrative-region-audit-logs" | "sort=createdAt,asc&sort=metadata,desc" | true
        "/organization-audit-logs"          | "sort=organization"                     | true
        "/organization-audit-logs"          | "sort=actor"                            | true
        "/organization-audit-logs"          | "sort=reason"                           | true
        "/organization-audit-logs"          | "sort=id,asc&sort=reason,desc"          | true
        "/project-audit-logs"               | "sort=project"                          | true
        "/project-audit-logs"               | "sort=actor"                            | true
        "/project-audit-logs"               | "sort=reason"                           | true
        "/project-audit-logs"               | "sort=id,asc&sort=reason,desc"          | true
    }

    @Unroll
    def "HTTP GET /users blocks hidden field '#hiddenField' for #callerLabel"(
            String callerLabel,
            boolean useUserManageRole,
            String hiddenField
    ) {
        given: "an authenticated caller with #callerLabel"
        MutableHttpRequest<?> request = HttpRequest.GET("/users?sort=${hiddenField}")
        if (useUserManageRole) {
            def user = dataBuilder.user().asAdmin().persist()
            request = authenticated(request, user.id().toString(), ["system:user:manage"])
        } else {
            request = asGlobalAdmin(request)
        }

        when: "sorting /users by hidden field #hiddenField"
        client.exchange(request, Map)

        then: "400 Bad Request is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.BAD_REQUEST

        where:
        [callerCase, hiddenField] << [
                [
                        [label: "SYSTEM_ADMIN", userManage: false],
                        [label: "SYSTEM_USER_MANAGE", userManage: true]
                ],
                ["issuer", "subject", "deletedAt"]
        ].combinations()
        callerLabel = callerCase.label
        useUserManageRole = callerCase.userManage
    }

    @Unroll
    def "HTTP GET #endpoint enforces #expectedStatus before binder validation for '#badQuery'"(
            String endpoint,
            boolean authenticatedUser,
            String badQuery,
            HttpStatus expectedStatus
    ) {
        given: "an unauthorized caller sending invalid pagination query '#badQuery'"
        MutableHttpRequest<?> request = HttpRequest.GET("${endpoint}?${badQuery}")
        if (authenticatedUser) {
            request = asStandardUser(request)
        }

        when: "calling #endpoint"
        client.exchange(request, Map)

        then: "auth fails with #expectedStatus instead of 400"
        def ex = thrown(HttpClientResponseException)
        ex.status == expectedStatus

        where:
        [endpointCase, badQuery] << [
                [
                        [endpoint: "/boundaries", auth: false, expected: HttpStatus.UNAUTHORIZED],
                        [endpoint: "/users", auth: false, expected: HttpStatus.UNAUTHORIZED],
                        [endpoint: "/organizations", auth: false, expected: HttpStatus.UNAUTHORIZED],
                        [endpoint: "/users", auth: true, expected: HttpStatus.FORBIDDEN],
                        [endpoint: "/organizations", auth: true, expected: HttpStatus.FORBIDDEN],
                        [endpoint: "/project-audit-logs", auth: true, expected: HttpStatus.FORBIDDEN]
                ],
                ["size=abc", "sort=unknownField"]
        ].combinations()
        endpoint = endpointCase.endpoint
        authenticatedUser = endpointCase.auth
        expectedStatus = endpointCase.expected
    }

    @Unroll
    def "HTTP GET #endpoint rejects invalid binder query '#query' with 400 Bad Request"(
            String endpoint,
            String query,
            boolean useAdmin
    ) {
        when: "calling #endpoint with malformed binder parameters"
        client.exchange(requestFor("${endpoint}?${query}", useAdmin), Map)

        then: "400 Bad Request is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.BAD_REQUEST

        where:
        endpoint    | query                                                                             | useAdmin
        "/projects" | "sort=,"                                                                          | false
        "/projects" | "sort="                                                                           | false
        "/projects" | "sort=title,"                                                                     | false
        "/projects" | "sort=title,bogus"                                                                | false
        "/projects" | "sort=title,asc,desc"                                                             | false
        "/projects" | "sort=title,asc&sort=title,desc"                                                  | false
        "/projects" | "sort=id&sort=title&sort=status&sort=projectType&sort=description&sort=createdAt" | false
        "/projects" | "size=abc"                                                                        | false
        "/projects" | "size=0"                                                                          | false
        "/projects" | "size=-1"                                                                         | false
        "/projects" | "size=5&size=10"                                                                  | false
        "/projects" | "page=abc"                                                                        | false
        "/projects" | "page=-1"                                                                         | false
        "/projects" | "page=0&page=1"                                                                   | false
        "/projects" | "number=-1"                                                                       | false
        "/projects" | "number=0&number=1"                                                               | false
        "/projects" | "mode=OFFSET"                                                                     | false
        "/projects" | "mode=CURSOR_NEXT&mode=CURSOR_PREVIOUS"                                           | false
        "/projects" | "requestTotal=maybe"                                                              | false
        "/projects" | "requestTotal=true&requestTotal=false"                                            | false
        "/projects" | "cursor=a&cursor=b&cursor=c&cursor=d&cursor=e&cursor=f&cursor=g&cursor=h"         | false
    }

    @Unroll
    def "HTTP GET #endpoint rejects malformed cursor '#query' with 400 and no SQL leak"(
            String endpoint,
            String query,
            boolean useAdmin
    ) {
        when: "calling #endpoint with invalid cursor '#query'"
        client.exchange(requestFor("${endpoint}?${query}", useAdmin), Map)

        then: "400 Bad Request is returned without exposing SQL"
        def ex = thrown(HttpClientResponseException)
        String body = ex.response.getBody(String).orElse("")
        verifyAll {
            ex.status == HttpStatus.BAD_REQUEST
            !body.toUpperCase().contains("SELECT")
        }

        where:
        endpoint                  | query                                                                               | useAdmin
        "/projects"               | "cursor="                                                                           | false
        "/projects"               | "sort=id&cursor=not-a-uuid"                                                         | false
        "/projects"               | "sort=id&cursor=not-a-uuid"                                                         | true
        "/projects"               | "sort=title&cursor=single-element-cursor"                                           | false
        "/projects"               | "sort=createdAt&cursor=not-a-timestamp&cursor=00000000-0000-0000-0000-000000000000" | false
        "/shifts"                 | "cursor=not-a-uuid"                                                                 | false
        "/shifts"                 | "sort=startTime&cursor=only-one"                                                    | false
        "/shifts"                 | "sort=startTime&cursor=not-a-timestamp&cursor=00000000-0000-0000-0000-000000000000" | false
        "/shifts"                 | "sort=endTime&cursor=not-a-timestamp&cursor=00000000-0000-0000-0000-000000000000"   | false
        "/shifts"                 | "sort=capacity&cursor=not-an-int&cursor=00000000-0000-0000-0000-000000000000"       | false
        "/users"                  | "sort=id&cursor=not-a-uuid"                                                         | true
        "/users"                  | "sort=email&cursor=only-one"                                                        | true
        "/boundaries"             | "sort=id&cursor=not-a-uuid"                                                         | true
        "/boundaries"             | "sort=name&cursor=only-one"                                                         | true
        "/locations"              | "sort=id&cursor=not-a-uuid"                                                         | true
        "/tags"                   | "sort=name&cursor=only-one"                                                         | true
        "/administrative-regions" | "sort=level&cursor=not-an-int&cursor=00000000-0000-0000-0000-000000000000"          | true
        "/organization-users"     | "cursor=00000000-0000-0000-0000-000000000000"                                       | true
        "/organization-users"     | "sort=role&cursor=ORG_ADMIN&cursor=00000000-0000-0000-0000-000000000000"            | true
        "/region-users"           | "cursor=00000000-0000-0000-0000-000000000000"                                       | true
        "/region-users"           | "sort=role&cursor=REGION_AGENT&cursor=00000000-0000-0000-0000-000000000000"         | true
    }

    def "IllegalArgumentExceptionHandler and DataAccessExceptionHandler return safe 500 for unrelated failures"() {
        when: "handling an unrelated IllegalArgumentException"
        def illegalArgResponse = illegalArgumentExceptionHandler.handle(
                HttpRequest.GET("/projects"),
                new IllegalArgumentException("unrelated failure")
        )

        then: "safe 500 Internal Server Error is returned without leaking the raw message"
        verifyAll(illegalArgResponse) {
            status == HttpStatus.INTERNAL_SERVER_ERROR
            body().message == "Internal server error"
            !body().message.contains("unrelated failure")
        }

        when: "handling an IllegalArgumentException with null message"
        def nullMessageResponse = illegalArgumentExceptionHandler.handle(
                HttpRequest.GET("/projects"),
                new IllegalArgumentException((String) null)
        )

        then: "safe 500 Internal Server Error is returned"
        verifyAll(nullMessageResponse) {
            status == HttpStatus.INTERNAL_SERVER_ERROR
            body().message == "Internal server error"
        }

        when: "handling an unrelated DataAccessException"
        def dbResponse = dataAccessExceptionHandler.handle(
                HttpRequest.GET("/projects"),
                new DataAccessException("unrelated db error")
        )

        then: "safe 500 Internal Server Error is returned without leaking the raw message"
        verifyAll(dbResponse) {
            status == HttpStatus.INTERNAL_SERVER_ERROR
            body().message == "Internal server error"
            !body().message.contains("unrelated db error")
        }

        when: "handling a DataAccessException wrapping an unrelated IllegalArgumentException"
        def wrappedIllegalArgResponse = dataAccessExceptionHandler.handle(
                HttpRequest.GET("/projects"),
                new DataAccessException("wrapped", new IllegalArgumentException("unrelated failure"))
        )

        then: "safe 500 Internal Server Error is returned without leaking either message"
        verifyAll(wrappedIllegalArgResponse) {
            status == HttpStatus.INTERNAL_SERVER_ERROR
            body().message == "Internal server error"
            !body().message.contains("wrapped")
            !body().message.contains("unrelated failure")
        }

        when: "handling a DataAccessException wrapping an unrelated DataAccessException"
        def wrappedDbResponse = dataAccessExceptionHandler.handle(
                HttpRequest.GET("/projects"),
                new DataAccessException("outer", new DataAccessException("constraint error"))
        )

        then: "safe 500 Internal Server Error is returned without leaking details"
        verifyAll(wrappedDbResponse) {
            status == HttpStatus.INTERNAL_SERVER_ERROR
            body().message == "Internal server error"
            !body().message.contains("outer")
            !body().message.contains("constraint error")
        }

        when: "handling a DataAccessException wrapping a DataAccessException with null message"
        def wrappedNullDbResponse = dataAccessExceptionHandler.handle(
                HttpRequest.GET("/projects"),
                new DataAccessException("outer-null", new DataAccessException((String) null))
        )

        then: "safe 500 Internal Server Error is returned"
        verifyAll(wrappedNullDbResponse) {
            status == HttpStatus.INTERNAL_SERVER_ERROR
            body().message == "Internal server error"
        }
    }

    @Unroll
    def "DataAccessExceptionHandler returns 400 without SQL for wrapped '#causeMessage' on GET with cursor"(String causeMessage) {
        given: "a DataAccessException whose message contains SQL and wraps a cursor conversion error"
        def outer = new DataAccessException(
                "Error executing SQL Query [SELECT * FROM project]: bad value",
                new DataAccessException(causeMessage)
        )

        when: "handling the exception on a GET request with a cursor parameter"
        def response = dataAccessExceptionHandler.handle(HttpRequest.GET("/projects?cursor=bad"), outer)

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

    @Unroll
    def "DataAccessExceptionHandler returns safe 500 instead of 400 for conversion errors on #label"(
            String label,
            HttpRequest<?> request
    ) {
        given: "a DataAccessException wrapping a conversion error message"
        def outer = new DataAccessException(
                "Error executing SQL Query [SELECT * FROM project]: bad value",
                new DataAccessException("Invalid UUID: secret-id")
        )

        when: "handling the exception"
        def response = dataAccessExceptionHandler.handle(request, outer)

        then: "500 Internal Server Error is returned without treating it as a cursor error"
        verifyAll(response) {
            status == HttpStatus.INTERNAL_SERVER_ERROR
            body().message == "Internal server error"
            !body().message.contains("secret-id")
            !body().message.contains("SELECT")
        }

        where:
        label                       | request
        "cursor-less GET /projects" | HttpRequest.GET("/projects")
        "POST /projects?cursor=bad" | HttpRequest.POST("/projects?cursor=bad", [:])
    }

    private MutableHttpRequest<?> requestFor(String pathAndQuery, boolean useAdmin) {
        MutableHttpRequest<?> request = HttpRequest.GET(pathAndQuery)
        return useAdmin ? asGlobalAdmin(request) : request
    }

    private static String buildCursorQuery(List elements) {
        return elements
                .collect { "cursor=${URLEncoder.encode(it.toString(), StandardCharsets.UTF_8)}" }
                .join("&")
    }

    private static Object extractRecordKey(Map item) {
        return item.id
    }

    private static List<Object> orderedUuidPair(UUID first, UUID second) {
        return [first.toString(), second.toString()].sort()
    }

    private static List<Object> orderedCompositeUserPair(UUID firstUserId, UUID firstSecondId, UUID secondUserId, UUID secondSecondId, String secondKeyName) {
        Map firstKey = [userId: firstUserId.toString(), (secondKeyName): firstSecondId.toString()]
        Map secondKey = [userId: secondUserId.toString(), (secondKeyName): secondSecondId.toString()]
        return firstUserId.toString() <= secondUserId.toString() ? [firstKey, secondKey] : [secondKey, firstKey]
    }

    private Map<String, Object> seedAllEndpointFixtures() {
        String suffix = UUID.randomUUID().toString().take(8)
        OffsetDateTime baseTime = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
        GeometryFactory gf = new GeometryFactory(new PrecisionModel(), 4326)
        def poly = gf.createPolygon([
                new Coordinate(-105.0d, 39.0d),
                new Coordinate(-104.0d, 39.0d),
                new Coordinate(-104.0d, 40.0d),
                new Coordinate(-105.0d, 40.0d),
                new Coordinate(-105.0d, 39.0d)
        ] as Coordinate[])
        poly.setSRID(4326)

        def publicOrg = dataBuilder.organization()
                .withName("Paginate Org A ${suffix}")
                .asPublic()
                .verified()
                .persist()
        def privateOrg = dataBuilder.organization()
                .withName("Paginate Org B ${suffix}")
                .asPrivate()
                .verified()
                .persist()

        def bnd1 = dataBuilder.boundary().withName("Paginate Boundary A ${suffix}").withGeometry(poly).persist()
        def bnd2 = dataBuilder.boundary().withName("Paginate Boundary B ${suffix}").withGeometry(poly).persist()

        def loc1 = dataBuilder.location()
                .withName("0000 Paginate Loc A ${suffix}")
                .withAddress("100 Alpha St", "Denver", "CO", "80202", "US")
                .atPoint(-104.99d, 39.73d)
                .persist()
        def loc2 = dataBuilder.location()
                .withName("0000 Paginate Loc B ${suffix}")
                .withAddress("200 Beta St", "Boulder", "CO", "80302", "US")
                .atPoint(-105.27d, 40.01d)
                .persist()
        def descLoc1 = dataBuilder.location()
                .withName("zzzz Paginate Loc A ${suffix}")
                .withAddress("300 Gamma St", "Denver", "CO", "80202", "US")
                .atPoint(-104.99d, 39.73d)
                .persist()
        def descLoc2 = dataBuilder.location()
                .withName("zzzz Paginate Loc B ${suffix}")
                .withAddress("400 Delta St", "Boulder", "CO", "80302", "US")
                .atPoint(-105.27d, 40.01d)
                .persist()

        def tag1 = dataBuilder.tag().withName("paginate-tag-a-${suffix}").persist()
        def tag2 = dataBuilder.tag().withName("paginate-tag-b-${suffix}").persist()

        def region1 = dataBuilder.region().withName("Paginate Region A ${suffix}").withGeometry(poly).persist()
        def region2 = dataBuilder.region().withName("Paginate Region B ${suffix}").withGeometry(poly).persist()

        def actor = dataBuilder.user()
                .withEmail("0000-paginate-a-${suffix}@example.org")
                .withRole(UserRole.STANDARD_USER)
                .withCreatedAt(baseTime.minusHours(2))
                .persist()
        def secondUser = dataBuilder.user()
                .withEmail("0000-paginate-b-${suffix}@example.org")
                .withRole(UserRole.REGION_AGENT)
                .withCreatedAt(baseTime.minusHours(1))
                .persist()
        def descUser1 = dataBuilder.user()
                .withEmail("zzzz-paginate-a-${suffix}@example.org")
                .withRole(UserRole.STANDARD_USER)
                .withCreatedAt(baseTime.minusMinutes(40))
                .persist()
        def descUser2 = dataBuilder.user()
                .withEmail("zzzz-paginate-b-${suffix}@example.org")
                .withRole(UserRole.STANDARD_USER)
                .withCreatedAt(baseTime.minusMinutes(30))
                .persist()

        String projectPrefix = "Paginate Proj ${suffix}"
        String filteredProjectTitle = "Paginate Exact Proj ${suffix}"
        def proj1 = dataBuilder.project()
                .forOrg(publicOrg)
                .withTitle("${projectPrefix} Alpha")
                .withDescription("First project for cursored pagination testing.")
                .withStatus(ProjectStatus.ACTIVE)
                .withCreatedAt(baseTime.minusMinutes(20))
                .persist()
        def proj2 = dataBuilder.project()
                .forOrg(publicOrg)
                .withTitle("${projectPrefix} Beta")
                .withDescription("Second project for cursored pagination testing.")
                .withStatus(ProjectStatus.ACTIVE)
                .withCreatedAt(baseTime.minusMinutes(10))
                .persist()
        dataBuilder.project()
                .forOrg(publicOrg)
                .withTitle(filteredProjectTitle)
                .withDescription("First exact-title project for filtered cursor testing.")
                .withStatus(ProjectStatus.ACTIVE)
                .withCreatedAt(baseTime.minusMinutes(25))
                .persist()
        dataBuilder.project()
                .forOrg(publicOrg)
                .withTitle(filteredProjectTitle)
                .withDescription("Second exact-title project for filtered cursor testing.")
                .withStatus(ProjectStatus.ACTIVE)
                .withCreatedAt(baseTime.minusMinutes(18))
                .persist()

        def shift1 = dataBuilder.shift()
                .forProject(proj1)
                .atLocation(loc1)
                .withTimes(baseTime.plusDays(1), baseTime.plusDays(1).plusHours(2))
                .withCapacity(5)
                .persist()
        def shift2 = dataBuilder.shift()
                .forProject(proj1)
                .asVirtual()
                .withTimezone("UTC")
                .withTimes(baseTime.plusDays(2), baseTime.plusDays(2).plusHours(2))
                .withCapacity(12)
                .persist()

        dataBuilder.organizationUser()
                .withUser(actor)
                .withOrganization(publicOrg)
                .withRole(OrganizationUserRole.ORG_MEMBER)
                .persist()
        dataBuilder.organizationUser()
                .withUser(secondUser)
                .withOrganization(privateOrg)
                .withRole(OrganizationUserRole.ORG_ADMIN)
                .persist()

        dataBuilder.regionUser()
                .withUser(actor)
                .withRegion(region1)
                .withRole(RegionUserRole.REGION_AGENT)
                .persist()
        dataBuilder.regionUser()
                .withUser(secondUser)
                .withRegion(region2)
                .withRole(RegionUserRole.REGION_DIRECTOR)
                .persist()

        def regAudit1 = regionAuditLogRepository.save(new AdministrativeRegionAuditLog(
                null,
                region1.id(),
                actor,
                RegionAuditAction.CREATE,
                '{"step":1}',
                baseTime.minusMinutes(15)
        ))
        def regAudit2 = regionAuditLogRepository.save(new AdministrativeRegionAuditLog(
                null,
                region1.id(),
                actor,
                RegionAuditAction.UPDATE,
                '{"step":2}',
                baseTime.minusMinutes(5)
        ))

        def orgAudit1 = organizationAuditLogRepository.save(new OrganizationAuditLog(
                null,
                publicOrg,
                actor,
                "UNVERIFIED",
                "VERIFIED",
                "First verification",
                baseTime.minusMinutes(15)
        ))
        def orgAudit2 = organizationAuditLogRepository.save(new OrganizationAuditLog(
                null,
                privateOrg,
                actor,
                "PENDING_REVIEW",
                "VERIFIED",
                "Second verification",
                baseTime.minusMinutes(5)
        ))

        def projAudit1 = projectAuditLogRepository.save(new ProjectAuditLog(
                null,
                proj1,
                actor,
                AuditAction.CREATED,
                "Created project",
                baseTime.minusMinutes(15)
        ))
        def projAudit2 = projectAuditLogRepository.save(new ProjectAuditLog(
                null,
                proj1,
                actor,
                AuditAction.APPROVED,
                "Approved project",
                baseTime.minusMinutes(5)
        ))

        Map<String, Map<String, List<Object>>> orderedPairs = [
                "/projects"                         : ascDescPair([proj1.id().toString(), proj2.id().toString()]),
                "/shifts"                           : ascDescPair(orderedUuidPair(shift1.id(), shift2.id())),
                "/boundaries"                       : ascDescPair([bnd1.id().toString(), bnd2.id().toString()]),
                "/locations"                        : [asc: [loc1.id().toString(), loc2.id().toString()], desc: [descLoc2.id().toString(), descLoc1.id().toString()]],
                "/tags"                             : ascDescPair([tag1.id().toString(), tag2.id().toString()]),
                "/administrative-regions"           : ascDescPair([region1.id().toString(), region2.id().toString()]),
                "/organizations"                    : ascDescPair([publicOrg.id().toString(), privateOrg.id().toString()]),
                "/organization-users"               : ascDescPair(orderedCompositeUserPair(actor.id(), publicOrg.id(), secondUser.id(), privateOrg.id(), "organizationId")),
                "/region-users"                     : ascDescPair(orderedCompositeUserPair(actor.id(), region1.id(), secondUser.id(), region2.id(), "regionId")),
                "/users"                            : [asc: [actor.id().toString(), secondUser.id().toString()], desc: [descUser2.id().toString(), descUser1.id().toString()]],
                "/administrative-region-audit-logs" : ascDescPair([regAudit1.id().toString(), regAudit2.id().toString()]),
                "/organization-audit-logs"          : ascDescPair(orderedUuidPair(orgAudit1.id(), orgAudit2.id())),
                "/project-audit-logs"               : ascDescPair(orderedUuidPair(projAudit1.id(), projAudit2.id()))
        ]

        return [
                projectPrefix       : projectPrefix,
                filteredProjectTitle: filteredProjectTitle,
                primaryProjectId    : proj1.id(),
                primaryRegionId     : region1.id(),
                orderedPairs        : orderedPairs
        ]
    }

    private static Map<String, List<Object>> ascDescPair(List<Object> ascPair) {
        return [asc: ascPair, desc: [ascPair[1], ascPair[0]]]
    }
}
