package lol.pbu.kaiju.shared

import io.micronaut.core.convert.ConversionContext
import io.micronaut.core.type.Argument
import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.json.tree.JsonNode
import io.micronaut.serde.Decoder
import io.micronaut.serde.Deserializer
import io.micronaut.serde.ObjectMapper
import io.micronaut.serde.exceptions.SerdeException
import io.micronaut.validation.validator.Validator as MicronautValidator
import jakarta.validation.Validator
import lol.pbu.kaiju.converter.JtsPointConverter
import lol.pbu.kaiju.converter.JtsPolygonConverter
import lol.pbu.kaiju.organization.CreateOrganizationRequest
import lol.pbu.kaiju.organization.UpdateOrganizationRequest
import lol.pbu.kaiju.project.ProjectDetailView
import lol.pbu.kaiju.region.AdministrativeRegionService
import lol.pbu.kaiju.region.BoundaryIngestionService
import lol.pbu.kaiju.region.IngestBoundaryRequest
import lol.pbu.kaiju.region.StubHttpClient
import lol.pbu.kaiju.region.StubHttpResponse
import lol.pbu.kaiju.serde.JtsGeometrySerde
import lol.pbu.kaiju.shift.CreateShiftRequest
import lol.pbu.kaiju.shift.ShiftTimeRange
import lol.pbu.kaiju.shift.UpdateShiftRequest
import lol.pbu.kaiju.shift.ValidShiftLocationValidator
import lol.pbu.kaiju.shift.ValidTimeRangeValidator
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.Point
import org.locationtech.jts.geom.Polygon
import org.locationtech.jts.geom.PrecisionModel
import org.postgresql.util.PGobject
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicBoolean

class SpatialAndInputValidationSpec extends Specification {

    @Shared
    GeometryFactory geometryFactory = new GeometryFactory(new PrecisionModel(), 4326)

    @Shared
    Validator validator = MicronautValidator.getInstance()

    @Shared
    ObjectMapper objectMapper = ObjectMapper.getDefault()

    SpatialMappingService spatialMappingService = new SpatialMappingService(geometryFactory)
    JtsGeometrySerde geometrySerde = new JtsGeometrySerde(geometryFactory)
    JtsPointConverter pointConverter = new JtsPointConverter()
    JtsPolygonConverter polygonConverter = new JtsPolygonConverter()

    // --- PageRequests tests ---

    def "null pageable defaults to size 20 and sorts by given field"() {
        when:
        CursoredPageable resolved = PageRequests.resolvePageable(null, "name")

        then:
        verifyAll(resolved) {
            size == PageRequests.DEFAULT_PAGE_SIZE
            size == 20
            sort.orderBy.size() == 1
            sort.orderBy[0].property == "name"
            sort.orderBy[0].direction == Sort.Order.Direction.ASC
        }
    }

    def "oversized pageable is capped at 100 while keeping page, cursor, and sort"() {
        given:
        Pageable.Cursor cursor = Pageable.Cursor.of("next-page-token")
        Sort customSort = Sort.of(Sort.Order.desc("createdAt"))
        CursoredPageable oversized = CursoredPageable.from(
                3,
                cursor,
                Pageable.Mode.CURSOR_NEXT,
                500,
                customSort,
                true
        )

        when:
        CursoredPageable resolved = PageRequests.resolvePageable(oversized, "name")

        then:
        verifyAll(resolved) {
            size == PageRequests.MAX_PAGE_SIZE
            size == 100
            number == 3
            mode == Pageable.Mode.CURSOR_NEXT
            requestTotal()
            resolved.cursor().isPresent()
            resolved.cursor().get() == cursor
            sort == customSort
        }
    }

    def "pageable with valid size 25 is kept as 25"() {
        given:
        CursoredPageable requested = CursoredPageable.from(
                1,
                null,
                Pageable.Mode.CURSOR_NEXT,
                25,
                Sort.of(Sort.Order.asc("id")),
                false
        )

        when:
        CursoredPageable resolved = PageRequests.resolvePageable(requested, "name")

        then:
        verifyAll(resolved) {
            size == 25
            number == 1
            sort.orderBy[0].property == "id"
        }
    }

    def "resolvePageable with allowlist accepts allowed sort fields and rejects unsupported ones with 400"() {
        given:
        Set<String> allowed = ["id", "title", "createdAt"] as Set
        CursoredPageable validPageable = CursoredPageable.from(
                10,
                Sort.of(Sort.Order.asc("title"), Sort.Order.desc("createdAt"))
        )
        CursoredPageable invalidPageable = CursoredPageable.from(
                10,
                Sort.of(Sort.Order.asc("title"), Sort.Order.asc("organization.name"))
        )

        when:
        CursoredPageable resolved = PageRequests.resolvePageable(validPageable, "title", allowed)

        then:
        verifyAll(resolved) {
            size == 10
            sort.orderBy*.property == ["title", "createdAt"]
        }

        when:
        PageRequests.resolvePageable(invalidPageable, "title", allowed)

        then:
        HttpStatusException ex = thrown(HttpStatusException)
        verifyAll(ex) {
            status == HttpStatus.BAD_REQUEST
            message == "Unsupported sort field: organization.name"
        }
    }

    def "resolvePageable preserves allowed sort and requestTotal on unpaged CursoredPageable while resetting cursor and mode"() {
        given:
        Set<String> allowed = ["id", "name", "createdAt"] as Set
        Sort customSort = Sort.of(Sort.Order.desc("createdAt"))
        CursoredPageable unpaged = CursoredPageable.from(
                2,
                Pageable.Cursor.of("prev-token"),
                Pageable.Mode.CURSOR_PREVIOUS,
                15,
                customSort,
                false
        ).withoutPaging()

        when:
        CursoredPageable resolved = PageRequests.resolvePageable(unpaged, "name", allowed)

        then:
        verifyAll(resolved) {
            !isUnpaged()
            size == PageRequests.DEFAULT_PAGE_SIZE
            number == 0
            cursor().isEmpty()
            mode == Pageable.Mode.CURSOR_NEXT
            !requestTotal()
            sort == customSort
        }
    }

    def "resolvePageable rejects disallowed sort on unpaged CursoredPageable with 400"() {
        given:
        Set<String> allowed = ["id", "name"] as Set
        CursoredPageable unpagedDisallowed = CursoredPageable.from(
                10,
                Sort.of(Sort.Order.asc("geom"))
        ).withoutPaging()

        when:
        PageRequests.resolvePageable(unpagedDisallowed, "name", allowed)

        then:
        HttpStatusException ex = thrown(HttpStatusException)
        verifyAll(ex) {
            status == HttpStatus.BAD_REQUEST
            message == "Unsupported sort field: geom"
        }
    }

    @Unroll
    def "resolvePageable rejects invalid #scenario with 400 Bad Request"(
            String scenario,
            CursoredPageable invalidPageable,
            String expectedMessage
    ) {
        when:
        PageRequests.resolvePageable(invalidPageable, "name")

        then:
        HttpStatusException ex = thrown(HttpStatusException)
        verifyAll(ex) {
            status == HttpStatus.BAD_REQUEST
            message == expectedMessage
        }

        where:
        scenario        | invalidPageable | expectedMessage
        "negative size" | CursoredPageable.from(0, null, Pageable.Mode.CURSOR_NEXT, -5, Sort.of(Sort.Order.asc("name")), true) | "Page size must be at least 1."
        "negative page" | ([getNumber: { -1 }, getSize: { 20 }, isUnpaged: { false }, getMode: { Pageable.Mode.CURSOR_NEXT }, getSort: { Sort.UNSORTED }, cursor: { Optional.empty() }, requestTotal: { true }] as CursoredPageable) | "Page number must be at least 0."
    }

    @Unroll
    def "normalizePageable normalizes #scenario pageable and strips client sort"(
            String scenario,
            Pageable input,
            int expectedPage,
            int expectedSize
    ) {
        when:
        Pageable normalized = PageRequests.normalizePageable(input)

        then:
        verifyAll(normalized) {
            number == expectedPage
            size == expectedSize
            mode == Pageable.Mode.OFFSET
            sort.orderBy.isEmpty()
        }

        where:
        scenario           | input                                                                                              | expectedPage | expectedSize
        "null"             | null                                                                                               | 0            | PageRequests.DEFAULT_PAGE_SIZE
        "unpaged"          | Pageable.unpaged()                                                                                 | 0            | PageRequests.DEFAULT_PAGE_SIZE
        "oversized"        | Pageable.from(2, 500)                                                                              | 2            | PageRequests.MAX_PAGE_SIZE
        "sorted valid"     | Pageable.from(1, 25, Sort.of(Sort.Order.asc("title")))                                             | 1            | 25
        "unsorted valid"   | Pageable.from(3, 15)                                                                               | 3            | 15
        "cursor next"      | CursoredPageable.from(1, Pageable.Cursor.of("next"), Pageable.Mode.CURSOR_NEXT, 15, Sort.UNSORTED, true) | 1      | 15
    }

    @Unroll
    def "normalizePageable rejects invalid #scenario with 400 Bad Request"(
            String scenario,
            int invalidPage,
            int invalidSize,
            String expectedMessage
    ) {
        given: "a pageable with invalid #scenario"
        Pageable invalidPageable = [
                getNumber : { invalidPage },
                getSize   : { invalidSize },
                isUnpaged : { false },
                getMode   : { Pageable.Mode.OFFSET },
                getSort   : { Sort.UNSORTED }
        ] as Pageable

        when:
        PageRequests.normalizePageable(invalidPageable)

        then:
        HttpStatusException ex = thrown(HttpStatusException)
        verifyAll(ex) {
            status == HttpStatus.BAD_REQUEST
            message == expectedMessage
        }

        where:
        scenario      | invalidPage | invalidSize | expectedMessage
        "page < 0"    | -1          | 20          | "Page number must be at least 0."
        "size < 1"    | 0           | 0           | "Page size must be at least 1."
        "negative size" | 0         | -5          | "Page size must be at least 1."
    }

    @Unroll
    def "canonicalPathFor formats #scenario slug"(String scenario, String slug, String expectedSuffix) {
        given:
        UUID id = UUID.fromString("11111111-1111-1111-1111-111111111111")

        expect:
        ProjectDetailView.canonicalPathFor(id, slug) == "/projects/${id}${expectedSuffix}"

        where:
        scenario          | slug            | expectedSuffix
        "null"            | null            | ""
        "blank"           | "   "           | ""
        "trimmed"         | "  river-clean  " | "/river-clean"
        "clean"           | "river-clean"   | "/river-clean"
    }

    def "hydrateCursoredPage short-circuits empty pages and all-null ID rows without calling batchLoader"() {
        given:
        CursoredPageable pageable = CursoredPageable.from(10, Sort.of(Sort.Order.asc("id")))
        CursoredPage<Map> emptyPage = CursoredPage.of([], pageable, [], 0L)
        CursoredPage<Map> allNullIdsPage = CursoredPage.of(
                [[id: null], [id: null]],
                pageable,
                [Pageable.Cursor.of("c1"), Pageable.Cursor.of("c2")],
                2L
        )
        AtomicBoolean loaderCalled = new AtomicBoolean(false)

        when:
        CursoredPage<Map> emptyResult = PageRequests.hydrateCursoredPage(
                emptyPage,
                { it.id as UUID },
                { ids -> loaderCalled.set(true); [] },
                { it.id as UUID }
        )
        CursoredPage<Map> nullIdsResult = PageRequests.hydrateCursoredPage(
                allNullIdsPage,
                { it.id as UUID },
                { ids -> loaderCalled.set(true); [] },
                { it.id as UUID }
        )

        then:
        verifyAll {
            !loaderCalled.get()
            emptyResult.isEmpty()
            emptyResult.cursors.isEmpty()
            emptyResult.hasTotalSize()
            emptyResult.totalSize == 0L
            nullIdsResult.isEmpty()
            nullIdsResult.cursors.isEmpty()
            nullIdsResult.hasTotalSize()
            nullIdsResult.totalSize == 2L
        }
    }

    def "hydrateCursoredPage handles mixed null/missing IDs, duplicate IDs, and preserves row order"() {
        given:
        UUID id1 = UUID.randomUUID()
        UUID id2 = UUID.randomUUID()
        UUID id3 = UUID.randomUUID()
        UUID missingId = UUID.randomUUID()
        CursoredPageable pageable = CursoredPageable.from(10, Sort.of(Sort.Order.asc("id")))
        Pageable.Cursor c1 = Pageable.Cursor.of("c1")
        Pageable.Cursor cNull = Pageable.Cursor.of("c-null")
        Pageable.Cursor cMissing = Pageable.Cursor.of("c-missing")
        Pageable.Cursor c2 = Pageable.Cursor.of("c2")
        Pageable.Cursor c1Dup = Pageable.Cursor.of("c1-dup")
        Pageable.Cursor c3 = Pageable.Cursor.of("c3")
        CursoredPage<Map> page = CursoredPage.of(
                [[id: id1], [id: null], [id: missingId], [id: id2], [id: id1], [id: id3]],
                pageable,
                [c1, cNull, cMissing, c2, c1Dup, c3],
                6L
        )
        List<Collection<UUID>> loaderInputs = []

        when:
        CursoredPage<Map> result = PageRequests.hydrateCursoredPage(
                page,
                { it.id as UUID },
                { Collection<UUID> ids ->
                    loaderInputs << ids.toList()
                    [
                            [id: id3, label: "third"],
                            [id: id1, label: "first"],
                            [id: id1, label: "first-duplicate"],
                            [id: id2, label: "second"]
                    ]
                },
                { it.id as UUID }
        )

        then:
        verifyAll(result) {
            loaderInputs == [[id1, missingId, id2, id3]]
            content == [
                    [id: id1, label: "first"],
                    [id: id2, label: "second"],
                    [id: id1, label: "first"],
                    [id: id3, label: "third"]
            ]
            cursors == [c1, c2, c1Dup, c3]
            hasTotalSize()
            totalSize == 6L
        }
    }

    def "hydrateCursoredPage omits rows missing a cursor and preserves withoutTotal"() {
        given:
        UUID id1 = UUID.randomUUID()
        UUID id2 = UUID.randomUUID()
        UUID id3 = UUID.randomUUID()
        CursoredPageable pageableWithoutTotal = CursoredPageable.from(10, Sort.of(Sort.Order.asc("id"))).withoutTotal()
        Pageable.Cursor c1 = Pageable.Cursor.of("c1")
        Pageable.Cursor c3 = Pageable.Cursor.of("c3")
        CursoredPage<Map> page = Stub(CursoredPage) {
            isEmpty() >> false
            hasTotalSize() >> false
            getPageable() >> pageableWithoutTotal
            getContent() >> [[id: id1], [id: id2], [id: id3]]
            getCursor(0) >> Optional.of(c1)
            getCursor(1) >> Optional.empty()
            getCursor(2) >> Optional.of(c3)
        }

        when:
        CursoredPage<Map> result = PageRequests.hydrateCursoredPage(
                page,
                { it.id as UUID },
                { Collection<UUID> ids -> [[id: id3, label: "third"], [id: id2, label: "second"], [id: id1, label: "first"]] },
                { it.id as UUID }
        )

        then:
        verifyAll(result) {
            content*.id == [id1, id3]
            cursors == [c1, c3]
            !hasTotalSize()
        }
    }

    @Unroll
    def "hydratePage returns #scenario page without calling batchLoader"() {
        given:
        Pageable pageable = Pageable.from(0, 10)
        Page<Map> page = Page.of(rows, pageable, expectedTotal)
        AtomicBoolean loaderCalled = new AtomicBoolean(false)

        when:
        Page<Map> result = PageRequests.hydratePage(
                page,
                { it.id as UUID },
                { ids -> loaderCalled.set(true); [] }
        )

        then:
        verifyAll(result) {
            !loaderCalled.get()
            content == rows
            hasTotalSize()
            totalSize == expectedTotal
        }

        where:
        scenario      | rows                     | expectedTotal
        "empty"       | []                       | 0L
        "all-null ID" | [[id: null], [id: null]] | 2L
    }

    def "hydratePage keeps order, drops missing IDs, deduplicates loader input, and preserves totals"() {
        given:
        UUID id1 = UUID.randomUUID()
        UUID id2 = UUID.randomUUID()
        UUID id3 = UUID.randomUUID()
        UUID missingId = UUID.randomUUID()
        Pageable pageable = Pageable.from(2, 10)
        Page<Map> page = Page.of(
                [[id: id3], [id: null], [id: missingId], [id: id1], [id: id3], [id: id2]],
                pageable,
                25L
        )
        List<Collection<UUID>> loaderInputs = []

        when:
        Page<Map> result = PageRequests.hydratePage(
                page,
                { it.id as UUID },
                { Collection<UUID> ids ->
                    loaderInputs << ids.toList()
                    [
                            [id: id2, label: "second"],
                            [id: id1, label: "first"],
                            [id: id1, label: "first-duplicate"],
                            [id: id3, label: "third"]
                    ]
                }
        )

        then:
        verifyAll(result) {
            loaderInputs == [[id3, missingId, id1, id2]]
            content == [
                    [id: id3, label: "third"],
                    [id: id1, label: "first"],
                    [id: id3, label: "third"],
                    [id: id2, label: "second"]
            ]
            result.pageable == pageable
            hasTotalSize()
            totalSize == 25L
        }
    }

    def "hydratePage keeps missing totalSize absent when source page has no total"() {
        given:
        UUID id1 = UUID.randomUUID()
        UUID id2 = UUID.randomUUID()
        Pageable pageable = Pageable.from(0, 10)
        Page<Map> page = Stub(Page) {
            isEmpty() >> false
            hasTotalSize() >> false
            getPageable() >> pageable
            getContent() >> [[id: id1], [id: id2]]
        }

        when:
        Page<Map> result = PageRequests.hydratePage(
                page,
                { it.id as UUID },
                { Collection<UUID> ids -> [[id: id2, label: "second"], [id: id1, label: "first"]] }
        )

        then:
        verifyAll(result) {
            content*.id == [id1, id2]
            result.pageable == pageable
            !hasTotalSize()
        }
    }

    // --- JtsGeometrySerde tests ---

    @Unroll
    def "geometry serde rejects NaN and Infinity numbers in coordinates (#lon, #lat)"() {
        given:
        JsonNode pointNode = JsonNode.createObjectNode([
                type       : JsonNode.createStringNode("Point"),
                coordinates: JsonNode.createArrayNode([
                        JsonNode.createNumberNode(lon),
                        JsonNode.createNumberNode(lat)
                ])
        ])

        when:
        geometrySerde.deserializeFromNode(pointNode)

        then:
        def ex = thrown(SerdeException)
        ex.message.contains("finite")

        where:
        lon                      | lat
        Double.NaN               | 39.0d
        -105.0d                  | Double.NaN
        Double.POSITIVE_INFINITY | 39.0d
        -105.0d                  | Double.NEGATIVE_INFINITY
    }

    @Unroll
    def "geometry serde rejects coordinates outside WGS84 bounds (#lon, #lat)"() {
        given:
        JsonNode pointNode = JsonNode.createObjectNode([
                type       : JsonNode.createStringNode("Point"),
                coordinates: JsonNode.createArrayNode([
                        JsonNode.createNumberNode(lon),
                        JsonNode.createNumberNode(lat)
                ])
        ])
        Decoder decoder = Mock(Decoder) {
            decodeNode() >> pointNode
        }
        Deserializer.DecoderContext context = Mock(Deserializer.DecoderContext)

        when:
        geometrySerde.deserialize(decoder, context, Argument.of(Geometry))

        then:
        def ex = thrown(SerdeException)
        ex.message.contains("WGS84 bounds")

        where:
        lon     | lat
        181.0d  | 39.0d
        -181.0d | 39.0d
        -105.0d | -91.0d
        -105.0d | 91.0d
    }

    @Unroll
    def "geometry serde rejects null elements inside #jsonPayload"() {
        given:
        JsonNode node = objectMapper.readValue(jsonPayload, JsonNode)

        when:
        geometrySerde.deserializeFromNode(node)

        then:
        thrown(SerdeException)

        where:
        jsonPayload << [
                '{"type":"Point","coordinates":[null,39.0]}',
                '{"type":"Point","coordinates":[-105.0,null]}',
                '{"type":"Polygon","coordinates":[null]}',
                '{"type":"Polygon","coordinates":[[[-105.0,39.0],null,[-104.0,40.0],[-105.0,39.0]]]}'
        ]
    }

    def "geometry serde rejects polygons with more than 10000 vertices"() {
        given:
        List<JsonNode> ringPoints = (0..<10_001).collect { int i ->
            double angle = (2.0d * Math.PI * i) / 10_001.0d
            JsonNode.createArrayNode([
                    JsonNode.createNumberNode(-105.0d + Math.cos(angle) * 0.1d),
                    JsonNode.createNumberNode(39.0d + Math.sin(angle) * 0.1d)
            ])
        }
        JsonNode polygonNode = JsonNode.createObjectNode([
                type       : JsonNode.createStringNode("Polygon"),
                coordinates: JsonNode.createArrayNode([JsonNode.createArrayNode(ringPoints)])
        ])

        when:
        geometrySerde.deserializeFromNode(polygonNode)

        then:
        def ex = thrown(SerdeException)
        ex.message.contains("10000")
    }

    // --- SpatialMappingService tests ---

    @Unroll
    def "toPoint rejects invalid WGS84 coordinates (#lon, #lat)"() {
        when:
        spatialMappingService.toPoint(lon, lat)

        then:
        thrown(IllegalArgumentException)

        where:
        lon                      | lat
        Double.NaN               | 39.0d
        -105.0d                  | Double.NaN
        Double.POSITIVE_INFINITY | 39.0d
        -105.0d                  | Double.NEGATIVE_INFINITY
        -181.0d                  | 39.0d
        181.0d                   | 39.0d
        -105.0d                  | 91.0d
        -105.0d                  | -91.0d
    }

    @Unroll
    def "toPolygon rejects invalid WGS84 coordinates (#badLon, #badLat)"() {
        given:
        List<Coordinates> coords = [
                new Coordinates(0.0d, 0.0d),
                new Coordinates(1.0d, 0.0d),
                new Coordinates(badLon, badLat)
        ]

        when:
        spatialMappingService.toPolygon(coords)

        then:
        thrown(IllegalArgumentException)

        where:
        badLon                   | badLat
        Double.NaN               | 1.0d
        1.0d                     | Double.NaN
        Double.POSITIVE_INFINITY | 1.0d
        1.0d                     | Double.NEGATIVE_INFINITY
        -181.0d                  | 1.0d
        181.0d                   | 1.0d
        1.0d                     | 91.0d
        1.0d                     | -91.0d
    }

    @Unroll
    def "toPolygon rejects null coordinate entries and values (#coords)"() {
        when:
        spatialMappingService.toPolygon(coords)

        then:
        thrown(IllegalArgumentException)

        where:
        coords << [
                [new Coordinates(0.0d, 0.0d), null, new Coordinates(1.0d, 1.0d)],
                [new Coordinates(0.0d, 0.0d), new Coordinates(null, 0.0d), new Coordinates(1.0d, 1.0d)],
                [new Coordinates(0.0d, 0.0d), new Coordinates(1.0d, null), new Coordinates(1.0d, 1.0d)]
        ]
    }

    def "toPolygon rejects polygons with more than 10000 vertices"() {
        given:
        List<Coordinates> coords = (0..<10_001).collect { int i ->
            double angle = (2.0d * Math.PI * i) / 10_001.0d
            new Coordinates(Math.cos(angle), Math.sin(angle))
        }

        when:
        spatialMappingService.toPolygon(coords)

        then:
        def ex = thrown(IllegalArgumentException)
        ex.message.contains("10000")
    }

    // --- JtsPointConverter and JtsPolygonConverter type guard tests ---

    def "JtsPointConverter rejects WKB representing a Polygon"() {
        given:
        Polygon polygon = geometryFactory.createPolygon([
                new Coordinate(-105.0d, 39.0d),
                new Coordinate(-104.0d, 39.0d),
                new Coordinate(-104.0d, 40.0d),
                new Coordinate(-105.0d, 40.0d),
                new Coordinate(-105.0d, 39.0d)
        ] as Coordinate[])
        PGobject polygonWkb = polygonConverter.convertToPersistedValue(polygon, ConversionContext.DEFAULT)

        when:
        pointConverter.convertToEntityValue(polygonWkb, ConversionContext.DEFAULT)

        then:
        def ex = thrown(IllegalArgumentException)
        ex.message.contains("Expected Point geometry")
    }

    def "JtsPolygonConverter rejects Point values on write"() {
        given:
        Point point = geometryFactory.createPoint(new Coordinate(-105.0d, 39.0d))

        when:
        polygonConverter.convertToPersistedValue(point, ConversionContext.DEFAULT)

        then:
        def writeEx = thrown(IllegalArgumentException)
        writeEx.message.contains("Expected Polygon or MultiPolygon")
    }

    def "JtsPolygonConverter rejects Point WKB values on read"() {
        given:
        Point point = geometryFactory.createPoint(new Coordinate(-105.0d, 39.0d))
        PGobject pointWkb = pointConverter.convertToPersistedValue(point, ConversionContext.DEFAULT)

        when:
        polygonConverter.convertToEntityValue(pointWkb, ConversionContext.DEFAULT)

        then:
        def readEx = thrown(IllegalArgumentException)
        readEx.message.contains("Expected Polygon or MultiPolygon")
    }

    // --- Bean Validation tests ---

    @Unroll
    def "#requestType rejects invalid #field URL '#badUrl'"() {
        given:
        String websiteUrl = field == "websiteUrl" ? badUrl : "https://example.org"
        String logoUrl = field == "logoUrl" ? badUrl : null
        def request = requestType == "CreateOrganizationRequest"
                ? new CreateOrganizationRequest("Mutual Aid Group", websiteUrl, logoUrl, null, true)
                : new UpdateOrganizationRequest("Mutual Aid Group", websiteUrl, logoUrl, null, true)

        when:
        def violations = validator.validate(request)

        then:
        verifyAll {
            violations.size() == 1
            violations[0].propertyPath.toString() == field
        }

        where:
        [requestType, field, badUrl] << [
                ["CreateOrganizationRequest", "UpdateOrganizationRequest"],
                ["websiteUrl", "logoUrl"],
                ["http://example.org/logo.png", "HTTP://cdn.example.org/Logo.png", "javascript:alert(1)", "ftp://example.org/logo.png", "/relative/path"]
        ].combinations()
    }

    @Unroll
    def "#requestType normalizes blank URLs to null and accepts uppercase HTTPS scheme"() {
        given:
        def blankRequest = requestType == "CreateOrganizationRequest"
                ? new CreateOrganizationRequest("Mutual Aid Group", "   ", "   ", null, true)
                : new UpdateOrganizationRequest("Mutual Aid Group", "   ", "   ", null, true)
        def uppercaseRequest = requestType == "CreateOrganizationRequest"
                ? new CreateOrganizationRequest("Mutual Aid Group", "  HTTPS://Example.org  ", "  HTTPS://cdn.example.org/Logo.png  ", null, true)
                : new UpdateOrganizationRequest("Mutual Aid Group", "  HTTPS://Example.org  ", "  HTTPS://cdn.example.org/Logo.png  ", null, true)

        when:
        def blankViolations = validator.validate(blankRequest)
        def uppercaseViolations = validator.validate(uppercaseRequest)

        then:
        verifyAll {
            blankViolations.isEmpty()
            blankRequest.websiteUrl() == null
            blankRequest.logoUrl() == null
            uppercaseViolations.isEmpty()
            uppercaseRequest.websiteUrl() == "HTTPS://Example.org"
            uppercaseRequest.logoUrl() == "HTTPS://cdn.example.org/Logo.png"
        }

        where:
        requestType << ["CreateOrganizationRequest", "UpdateOrganizationRequest"]
    }

    @Unroll
    def "#requestType rejects endTime before startTime"() {
        given:
        OffsetDateTime start = OffsetDateTime.of(2026, 6, 15, 14, 0, 0, 0, ZoneOffset.UTC)
        OffsetDateTime end = start.minusHours(2)
        def request = requestType == "CreateShiftRequest"
                ? new CreateShiftRequest(UUID.randomUUID(), true, null, start, end, [])
                : new UpdateShiftRequest(true, null, start, end, [])

        when:
        def violations = validator.validate(request)

        then:
        verifyAll {
            violations.size() == 1
            violations[0].message == "Shift start time must be before end time."
        }

        where:
        requestType << ["CreateShiftRequest", "UpdateShiftRequest"]
    }

    // --- BoundaryIngestionService audit guard test ---

    def "BoundaryIngestionService rejects null actorUserId when AdministrativeRegionService is configured"() {
        given:
        AdministrativeRegionService regionService = Mock(AdministrativeRegionService)
        String geoJson = '''{
            "type": "Polygon",
            "coordinates": [[
                [-105.1, 39.7],
                [-104.9, 39.7],
                [-104.9, 39.8],
                [-105.1, 39.8],
                [-105.1, 39.7]
            ]]
        }'''
        StubHttpClient httpClient = new StubHttpClient(sendHandler: { HttpRequest req, HttpResponse.BodyHandler handler ->
            new StubHttpResponse<InputStream>(200, new ByteArrayInputStream(geoJson.getBytes(StandardCharsets.UTF_8)))
        })

        ObjectMapper mockFriendlyMapper = Mock(ObjectMapper) {
            readValue(_ as byte[], JsonNode) >> objectMapper.readValue(geoJson, JsonNode)
            writeValueAsString(_ as Geometry) >> geoJson
        }

        BoundaryIngestionService ingestionService = new BoundaryIngestionService(
                regionService,
                null,
                mockFriendlyMapper,
                geometrySerde,
                httpClient,
                "tigerweb.geo.census.gov",
                "/arcgis/rest/services/TIGERweb/"
        )
        UUID regionId = UUID.randomUUID()
        IngestBoundaryRequest request = new IngestBoundaryRequest(
                "https://tigerweb.geo.census.gov/arcgis/rest/services/TIGERweb/query",
                0.001d
        )

        when:
        ingestionService.ingestBoundary(regionId, request, null)

        then:
        def ex = thrown(IllegalArgumentException)
        ex.message.contains("actorUserId must not be null")
        0 * regionService.applyIngestedBoundary(*_)
    }

    // --- Validator null-input tests ---

    @Unroll
    def "ValidTimeRangeValidator accepts #caseLabel"() {
        given:
        ValidTimeRangeValidator rangeValidator = new ValidTimeRangeValidator()

        expect:
        rangeValidator.isValid(range, null)

        where:
        caseLabel                       | range
        "null range"                    | null
        "range with missing start time" | ([startTime: { null }, endTime: { OffsetDateTime.of(2026, 6, 15, 10, 0, 0, 0, ZoneOffset.UTC) }] as ShiftTimeRange)
        "range with missing end time"   | ([startTime: { OffsetDateTime.of(2026, 6, 15, 10, 0, 0, 0, ZoneOffset.UTC) }, endTime: { null }] as ShiftTimeRange)
    }

    def "ValidShiftLocationValidator accepts null ShiftLocation and checks context-null timezone rules"() {
        given:
        ValidShiftLocationValidator locationValidator = new ValidShiftLocationValidator()
        OffsetDateTime start = OffsetDateTime.of(2026, 6, 15, 10, 0, 0, 0, ZoneOffset.UTC)
        def virtualWithZone = new CreateShiftRequest(UUID.randomUUID(), true, null, start, start.plusHours(2), null, "America/Denver", null)
        def physicalWithZone = new CreateShiftRequest(UUID.randomUUID(), false, UUID.randomUUID(), start, start.plusHours(2), null, "America/Denver", null)

        expect:
        verifyAll {
            locationValidator.isValid(null, null)
            locationValidator.isValid(virtualWithZone, null)
            !locationValidator.isValid(physicalWithZone, null)
        }
    }

    @Unroll
    def "#requestType accepts and normalizes valid virtual shift timezone '#rawTimezone'"() {
        given:
        OffsetDateTime start = OffsetDateTime.of(2026, 6, 15, 10, 0, 0, 0, ZoneOffset.UTC)
        OffsetDateTime end = start.plusHours(2)
        def request = requestType == "CreateShiftRequest"
                ? new CreateShiftRequest(UUID.randomUUID(), true, null, start, end, null, rawTimezone, null)
                : new UpdateShiftRequest(true, null, start, end, null, rawTimezone, null)

        when:
        def violations = validator.validate(request)

        then:
        verifyAll {
            violations.isEmpty()
            request.timezone() == expectedTimezone
        }

        where:
        [requestType, tzCase] << [
                ["CreateShiftRequest", "UpdateShiftRequest"],
                [
                        [raw: "America/Denver", expected: "America/Denver"],
                        [raw: "  America/New_York  ", expected: "America/New_York"],
                        [raw: "UTC", expected: "UTC"],
                        [raw: "Etc/UTC", expected: "Etc/UTC"],
                        [raw: "   ", expected: null],
                        [raw: null, expected: null]
                ]
        ].combinations()
        rawTimezone = tzCase.raw
        expectedTimezone = tzCase.expected
    }

    @Unroll
    def "#requestType rejects invalid virtual shift timezone '#badTimezone'"() {
        given:
        OffsetDateTime start = OffsetDateTime.of(2026, 6, 15, 10, 0, 0, 0, ZoneOffset.UTC)
        OffsetDateTime end = start.plusHours(2)
        def request = requestType == "CreateShiftRequest"
                ? new CreateShiftRequest(UUID.randomUUID(), true, null, start, end, null, badTimezone, null)
                : new UpdateShiftRequest(true, null, start, end, null, badTimezone, null)

        when:
        def violations = validator.validate(request)

        then:
        verifyAll {
            !violations.isEmpty()
            violations.every { it.propertyPath.toString() == "timezone" }
        }

        where:
        [requestType, badTimezone] << [
                ["CreateShiftRequest", "UpdateShiftRequest"],
                ["Mars/Olympus", "Not/A_Zone", "+05:00", "Z", "EST", "America/Not_Real", "A" * 65]
        ].combinations()
    }

    @Unroll
    def "#requestType rejects timezone '#timezoneValue' on physical shift without masking location errors"() {
        given:
        OffsetDateTime start = OffsetDateTime.of(2026, 6, 15, 10, 0, 0, 0, ZoneOffset.UTC)
        OffsetDateTime end = start.plusHours(2)
        def requestWithLoc = requestType == "CreateShiftRequest"
                ? new CreateShiftRequest(UUID.randomUUID(), false, UUID.randomUUID(), start, end, null, timezoneValue, null)
                : new UpdateShiftRequest(false, UUID.randomUUID(), start, end, null, timezoneValue, null)
        def requestMissingLoc = requestType == "CreateShiftRequest"
                ? new CreateShiftRequest(UUID.randomUUID(), false, null, start, end, null, timezoneValue, null)
                : new UpdateShiftRequest(false, null, start, end, null, timezoneValue, null)

        when:
        def withLocViolations = validator.validate(requestWithLoc)
        def missingLocViolations = validator.validate(requestMissingLoc)

        then:
        verifyAll {
            withLocViolations.any {
                it.propertyPath.toString() == "timezone" &&
                        it.message == "Timezone can only be set for virtual shifts."
            }
            missingLocViolations.any {
                it.message == "A shift must have a location if it is not virtual, and must not have a location if it is virtual."
            }
        }

        where:
        [requestType, timezoneValue] << [
                ["CreateShiftRequest", "UpdateShiftRequest"],
                ["America/Denver", "Mars/Olympus"]
        ].combinations()
    }
}
