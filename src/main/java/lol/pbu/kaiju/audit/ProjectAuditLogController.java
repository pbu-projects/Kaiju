package lol.pbu.kaiju.audit;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import lol.pbu.kaiju.config.CursoredQueryParams;
import lol.pbu.kaiju.shared.PageRequests;
import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static lol.pbu.kaiju.security.Permission.SYSTEM_ADMIN_CLAIM;

@ExecuteOn(TaskExecutors.VIRTUAL)
@Secured(SYSTEM_ADMIN_CLAIM)
@Controller("/project-audit-logs")
public class ProjectAuditLogController {

    public static final String DEFAULT_SORT_FIELD = "id";
    public static final Set<String> ALLOWED_SORT_FIELDS = Set.of(
            DEFAULT_SORT_FIELD, "action", "createdAt"
    );

    private final ProjectAuditLogRepository projectAuditLogRepository;

    public ProjectAuditLogController(
            ProjectAuditLogRepository projectAuditLogRepository
    ) {
        this.projectAuditLogRepository = projectAuditLogRepository;
    }

    @CursoredQueryParams
    @Get
    public CursoredPage<ProjectAuditLog> getProjectAuditLogs(
            @Parameter(hidden = true) @Nullable @Valid CursoredPageable pageable
    ) {
        return projectAuditLogRepository.findAll(
                PageRequests.resolvePageable(pageable, DEFAULT_SORT_FIELD, ALLOWED_SORT_FIELDS)
        ).map(ProjectAuditLog::withoutProjectOrganizationLocations);
    }

    @Get("/{id}")
    public Optional<ProjectAuditLog> getProjectAuditLog(@PathVariable UUID id) {
        return projectAuditLogRepository.findById(id)
                .map(ProjectAuditLog::withoutProjectOrganizationLocations);
    }
}
