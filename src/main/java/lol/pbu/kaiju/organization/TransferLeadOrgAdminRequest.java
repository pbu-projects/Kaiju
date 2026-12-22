package lol.pbu.kaiju.organization;

import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

@Serdeable
public record TransferLeadOrgAdminRequest(
        @NotNull(message = "New lead org admin user ID is required.")
        UUID newLeadUserId
) {}
