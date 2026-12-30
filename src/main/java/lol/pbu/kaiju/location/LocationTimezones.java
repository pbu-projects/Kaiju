package lol.pbu.kaiju.location;

import io.micronaut.data.jdbc.runtime.JdbcOperations;
import lol.pbu.kaiju.shared.Text;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.locationtech.jts.geom.Point;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Resolves location timezones from map boundary intersections with an optional fallback.
 */
public final class LocationTimezones {

    private static final String BATCH_TIMEZONE_SQL = """
            WITH pts AS (
                SELECT idx, ST_SetSRID(ST_MakePoint(lon, lat), 4326) AS pt
                FROM UNNEST(?::float8[], ?::float8[]) WITH ORDINALITY AS t(lon, lat, idx)
            )
            SELECT pts.idx, tz.tzid
            FROM pts
            LEFT JOIN LATERAL (
                SELECT tb.tzid
                FROM timezone_boundaries tb
                WHERE ST_Intersects(tb.geom, pts.pt)
                ORDER BY ST_Area(tb.geom::geography) ASC, tb.tzid ASC
                LIMIT 1
            ) tz ON TRUE
            """;

    private LocationTimezones() {
    }

    @Nullable
    public static String normalizeTimezone(@Nullable String timezone) {
        return Text.normalize(timezone);
    }

    @Nullable
    public static String resolveTimezone(
            LocationRepository locationRepository,
            @Nullable Point point,
            @Nullable String fallbackTimezone
    ) {
        String normalizedFallback = normalizeTimezone(fallbackTimezone);
        if (point == null) {
            return normalizedFallback;
        }
        return locationRepository.findTimezoneByPoint(point)
                .orElse(normalizedFallback);
    }

    @NonNull
    public static List<Location> resolveNewLocations(
            @NonNull JdbcOperations jdbcOperations,
            @NonNull List<Location> locations
    ) {
        if (locations.isEmpty() || locations.stream().noneMatch(loc -> loc.id() == null)) {
            return locations;
        }
        List<CoordinateKey> uniqueCoordinates = locations.stream()
                .filter(loc -> loc.id() == null)
                .map(LocationTimezones::toCoordinateKey)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<CoordinateKey, String> resolvedTimezones = uniqueCoordinates.isEmpty()
                ? Map.of()
                : lookupTimezonesByPoints(jdbcOperations, uniqueCoordinates);
        return locations.stream()
                .map(loc -> applyResolvedTimezone(loc, resolvedTimezones))
                .toList();
    }

    @Nullable
    private static CoordinateKey toCoordinateKey(Location location) {
        Point point = location.geom();
        if (point == null || !Double.isFinite(point.getX()) || !Double.isFinite(point.getY())) {
            return null;
        }
        return new CoordinateKey(point.getX(), point.getY());
    }

    private static Location applyResolvedTimezone(Location location, Map<CoordinateKey, String> resolvedTimezones) {
        if (location.id() != null) {
            return location;
        }
        CoordinateKey key = toCoordinateKey(location);
        String matched = key != null ? resolvedTimezones.get(key) : null;
        String timezone = matched != null ? matched : normalizeTimezone(location.timezone());
        return location.withTimezone(timezone);
    }

    private static Map<CoordinateKey, String> lookupTimezonesByPoints(
            JdbcOperations jdbcOperations,
            List<CoordinateKey> coordinates
    ) {
        Double[] longitudes = coordinates.stream().map(CoordinateKey::lon).toArray(Double[]::new);
        Double[] latitudes = coordinates.stream().map(CoordinateKey::lat).toArray(Double[]::new);
        Map<CoordinateKey, String> matches = new HashMap<>();
        jdbcOperations.execute(connection -> {
            Array lonArray = connection.createArrayOf("float8", longitudes);
            Array latArray = null;
            try {
                latArray = connection.createArrayOf("float8", latitudes);
                try (PreparedStatement stmt = connection.prepareStatement(BATCH_TIMEZONE_SQL)) {
                    stmt.setArray(1, lonArray);
                    stmt.setArray(2, latArray);
                    matches.putAll(readTimezoneMatches(stmt, coordinates));
                    return matches;
                }
            } finally {
                freeArrays(latArray, lonArray);
            }
        });
        return matches;
    }

    private static Map<CoordinateKey, String> readTimezoneMatches(
            PreparedStatement stmt,
            List<CoordinateKey> coordinates
    ) throws SQLException {
        Map<CoordinateKey, String> matches = new HashMap<>();
        try (ResultSet rs = stmt.executeQuery()) {
            while (rs.next()) {
                long idx = rs.getLong(1);
                String tzid = rs.getString(2);
                if (idx >= 1 && idx <= coordinates.size() && tzid != null && !tzid.isBlank()) {
                    matches.put(coordinates.get(Math.toIntExact(idx) - 1), tzid);
                }
            }
        }
        return matches;
    }

    private static void freeArrays(@Nullable Array latArray, Array lonArray) throws SQLException {
        try {
            if (latArray != null) {
                latArray.free();
            }
        } finally {
            lonArray.free();
        }
    }

    private record CoordinateKey(double lon, double lat) {
    }
}
