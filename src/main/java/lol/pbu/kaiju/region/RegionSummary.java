package lol.pbu.kaiju.region;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.serde.annotation.Serdeable;
import org.jspecify.annotations.Nullable;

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
        @Nullable String timeZone,
        @Nullable String geoid
) {
}
