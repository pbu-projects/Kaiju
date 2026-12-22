package lol.pbu.kaiju.organization;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lol.pbu.kaiju.shared.Text;

@Serdeable
public record UpdateOrganizationVerificationRequest(
        @NotNull(message = "Verification status is required.")
        VerificationStatus status,

        @Nullable
        @Size(max = 1000, message = "Verification reason must be at most 1000 characters.")
        String reason
) {
    public UpdateOrganizationVerificationRequest {
        reason = Text.normalize(reason);
    }
}
