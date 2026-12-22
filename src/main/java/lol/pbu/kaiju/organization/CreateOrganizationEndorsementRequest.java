package lol.pbu.kaiju.organization;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lol.pbu.kaiju.shared.Text;

import java.util.UUID;

@Serdeable
public record CreateOrganizationEndorsementRequest(
        @NotNull(message = "Endorsing organization ID is required.")
        UUID endorsingOrganizationId,

        @Nullable
        @Size(max = 1000, message = "Endorsement message must be at most 1000 characters.")
        String message
) {
    public CreateOrganizationEndorsementRequest {
        message = Text.normalize(message);
    }
}
