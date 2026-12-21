package lol.pbu.kaiju.region;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

import java.util.UUID;

/**
 * Public summary of an active regional specialist assigned to an administrative region.
 */
@Introspected
@Serdeable
public record RegionSpecialist(
        UUID userId,
        RegionUserRole regionRole,
        UUID regionId,
        String regionName,
        @Nullable Integer regionLevel,
        double distanceMeters
) {
}
