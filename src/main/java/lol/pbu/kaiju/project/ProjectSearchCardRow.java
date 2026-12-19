package lol.pbu.kaiju.project;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

import java.time.OffsetDateTime;
import java.util.UUID;

@Serdeable
public record ProjectSearchCardRow(
        UUID projectId,
        String projectTitle,
        @Nullable String slug,
        @Nullable String imageUrl,
        UUID organizationId,
        String organizationName,
        @Nullable String organizationWebsiteUrl,
        @Nullable String organizationLogoUrl,
        @Nullable UUID locationId,
        @Nullable String locationName,
        @Nullable String locationCity,
        @Nullable String locationTimezone,
        @Nullable UUID nextShiftId,
        @Nullable OffsetDateTime nextShiftStart,
        @Nullable OffsetDateTime nextShiftEnd,
        @Nullable Integer nextShiftCapacity,
        @Nullable Integer minAge,
        @Nullable Integer maxGroupSize,
        @Nullable PhysicalDemand physicalDemand,
        @Nullable Double distanceMeters,
        @Nullable Double latitude,
        @Nullable Double longitude
) {
}
