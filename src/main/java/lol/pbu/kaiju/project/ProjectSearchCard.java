package lol.pbu.kaiju.project;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import lol.pbu.kaiju.organization.OrganizationSummary;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS;
import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;

@Serdeable
public record ProjectSearchCard(
        UUID projectId,
        String projectTitle,
        @Nullable String slug,
        @Nullable String imageUrl,
        OrganizationSummary organization,
        @Nullable UUID locationId,
        @Nullable String locationName,
        @Nullable String locationCity,
        @Nullable String locationTimezone,
        @Nullable UUID nextShiftId,
        @Nullable OffsetDateTime nextShiftStart,
        @Nullable OffsetDateTime nextShiftEnd,
        @Nullable Integer nextShiftCapacity,
        @Nullable Integer remainingSpots,
        @Nullable Integer minAge,
        @Nullable Integer maxGroupSize,
        @Nullable PhysicalDemand physicalDemand,
        @JsonInclude(ALWAYS) List<ProjectContributionView> contributions,
        int totalLocationCount,
        int upcomingShiftCount,
        @Nullable @JsonInclude(NON_NULL) Double distanceMeters,
        @Nullable @JsonInclude(NON_NULL) Double latitude,
        @Nullable @JsonInclude(NON_NULL) Double longitude
) {
    public ProjectSearchCard {
        contributions = contributions != null ? contributions : List.of();
    }

    public ProjectSearchCard withoutCoordinates() {
        return new ProjectSearchCard(
                projectId,
                projectTitle,
                slug,
                imageUrl,
                organization,
                locationId,
                locationName,
                locationCity,
                locationTimezone,
                nextShiftId,
                nextShiftStart,
                nextShiftEnd,
                nextShiftCapacity,
                remainingSpots,
                minAge,
                maxGroupSize,
                physicalDemand,
                contributions,
                totalLocationCount,
                upcomingShiftCount,
                distanceMeters,
                null,
                null
        );
    }
}
