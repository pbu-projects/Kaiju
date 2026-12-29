package lol.pbu.kaiju.location;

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
import org.jspecify.annotations.Nullable;

import java.security.Principal;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static io.micronaut.security.rules.SecurityRule.IS_AUTHENTICATED;
import static lol.pbu.kaiju.security.Permission.REGION_MANAGE_CLAIM;
import static lol.pbu.kaiju.security.Permission.SYSTEM_ADMIN_CLAIM;

/**
 * REST controller for managing locations.
 */
@ExecuteOn(TaskExecutors.VIRTUAL)
@Secured(IS_AUTHENTICATED)
@Controller("/locations")
public class LocationController {

    public static final String DEFAULT_SORT_FIELD = LocationService.DEFAULT_SORT_FIELD;
    public static final Set<String> ALLOWED_SORT_FIELDS = LocationService.ALLOWED_SORT_FIELDS;

    private final LocationService locationService;

    public LocationController(LocationService locationService) {
        this.locationService = locationService;
    }

    @CursoredQueryParams
    @Get
    public CursoredPage<Location> getLocations(@Parameter(hidden = true) @Nullable @Valid CursoredPageable pageable) {
        return locationService.getLocations(pageable);
    }

    @Get("/{id}")
    public Optional<Location> getLocation(@PathVariable UUID id) {
        return locationService.getLocation(id);
    }

    /**
     * Creates a new location.
     * Restricted to platform administrators and directors of the enclosing region.
     *
     * @param request   the payload containing location details
     * @param principal the authenticated caller
     * @return the persisted location
     */
    @Secured({SYSTEM_ADMIN_CLAIM, REGION_MANAGE_CLAIM})
    @Post
    public Location addLocation(@Valid @Body CreateLocationRequest request, Principal principal) {
        return locationService.createLocation(request, UUID.fromString(principal.getName()));
    }

    /**
     * Updates an existing location after checking caller permission and region access.
     *
     * @param id        the ID of the location to update
     * @param request   the updated location details
     * @param principal the authenticated caller
     * @return the updated location
     */
    @Secured({SYSTEM_ADMIN_CLAIM, REGION_MANAGE_CLAIM})
    @Put("/{id}")
    public Location updateLocation(
            @PathVariable UUID id,
            @Valid @Body UpdateLocationRequest request,
            Principal principal
    ) {
        return locationService.updateLocation(id, request, UUID.fromString(principal.getName()));
    }

    /**
     * Deletes a location by its ID after checking caller permission and region access.
     *
     * @param id        the ID of the location to delete
     * @param principal the authenticated caller
     */
    @Secured({SYSTEM_ADMIN_CLAIM, REGION_MANAGE_CLAIM})
    @Delete("/{id}")
    public void deleteLocation(@PathVariable UUID id, Principal principal) {
        locationService.deleteLocation(id, UUID.fromString(principal.getName()));
    }
}
