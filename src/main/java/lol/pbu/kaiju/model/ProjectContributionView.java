package lol.pbu.kaiju.model;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import lol.pbu.kaiju.domain.ProjectContribution;

import java.util.UUID;

@Serdeable
public record ProjectContributionView(
        UUID id,
        ContributionType contributionType,
        AvailabilityUnit availabilityUnit,
        @Nullable String title,
        @Nullable String description
) {
    public static ProjectContributionView from(ProjectContribution contribution) {
        return new ProjectContributionView(
                contribution.id(),
                contribution.contributionType(),
                contribution.availabilityUnit(),
                contribution.title(),
                contribution.description()
        );
    }
}
