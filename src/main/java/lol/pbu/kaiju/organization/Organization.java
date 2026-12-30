package lol.pbu.kaiju.organization;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.micronaut.core.annotation.Creator;
import io.micronaut.data.annotation.GeneratedValue;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.data.annotation.Relation;
import io.micronaut.data.annotation.sql.JoinColumn;
import io.micronaut.data.annotation.sql.JoinTable;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lol.pbu.kaiju.location.Location;
import org.jspecify.annotations.Nullable;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;
import static io.micronaut.data.annotation.Relation.Kind.MANY_TO_MANY;

@Serdeable
@MappedEntity("organizations")
public record Organization(
        @Id
        @GeneratedValue
        UUID id,

        @NotBlank(message = "Organization name is required.")
        @Size(min = 1, max = 255, message = "Organization name must be between 1 and 255 characters.")
        String name,

        @Nullable
        @Size(min = 1, max = 255, message = "Organization website URL must be between 1 and 255 characters.")
        String websiteUrl,

        @Nullable
        @Size(max = 500, message = "Logo URL must be at most 500 characters.")
        String logoUrl,

        @Nullable UUID parentId,

        @NotNull(message = "isPublic is required.")
        Boolean isPublic,

        @NotNull(message = "Verification status is required.")
        VerificationStatus verificationStatus,

        @Nullable
        OffsetDateTime verificationExpiresAt,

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

        @NotNull(message = "Organization type is required.")
        OrganizationType organizationType,

        @Relation(MANY_TO_MANY)
        @JoinTable(
                name = "organization_locations",
                joinColumns = @JoinColumn(name = "organization_id"),
                inverseJoinColumns = @JoinColumn(name = "location_id")
        )
        @Nullable
        @JsonInclude(NON_NULL)
        List<Location> locations
) {
    @Creator
    public Organization {
        organizationType = organizationType != null ? organizationType : OrganizationType.PARTNER;
    }

    public Organization(
            UUID id,
            String name,
            @Nullable String websiteUrl,
            @Nullable String logoUrl,
            @Nullable UUID parentId,
            Boolean isPublic,
            VerificationStatus verificationStatus,
            @Nullable OffsetDateTime verificationExpiresAt,
            @Nullable List<Location> locations
    ) {
        this(
                id,
                name,
                websiteUrl,
                logoUrl,
                parentId,
                isPublic,
                verificationStatus,
                verificationExpiresAt,
                null,
                null,
                null,
                null,
                OrganizationType.PARTNER,
                locations
        );
    }

    public static Organization forId(@NotNull UUID id) {
        return new Organization(id, null, null, null, null, true, null, null, null);
    }

    public static Organization forCreation(
            @NotNull String name,
            @Nullable String websiteUrl,
            @Nullable UUID parentId,
            @NotNull Boolean isPublic
    ) {
        return forCreation(name, websiteUrl, null, parentId, isPublic);
    }

    public static Organization forCreation(
            @NotNull String name,
            @Nullable String websiteUrl,
            @Nullable String logoUrl,
            @Nullable UUID parentId,
            @NotNull Boolean isPublic
    ) {
        return forCreation(
                name,
                websiteUrl,
                logoUrl,
                parentId,
                isPublic,
                null,
                OrganizationType.PARTNER
        );
    }

    public static Organization forCreation(
            @NotNull String name,
            @Nullable String websiteUrl,
            @Nullable String logoUrl,
            @Nullable UUID parentId,
            @NotNull Boolean isPublic,
            @Nullable OrganizationProfile profile,
            @Nullable OrganizationType organizationType
    ) {
        return new Organization(
                null,
                name,
                websiteUrl,
                logoUrl,
                parentId,
                isPublic,
                VerificationStatus.UNVERIFIED,
                null,
                profile != null ? profile.slug() : null,
                profile != null ? profile.description() : null,
                profile != null ? profile.contactEmail() : null,
                profile != null ? profile.contactPhone() : null,
                organizationType != null ? organizationType : OrganizationType.PARTNER,
                List.of()
        );
    }

    public static Organization forUpdate(
            @NotNull UUID id,
            @NotNull String name,
            @Nullable String websiteUrl,
            @Nullable UUID parentId,
            @NotNull Boolean isPublic
    ) {
        return forUpdate(id, name, websiteUrl, null, parentId, isPublic);
    }

    public static Organization forUpdate(
            @NotNull UUID id,
            @NotNull String name,
            @Nullable String websiteUrl,
            @Nullable String logoUrl,
            @Nullable UUID parentId,
            @NotNull Boolean isPublic
    ) {
        return forUpdate(id, name, websiteUrl, logoUrl, parentId, isPublic, null);
    }

    public static Organization forUpdate(
            @NotNull UUID id,
            @NotNull String name,
            @Nullable String websiteUrl,
            @Nullable String logoUrl,
            @Nullable UUID parentId,
            @NotNull Boolean isPublic,
            @Nullable OrganizationProfile profile
    ) {
        return new Organization(
                id,
                name,
                websiteUrl,
                logoUrl,
                parentId,
                isPublic,
                null,
                null,
                profile != null ? profile.slug() : null,
                profile != null ? profile.description() : null,
                profile != null ? profile.contactEmail() : null,
                profile != null ? profile.contactPhone() : null,
                OrganizationType.PARTNER,
                null
        );
    }

    /**
     * Instead of using setters, this method gives the opportunity to take an existing organization ID and assign that to
     * the organization properties in this organization record.
     *
     * @param newId The UUID to assign to the organization.
     * @return A new {@link Organization} with the given ID.
     */
    public Organization withId(@NotNull UUID newId) {
        return new Organization(
                newId,
                this.name(),
                this.websiteUrl(),
                this.logoUrl(),
                this.parentId(),
                this.isPublic(),
                this.verificationStatus(),
                this.verificationExpiresAt(),
                this.slug(),
                this.description(),
                this.contactEmail(),
                this.contactPhone(),
                this.organizationType(),
                this.locations()
        );
    }

    public Organization withCreationDetails(
            @Nullable String normalizedWebsiteUrl,
            @Nullable String normalizedLogoUrl,
            @NotNull VerificationStatus newVerificationStatus,
            @NotNull List<Location> newLocations
    ) {
        return withCreationDetails(
                normalizedWebsiteUrl,
                normalizedLogoUrl,
                newVerificationStatus,
                new OrganizationProfile(this.slug(), this.description(), this.contactEmail(), this.contactPhone()),
                this.organizationType(),
                newLocations
        );
    }

    public Organization withCreationDetails(
            @Nullable String normalizedWebsiteUrl,
            @Nullable String normalizedLogoUrl,
            @NotNull VerificationStatus newVerificationStatus,
            @Nullable OrganizationProfile normalizedProfile,
            @Nullable OrganizationType resolvedOrganizationType,
            @NotNull List<Location> newLocations
    ) {
        return new Organization(
                null,
                this.name(),
                normalizedWebsiteUrl,
                normalizedLogoUrl,
                this.parentId(),
                this.isPublic(),
                newVerificationStatus,
                null,
                normalizedProfile != null ? normalizedProfile.slug() : null,
                normalizedProfile != null ? normalizedProfile.description() : null,
                normalizedProfile != null ? normalizedProfile.contactEmail() : null,
                normalizedProfile != null ? normalizedProfile.contactPhone() : null,
                resolvedOrganizationType != null ? resolvedOrganizationType : OrganizationType.PARTNER,
                newLocations
        );
    }

    public Organization withUpdatedDetails(
            @NotNull Organization source,
            @Nullable String normalizedWebsiteUrl,
            @Nullable String normalizedLogoUrl,
            @Nullable UUID newParentId
    ) {
        return withUpdatedDetails(
                source,
                normalizedWebsiteUrl,
                normalizedLogoUrl,
                newParentId,
                new OrganizationProfile(source.slug(), source.description(), source.contactEmail(), source.contactPhone())
        );
    }

    public Organization withUpdatedDetails(
            @NotNull Organization source,
            @Nullable String normalizedWebsiteUrl,
            @Nullable String normalizedLogoUrl,
            @Nullable UUID newParentId,
            @Nullable OrganizationProfile normalizedProfile
    ) {
        return new Organization(
                this.id(),
                source.name(),
                normalizedWebsiteUrl,
                normalizedLogoUrl,
                newParentId,
                source.isPublic(),
                this.verificationStatus(),
                this.verificationExpiresAt(),
                normalizedProfile != null ? normalizedProfile.slug() : null,
                normalizedProfile != null ? normalizedProfile.description() : null,
                normalizedProfile != null ? normalizedProfile.contactEmail() : null,
                normalizedProfile != null ? normalizedProfile.contactPhone() : null,
                this.organizationType(),
                this.locations()
        );
    }

    public Organization withLocations(@Nullable List<Location> newLocations) {
        return new Organization(
                this.id(),
                this.name(),
                this.websiteUrl(),
                this.logoUrl(),
                this.parentId(),
                this.isPublic(),
                this.verificationStatus(),
                this.verificationExpiresAt(),
                this.slug(),
                this.description(),
                this.contactEmail(),
                this.contactPhone(),
                this.organizationType(),
                newLocations
        );
    }

    public Organization withVerificationStatus(@NotNull VerificationStatus newStatus) {
        return new Organization(
                this.id(),
                this.name(),
                this.websiteUrl(),
                this.logoUrl(),
                this.parentId(),
                this.isPublic(),
                newStatus,
                this.verificationExpiresAt(),
                this.slug(),
                this.description(),
                this.contactEmail(),
                this.contactPhone(),
                this.organizationType(),
                this.locations()
        );
    }
}
