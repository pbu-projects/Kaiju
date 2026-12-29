package lol.pbu.kaiju.boundary;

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
 * REST controller for managing geographic boundaries.
 */
@ExecuteOn(TaskExecutors.VIRTUAL)
@Secured(IS_AUTHENTICATED)
@Controller("/boundaries")
public class BoundaryController {

    public static final String DEFAULT_SORT_FIELD = BoundaryService.DEFAULT_SORT_FIELD;
    public static final Set<String> ALLOWED_SORT_FIELDS = BoundaryService.ALLOWED_SORT_FIELDS;

    private final BoundaryService boundaryService;

    public BoundaryController(BoundaryService boundaryService) {
        this.boundaryService = boundaryService;
    }

    /**
     * Retrieves a paginated list of geographic boundaries.
     *
     * @param pageable pagination and sorting parameters
     * @return a cursored page of {@link Boundary} records
     */
    @CursoredQueryParams
    @Get
    public CursoredPage<Boundary> getBoundaries(@Parameter(hidden = true) @Nullable @Valid CursoredPageable pageable) {
        return boundaryService.getBoundaries(pageable);
    }

    /**
     * Retrieves a specific boundary by its identifier.
     *
     * @param id the unique identifier of the boundary
     * @return an optional containing the {@link Boundary} if found
     */
    @Get("/{id}")
    public Optional<Boundary> getBoundary(@PathVariable UUID id) {
        return boundaryService.getBoundary(id);
    }

    /**
     * Creates a new boundary polygon.
     * Restricted to platform administrators and directors of an intersecting region.
     *
     * @param request   the payload containing boundary name and polygon coordinates
     * @param principal the authenticated caller
     * @return the persisted {@link Boundary}
     */
    @Secured({SYSTEM_ADMIN_CLAIM, REGION_MANAGE_CLAIM})
    @Post
    public Boundary addBoundary(@Valid @Body CreateBoundaryRequest request, Principal principal) {
        return boundaryService.createBoundary(request, UUID.fromString(principal.getName()));
    }

    /**
     * Updates an existing boundary after checking caller permission and region access.
     *
     * @param id        the ID of the boundary to update
     * @param request   the updated boundary details
     * @param principal the authenticated caller
     * @return the updated boundary
     */
    @Secured({SYSTEM_ADMIN_CLAIM, REGION_MANAGE_CLAIM})
    @Put("/{id}")
    public Boundary updateBoundary(
            @PathVariable UUID id,
            @Valid @Body UpdateBoundaryRequest request,
            Principal principal
    ) {
        return boundaryService.updateBoundary(id, request, UUID.fromString(principal.getName()));
    }

    /**
     * Deletes a boundary by its ID after checking caller permission and region access.
     *
     * @param id        the ID of the boundary to delete
     * @param principal the authenticated caller
     */
    @Secured({SYSTEM_ADMIN_CLAIM, REGION_MANAGE_CLAIM})
    @Delete("/{id}")
    public void deleteBoundary(@PathVariable UUID id, Principal principal) {
        boundaryService.deleteBoundary(id, UUID.fromString(principal.getName()));
    }
}
