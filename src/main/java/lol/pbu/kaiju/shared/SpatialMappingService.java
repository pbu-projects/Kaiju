package lol.pbu.kaiju.shared;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import jakarta.inject.Singleton;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.MultiPoint;
import org.locationtech.jts.geom.MultiPolygon;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.io.WKBWriter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.stream.Stream;

@Singleton
public class SpatialMappingService {

    public static final int MAX_VERTICES = 10_000;
    private static final String MIN_COORDINATES_MESSAGE = "A polygon requires at least 3 coordinates.";
    private static final String DEGENERATE_RING = "A polygon requires at least 3 vertices forming a closed ring.";
    private static final String MAX_VERTICES_PREFIX = "A polygon cannot exceed ";
    private static final String NULL_COORDINATES_MESSAGE = "Polygon coordinates must not contain null elements.";
    private static final String NON_FINITE_COORDINATE_MESSAGE = "Coordinate values must be finite numbers.";
    private static final String OUT_OF_BOUNDS_PREFIX = "Coordinate out of WGS84 bounds:";
    private static final List<String> VALIDATION_MESSAGE_PREFIXES = List.of(
            "A polygon requires ",
            MAX_VERTICES_PREFIX,
            NULL_COORDINATES_MESSAGE,
            NON_FINITE_COORDINATE_MESSAGE,
            OUT_OF_BOUNDS_PREFIX
    );

    private final GeometryFactory geometryFactory;

    public SpatialMappingService(GeometryFactory geometryFactory) {
        this.geometryFactory = geometryFactory;
    }

    public Point toPoint(Double longitude, Double latitude) {
        if (longitude == null || latitude == null) {
            return null;
        }
        validateCoordinate(longitude, latitude);
        return geometryFactory.createPoint(new Coordinate(longitude, latitude));
    }

    public Optional<byte[]> buildMultiPointWkb(@Nullable List<Point> points) {
        if (points == null || points.isEmpty() || points.stream().anyMatch(Objects::isNull)) {
            return Optional.empty();
        }
        MultiPoint multiPoint = geometryFactory.createMultiPoint(points.toArray(Point[]::new));
        return Optional.of(toSrid4326Wkb(multiPoint));
    }

    public Optional<byte[]> buildMultiPolygonWkb(@Nullable List<Geometry> geometries) {
        if (geometries == null || geometries.isEmpty() || !geometries.stream().allMatch(this::isValidPolygonInput)) {
            return Optional.empty();
        }
        Polygon[] polygons = geometries.stream()
                .flatMap(SpatialMappingService::extractPolygons)
                .toArray(Polygon[]::new);
        if (polygons.length == 0) {
            return Optional.empty();
        }
        // Do not call isValid() on the combined MultiPolygon: separate project boundaries can overlap.
        MultiPolygon multiPolygon = geometryFactory.createMultiPolygon(polygons);
        return Optional.of(toSrid4326Wkb(multiPolygon));
    }

    private byte[] toSrid4326Wkb(Geometry geometry) {
        geometry.setSRID(4326);
        WKBWriter writer = new WKBWriter(2, true);
        return writer.write(geometry);
    }

    private boolean isValidPolygonInput(@Nullable Geometry geom) {
        if (geom == null || geom.isEmpty() || (!(geom instanceof Polygon) && !(geom instanceof MultiPolygon))) {
            return false;
        }
        boolean allCoordsValid = Arrays.stream(geom.getCoordinates()).allMatch(this::isValidWgs84Coordinate);
        return allCoordsValid && geom.isValid();
    }

    private static Stream<Polygon> extractPolygons(Geometry geom) {
        if (geom instanceof Polygon polygon) {
            return Stream.of(polygon);
        }
        MultiPolygon multiPolygon = (MultiPolygon) geom;
        return IntStream.range(0, multiPolygon.getNumGeometries())
                .mapToObj(i -> (Polygon) multiPolygon.getGeometryN(i));
    }

    private boolean isValidWgs84Coordinate(@Nullable Coordinate coord) {
        return coord != null
                && Double.isFinite(coord.x)
                && Double.isFinite(coord.y)
                && isWithinWgs84Bounds(coord.x, coord.y);
    }

    public Polygon toPolygon(List<Coordinates> coordinates) {
        if (coordinates == null || coordinates.size() < 3) {
            throw new IllegalArgumentException(MIN_COORDINATES_MESSAGE);
        }
        if (coordinates.size() > MAX_VERTICES) {
            throw new IllegalArgumentException(MAX_VERTICES_PREFIX + MAX_VERTICES + " vertices.");
        }
        List<Coordinate> coords = new ArrayList<>(coordinates.stream()
                .map(this::toValidatedCoordinate)
                .toList());
        // Ensure polygon ring closure
        Coordinate first = coords.get(0);
        Coordinate last = coords.get(coords.size() - 1);
        if (!first.equals2D(last)) {
            coords.add(new Coordinate(first.x, first.y));
        }
        if (coords.size() < 4) {
            throw new IllegalArgumentException(DEGENERATE_RING);
        }
        LinearRing ring = geometryFactory.createLinearRing(coords.toArray(new Coordinate[0]));
        return geometryFactory.createPolygon(ring);
    }

    public static void requireValidPolygon(@Nullable Geometry geometry, @NonNull String invalidGeometryMessage) {
        Objects.requireNonNull(invalidGeometryMessage, "invalidGeometryMessage must not be null");
        if (geometry == null) {
            return;
        }
        if (geometry instanceof Polygon polygon && polygon.getExteriorRing().getNumPoints() < 4) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, DEGENERATE_RING);
        }
        if (!geometry.isValid()) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, invalidGeometryMessage);
        }
    }

    public static boolean isValidationMessage(@Nullable String message) {
        return message != null && VALIDATION_MESSAGE_PREFIXES.stream().anyMatch(message::startsWith);
    }

    public Polygon toValidPolygon(@Nullable List<Coordinates> coordinates, @NonNull String invalidGeometryMessage) {
        Objects.requireNonNull(invalidGeometryMessage, "invalidGeometryMessage must not be null");
        if (coordinates == null || coordinates.size() < 3) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, MIN_COORDINATES_MESSAGE);
        }
        Polygon polygon;
        try {
            polygon = toPolygon(coordinates);
        } catch (IllegalArgumentException e) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        requireValidPolygon(polygon, invalidGeometryMessage);
        return polygon;
    }

    private Coordinate toValidatedCoordinate(Coordinates coordinate) {
        if (coordinate == null || coordinate.longitude() == null || coordinate.latitude() == null) {
            throw new IllegalArgumentException(NULL_COORDINATES_MESSAGE);
        }
        validateCoordinate(coordinate.longitude(), coordinate.latitude());
        return new Coordinate(coordinate.longitude(), coordinate.latitude());
    }

    private void validateCoordinate(double longitude, double latitude) {
        if (!Double.isFinite(longitude) || !Double.isFinite(latitude)) {
            throw new IllegalArgumentException(NON_FINITE_COORDINATE_MESSAGE);
        }
        if (!isWithinWgs84Bounds(longitude, latitude)) {
            throw new IllegalArgumentException(
                    OUT_OF_BOUNDS_PREFIX + " longitude must be in [-180, 180] and latitude in [-90, 90]."
            );
        }
    }

    private static boolean isWithinWgs84Bounds(double longitude, double latitude) {
        return longitude >= -180.0 && longitude <= 180.0 && latitude >= -90.0 && latitude <= 90.0;
    }
}
