package lol.pbu.kaiju.project;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import lol.pbu.kaiju.location.Location;
import lol.pbu.kaiju.shared.Coordinates;
import org.locationtech.jts.geom.Point;

import java.util.List;
import java.util.UUID;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS;

@Serdeable
public record LocationScheduleView(
        UUID id,
        String name,
        String addressLine,
        String city,
        @Nullable String stateProvince,
        @Nullable String postalCode,
        String countryCode,
        @Nullable Coordinates coordinates,
        @Nullable String accessibilityNotes,
        @Nullable String timezone,
        @JsonInclude(ALWAYS)
        List<LocationShiftView> shifts
) {
    public LocationScheduleView {
        shifts = shifts != null ? shifts : List.of();
    }

    public static LocationScheduleView from(Location location, @Nullable List<LocationShiftView> shifts) {
        return new LocationScheduleView(
                location.id(),
                location.name(),
                location.addressLine(),
                location.city(),
                location.stateProvince(),
                location.postalCode(),
                location.countryCode(),
                toCoordinates(location.geom()),
                location.accessibilityNotes(),
                location.timezone(),
                shifts
        );
    }

    @Nullable
    private static Coordinates toCoordinates(@Nullable Point point) {
        if (point == null || point.isEmpty()) {
            return null;
        }
        return new Coordinates(point.getX(), point.getY());
    }
}
