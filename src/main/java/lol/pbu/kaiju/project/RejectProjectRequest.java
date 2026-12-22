package lol.pbu.kaiju.project;

import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lol.pbu.kaiju.shared.Text;

@Serdeable
public record RejectProjectRequest(
        @NotBlank(message = "Rejection reason is required.")
        @Size(max = 1000, message = "Rejection reason must be at most 1000 characters.")
        String reason
) {
    public RejectProjectRequest {
        reason = Text.normalize(reason);
    }
}
