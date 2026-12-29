package lol.pbu.kaiju.region;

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
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import lol.pbu.kaiju.config.CursoredQueryParams;
import lol.pbu.kaiju.shared.PageRequests;
import org.jspecify.annotations.Nullable;

import java.security.Principal;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static io.micronaut.security.rules.SecurityRule.IS_AUTHENTICATED;
import static lol.pbu.kaiju.security.Permission.REGION_MANAGE_CLAIM;
import static lol.pbu.kaiju.security.Permission.SYSTEM_ADMIN_CLAIM;

/**
 * REST controller for managing regional user associations and role assignments.
 */
@ExecuteOn(TaskExecutors.VIRTUAL)
@Secured(IS_AUTHENTICATED)
@Controller("/region-users")
public class RegionUserController {

    public static final String DEFAULT_SORT_FIELD = "id.userId";
    public static final Set<String> ALLOWED_SORT_FIELDS = Set.of(
            DEFAULT_SORT_FIELD, "id.regionId", "role"
    );

    private final AdministrativeRegionService administrativeRegionService;

    public RegionUserController(AdministrativeRegionService administrativeRegionService) {
        this.administrativeRegionService = administrativeRegionService;
    }

    /**
     * Retrieves a paginated list of regional user associations.
     *
     * @param pageable pagination and sorting parameters
     * @return a cursored page of {@link RegionUser} records
     */
    @CursoredQueryParams
    @Secured(SYSTEM_ADMIN_CLAIM)
    @Get
    public CursoredPage<RegionUser> getRegionUsers(
            @Parameter(hidden = true) @Nullable @Valid CursoredPageable pageable
    ) {
        return administrativeRegionService.getRegionUsers(
                PageRequests.resolvePageable(pageable, DEFAULT_SORT_FIELD, ALLOWED_SORT_FIELDS)
        );
    }

    /**
     * Retrieves a specific region-user association by composite identifier.
     *
     * @param userId    the unique identifier of the user
     * @param regionId  the unique identifier of the region
     * @param principal the authenticated caller
     * @return an optional containing the {@link RegionUser} if found
     */
    @Get("/{userId}/{regionId}")
    public Optional<RegionUser> getRegionUser(
            @PathVariable UUID userId,
            @PathVariable UUID regionId,
            Principal principal
    ) {
        return administrativeRegionService.getRegionUser(userId, regionId, actorId(principal));
    }

    /**
     * Associates a user with an administrative region under a designated role.
     * Restricted to platform administrators and directors of the target region.
     *
     * @param request   the payload containing the target user ID, region ID, and role
     * @param principal the authenticated caller
     * @return the persisted {@link RegionUser} relationship
     */
    @Secured({SYSTEM_ADMIN_CLAIM, REGION_MANAGE_CLAIM})
    @Post
    public RegionUser addRegionUser(@Valid @Body CreateRegionUserRequest request, Principal principal) {
        return administrativeRegionService.addRegionUser(request, actorId(principal));
    }

    /**
     * Updates an existing user role assignment within an administrative region.
     * Restricted to platform administrators and directors of the target region.
     *
     * @param userId    the unique identifier of the user
     * @param regionId  the unique identifier of the region
     * @param request   the payload containing the new role assignment
     * @param principal the authenticated caller
     * @return the updated {@link RegionUser} relationship
     */
    @Secured({SYSTEM_ADMIN_CLAIM, REGION_MANAGE_CLAIM})
    @Put("/{userId}/{regionId}")
    public RegionUser updateRegionUser(
            @PathVariable UUID userId,
            @PathVariable UUID regionId,
            @Valid @Body UpdateRegionUserRequest request,
            Principal principal
    ) {
        return administrativeRegionService.updateRegionUser(userId, regionId, request, actorId(principal));
    }

    /**
     * Removes a user role assignment from an administrative region.
     * Restricted to platform administrators and directors of the target region.
     *
     * @param userId    the unique identifier of the user to remove
     * @param regionId  the unique identifier of the region
     * @param principal the authenticated caller
     */
    @Secured({SYSTEM_ADMIN_CLAIM, REGION_MANAGE_CLAIM})
    @Delete("/{userId}/{regionId}")
    public void deleteRegionUser(
            @PathVariable UUID userId,
            @PathVariable UUID regionId,
            Principal principal
    ) {
        administrativeRegionService.deleteRegionUser(userId, regionId, actorId(principal));
    }

    private static UUID actorId(Principal principal) {
        return UUID.fromString(principal.getName());
    }
}
