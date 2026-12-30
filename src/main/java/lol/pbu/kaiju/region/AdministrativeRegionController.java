package lol.pbu.kaiju.region;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Delete;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.Put;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lol.pbu.kaiju.config.CursoredQueryParams;
import lol.pbu.kaiju.shared.PageRequests;
import org.jspecify.annotations.Nullable;

import java.security.Principal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static io.micronaut.security.rules.SecurityRule.IS_AUTHENTICATED;
import static lol.pbu.kaiju.security.Permission.PROJECT_APPROVE_CLAIM;
import static lol.pbu.kaiju.security.Permission.REGION_MANAGE_CLAIM;
import static lol.pbu.kaiju.security.Permission.SYSTEM_ADMIN_CLAIM;

/**
 * REST controller for managing geographical administrative regions.
 *
 * Most read endpoints are open to any signed-in user, while `/members` and
 * `/specialists/nearest` require elevated permissions, and write or sync
 * operations are restricted to platform administrators.
 */
@ExecuteOn(TaskExecutors.VIRTUAL)
@Secured(IS_AUTHENTICATED)
@Controller("/administrative-regions")
public class AdministrativeRegionController {

    public static final String DEFAULT_SORT_FIELD = "name";
    public static final Set<String> ALLOWED_SORT_FIELDS = Set.of(
            "id", DEFAULT_SORT_FIELD, "parentRegionId", "level", "countryCode", "stateCode", "timeZone", "geoid"
    );

    private final AdministrativeRegionService administrativeRegionService;
    private final BoundaryIngestionService boundaryIngestionService;
    private final UsBoundarySyncService usBoundarySyncService;

    public AdministrativeRegionController(
            AdministrativeRegionService administrativeRegionService,
            BoundaryIngestionService boundaryIngestionService,
            UsBoundarySyncService usBoundarySyncService
    ) {
        this.administrativeRegionService = administrativeRegionService;
        this.boundaryIngestionService = boundaryIngestionService;
        this.usBoundarySyncService = usBoundarySyncService;
    }

    /**
     * Retrieves a paginated list of administrative regions using cursor-based pagination.
     * Accessible to all authenticated platform roles.
     *
     * @param pageable cursor pagination parameters (cursor, limit, sort)
     * @return a page containing administrative region entities and next cursor details
     */
    @CursoredQueryParams
    @Get
    public CursoredPage<AdministrativeRegion> getAdministrativeRegions(
            @Parameter(hidden = true) @Nullable @Valid CursoredPageable pageable
    ) {
        return administrativeRegionService.getAdministrativeRegions(
                PageRequests.resolvePageable(pageable, DEFAULT_SORT_FIELD, ALLOWED_SORT_FIELDS)
        );
    }

    /**
     * Resolves latitude and longitude coordinates to covering region names, codes, and timezone.
     *
     * @param lat latitude in degrees (-90 to 90)
     * @param lon longitude in degrees (-180 to 180)
     * @return the resolved region details, or empty if no region covers the point
     */
    @Get("/resolve")
    public Optional<RegionCoordinateResolution> resolveCoordinates(
            @QueryValue @DecimalMin("-90") @DecimalMax("90") double lat,
            @QueryValue @DecimalMin("-180") @DecimalMax("180") double lon
    ) {
        return administrativeRegionService.resolveCoordinates(lat, lon);
    }

    /**
     * Searches administrative region summaries across countries by country, level, parent region, or text query.
     *
     * @param country        optional ISO country code filter (such as US, CA, FR, AU)
     * @param level          optional hierarchy level filter (1 or higher)
     * @param parentRegionId optional parent administrative region UUID filter
     * @param q              optional name prefix, short code, or subdivision code (such as CA-ON) filter
     * @param pageable       pagination parameters
     * @return page of matching region summaries without boundary geometry
     */
    @Get("/summaries")
    public Page<RegionSummary> searchRegionSummaries(
            @Nullable @QueryValue String country,
            @Nullable @QueryValue @Min(1) Integer level,
            @Nullable @QueryValue UUID parentRegionId,
            @Nullable @QueryValue String q,
            @Nullable @Valid Pageable pageable
    ) {
        return administrativeRegionService.searchRegionSummaries(
                country,
                level,
                parentRegionId,
                q,
                PageRequests.normalizePageable(pageable)
        );
    }

    /**
     * Lists state and territory region summaries sorted by name.
     * Prefer {@code GET /administrative-regions/summaries} or
     * {@code GET /administrative-regions/{id}/children} for multi-country lookups.
     *
     * @param pageable pagination parameters
     * @return page of level-1 region summaries
     */
    @Operation(deprecated = true)
    @Get("/states")
    public Page<RegionSummary> getStates(@Nullable @Valid Pageable pageable) {
        return administrativeRegionService.getStates(PageRequests.normalizePageable(pageable));
    }

    /**
     * Finds a state or territory region summary by two-letter code or name.
     * Prefer {@code GET /administrative-regions/summaries} or
     * {@code GET /administrative-regions/{id}/children} for multi-country lookups.
     *
     * @param state two-letter code, full name, or prefix
     * @return the matching state region summary, or empty if not found
     */
    @Operation(deprecated = true)
    @Get("/states/{state}")
    public Optional<RegionSummary> findState(@PathVariable String state) {
        return administrativeRegionService.findState(state);
    }

    /**
     * Lists county region summaries, optionally filtered by state code or name.
     * Prefer {@code GET /administrative-regions/summaries} or
     * {@code GET /administrative-regions/{id}/children} for multi-country lookups.
     *
     * @param state    optional two-letter code or state name filter
     * @param pageable pagination parameters
     * @return page of matching county region summaries
     */
    @Operation(deprecated = true)
    @Get("/counties")
    public Page<RegionSummary> getCounties(
            @Nullable @QueryValue String state,
            @Nullable @Valid Pageable pageable
    ) {
        return administrativeRegionService.getCounties(state, PageRequests.normalizePageable(pageable));
    }

    /**
     * Lists city region summaries, optionally filtered by state and county.
     * Prefer {@code GET /administrative-regions/summaries} or
     * {@code GET /administrative-regions/{id}/children} for multi-country lookups.
     *
     * @param state    optional state code or name filter
     * @param county   optional county name filter
     * @param pageable pagination parameters
     * @return page of matching city region summaries
     */
    @Operation(deprecated = true)
    @Get("/cities")
    public Page<RegionSummary> getCities(
            @Nullable @QueryValue String state,
            @Nullable @QueryValue String county,
            @Nullable @Valid Pageable pageable
    ) {
        return administrativeRegionService.getCities(state, county, PageRequests.normalizePageable(pageable));
    }

    /**
     * Finds active regional specialists nearest to the given coordinates.
     * Covering regions are ranked ahead of nearby regions outside the point.
     *
     * @param lat   latitude in degrees (-90 to 90)
     * @param lon   longitude in degrees (-180 to 180)
     * @param limit maximum number of specialists to return (1 to 50)
     * @return ordered list of active regional specialists
     */
    @Secured({SYSTEM_ADMIN_CLAIM, REGION_MANAGE_CLAIM, PROJECT_APPROVE_CLAIM})
    @Get("/specialists/nearest")
    public List<RegionSpecialist> getNearestSpecialists(
            @QueryValue @DecimalMin("-90") @DecimalMax("90") double lat,
            @QueryValue @DecimalMin("-180") @DecimalMax("180") double lon,
            @QueryValue(defaultValue = "10") @Min(1) @Max(50) int limit
    ) {
        return administrativeRegionService.findNearestSpecialists(lat, lon, limit);
    }

    /**
     * Retrieves an administrative region by its unique identifier.
     * Accessible to all authenticated platform roles.
     *
     * @param id the unique UUID of the administrative region
     * @return an Optional containing the matching administrative region, or empty if not found
     */
    @Get("/{id}")
    public Optional<AdministrativeRegion> getAdministrativeRegion(@PathVariable UUID id) {
        return administrativeRegionService.getAdministrativeRegionById(id);
    }

    /**
     * Lists direct child region summaries for a parent administrative region, optionally filtered by level.
     *
     * @param id       the unique UUID of the parent administrative region
     * @param level    optional hierarchy level filter (1 or higher)
     * @param pageable pagination parameters
     * @return page of child region summaries without boundary geometry
     */
    @Get("/{id}/children")
    public Page<RegionSummary> getChildRegions(
            @PathVariable UUID id,
            @Nullable @QueryValue @Min(1) Integer level,
            @Nullable @Valid Pageable pageable
    ) {
        return administrativeRegionService.getChildRegions(id, level, PageRequests.normalizePageable(pageable));
    }

    /**
     * Lists all assigned members of an administrative region.
     * Restricted to platform admins and directors of the target region.
     *
     * @param id        the unique UUID of the administrative region
     * @param principal the authenticated caller
     * @return list of assigned region users
     */
    @Secured({SYSTEM_ADMIN_CLAIM, REGION_MANAGE_CLAIM})
    @Get("/{id}/members")
    public List<RegionUser> getRegionMembers(@PathVariable UUID id, Principal principal) {
        return administrativeRegionService.getRegionMembers(id, UUID.fromString(principal.getName()));
    }

    /**
     * Creates and persists a new administrative region polygon.
     * Restricted to platform administrators.
     *
     * @param request   the administrative region creation request
     * @param principal the authenticated user making the request
     * @return the persisted administrative region
     */
    @Secured(SYSTEM_ADMIN_CLAIM)
    @Post
    public AdministrativeRegion addAdministrativeRegion(
            @Valid @Body CreateAdministrativeRegionRequest request,
            Principal principal
    ) {
        UUID actorUserId = UUID.fromString(principal.getName());
        return administrativeRegionService.createAdministrativeRegion(request, actorUserId);
    }

    /**
     * Updates an existing administrative region by ID.
     * Restricted to platform administrators.
     *
     * @param id        the unique UUID of the administrative region to update
     * @param request   the updated region request data
     * @param principal the authenticated user making the request
     * @return the updated administrative region
     */
    @Secured(SYSTEM_ADMIN_CLAIM)
    @Put("/{id}")
    public AdministrativeRegion updateAdministrativeRegion(
            @PathVariable UUID id,
            @Valid @Body UpdateAdministrativeRegionRequest request,
            Principal principal
    ) {
        UUID actorUserId = UUID.fromString(principal.getName());
        return administrativeRegionService.updateAdministrativeRegion(id, request, actorUserId);
    }

    /**
     * Deletes an administrative region by its unique identifier.
     * Restricted to platform administrators.
     *
     * @param id        the unique UUID of the administrative region to delete
     * @param principal the authenticated user making the request
     */
    @Secured(SYSTEM_ADMIN_CLAIM)
    @Delete("/{id}")
    public void deleteAdministrativeRegion(
            @PathVariable UUID id,
            Principal principal
    ) {
        UUID actorUserId = UUID.fromString(principal.getName());
        administrativeRegionService.deleteAdministrativeRegion(id, actorUserId);
    }

    /**
     * Ingests, simplifies, and validates a geographic boundary for an administrative region
     * from an authoritative external source such as US Census Bureau TIGERweb.
     * Restricted strictly to platform administrators.
     *
     * @param id        the unique UUID of the administrative region to update
     * @param request   the boundary ingestion request
     * @param principal the authenticated user making the request
     * @return the ingestion summary response
     */
    @Secured(SYSTEM_ADMIN_CLAIM)
    @Post("/{id}/boundary/ingest")
    public IngestBoundaryResponse ingestBoundary(
            @PathVariable UUID id,
            @Valid @Body IngestBoundaryRequest request,
            Principal principal
    ) {
        UUID actorUserId = UUID.fromString(principal.getName());
        return boundaryIngestionService.ingestBoundary(id, request, actorUserId);
    }

    /**
     * Syncs all US state and territory boundaries from US Census Bureau TIGERweb.
     * Restricted strictly to platform administrators.
     *
     * @param principal the authenticated user making the request
     * @return the sync summary response
     */
    @Secured(SYSTEM_ADMIN_CLAIM)
    @Post("/sync/us/states")
    public UsSyncResult syncUsStates(Principal principal) {
        UUID actorUserId = UUID.fromString(principal.getName());
        return usBoundarySyncService.syncStates(actorUserId);
    }

    /**
     * Syncs county boundaries for a US state or territory from US Census Bureau TIGERweb.
     * Restricted strictly to platform administrators.
     *
     * @param stateCode the two-letter USPS state or territory code
     * @param principal the authenticated user making the request
     * @return the sync summary response
     */
    @Secured(SYSTEM_ADMIN_CLAIM)
    @Post("/sync/us/states/{stateCode}/counties")
    public UsSyncResult syncUsCounties(
            @PathVariable String stateCode,
            Principal principal
    ) {
        UUID actorUserId = UUID.fromString(principal.getName());
        return usBoundarySyncService.syncStateCounties(stateCode, actorUserId);
    }

    /**
     * Syncs place boundaries for a US state or territory from US Census Bureau TIGERweb.
     * Restricted strictly to platform administrators.
     *
     * @param stateCode   the two-letter USPS state or territory code
     * @param includeCdps whether to include Census Designated Places in addition to incorporated places
     * @param principal   the authenticated user making the request
     * @return the sync summary response
     */
    @Secured(SYSTEM_ADMIN_CLAIM)
    @Post("/sync/us/states/{stateCode}/places")
    public UsSyncResult syncUsPlaces(
            @PathVariable String stateCode,
            @Nullable @QueryValue Boolean includeCdps,
            Principal principal
    ) {
        UUID actorUserId = UUID.fromString(principal.getName());
        return usBoundarySyncService.syncStatePlaces(stateCode, Boolean.TRUE.equals(includeCdps), actorUserId);
    }
}
