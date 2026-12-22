package lol.pbu.kaiju.organization;

import io.micronaut.core.annotation.Nullable;

public record OrganizationProfile(
        @Nullable String slug,
        @Nullable String description,
        @Nullable String contactEmail,
        @Nullable String contactPhone
) {
    public static final OrganizationProfile EMPTY = new OrganizationProfile(null, null, null, null);
}
