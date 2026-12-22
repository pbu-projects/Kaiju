package lol.pbu.kaiju.audit;

import lol.pbu.kaiju.organization.Organization;
import lol.pbu.kaiju.project.Project;
import lol.pbu.kaiju.user.User;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.time.OffsetDateTime;
import java.util.UUID;

public interface AuditService {

    @NonNull
    ProjectAuditLog recordProjectAudit(
            @NonNull Project project,
            @NonNull User actor,
            @NonNull AuditAction action
    );

    @NonNull
    ProjectAuditLog recordProjectAudit(
            @NonNull Project project,
            @NonNull User actor,
            @NonNull AuditAction action,
            @Nullable String reason
    );

    @NonNull
    ProjectAuditLog recordSystemProjectAudit(
            @NonNull Project project,
            @NonNull AuditAction action,
            @Nullable String reason
    );

    @NonNull
    ProjectAuditLog recordSystemProjectAudit(
            @NonNull Project project,
            @NonNull AuditAction action,
            @Nullable String reason,
            @NonNull OffsetDateTime createdAt
    );

    @NonNull
    OrganizationAuditLog recordOrganizationAudit(
            @NonNull Organization organization,
            @NonNull User actor,
            @NonNull String previousStatus,
            @NonNull String newStatus,
            @Nullable String reason
    );

    @NonNull
    AdministrativeRegionAuditLog recordAdministrativeRegionAudit(
            @NonNull UUID regionId,
            @NonNull User actor,
            @NonNull RegionAuditAction action,
            @Nullable String metadata
    );
}
