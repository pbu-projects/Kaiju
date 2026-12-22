package lol.pbu.kaiju.organization;

import io.micronaut.core.annotation.Creator;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lol.pbu.kaiju.shared.Text;

import java.util.UUID;

@Serdeable
public record CreateOrganizationRequest(
        @NotBlank(message = "Organization name is required.")
        @Size(min = 1, max = 255, message = "Organization name must be between 1 and 255 characters.")
        String name,

        @Nullable
        @Size(min = 1, max = 255, message = "Organization website URL must be between 1 and 255 characters.")
        @Pattern(regexp = "(?i)^https://.+", message = "Organization website URL must start with https://.")
        String websiteUrl,

        @Nullable
        @Size(max = 500, message = "Logo URL must be at most 500 characters.")
        @Pattern(regexp = "(?i)^https://.+", message = "Logo URL must start with https://.")
        String logoUrl,

        @Nullable
        UUID parentId,

        @NotNull(message = "isPublic is required.")
        Boolean isPublic,

        @Nullable
        @Size(max = 120, message = "Organization slug must be at most 120 characters.")
        String slug,

        @Nullable
        @Size(max = 4000, message = "Organization description must be at most 4000 characters.")
        String description,

        @Nullable
        @Email(message = "Contact email must be a valid email address.")
        @Size(max = 255, message = "Contact email must be at most 255 characters.")
        String contactEmail,

        @Nullable
        @Size(max = 50, message = "Contact phone must be at most 50 characters.")
        String contactPhone,

        @Nullable
        OrganizationType organizationType
) {
    @Creator
    public CreateOrganizationRequest {
        websiteUrl = Text.normalize(websiteUrl);
        logoUrl = Text.normalize(logoUrl);
        slug = Text.normalize(slug);
        description = Text.normalize(description);
        contactEmail = Text.normalize(contactEmail);
        contactPhone = Text.normalize(contactPhone);
    }

    public CreateOrganizationRequest(
            String name,
            @Nullable String websiteUrl,
            @Nullable String logoUrl,
            @Nullable UUID parentId,
            Boolean isPublic
    ) {
        this(name, websiteUrl, logoUrl, parentId, isPublic, null, null, null, null, null);
    }
}
