package lol.pbu.kaiju.model;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import lol.pbu.kaiju.domain.Organization;

import java.util.UUID;

@Serdeable
public record OrganizationSummary(
        UUID id,
        String name,
        @Nullable String websiteUrl
) {
    @Nullable
    public static OrganizationSummary from(@Nullable Organization org) {
        if (org == null) {
            return null;
        }
        return new OrganizationSummary(org.id(), org.name(), org.websiteUrl());
    }
}
