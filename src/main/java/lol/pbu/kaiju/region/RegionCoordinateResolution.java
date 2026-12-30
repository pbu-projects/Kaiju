package lol.pbu.kaiju.region;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.serde.annotation.Serdeable;
import org.jspecify.annotations.Nullable;

@Introspected
@Serdeable
public record RegionCoordinateResolution(
        @Nullable String state,
        @Nullable String county,
        @Nullable String city,
        @Nullable String timeZone,
        @Nullable String countryCode,
        @Nullable String subdivisionName,
        @Nullable String subdivisionCode,
        @Nullable String level2Name,
        @Nullable String localityName
) {
    public RegionCoordinateResolution(
            @Nullable String state,
            @Nullable String county,
            @Nullable String city,
            @Nullable String timeZone
    ) {
        this(state, county, city, timeZone, null, null, null, null, null);
    }
}
