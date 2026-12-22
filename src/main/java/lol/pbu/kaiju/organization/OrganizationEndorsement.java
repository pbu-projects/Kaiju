package lol.pbu.kaiju.organization;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.GeneratedValue;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotNull;

import java.time.OffsetDateTime;
import java.util.UUID;

@Serdeable
@MappedEntity("organization_endorsements")
public record OrganizationEndorsement(
        @Id
        @GeneratedValue
        UUID id,

        @NotNull
        UUID endorsingOrganizationId,

        @NotNull
        UUID endorsedOrganizationId,

        @NotNull
        OrganizationEndorsementStatus status,

        @Nullable
        String message,

        @Nullable
        String decisionReason,

        @Nullable
        UUID requestedByUserId,

        @Nullable
        UUID decidedByUserId,

        @NotNull
        OffsetDateTime createdAt,

        @NotNull
        OffsetDateTime updatedAt,

        @Nullable
        OffsetDateTime decidedAt
) {
    public static OrganizationEndorsement forRequest(
            @NotNull UUID endorsingOrganizationId,
            @NotNull UUID endorsedOrganizationId,
            @Nullable String message,
            @NotNull UUID requestedByUserId,
            @NotNull OffsetDateTime now
    ) {
        return new OrganizationEndorsement(
                null,
                endorsingOrganizationId,
                endorsedOrganizationId,
                OrganizationEndorsementStatus.PENDING,
                message,
                null,
                requestedByUserId,
                null,
                now,
                now,
                null
        );
    }

    public OrganizationEndorsement reopened(
            @Nullable String newMessage,
            @NotNull UUID newRequestedByUserId,
            @NotNull OffsetDateTime now
    ) {
        return new OrganizationEndorsement(
                this.id(),
                this.endorsingOrganizationId(),
                this.endorsedOrganizationId(),
                OrganizationEndorsementStatus.PENDING,
                newMessage,
                null,
                newRequestedByUserId,
                null,
                this.createdAt(),
                now,
                null
        );
    }

    public OrganizationEndorsement decided(
            @NotNull OrganizationEndorsementStatus newStatus,
            @Nullable String reason,
            @NotNull UUID actorUserId,
            @NotNull OffsetDateTime now
    ) {
        return new OrganizationEndorsement(
                this.id(),
                this.endorsingOrganizationId(),
                this.endorsedOrganizationId(),
                newStatus,
                this.message(),
                reason,
                this.requestedByUserId(),
                actorUserId,
                this.createdAt(),
                now,
                now
        );
    }
}
