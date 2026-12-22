package lol.pbu.kaiju.organization;

import org.jspecify.annotations.Nullable;

public record OrganizationProfile(
        @Nullable String slug,
        @Nullable String description,
        @Nullable String contactEmail,
        @Nullable String contactPhone
) {
    public static final OrganizationProfile EMPTY = new OrganizationProfile(null, null, null, null);
}
