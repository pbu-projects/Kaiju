package lol.pbu.kaiju.shared;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import jakarta.inject.Singleton;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Singleton
public class SpatialMappingService {

    public static final int MAX_VERTICES = 10_000;
    private static final String MIN_COORDINATES_MESSAGE = "A polygon requires at least 3 coordinates.";
    private static final String DEGENERATE_RING = "A polygon requires at least 3 vertices forming a closed ring.";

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

    public Polygon toPolygon(List<Coordinates> coordinates) {
        if (coordinates == null || coordinates.size() < 3) {
            throw new IllegalArgumentException(MIN_COORDINATES_MESSAGE);
        }
        if (coordinates.size() > MAX_VERTICES) {
            throw new IllegalArgumentException("A polygon cannot exceed " + MAX_VERTICES + " vertices.");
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
        LinearRing ring = geometryFactory.createLinearRing(coords.toArray(new Coordinate[0]));
        return geometryFactory.createPolygon(ring);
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
        if (polygon.getExteriorRing().getNumPoints() < 4) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, DEGENERATE_RING);
        }
        if (!polygon.isValid()) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, invalidGeometryMessage);
        }
        return polygon;
    }

    private Coordinate toValidatedCoordinate(Coordinates coordinate) {
        if (coordinate == null || coordinate.longitude() == null || coordinate.latitude() == null) {
            throw new IllegalArgumentException("Polygon coordinates must not contain null elements.");
        }
        validateCoordinate(coordinate.longitude(), coordinate.latitude());
        return new Coordinate(coordinate.longitude(), coordinate.latitude());
    }

    private void validateCoordinate(double longitude, double latitude) {
        if (!Double.isFinite(longitude) || !Double.isFinite(latitude)) {
            throw new IllegalArgumentException("Coordinate values must be finite numbers.");
        }
        if (longitude < -180.0 || longitude > 180.0 || latitude < -90.0 || latitude > 90.0) {
            throw new IllegalArgumentException(
                    "Coordinate out of WGS84 bounds: longitude must be in [-180, 180] and latitude in [-90, 90]."
            );
        }
    }
}
