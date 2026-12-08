package lol.pbu.kaiju.dto;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lol.pbu.kaiju.domain.Location;
import lol.pbu.kaiju.model.AvailabilityUnit;
import lol.pbu.kaiju.model.ContributionType;

@Serdeable
public record ProjectContributionRequest(
        @NotNull(message = "Contribution type is required.")
        ContributionType contributionType,

        @Nullable
        AvailabilityUnit availabilityUnit,

        @Nullable
        @Size(max = 150, message = "Contribution title must be at most 150 characters.")
        String title,

        @Nullable
        @Size(max = 2000, message = "Contribution description must be at most 2000 characters.")
        String description
) {
    public ProjectContributionRequest {
        if (availabilityUnit == null) {
            availabilityUnit = AvailabilityUnit.SPOT;
        }
        title = Location.normalizeText(title);
        description = Location.normalizeText(description);
    }

    public ProjectContributionRequest(
            ContributionType contributionType,
            @Nullable AvailabilityUnit availabilityUnit,
            @Nullable String title
    ) {
        this(contributionType, availabilityUnit, title, null);
    }

    public ProjectContributionRequest(ContributionType contributionType) {
        this(contributionType, AvailabilityUnit.SPOT, null, null);
    }
}
