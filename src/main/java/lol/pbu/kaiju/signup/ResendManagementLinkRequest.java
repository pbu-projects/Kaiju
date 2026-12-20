package lol.pbu.kaiju.signup;

import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lol.pbu.kaiju.shared.Text;

import java.util.Locale;

@Serdeable
public record ResendManagementLinkRequest(
        @NotBlank(message = "Email is required.")
        @Email(message = "Email must be a valid email address.")
        @Size(max = 255, message = "Email must be at most 255 characters.")
        String email
) {
    public ResendManagementLinkRequest {
        String normalized = Text.normalize(email);
        email = normalized != null ? normalized.toLowerCase(Locale.ROOT) : null;
    }
}
