package lol.pbu.kaiju.region;

import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotNull;

@Serdeable
public record UpdateRegionUserRequest(
        @NotNull(message = "Region user role is required.")
        RegionUserRole role
) {}
