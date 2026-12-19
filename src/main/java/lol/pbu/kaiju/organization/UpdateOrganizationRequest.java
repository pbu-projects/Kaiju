package lol.pbu.kaiju.organization;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lol.pbu.kaiju.shared.Text;

import java.util.UUID;

@Serdeable
public record UpdateOrganizationRequest(
        @NotBlank(message = "Organization name is required.")
        @Size(min = 1, max = 255, message = "Organization name must be between 1 and 255 characters.")
        String name,

        @Nullable
        @Size(min = 1, max = 255, message = "Organization website URL must be between 1 and 255 characters.")
        @Pattern(regexp = "(?i)^https?://.+", message = "Organization website URL must start with http:// or https://.")
        String websiteUrl,

        @Nullable
        @Size(max = 500, message = "Logo URL must be at most 500 characters.")
        @Pattern(regexp = "(?i)^https?://.+", message = "Logo URL must start with http:// or https://.")
        String logoUrl,

        @Nullable
        UUID parentId,

        @NotNull(message = "isPublic is required.")
        Boolean isPublic
) {
    public UpdateOrganizationRequest {
        websiteUrl = Text.normalize(websiteUrl);
        logoUrl = Text.normalize(logoUrl);
    }
}
