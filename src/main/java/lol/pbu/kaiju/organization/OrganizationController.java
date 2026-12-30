package lol.pbu.kaiju.organization;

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
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import lol.pbu.kaiju.config.CursoredQueryParams;
import lol.pbu.kaiju.moderation.ModerationService;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.shared.PageRequests;
import lol.pbu.kaiju.shared.SpatialMappingService;
import lol.pbu.kaiju.shared.Text;
import lol.pbu.kaiju.user.User;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.locationtech.jts.geom.Point;

import java.security.Principal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static io.micronaut.security.rules.SecurityRule.IS_AUTHENTICATED;
import static lol.pbu.kaiju.security.Permission.PROJECT_APPROVE_CLAIM;
import static lol.pbu.kaiju.security.Permission.REGION_MANAGE_CLAIM;
import static lol.pbu.kaiju.security.Permission.SYSTEM_ADMIN_CLAIM;

@ExecuteOn(TaskExecutors.VIRTUAL)
@Secured(IS_AUTHENTICATED)
@Controller("/organizations")
public class OrganizationController {

    public static final String DEFAULT_SORT_FIELD = "name";
    public static final Set<String> ALLOWED_SORT_FIELDS = Set.of(
            "id", DEFAULT_SORT_FIELD, "parentId", "isPublic", "verificationStatus",
            "verificationExpiresAt", "slug", "organizationType"
    );

    private final OrganizationService organizationService;
    private final OrganizationRepository organizationRepository;
    private final SpatialMappingService spatialMappingService;
    private final AuthorizationService authorizationService;
    private final ModerationService moderationService;

    public OrganizationController(
            OrganizationService organizationService,
            OrganizationRepository organizationRepository,
            SpatialMappingService spatialMappingService,
            AuthorizationService authorizationService,
            ModerationService moderationService
    ) {
        this.organizationService = organizationService;
        this.organizationRepository = organizationRepository;
        this.spatialMappingService = spatialMappingService;
        this.authorizationService = authorizationService;
        this.moderationService = moderationService;
    }

    @CursoredQueryParams
    @Secured(SYSTEM_ADMIN_CLAIM)
    @Get
    public CursoredPage<Organization> getOrganizations(
            @Parameter(hidden = true) @Nullable @Valid CursoredPageable pageable
    ) {
        return organizationService.getOrganizations(
                PageRequests.resolvePageable(pageable, DEFAULT_SORT_FIELD, ALLOWED_SORT_FIELDS)
        );
    }

    /**
     * Searches organizations by name.
     * Supports exact name matching when {@code exact=true} or when the search query is enclosed in quotes (e.g. "The Salvation Army").
     * Otherwise, performs an intelligent tiered ranking search where exact matches are ranked first, followed by prefix matches,
     * word-boundary matches, general substring matches, and typo-tolerant trigram similarity matches.
     *
     * @param name     the organization name or query string
     * @param exact    whether to force an exact case-insensitive match
     * @param pageable pagination parameters
     * @return a page of matching organizations
     */
    @Get("/search-by-name")
    public Page<Organization> searchByName(
            @QueryValue @NonNull String name,
            @QueryValue(defaultValue = "false") boolean exact,
            @Valid Pageable pageable
    ) {
        String trimmed = name.trim();
        if (trimmed.isEmpty()) {
            return Page.empty();
        }

        boolean isQuoted = (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length() >= 2)
                || (trimmed.startsWith("'") && trimmed.endsWith("'") && trimmed.length() >= 2);

        String unquoted = isQuoted ? trimmed.substring(1, trimmed.length() - 1).trim() : trimmed;
        if (unquoted.isEmpty()) {
            return Page.empty();
        }

        // Defend against pure wildcard injection (e.g. "%", "_", "%%")
        String strippedOfWildcards = unquoted.replace("%", "").replace("_", "").trim();
        if (strippedOfWildcards.isEmpty()) {
            return Page.empty();
        }

        Pageable effectivePageable = PageRequests.normalizePageable(pageable);
        if (exact || isQuoted) {
            return organizationRepository.searchByNameExact(unquoted, effectivePageable);
        } else {
            String escapedTerm = Text.escapeSqlLike(unquoted);
            String canonicalTerm = extractCanonicalTerm(unquoted);
            String escapedCanonical = Text.escapeSqlLike(canonicalTerm);
            Page<Organization> results = organizationRepository.searchByNameRanked(
                    unquoted,
                    escapedTerm,
                    canonicalTerm,
                    escapedCanonical,
                    effectivePageable
            );
            if (results.getTotalSize() == 0) {
                return organizationRepository.searchByNameFuzzy(
                        unquoted,
                        canonicalTerm,
                        effectivePageable
                );
            }
            return results;
        }
    }

    /**
     * Searches organizations by geographic coordinates and radius.
     * Finds organizations associated with locations within {@code radiusMeters} of the given point,
     * ordered by distance ascending.
     *
     * @param longitude    the longitude of the center point
     * @param latitude     the latitude of the center point
     * @param radiusMeters the search radius in meters
     * @param pageable     pagination parameters
     * @return a page of organizations within range, closest first
     */
    @Get("/search-by-location")
    public Page<Organization> searchByLocation(
            @QueryValue @Min(-180) @Max(180) double longitude,
            @QueryValue @Min(-90) @Max(90) double latitude,
            @QueryValue @Positive @Max(500000) double radiusMeters,
            @Valid Pageable pageable
    ) {
        Pageable effectivePageable = PageRequests.normalizePageable(pageable);
        Point point = spatialMappingService.toPoint(longitude, latitude);
        return organizationRepository.searchByLocation(point, radiusMeters, effectivePageable);
    }

    /**
     * Searches organizations associated with an administrative region.
     * Only returns verified, public organizations operating within the specified region.
     *
     * @param regionId the unique identifier of the administrative region
     * @param pageable pagination parameters
     * @return a page of matching organizations in the region
     */
    @Get("/search-by-region")
    public Page<Organization> searchByRegion(
            @QueryValue @NonNull UUID regionId,
            @Valid Pageable pageable
    ) {
        Pageable effectivePageable = PageRequests.normalizePageable(pageable);
        return organizationRepository.searchByRegion(regionId, effectivePageable);
    }

    private static String extractCanonicalTerm(String term) {
        return term.replaceFirst("^(?i)(the|a|an)\\s+", "").trim();
    }

    @Get("/{id}")
    public Optional<Organization> getOrganization(@PathVariable UUID id, Principal principal) {
        UUID callerId = UUID.fromString(principal.getName());
        User actor = authorizationService.requireActor(callerId);
        return organizationService.getOrganizationById(id)
                .filter(org -> authorizationService.canViewOrganizationForActor(actor, org));
    }

    @Post
    public Organization addOrganization(@Valid @Body CreateOrganizationRequest request, Principal principal) {
        UUID creatorUserId = UUID.fromString(principal.getName());
        Organization organization = Organization.forCreation(
                request.name(),
                request.websiteUrl(),
                request.logoUrl(),
                request.parentId(),
                request.isPublic(),
                new OrganizationProfile(
                        request.slug(),
                        request.description(),
                        request.contactEmail(),
                        request.contactPhone()
                ),
                request.organizationType()
        );
        return organizationService.createOrganization(organization, creatorUserId);
    }

    /**
     * Updates an existing organization by ID.
     * Verifies that the caller is a global admin or organization manager before checking if the organization exists.
     * Throws 403 FORBIDDEN if unauthorized, or 404 NOT_FOUND if the organization does not exist.
     *
     * @param id        the ID of the organization to update
     * @param request   the updated organization request
     * @param principal the authenticated principal
     * @return the updated organization
     */
    @Put("/{id}")
    public Organization updateOrganization(@PathVariable UUID id, @Valid @Body UpdateOrganizationRequest request, Principal principal) {
        Organization candidate = Organization.forUpdate(
                id,
                request.name(),
                request.websiteUrl(),
                request.logoUrl(),
                request.parentId(),
                request.isPublic(),
                new OrganizationProfile(
                        request.slug(),
                        request.description(),
                        request.contactEmail(),
                        request.contactPhone()
                )
        );
        UUID actorUserId = UUID.fromString(principal.getName());
        return organizationService.updateOrganization(id, candidate, actorUserId);
    }

    /**
     * Deletes an organization by ID.
     * Verifies that the caller is an organization admin or system admin before deleting the organization.
     * Throws 403 FORBIDDEN if unauthorized, or 404 NOT_FOUND if the organization does not exist.
     *
     * @param id        the ID of the organization to delete
     * @param principal the authenticated principal
     */
    @Delete("/{id}")
    public void deleteOrganization(@PathVariable UUID id, Principal principal) {
        UUID actorUserId = UUID.fromString(principal.getName());
        organizationService.deleteOrganization(id, actorUserId);
    }

    @Secured({SYSTEM_ADMIN_CLAIM, REGION_MANAGE_CLAIM, PROJECT_APPROVE_CLAIM})
    @Put("/{id}/verification")
    public Organization updateVerificationStatus(
            @PathVariable UUID id,
            @Valid @Body UpdateOrganizationVerificationRequest request,
            Principal principal
    ) {
        UUID actorUserId = UUID.fromString(principal.getName());
        return moderationService.updateOrganizationVerificationStatus(id, request.status(), request.reason(), actorUserId);
    }

    @Get("/{id}/members")
    public List<OrganizationUser> getOrganizationMembers(@PathVariable UUID id, Principal principal) {
        UUID actorUserId = UUID.fromString(principal.getName());
        return organizationService.getOrganizationMembers(id, actorUserId);
    }

    @Post("/{id}/lead-admin/transfer")
    public OrganizationUser transferLeadOrgAdmin(
            @PathVariable UUID id,
            @Valid @Body TransferLeadOrgAdminRequest request,
            Principal principal
    ) {
        UUID actorUserId = UUID.fromString(principal.getName());
        return organizationService.transferLeadOrgAdmin(id, request.newLeadUserId(), actorUserId);
    }

    @Post("/{id}/endorsement-requests")
    public OrganizationEndorsement requestEndorsement(
            @PathVariable UUID id,
            @Valid @Body CreateOrganizationEndorsementRequest request,
            Principal principal
    ) {
        UUID actorUserId = UUID.fromString(principal.getName());
        return organizationService.requestEndorsement(
                id,
                request.endorsingOrganizationId(),
                request.message(),
                actorUserId
        );
    }

    @Put("/{id}/endorsements/{endorsementId}")
    public OrganizationEndorsement decideEndorsement(
            @PathVariable UUID id,
            @PathVariable UUID endorsementId,
            @Valid @Body UpdateOrganizationEndorsementRequest request,
            Principal principal
    ) {
        UUID actorUserId = UUID.fromString(principal.getName());
        return organizationService.decideEndorsement(
                id,
                endorsementId,
                request.status(),
                request.reason(),
                actorUserId
        );
    }

    @Get("/{id}/endorsements")
    public List<OrganizationEndorsement> getEndorsements(@PathVariable UUID id, Principal principal) {
        UUID actorUserId = UUID.fromString(principal.getName());
        return organizationService.getEndorsementsForOrganization(id, actorUserId);
    }
}
