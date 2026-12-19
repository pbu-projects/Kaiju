package lol.pbu.kaiju.project;

import io.micronaut.core.annotation.Nullable;

import java.time.LocalDate;

public record ProjectSearchFilters(
        @Nullable ContributionType contributionType,
        @Nullable Integer minAge,
        @Nullable Integer maxGroupSize,
        @Nullable PhysicalDemand physicalDemand,
        @Nullable String keyword,
        @Nullable LocalDate startDate,
        @Nullable LocalDate endDate,
        @Nullable ProjectSearchSort sort
) {
    public static final int MAX_KEYWORD_LENGTH = 200;

    public static ProjectSearchFilters empty() {
        return new ProjectSearchFilters(null, null, null, null, null, null, null, null);
    }
}
