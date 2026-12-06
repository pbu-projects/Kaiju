package lol.pbu.kaiju.controller;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Delete;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.Put;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import jakarta.validation.Valid;
import lol.pbu.kaiju.domain.OrganizationUser;
import lol.pbu.kaiju.domain.OrganizationUserId;
import lol.pbu.kaiju.dto.CreateOrganizationUserRequest;
import lol.pbu.kaiju.dto.UpdateOrganizationUserRequest;
import lol.pbu.kaiju.repository.OrganizationUserRepository;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.util.PageRequests;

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

    private final OrganizationUserRepository organizationUserRepository;
    private final AuthorizationService authorizationService;

    public OrganizationUserController(
            OrganizationUserRepository organizationUserRepository,
            AuthorizationService authorizationService
    ) {
        this.organizationUserRepository = organizationUserRepository;
        this.authorizationService = authorizationService;
    }

    @Secured(SYSTEM_ADMIN_CLAIM)
    @Get
    public CursoredPage<OrganizationUser> getOrganizationUsers(@Nullable @Valid CursoredPageable pageable) {
        return organizationUserRepository.findAll(PageRequests.resolvePageable(pageable, DEFAULT_SORT_FIELD));
    }

    @Get("/{userId}/{organizationId}")
    public Optional<OrganizationUser> getOrganizationUser(
            @PathVariable UUID userId,
            @PathVariable UUID organizationId,
            Principal principal
    ) {
        UUID actorId = UUID.fromString(principal.getName());
        authorizationService.authorizeOrganizationUserView(actorId, userId, organizationId);
        return organizationUserRepository.findById(new OrganizationUserId(userId, organizationId));
    }

    @Post
    public OrganizationUser addOrganizationUser(@Valid @Body CreateOrganizationUserRequest request, Principal principal) {
        verifyOrgAdminAuthority(principal, request.organizationId());
        authorizationService.requireActiveUser(request.userId());
        OrganizationUserId id = new OrganizationUserId(request.userId(), request.organizationId());
        return organizationUserRepository.save(new OrganizationUser(id, request.role()));
    }

    @Put("/{userId}/{organizationId}")
    public OrganizationUser updateOrganizationUser(
            @PathVariable UUID userId,
            @PathVariable UUID organizationId,
            @Valid @Body UpdateOrganizationUserRequest request,
            Principal principal
    ) {
        verifyOrgAdminAuthority(principal, organizationId);
        authorizationService.requireActiveUser(userId);
        long updatedCount = organizationUserRepository.updateRole(userId, organizationId, request.role());
        if (updatedCount == 0) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, "Organization user not found");
        }
        return new OrganizationUser(new OrganizationUserId(userId, organizationId), request.role());
    }

    @Delete("/{userId}/{organizationId}")
    public void deleteOrganizationUser(
            @PathVariable UUID userId,
            @PathVariable UUID organizationId,
            Principal principal
    ) {
        verifyOrgAdminAuthority(principal, organizationId);
        OrganizationUserId id = new OrganizationUserId(userId, organizationId);
        long deletedCount = organizationUserRepository.removeById(id);
        if (deletedCount == 0) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, "Organization user not found");
        }
    }

    private void verifyOrgAdminAuthority(Principal principal, UUID organizationId) {
        UUID callerId = UUID.fromString(principal.getName());
        authorizationService.authorizeOrganizationAdmin(callerId, organizationId, true);
    }
}
