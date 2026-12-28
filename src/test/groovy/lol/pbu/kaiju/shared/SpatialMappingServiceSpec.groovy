package lol.pbu.kaiju.shared

import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.MultiPolygon
import org.locationtech.jts.geom.Polygon
import org.locationtech.jts.geom.PrecisionModel
import org.locationtech.jts.io.WKBReader
import spock.lang.Specification
import spock.lang.Unroll

class SpatialMappingServiceSpec extends Specification {

    GeometryFactory geometryFactory = new GeometryFactory(new PrecisionModel(), 4326)
    SpatialMappingService service = new SpatialMappingService(geometryFactory)

    def "toPoint returns null when coordinates are null"() {
        expect:
        verifyAll {
            service.toPoint(null, null) == null
            service.toPoint(10.0, null) == null
            service.toPoint(null, 20.0) == null
        }
    }

    def "toPoint creates JTS point with correct coordinates and srid"() {
        when:
        def point = service.toPoint(-104.9903, 39.7392)

        then:
        verifyAll(point) {
            it != null
            x == -104.9903
            y == 39.7392
            getSRID() == 4326
        }
    }

    @Unroll
    def "toPolygon throws exception when coordinates are #caseLabel"(String caseLabel, List<Coordinates> coords) {
        when:
        service.toPolygon(coords)

        then:
        thrown(IllegalArgumentException)

        where:
        caseLabel      | coords
        "null"         | null
        "fewer than 3" | [new Coordinates(0.0, 0.0), new Coordinates(1.0, 1.0)]
    }

    def "toPolygon automatically closes open ring"() {
        given:
        def coords = [
                new Coordinates(0.0, 0.0),
                new Coordinates(1.0, 0.0),
                new Coordinates(1.0, 1.0)
        ]

        when:
        def polygon = service.toPolygon(coords)

        then:
        verifyAll(polygon) {
            it != null
            coordinates.length == 4
            coordinates[0].x == 0.0
            coordinates[0].y == 0.0
            coordinates[3].x == 0.0
            coordinates[3].y == 0.0
            getSRID() == 4326
        }
    }

    def "toPolygon does not duplicate closing coordinate if already closed"() {
        given:
        def coords = [
                new Coordinates(0.0, 0.0),
                new Coordinates(1.0, 0.0),
                new Coordinates(1.0, 1.0),
                new Coordinates(0.0, 0.0)
        ]

        when:
        def polygon = service.toPolygon(coords)

        then:
        verifyAll(polygon) {
            it != null
            coordinates.length == 4
            coordinates[0].equals2D(coordinates[3])
        }
    }

    @Unroll
    def "toValidPolygon returns valid JTS Polygon with SRID 4326 for #caseLabel"(
            String caseLabel,
            List<Coordinates> coords,
            int expectedPoints
    ) {
        when:
        Polygon polygon = service.toValidPolygon(coords, "Geometry is invalid")

        then:
        verifyAll(polygon) {
            it != null
            valid
            SRID == 4326
            exteriorRing.numPoints == expectedPoints
        }

        where:
        caseLabel             | coords                                                                                                                                  | expectedPoints
        "valid open triangle" | [new Coordinates(0.0, 0.0), new Coordinates(1.0, 0.0), new Coordinates(0.5, 1.0)]                                                       | 4
        "valid closed square" | [new Coordinates(0.0, 0.0), new Coordinates(1.0, 0.0), new Coordinates(1.0, 1.0), new Coordinates(0.0, 1.0), new Coordinates(0.0, 0.0)] | 5
    }

    @Unroll
    def "toValidPolygon rejects #caseLabel with 400 BAD_REQUEST"(
            String caseLabel,
            List<Coordinates> coords,
            String expectedMessage
    ) {
        when:
        service.toValidPolygon(coords, "Geometry is invalid")

        then:
        HttpStatusException e = thrown(HttpStatusException)
        verifyAll(e) {
            status == HttpStatus.BAD_REQUEST
            message == expectedMessage
        }

        where:
        caseLabel                  | coords                                                                                                                            | expectedMessage
        "null list"                | null                                                                                                                              | "A polygon requires at least 3 coordinates."
        "fewer than 3 points"      | [new Coordinates(0.0, 0.0), new Coordinates(1.0, 1.0)]                                                                            | "A polygon requires at least 3 coordinates."
        "null element"             | [new Coordinates(0.0, 0.0), null, new Coordinates(1.0, 1.0)]                                                                      | "Polygon coordinates must not contain null elements."
        "fractional out of bounds" | [new Coordinates(180.5, 0.0), new Coordinates(1.0, 0.0), new Coordinates(1.0, 1.0)]                                               | "Coordinate out of WGS84 bounds: longitude must be in [-180, 180] and latitude in [-90, 90]."
        "NaN coordinate"           | [new Coordinates(Double.NaN, 0.0), new Coordinates(1.0, 0.0), new Coordinates(1.0, 1.0)]                                          | "Coordinate values must be finite numbers."
        "more than 10000 vertices" | (0..<10_001).collect { int i -> new Coordinates(Math.cos(2.0 * Math.PI * i / 10_001.0), Math.sin(2.0 * Math.PI * i / 10_001.0)) } | "A polygon cannot exceed 10000 vertices."
        "closed 3-point ring"      | [new Coordinates(0.0, 0.0), new Coordinates(1.0, 1.0), new Coordinates(0.0, 0.0)]                                                 | "A polygon requires at least 3 vertices forming a closed ring."
        "3 identical points"       | [new Coordinates(0.0, 0.0), new Coordinates(0.0, 0.0), new Coordinates(0.0, 0.0)]                                                 | "A polygon requires at least 3 vertices forming a closed ring."
    }

    @Unroll
    def "toValidPolygon rejects #caseLabel with 422 UNPROCESSABLE_ENTITY"(String caseLabel, List<Coordinates> coords) {
        given:
        String invalidGeometryMessage = "Custom invalid geometry message"

        when:
        service.toValidPolygon(coords, invalidGeometryMessage)

        then:
        HttpStatusException e = thrown(HttpStatusException)
        verifyAll(e) {
            status == HttpStatus.UNPROCESSABLE_ENTITY
            message == invalidGeometryMessage
        }

        where:
        caseLabel                         | coords
        "self-intersecting bowtie"        | [new Coordinates(0.0, 0.0), new Coordinates(1.0, 1.0), new Coordinates(1.0, 0.0), new Coordinates(0.0, 1.0)]
        "collinear triangle"              | [new Coordinates(0.0, 0.0), new Coordinates(1.0, 1.0), new Coordinates(2.0, 2.0)]
        "4-point collapsed repeated ring" | [new Coordinates(0.0, 0.0), new Coordinates(1.0, 0.0), new Coordinates(1.0, 0.0), new Coordinates(0.0, 0.0)]
    }

    @Unroll
    def "toPolygon rejects #caseLabel with IllegalArgumentException"(String caseLabel, List<Coordinates> coords) {
        when:
        service.toPolygon(coords)

        then:
        IllegalArgumentException e = thrown(IllegalArgumentException)
        e.message == "A polygon requires at least 3 vertices forming a closed ring."

        where:
        caseLabel             | coords
        "closed 3-point ring" | [new Coordinates(0.0, 0.0), new Coordinates(1.0, 1.0), new Coordinates(0.0, 0.0)]
        "3 identical points"  | [new Coordinates(0.0, 0.0), new Coordinates(0.0, 0.0), new Coordinates(0.0, 0.0)]
    }

    def "requireValidPolygon accepts null and valid polygon, and rejects invalid geometries"() {
        given:
        Polygon validPolygon = service.toPolygon([
                new Coordinates(0.0, 0.0),
                new Coordinates(1.0, 0.0),
                new Coordinates(0.5, 1.0)
        ])
        Polygon bowtiePolygon = service.toPolygon([
                new Coordinates(0.0, 0.0),
                new Coordinates(1.0, 1.0),
                new Coordinates(1.0, 0.0),
                new Coordinates(0.0, 1.0)
        ])
        Polygon degeneratePolygon = geometryFactory.createPolygon([
                new Coordinate(0.0, 0.0),
                new Coordinate(1.0, 1.0),
                new Coordinate(0.0, 0.0)
        ] as Coordinate[])

        when:
        SpatialMappingService.requireValidPolygon(null, "Geometry is invalid")
        SpatialMappingService.requireValidPolygon(validPolygon, "Geometry is invalid")

        then:
        noExceptionThrown()

        when:
        SpatialMappingService.requireValidPolygon(degeneratePolygon, "Geometry is invalid")

        then:
        HttpStatusException badEx = thrown(HttpStatusException)
        verifyAll(badEx) {
            status == HttpStatus.BAD_REQUEST
            message == "A polygon requires at least 3 vertices forming a closed ring."
        }

        when:
        SpatialMappingService.requireValidPolygon(bowtiePolygon, "Custom invalid message")

        then:
        HttpStatusException unprocessableEx = thrown(HttpStatusException)
        verifyAll(unprocessableEx) {
            status == HttpStatus.UNPROCESSABLE_ENTITY
            message == "Custom invalid message"
        }
    }

    @Unroll
    def "isValidationMessage returns #expected for '#message'"(String message, boolean expected) {
        expect:
        SpatialMappingService.isValidationMessage(message) == expected

        where:
        message                                                                                          | expected
        "A polygon requires at least 3 coordinates."                                                     | true
        "A polygon requires at least 3 vertices forming a closed ring."                                  | true
        "A polygon cannot exceed 10000 vertices."                                                        | true
        "Polygon coordinates must not contain null elements."                                            | true
        "Coordinate values must be finite numbers."                                                      | true
        "Coordinate out of WGS84 bounds: longitude must be in [-180, 180] and latitude in [-90, 90]."   | true
        null                                                                                             | false
        ""                                                                                               | false
        "   "                                                                                            | false
        "Unexpected internal failure"                                                                    | false
    }

    @Unroll
    def "buildMultiPolygonWkb returns empty for #caseLabel"(String caseLabel) {
        given: "invalid or empty geometry list matching #caseLabel"
        List<Geometry> geometries = switch (caseLabel) {
            case "null list" -> null
            case "empty list" -> []
            case "list containing null element" -> [null]
            case "empty polygon" -> [geometryFactory.createPolygon()]
            case "non-polygon point geometry" -> [geometryFactory.createPoint(new Coordinate(-104.9, 39.7))]
            case "non-polygon line geometry" -> [geometryFactory.createLineString([new Coordinate(0.0, 0.0), new Coordinate(1.0, 1.0)] as Coordinate[])]
            case "invalid bowtie polygon" -> [service.toPolygon([new Coordinates(0.0, 0.0), new Coordinates(1.0, 1.0), new Coordinates(1.0, 0.0), new Coordinates(0.0, 1.0)])]
            case "out-of-bounds longitude > 180" -> [geometryFactory.createPolygon([new Coordinate(181.0, 0.0), new Coordinate(182.0, 0.0), new Coordinate(182.0, 1.0), new Coordinate(181.0, 0.0)] as Coordinate[])]
            case "out-of-bounds latitude < -90" -> [geometryFactory.createPolygon([new Coordinate(0.0, -91.0), new Coordinate(1.0, -91.0), new Coordinate(1.0, -90.0), new Coordinate(0.0, -91.0)] as Coordinate[])]
            case "non-finite NaN coordinate" -> [geometryFactory.createPolygon([new Coordinate(0.0, 0.0), new Coordinate(Double.NaN, 0.0), new Coordinate(1.0, 1.0), new Coordinate(0.0, 0.0)] as Coordinate[])]
            case "empty MultiPolygon" -> [geometryFactory.createMultiPolygon()]
            default -> [
                    service.toPolygon([new Coordinates(0.0, 0.0), new Coordinates(1.0, 0.0), new Coordinates(0.5, 1.0)]),
                    service.toPolygon([new Coordinates(0.0, 0.0), new Coordinates(1.0, 1.0), new Coordinates(1.0, 0.0), new Coordinates(0.0, 1.0)])
            ]
        }

        expect:
        service.buildMultiPolygonWkb(geometries).isEmpty()

        where:
        caseLabel << [
                "null list",
                "empty list",
                "list containing null element",
                "empty polygon",
                "non-polygon point geometry",
                "non-polygon line geometry",
                "invalid bowtie polygon",
                "out-of-bounds longitude > 180",
                "out-of-bounds latitude < -90",
                "non-finite NaN coordinate",
                "empty MultiPolygon",
                "valid plus invalid polygon"
        ]
    }

    def "buildMultiPolygonWkb flattens polygons, MultiPolygons, and overlapping valid polygons with SRID 4326"() {
        given: "two overlapping valid polygons and a valid MultiPolygon"
        Polygon zoneA = service.toPolygon([
                new Coordinates(-105.0, 39.7),
                new Coordinates(-104.9, 39.7),
                new Coordinates(-104.9, 39.8),
                new Coordinates(-105.0, 39.8)
        ])
        Polygon zoneB = service.toPolygon([
                new Coordinates(-104.95, 39.72),
                new Coordinates(-104.85, 39.72),
                new Coordinates(-104.85, 39.82),
                new Coordinates(-104.95, 39.82)
        ])
        Polygon partC = service.toPolygon([
                new Coordinates(-104.8, 39.7),
                new Coordinates(-104.7, 39.7),
                new Coordinates(-104.7, 39.8),
                new Coordinates(-104.8, 39.8)
        ])
        MultiPolygon multi = geometryFactory.createMultiPolygon([partC] as Polygon[])

        when: "encoding to MultiPolygon WKB"
        Optional<byte[]> wkbOpt = service.buildMultiPolygonWkb([zoneA, zoneB, multi])

        then: "WKB is present with SRID 4326 and 3 component polygons"
        assert wkbOpt.isPresent()
        Geometry parsed = new WKBReader(geometryFactory).read(wkbOpt.get())
        verifyAll {
            parsed instanceof MultiPolygon
            parsed.SRID == 4326
            parsed.numGeometries == 3
        }
    }
}
