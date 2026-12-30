package lol.pbu.kaiju.audit;

import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.organization.Organization;
import lol.pbu.kaiju.project.Project;
import lol.pbu.kaiju.user.User;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.UUID;

@Singleton
public class DefaultAuditService implements AuditService {

    private final ProjectAuditLogRepository projectAuditLogRepository;
    private final OrganizationAuditLogRepository organizationAuditLogRepository;
    private final AdministrativeRegionAuditLogRepository administrativeRegionAuditLogRepository;

    public DefaultAuditService(
            ProjectAuditLogRepository projectAuditLogRepository,
            OrganizationAuditLogRepository organizationAuditLogRepository,
            AdministrativeRegionAuditLogRepository administrativeRegionAuditLogRepository
    ) {
        this.projectAuditLogRepository = projectAuditLogRepository;
        this.organizationAuditLogRepository = organizationAuditLogRepository;
        this.administrativeRegionAuditLogRepository = administrativeRegionAuditLogRepository;
    }

    @Override
    @Transactional
    @NonNull
    public ProjectAuditLog recordProjectAudit(
            @NonNull Project project,
            @NonNull User actor,
            @NonNull AuditAction action
    ) {
        return recordProjectAudit(project, actor, action, null);
    }

    @Override
    @Transactional
    @NonNull
    public ProjectAuditLog recordProjectAudit(
            @NonNull Project project,
            @NonNull User actor,
            @NonNull AuditAction action,
            @Nullable String reason
    ) {
        Objects.requireNonNull(actor, "Audit actor is required.");
        if (action == AuditAction.ESCALATED) {
            throw new IllegalArgumentException("Use recordSystemProjectAudit for ESCALATED actions.");
        }
        ProjectAuditLog log = new ProjectAuditLog(
                null,
                project,
                actor,
                action,
                reason,
                OffsetDateTime.now(ZoneOffset.UTC)
        );
        return projectAuditLogRepository.save(log);
    }

    @Override
    @Transactional
    @NonNull
    public ProjectAuditLog recordSystemProjectAudit(
            @NonNull Project project,
            @NonNull AuditAction action,
            @Nullable String reason
    ) {
        return recordSystemProjectAudit(project, action, reason, OffsetDateTime.now(ZoneOffset.UTC));
    }

    @Override
    @Transactional
    @NonNull
    public ProjectAuditLog recordSystemProjectAudit(
            @NonNull Project project,
            @NonNull AuditAction action,
            @Nullable String reason,
            @NonNull OffsetDateTime createdAt
    ) {
        Objects.requireNonNull(project, "Audit project is required.");
        Objects.requireNonNull(createdAt, "Audit createdAt is required.");
        if (action != AuditAction.ESCALATED) {
            throw new IllegalArgumentException("System project audit only supports ESCALATED actions.");
        }
        ProjectAuditLog log = new ProjectAuditLog(
                null,
                project,
                null,
                action,
                reason,
                createdAt
        );
        return projectAuditLogRepository.save(log);
    }

    @Override
    @Transactional
    @NonNull
    public OrganizationAuditLog recordOrganizationAudit(
            @NonNull Organization organization,
            @NonNull User actor,
            @NonNull String previousStatus,
            @NonNull String newStatus,
            @Nullable String reason
    ) {
        OrganizationAuditLog log = new OrganizationAuditLog(
                null,
                organization,
                actor,
                previousStatus,
                newStatus,
                reason,
                OffsetDateTime.now(ZoneOffset.UTC)
        );
        return organizationAuditLogRepository.save(log);
    }

    @Override
    @Transactional
    @NonNull
    public AdministrativeRegionAuditLog recordAdministrativeRegionAudit(
            @NonNull UUID regionId,
            @NonNull User actor,
            @NonNull RegionAuditAction action,
            @Nullable String metadata
    ) {
        Objects.requireNonNull(regionId, "Audit region ID is required.");
        Objects.requireNonNull(actor, "Audit actor is required.");
        Objects.requireNonNull(action, "Audit action is required.");
        AdministrativeRegionAuditLog log = new AdministrativeRegionAuditLog(
                null,
                regionId,
                actor,
                action,
                metadata,
                OffsetDateTime.now(ZoneOffset.UTC)
        );
        return administrativeRegionAuditLogRepository.save(log);
    }
}
