package lol.pbu.kaiju.organization;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Delete;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.Put;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import jakarta.validation.Valid;
import lol.pbu.kaiju.shared.PageRequests;

import java.security.Principal;
import java.util.Optional;
import java.util.UUID;

import static io.micronaut.security.rules.SecurityRule.IS_AUTHENTICATED;
import static lol.pbu.kaiju.security.Permission.SYSTEM_ADMIN_CLAIM;

@ExecuteOn(TaskExecutors.VIRTUAL)
@Secured(IS_AUTHENTICATED)
@Controller("/organization-users")
public class OrganizationUserController {

    public static final String DEFAULT_SORT_FIELD = "id.userId";

    private final OrganizationService organizationService;

    public OrganizationUserController(OrganizationService organizationService) {
        this.organizationService = organizationService;
    }

    @Secured(SYSTEM_ADMIN_CLAIM)
    @Get
    public CursoredPage<OrganizationUser> getOrganizationUsers(@Nullable @Valid CursoredPageable pageable) {
        return organizationService.getOrganizationUsers(PageRequests.resolvePageable(pageable, DEFAULT_SORT_FIELD));
    }

    @Get("/{userId}/{organizationId}")
    public Optional<OrganizationUser> getOrganizationUser(
            @PathVariable UUID userId,
            @PathVariable UUID organizationId,
            Principal principal
    ) {
        UUID actorId = UUID.fromString(principal.getName());
        return organizationService.getOrganizationUser(userId, organizationId, actorId);
    }

    @Post
    public OrganizationUser addOrganizationUser(@Valid @Body CreateOrganizationUserRequest request, Principal principal) {
        UUID actorId = UUID.fromString(principal.getName());
        return organizationService.addOrganizationUser(request, actorId);
    }

    @Put("/{userId}/{organizationId}")
    public OrganizationUser updateOrganizationUser(
            @PathVariable UUID userId,
            @PathVariable UUID organizationId,
            @Valid @Body UpdateOrganizationUserRequest request,
            Principal principal
    ) {
        UUID actorId = UUID.fromString(principal.getName());
        return organizationService.updateOrganizationUser(userId, organizationId, request, actorId);
    }

    @Delete("/{userId}/{organizationId}")
    public void deleteOrganizationUser(
            @PathVariable UUID userId,
            @PathVariable UUID organizationId,
            Principal principal
    ) {
        UUID actorId = UUID.fromString(principal.getName());
        organizationService.deleteOrganizationUser(userId, organizationId, actorId);
    }
}
