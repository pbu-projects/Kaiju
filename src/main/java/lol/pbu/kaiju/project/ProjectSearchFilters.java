package lol.pbu.kaiju.project;

import io.micronaut.core.annotation.Nullable;

public record ProjectSearchFilters(
        @Nullable ContributionType contributionType,
        @Nullable Integer minAge,
        @Nullable Integer maxGroupSize,
        @Nullable PhysicalDemand physicalDemand
) {
}
