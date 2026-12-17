package lol.pbu.kaiju.organization;

import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotNull;

@Serdeable
public record UpdateOrganizationUserRequest(
        @NotNull(message = "Organization user role is required.")
        OrganizationUserRole role
) {}
