package lol.pbu.kaiju.organization;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.data.annotation.Embeddable;
import io.micronaut.data.annotation.MappedProperty;
import io.micronaut.serde.annotation.Serdeable;

import java.io.Serializable;
import java.util.UUID;

@Embeddable
@Introspected
@Serdeable
public record OrganizationUserId(
        @MappedProperty("user_id") UUID userId,
        @MappedProperty("organization_id") UUID organizationId
) implements Serializable {}
