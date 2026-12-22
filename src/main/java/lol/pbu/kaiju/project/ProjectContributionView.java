package lol.pbu.kaiju.project;

import io.micronaut.serde.annotation.Serdeable;
import org.jspecify.annotations.Nullable;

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
