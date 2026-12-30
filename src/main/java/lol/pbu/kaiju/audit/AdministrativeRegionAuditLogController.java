package lol.pbu.kaiju.audit;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.QueryValue;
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
@Controller("/administrative-region-audit-logs")
public class AdministrativeRegionAuditLogController {

    public static final String DEFAULT_SORT_FIELD = "createdAt";
    public static final Set<String> ALLOWED_SORT_FIELDS = Set.of(
            "id", "regionId", "action", DEFAULT_SORT_FIELD
    );

    private final AdministrativeRegionAuditLogRepository auditLogRepository;

    public AdministrativeRegionAuditLogController(AdministrativeRegionAuditLogRepository auditLogRepository) {
        this.auditLogRepository = auditLogRepository;
    }

    @CursoredQueryParams
    @Get
    public CursoredPage<AdministrativeRegionAuditLog> getAdministrativeRegionAuditLogs(
            @Nullable @QueryValue UUID regionId,
            @Parameter(hidden = true) @Nullable @Valid CursoredPageable pageable
    ) {
        CursoredPageable resolved = PageRequests.resolvePageable(pageable, DEFAULT_SORT_FIELD, ALLOWED_SORT_FIELDS);
        if (regionId != null) {
            return auditLogRepository.findByRegionId(regionId, resolved);
        }
        return auditLogRepository.findAll(resolved);
    }

    @Get("/{id}")
    public Optional<AdministrativeRegionAuditLog> getAdministrativeRegionAuditLog(@PathVariable UUID id) {
        return auditLogRepository.findById(id);
    }
}
