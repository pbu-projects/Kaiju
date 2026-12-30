package lol.pbu.kaiju.audit;

import io.micronaut.core.annotation.Creator;
import io.micronaut.data.annotation.GeneratedValue;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.data.annotation.Relation;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotNull;
import lol.pbu.kaiju.project.Project;
import lol.pbu.kaiju.user.User;
import org.jspecify.annotations.Nullable;

import java.time.OffsetDateTime;
import java.util.UUID;

import static io.micronaut.data.annotation.Relation.Kind.MANY_TO_ONE;

@Serdeable
@MappedEntity("project_audit_logs")
public record ProjectAuditLog(
        @Id
        @GeneratedValue
        UUID id,

        @Relation(MANY_TO_ONE)
        @NotNull(message = "Audit log project is required.")
        Project project,

        @Relation(MANY_TO_ONE)
        @Nullable
        User actor,

        @NotNull(message = "Audit log action is required.")
        AuditAction action,

        @Nullable
        String reason,

        OffsetDateTime createdAt
) {
    @Creator
    public ProjectAuditLog {
    }

    public ProjectAuditLog(
            UUID id,
            Project project,
            User actor,
            AuditAction action,
            OffsetDateTime createdAt
    ) {
        this(id, project, actor, action, null, createdAt);
    }

    /**
     * Instead of using setters, this method gives the opportunity to take an existing audit log ID and assign that to
     * the audit log properties in this audit log record.
     *
     * @param newId The UUID to assign to the audit log.
     * @return A new {@link ProjectAuditLog} with the given ID.
     */
    public ProjectAuditLog withId(@NotNull UUID newId) {
        return new ProjectAuditLog(
                newId,
                this.project(),
                this.actor(),
                this.action(),
                this.reason(),
                this.createdAt()
        );
    }

    public ProjectAuditLog withProject(@NotNull Project newProject) {
        return new ProjectAuditLog(
                this.id(),
                newProject,
                this.actor(),
                this.action(),
                this.reason(),
                this.createdAt()
        );
    }

    public ProjectAuditLog withoutProjectOrganizationLocations() {
        if (this.project() == null) {
            return this;
        }
        Project cleaned = this.project().withoutOrganizationLocations();
        return cleaned == this.project() ? this : withProject(cleaned);
    }
}
