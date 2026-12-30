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
@Controller("/organization-audit-logs")
public class OrganizationAuditLogController {

    public static final String DEFAULT_SORT_FIELD = "id";
    public static final Set<String> ALLOWED_SORT_FIELDS = Set.of(
            DEFAULT_SORT_FIELD, "previousStatus", "newStatus", "createdAt"
    );

    private final OrganizationAuditLogRepository organizationAuditLogRepository;

    public OrganizationAuditLogController(
            OrganizationAuditLogRepository organizationAuditLogRepository
    ) {
        this.organizationAuditLogRepository = organizationAuditLogRepository;
    }

    @CursoredQueryParams
    @Get
    public CursoredPage<OrganizationAuditLog> getOrganizationAuditLogs(
            @Parameter(hidden = true) @Nullable @Valid CursoredPageable pageable
    ) {
        return organizationAuditLogRepository.findAll(
                PageRequests.resolvePageable(pageable, DEFAULT_SORT_FIELD, ALLOWED_SORT_FIELDS)
        ).map(OrganizationAuditLog::withoutOrganizationLocations);
    }

    @Get("/{id}")
    public Optional<OrganizationAuditLog> getOrganizationAuditLog(@PathVariable UUID id) {
        return organizationAuditLogRepository.findById(id)
                .map(OrganizationAuditLog::withoutOrganizationLocations);
    }
}
