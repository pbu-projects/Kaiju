package lol.pbu.kaiju.organization;

import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

@Serdeable
public record CreateOrganizationUserRequest(
        @NotNull(message = "User ID is required.")
        UUID userId,

        @NotNull(message = "Organization ID is required.")
        UUID organizationId,

        @NotNull(message = "Organization user role is required.")
        OrganizationUserRole role
) {}
