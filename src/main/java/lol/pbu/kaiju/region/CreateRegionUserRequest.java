package lol.pbu.kaiju.region;

import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

@Serdeable
public record CreateRegionUserRequest(
        @NotNull(message = "User ID is required.")
        UUID userId,

        @NotNull(message = "Region ID is required.")
        UUID regionId,

        @NotNull(message = "Region user role is required.")
        RegionUserRole role
) {}
