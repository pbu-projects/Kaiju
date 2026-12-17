package lol.pbu.kaiju.user;

import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotNull;

@Serdeable
public record UpdateUserRoleRequest(
        @NotNull(message = "Role is required.")
        UserRole role
) {}
