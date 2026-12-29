package lol.pbu.kaiju.user;

import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;

/**
 * Input for creating a new user account.
 * The {@code role} field is optional and defaults to {@code STANDARD_USER}.
 * Only system administrators can assign a role higher than {@code STANDARD_USER}.
 */
@Serdeable
public record CreateUserRequest(
        @NotBlank(message = "User email is required.")
        @Email(message = "User email must be a valid email address.")
        @Size(min = 1, max = 255, message = "User email must be between 1 and 255 characters.")
        String email,

        @Nullable
        UserRole role
) {}
