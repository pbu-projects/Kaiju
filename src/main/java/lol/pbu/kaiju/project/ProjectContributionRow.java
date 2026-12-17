package lol.pbu.kaiju.project;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

import java.util.UUID;

@Serdeable
public record ProjectContributionRow(
        UUID id,
        UUID projectId,
        ContributionType contributionType,
        AvailabilityUnit availabilityUnit,
        @Nullable String title,
        @Nullable String description
) {
    public ProjectContributionView toView() {
        return new ProjectContributionView(
                id,
                contributionType,
                availabilityUnit,
                title,
                description
        );
    }
}
