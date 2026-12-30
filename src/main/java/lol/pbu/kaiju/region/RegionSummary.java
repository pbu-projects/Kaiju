package lol.pbu.kaiju.region;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.serde.annotation.Serdeable;
import lol.pbu.kaiju.shared.Text;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.UUID;

/**
 * Lightweight administrative region summary without boundary geometry.
 */
@Introspected
@Serdeable
public record RegionSummary(
        UUID id,
        String name,
        @Nullable UUID parentRegionId,
        @Nullable Integer level,
        @Nullable String countryCode,
        @Nullable String stateCode,
        @Nullable String subdivisionCode,
        @Nullable String timeZone,
        @Nullable String geoid
) {
    @SuppressWarnings("java:S107")
    public RegionSummary(
            UUID id,
            String name,
            @Nullable UUID parentRegionId,
            @Nullable Integer level,
            @Nullable String countryCode,
            @Nullable String stateCode,
            @Nullable String timeZone,
            @Nullable String geoid
    ) {
        this(
                id,
                name,
                parentRegionId,
                level,
                countryCode,
                stateCode,
                formatSubdivisionCode(countryCode, stateCode),
                timeZone,
                geoid
        );
    }

    public static @Nullable String formatSubdivisionCode(
            @Nullable String countryCode,
            @Nullable String stateCode
    ) {
        String normalizedState = Text.normalize(stateCode);
        if (normalizedState == null) {
            return null;
        }
        String upperState = normalizedState.toUpperCase(Locale.ROOT);
        String normalizedCountry = Text.normalize(countryCode);
        if (normalizedCountry == null) {
            return upperState;
        }
        String upperCountry = normalizedCountry.toUpperCase(Locale.ROOT);
        String prefix = upperCountry + "-";
        return upperState.startsWith(prefix) ? upperState : prefix + upperState;
    }
}
