package lol.pbu.kaiju.region;

import io.micronaut.data.exceptions.DataAccessException;
import io.micronaut.data.jdbc.runtime.JdbcOperations;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.serde.ObjectMapper;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.audit.AuditService;
import lol.pbu.kaiju.audit.RegionAuditAction;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.shared.PageRequests;
import lol.pbu.kaiju.shared.SpatialMappingService;
import lol.pbu.kaiju.shared.SqlErrors;
import lol.pbu.kaiju.shared.Text;
import lol.pbu.kaiju.user.User;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.locationtech.jts.geom.Polygon;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

@Singleton
public class DefaultAdministrativeRegionService implements AdministrativeRegionService {

    private static final Logger LOG = LoggerFactory.getLogger(DefaultAdministrativeRegionService.class);

    private static final String REGION_NOT_FOUND = "Administrative region not found";
    private static final String REGION_USER_NOT_FOUND = "Region user not found";
    private static final String REGION_USER_ALREADY_EXISTS = "User is already assigned to this administrative region";
    private static final String PARENT_NOT_FOUND = "Parent administrative region does not exist";
    private static final String INVALID_GEOMETRY = "Region geometry is topologically invalid";
    private static final String STATE_FILTER_LABEL = "State";
    private static final String COUNTY_FILTER_LABEL = "County";
    private static final String COUNTRY_FILTER_LABEL = "Country";
    private static final String QUERY_FILTER_LABEL = "Query";
    private static final int MAX_REGION_FILTER_LENGTH = 255;
    private static final int MIN_SPECIALIST_LIMIT = 1;
    private static final int MAX_SPECIALIST_LIMIT = 50;

    private static final Pattern CITY_SUFFIX_PATTERN =
            Pattern.compile("(?i)\\s+(Downtown Core|Downtown|City Core)$");
    private static final Pattern COUNTY_SUFFIX_PATTERN =
            Pattern.compile("(?i)\\s+Region$");
    private static final Pattern STATE_SUFFIX_PATTERN =
            Pattern.compile("(?i)\\s+(State Region|State|Region)$");

    private static final Map<String, String> STATE_NAME_TO_CODE = Map.ofEntries(
            Map.entry("alabama", "AL"),
            Map.entry("alaska", "AK"),
            Map.entry("arizona", "AZ"),
            Map.entry("arkansas", "AR"),
            Map.entry("california", "CA"),
            Map.entry("colorado", "CO"),
            Map.entry("connecticut", "CT"),
            Map.entry("delaware", "DE"),
            Map.entry("florida", "FL"),
            Map.entry("georgia", "GA"),
            Map.entry("hawaii", "HI"),
            Map.entry("idaho", "ID"),
            Map.entry("illinois", "IL"),
            Map.entry("indiana", "IN"),
            Map.entry("iowa", "IA"),
            Map.entry("kansas", "KS"),
            Map.entry("kentucky", "KY"),
            Map.entry("louisiana", "LA"),
            Map.entry("maine", "ME"),
            Map.entry("maryland", "MD"),
            Map.entry("massachusetts", "MA"),
            Map.entry("michigan", "MI"),
            Map.entry("minnesota", "MN"),
            Map.entry("mississippi", "MS"),
            Map.entry("missouri", "MO"),
            Map.entry("montana", "MT"),
            Map.entry("nebraska", "NE"),
            Map.entry("nevada", "NV"),
            Map.entry("new hampshire", "NH"),
            Map.entry("new jersey", "NJ"),
            Map.entry("new mexico", "NM"),
            Map.entry("new york", "NY"),
            Map.entry("north carolina", "NC"),
            Map.entry("north dakota", "ND"),
            Map.entry("ohio", "OH"),
            Map.entry("oklahoma", "OK"),
            Map.entry("oregon", "OR"),
            Map.entry("pennsylvania", "PA"),
            Map.entry("rhode island", "RI"),
            Map.entry("south carolina", "SC"),
            Map.entry("south dakota", "SD"),
            Map.entry("tennessee", "TN"),
            Map.entry("texas", "TX"),
            Map.entry("utah", "UT"),
            Map.entry("vermont", "VT"),
            Map.entry("virginia", "VA"),
            Map.entry("washington", "WA"),
            Map.entry("west virginia", "WV"),
            Map.entry("wisconsin", "WI"),
            Map.entry("wyoming", "WY"),
            Map.entry("district of columbia", "DC"),
            Map.entry("puerto rico", "PR"),
            Map.entry("united states virgin islands", "VI"),
            Map.entry("u.s. virgin islands", "VI"),
            Map.entry("virgin islands", "VI"),
            Map.entry("guam", "GU"),
            Map.entry("american samoa", "AS"),
            Map.entry("commonwealth of the northern mariana islands", "MP"),
            Map.entry("northern mariana islands", "MP")
    );

    private final AdministrativeRegionRepository regionRepository;
    private final RegionUserRepository regionUserRepository;
    private final AuthorizationService authorizationService;
    private final SpatialMappingService spatialMappingService;
    private final AuditService auditService;
    private final JdbcOperations jdbcOperations;
    private final ObjectMapper objectMapper;

    public DefaultAdministrativeRegionService(
            AdministrativeRegionRepository regionRepository,
            RegionUserRepository regionUserRepository,
            AuthorizationService authorizationService,
            SpatialMappingService spatialMappingService,
            AuditService auditService,
            JdbcOperations jdbcOperations,
            ObjectMapper objectMapper
    ) {
        this.regionRepository = regionRepository;
        this.regionUserRepository = regionUserRepository;
        this.authorizationService = authorizationService;
        this.spatialMappingService = spatialMappingService;
        this.auditService = auditService;
        this.jdbcOperations = jdbcOperations;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<AdministrativeRegion> getAdministrativeRegions(@NonNull CursoredPageable pageable) {
        return regionRepository.findAll(pageable);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<AdministrativeRegion> getAdministrativeRegionById(@NonNull UUID id) {
        return regionRepository.findById(id);
    }

    @Override
    @Transactional
    @NonNull
    public AdministrativeRegion createAdministrativeRegion(
            @NonNull CreateAdministrativeRegionRequest request,
            @NonNull UUID actorUserId
    ) {
        User actor = resolveActor(actorUserId);
        Polygon polygon = spatialMappingService.toValidPolygon(request.coordinates(), INVALID_GEOMETRY);

        UUID parentRegionId = request.parentRegionId();
        AdministrativeRegion parent = null;
        if (parentRegionId != null) {
            parent = regionRepository.findById(parentRegionId)
                    .orElseThrow(() -> new HttpStatusException(HttpStatus.BAD_REQUEST, PARENT_NOT_FOUND));
        }

        Integer level = determineLevel(parent);
        String countryCode = parent != null ? parent.countryCode() : "US";
        String stateCode = parent != null ? parent.stateCode() : null;
        String timeZone = parent != null ? parent.timeZone() : null;

        AdministrativeRegion region = AdministrativeRegion.forCreation(
                request.name(),
                parentRegionId,
                polygon,
                level,
                countryCode,
                stateCode,
                timeZone
        );
        AdministrativeRegion saved = regionRepository.save(region);

        String metadata = buildMetadata(Map.of("name", saved.name()));
        auditService.recordAdministrativeRegionAudit(saved.id(), actor, RegionAuditAction.CREATE, metadata);
        return saved;
    }

    @Override
    @Transactional
    @NonNull
    public AdministrativeRegion updateAdministrativeRegion(
            @NonNull UUID id,
            @NonNull UpdateAdministrativeRegionRequest request,
            @NonNull UUID actorUserId
    ) {
        User actor = resolveActor(actorUserId);
        Polygon polygon = spatialMappingService.toValidPolygon(request.coordinates(), INVALID_GEOMETRY);

        // Lock the region tree before reading existing.parentRegionId() so concurrent reparents cannot form cycles.
        regionRepository.lockHierarchy();

        AdministrativeRegion existing = regionRepository.findById(id)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, REGION_NOT_FOUND));

        UUID parentRegionId = request.parentRegionId();
        validateParentRegionChange(id, existing.parentRegionId(), parentRegionId);

        AdministrativeRegion updated = existing.withUpdatedDetails(
                request.name(),
                parentRegionId,
                polygon
        );
        AdministrativeRegion saved = regionRepository.update(updated);

        String metadata = buildMetadata(Map.of("previousName", existing.name(), "newName", saved.name()));
        auditService.recordAdministrativeRegionAudit(id, actor, RegionAuditAction.UPDATE, metadata);
        return saved;
    }

    private void validateParentRegionChange(
            UUID regionId,
            @Nullable UUID currentParentRegionId,
            @Nullable UUID newParentRegionId
    ) {
        if (newParentRegionId == null) {
            return;
        }
        if (regionId.equals(newParentRegionId)) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "An administrative region cannot be its own parent");
        }
        if (newParentRegionId.equals(currentParentRegionId)) {
            return;
        }
        if (!regionRepository.existsById(newParentRegionId)) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, PARENT_NOT_FOUND);
        }
        if (regionRepository.isAncestor(regionId, newParentRegionId)) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "An administrative region cannot be moved under one of its descendants"
            );
        }
    }

    @Override
    @Transactional
    public void deleteAdministrativeRegion(@NonNull UUID id, @NonNull UUID actorUserId) {
        User actor = resolveActor(actorUserId);

        String deletedName = regionRepository.deleteAndReturnName(id)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, REGION_NOT_FOUND));

        String metadata = buildMetadata(Map.of("deletedName", deletedName));
        auditService.recordAdministrativeRegionAudit(id, actor, RegionAuditAction.DELETE, metadata);
    }

    @Override
    @Transactional
    @NonNull
    public IngestBoundaryResponse applyIngestedBoundary(
            @NonNull UUID regionId,
            @NonNull String geomJson,
            double tolerance,
            @NonNull String sourceUrl,
            @NonNull UUID actorUserId
    ) {
        User actor = resolveActor(actorUserId);

        IngestBoundaryResponse response = BoundaryIngestionService.executeBoundaryUpdate(
                jdbcOperations,
                regionId,
                geomJson,
                tolerance
        );

        String metadata = buildMetadata(Map.of(
                "sourceUrl", sourceUrl,
                "tolerance", tolerance,
                "originalPoints", response.originalPoints(),
                "simplifiedPoints", response.simplifiedPoints(),
                "reductionRatio", response.reductionRatio()
        ));
        auditService.recordAdministrativeRegionAudit(regionId, actor, RegionAuditAction.BOUNDARY_INGEST, metadata);

        return response;
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<RegionCoordinateResolution> resolveCoordinates(double lat, double lon) {
        List<CoveringRegion> regions = findCoveringRegions(lat, lon);
        if (regions.isEmpty()) {
            return Optional.empty();
        }

        String countryCode = regions.stream()
                .map(CoveringRegion::countryCode)
                .map(Text::normalize)
                .filter(Objects::nonNull)
                .map(code -> code.toUpperCase(Locale.ROOT))
                .findFirst()
                .orElse(null);

        String localityName = regions.stream()
                .filter(r -> r.level() != null && r.level() >= 3)
                .map(r -> normalizeRegionName(r, countryCode, CITY_SUFFIX_PATTERN))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);

        String level2Name = regions.stream()
                .filter(r -> r.level() != null && r.level() == 2)
                .map(r -> normalizeRegionName(r, countryCode, COUNTY_SUFFIX_PATTERN))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);

        String subdivisionName = regions.stream()
                .filter(r -> r.level() != null && r.level() == 1)
                .map(r -> normalizeRegionName(r, countryCode, STATE_SUFFIX_PATTERN))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);

        String subdivisionCode = regions.stream()
                .filter(r -> r.level() != null && r.level() == 1)
                .map(r -> RegionSummary.formatSubdivisionCode(r.countryCode(), r.stateCode()))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);

        String state = regions.stream()
                .filter(r -> r.level() != null && r.level() == 1)
                .map(r -> normalizeLegacyState(r, countryCode))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);

        String timeZone = regions.stream()
                .map(CoveringRegion::timeZone)
                .map(Text::normalize)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);

        if (localityName == null
                && level2Name == null
                && state == null
                && subdivisionName == null
                && subdivisionCode == null
                && timeZone == null) {
            return Optional.empty();
        }
        return Optional.of(new RegionCoordinateResolution(
                state,
                level2Name,
                localityName,
                timeZone,
                countryCode,
                subdivisionName,
                subdivisionCode,
                level2Name,
                localityName
        ));
    }

    private static boolean isUsRegion(CoveringRegion region, @Nullable String fallbackCountryCode) {
        String effectiveCountry = Text.normalize(region.countryCode());
        if (effectiveCountry == null) {
            effectiveCountry = fallbackCountryCode;
        }
        return effectiveCountry == null || "US".equalsIgnoreCase(effectiveCountry);
    }

    @Nullable
    private static String normalizeRegionName(
            CoveringRegion region,
            @Nullable String fallbackCountryCode,
            Pattern usSuffixPattern
    ) {
        String trimmed = Text.normalize(region.name());
        if (trimmed == null) {
            return null;
        }
        if (!isUsRegion(region, fallbackCountryCode)) {
            return trimmed;
        }
        return Text.normalize(usSuffixPattern.matcher(trimmed).replaceAll(""));
    }

    @Nullable
    private String normalizeLegacyState(CoveringRegion region, @Nullable String fallbackCountryCode) {
        String trimmedCode = Text.normalize(region.stateCode());
        if (trimmedCode != null) {
            return trimmedCode;
        }
        String trimmedName = Text.normalize(region.name());
        if (trimmedName == null) {
            return null;
        }
        if (!isUsRegion(region, fallbackCountryCode)) {
            return trimmedName;
        }
        String stripped = Text.normalize(STATE_SUFFIX_PATTERN.matcher(trimmedName).replaceAll(""));
        if (stripped == null) {
            return null;
        }
        if (stripped.length() == 2) {
            return stripped.toUpperCase(Locale.ROOT);
        }
        String lookup = STATE_NAME_TO_CODE.get(stripped.toLowerCase(Locale.ROOT));
        return lookup != null ? lookup : stripped;
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Page<RegionSummary> searchRegionSummaries(
            @Nullable String country,
            @Nullable Integer level,
            @Nullable UUID parentRegionId,
            @Nullable String query,
            @Nullable Pageable pageable
    ) {
        String normalizedCountry = normalizeRegionFilter(country, COUNTRY_FILTER_LABEL);
        String normalizedQuery = normalizeRegionFilter(query, QUERY_FILTER_LABEL);
        validateMinLevel(level);
        Pageable normalizedPageable = PageRequests.normalizePageable(pageable);
        String prefixPattern = normalizedQuery != null ? prefixPattern(normalizedQuery) : null;
        return regionRepository.searchSummaries(
                normalizedCountry,
                level,
                parentRegionId,
                normalizedQuery,
                prefixPattern,
                normalizedPageable
        );
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Page<RegionSummary> getChildRegions(
            @NonNull UUID parentRegionId,
            @Nullable Integer level,
            @Nullable Pageable pageable
    ) {
        validateMinLevel(level);
        Pageable normalizedPageable = PageRequests.normalizePageable(pageable);
        if (!regionRepository.existsById(parentRegionId)) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, REGION_NOT_FOUND);
        }
        return regionRepository.searchSummaries(null, level, parentRegionId, null, null, normalizedPageable);
    }

    private static void validateMinLevel(@Nullable Integer level) {
        if (level != null && level < 1) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Level must be at least 1");
        }
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Page<RegionSummary> getStates(@Nullable Pageable pageable) {
        return regionRepository.findSummariesByLevel(1, PageRequests.normalizePageable(pageable));
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<RegionSummary> findState(@Nullable String state) {
        String term = normalizeRegionFilter(state, STATE_FILTER_LABEL);
        if (term == null) {
            return Optional.empty();
        }
        return findNormalizedState(term);
    }

    private Optional<RegionSummary> findNormalizedState(String term) {
        String code = term.length() == 2 ? term : STATE_NAME_TO_CODE.get(term.toLowerCase(Locale.ROOT));
        if (code != null) {
            Optional<RegionSummary> byCode = regionRepository.findFirstSummaryByLevelAndStateCode(1, code);
            if (byCode.isPresent()) {
                return byCode;
            }
        }
        return regionRepository.findStateByTerm(term, prefixPattern(term));
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Page<RegionSummary> getCounties(@Nullable String state, @Nullable Pageable pageable) {
        Pageable normalized = PageRequests.normalizePageable(pageable);
        String term = normalizeRegionFilter(state, STATE_FILTER_LABEL);
        if (term == null) {
            return regionRepository.findSummariesByLevel(2, normalized);
        }
        return findNormalizedState(term)
                .map(s -> regionRepository.findSummariesByLevelAndParentRegionId(2, s.id(), normalized))
                .orElseGet(() -> emptySummaryPage(normalized));
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Page<RegionSummary> getCities(
            @Nullable String state,
            @Nullable String county,
            @Nullable Pageable pageable
    ) {
        Pageable normalized = PageRequests.normalizePageable(pageable);
        String normalizedState = normalizeRegionFilter(state, STATE_FILTER_LABEL);
        String normalizedCounty = normalizeRegionFilter(county, COUNTY_FILTER_LABEL);
        if (normalizedCounty != null) {
            return getCitiesInCounty(normalizedState, normalizedCounty, normalized);
        }
        if (normalizedState != null) {
            String resolvedCode = findNormalizedState(normalizedState)
                    .map(RegionSummary::stateCode)
                    .orElse(null);
            String stateCode = resolvedCode != null && !resolvedCode.isBlank() ? resolvedCode : normalizedState;
            return regionRepository.findSummariesByLevelAndStateCode(3, stateCode, normalized);
        }
        return regionRepository.findSummariesByLevel(3, normalized);
    }

    private Page<RegionSummary> getCitiesInCounty(
            @Nullable String normalizedState,
            String normalizedCounty,
            Pageable normalized
    ) {
        String prefix = prefixPattern(normalizedCounty);
        Optional<UUID> countyId;
        if (normalizedState != null) {
            Optional<RegionSummary> resolvedState = findNormalizedState(normalizedState);
            if (resolvedState.isEmpty()) {
                return emptySummaryPage(normalized);
            }
            countyId = regionRepository.findMatchingCountyIdInState(resolvedState.get().id(), normalizedCounty, prefix);
        } else {
            countyId = regionRepository.findMatchingCountyIdAnyState(normalizedCounty, prefix);
        }
        return countyId
                .map(id -> regionRepository.findCitySummariesInCounty(id, normalized))
                .orElseGet(() -> emptySummaryPage(normalized));
    }

    @Nullable
    private static String normalizeRegionFilter(@Nullable String rawValue, String filterLabel) {
        if (rawValue == null) {
            return null;
        }
        if (rawValue.length() > MAX_REGION_FILTER_LENGTH) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    filterLabel + " filter must be at most " + MAX_REGION_FILTER_LENGTH + " characters"
            );
        }
        if (rawValue.indexOf('\0') >= 0) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, filterLabel + " filter contains invalid characters");
        }
        return Text.normalize(rawValue);
    }

    private static String prefixPattern(String term) {
        return Text.escapeSqlLike(term) + "%";
    }

    private static Page<RegionSummary> emptySummaryPage(Pageable pageable) {
        return Page.of(List.of(), pageable, 0L);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public List<CoveringRegion> findCoveringRegions(double lat, double lon) {
        if (!isValidCoordinates(lat, lon)) {
            return List.of();
        }
        List<CoveringRegion> regions = regionRepository.findCoveringRegions(lat, lon);
        return regions == null ? List.of() : regions;
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<CoveringRegion> findMostSpecificRegion(double lat, double lon) {
        return findCoveringRegions(lat, lon).stream().findFirst();
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public List<RegionSpecialist> findSpecialistsForRegion(@NonNull UUID regionId) {
        List<RegionSpecialist> specialists = regionUserRepository.findActiveSpecialistsInRegion(regionId);
        return specialists == null ? List.of() : specialists;
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public List<RegionSpecialist> findNearestSpecialists(double lat, double lon, int limit) {
        if (!isValidCoordinates(lat, lon)) {
            return List.of();
        }
        int clampedLimit = Math.clamp(limit, MIN_SPECIALIST_LIMIT, MAX_SPECIALIST_LIMIT);
        List<RegionSpecialist> specialists = regionUserRepository.findNearestActiveSpecialists(lat, lon, clampedLimit);
        return specialists == null ? List.of() : specialists;
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<RegionUser> getRegionUsers(@NonNull CursoredPageable pageable) {
        return regionUserRepository.findAll(pageable);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<RegionUser> getRegionUser(
            @NonNull UUID userId,
            @NonNull UUID regionId,
            @NonNull UUID actorUserId
    ) {
        authorizationService.authorizeRegionUserView(actorUserId, userId, regionId);
        return regionUserRepository.findById(new RegionUserId(userId, regionId));
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public List<RegionUser> getRegionMembers(@NonNull UUID regionId, @NonNull UUID actorUserId) {
        // Check region authority before region lookup so unauthorized callers always get 403 before 404.
        authorizationService.authorizeRegionDirector(actorUserId, regionId);
        if (!regionRepository.existsById(regionId)) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, REGION_NOT_FOUND);
        }
        List<RegionUser> members = regionUserRepository.findByIdRegionId(regionId);
        return members == null ? List.of() : members;
    }

    @Override
    @Transactional
    @NonNull
    public RegionUser addRegionUser(@NonNull CreateRegionUserRequest request, @NonNull UUID actorUserId) {
        authorizeAndLockRegionDirector(actorUserId, request.regionId());
        User targetUser = authorizationService.requireActiveUser(request.userId());
        RegionUserId id = new RegionUserId(request.userId(), request.regionId());
        if (regionUserRepository.existsById(id)) {
            throw new HttpStatusException(HttpStatus.CONFLICT, REGION_USER_ALREADY_EXISTS);
        }
        validateRegionRoleEligibility(targetUser, request.role());
        try {
            return regionUserRepository.save(new RegionUser(id, request.role()));
        } catch (DataAccessException ex) {
            if (SqlErrors.hasSqlState(ex, "23505")) {
                throw new HttpStatusException(HttpStatus.CONFLICT, REGION_USER_ALREADY_EXISTS);
            }
            throw ex;
        }
    }

    @Override
    @Transactional
    @NonNull
    public RegionUser updateRegionUser(
            @NonNull UUID userId,
            @NonNull UUID regionId,
            @NonNull UpdateRegionUserRequest request,
            @NonNull UUID actorUserId
    ) {
        authorizeAndLockRegionDirector(actorUserId, regionId);
        User targetUser = authorizationService.requireActiveUser(userId);
        RegionUserId id = new RegionUserId(userId, regionId);
        RegionUser existing = regionUserRepository.findById(id)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, REGION_USER_NOT_FOUND));
        authorizePeerDirectorChange(existing, actorUserId, userId);
        validateRegionRoleEligibility(targetUser, request.role());
        if (existing.role() == RegionUserRole.REGION_DIRECTOR
                && request.role() != RegionUserRole.REGION_DIRECTOR
                && regionUserRepository.isSoleActiveDirector(regionId, userId)) {
            throw new HttpStatusException(HttpStatus.CONFLICT, "Cannot demote the last remaining region director");
        }
        long updatedCount = regionUserRepository.updateRole(userId, regionId, request.role());
        if (updatedCount == 0) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, REGION_USER_NOT_FOUND);
        }
        return new RegionUser(id, request.role());
    }

    @Override
    @Transactional
    public void deleteRegionUser(@NonNull UUID userId, @NonNull UUID regionId, @NonNull UUID actorUserId) {
        authorizeAndLockRegionDirector(actorUserId, regionId);
        RegionUserId id = new RegionUserId(userId, regionId);
        RegionUser existing = regionUserRepository.findById(id)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, REGION_USER_NOT_FOUND));
        authorizePeerDirectorChange(existing, actorUserId, userId);
        if (existing.role() == RegionUserRole.REGION_DIRECTOR
                && regionUserRepository.isSoleActiveDirector(regionId, userId)) {
            throw new HttpStatusException(HttpStatus.CONFLICT, "Cannot remove the last remaining region director");
        }
        long deletedCount = regionUserRepository.removeById(id);
        if (deletedCount == 0) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, REGION_USER_NOT_FOUND);
        }
    }

    private void authorizeAndLockRegionDirector(UUID actorUserId, UUID regionId) {
        authorizationService.authorizeRegionDirector(actorUserId, regionId);
        lockRegionOrThrow(regionId);
        // Re-check under the row lock so concurrent director changes cannot outlive the pre-lock check.
        authorizationService.authorizeRegionDirector(actorUserId, regionId);
    }

    private void lockRegionOrThrow(UUID regionId) {
        regionRepository.lockByIdForUpdate(regionId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, REGION_NOT_FOUND));
    }

    private void authorizePeerDirectorChange(RegionUser existing, UUID actorUserId, UUID targetUserId) {
        if (existing.role() == RegionUserRole.REGION_DIRECTOR && !actorUserId.equals(targetUserId)) {
            authorizationService.authorizeSystemAdmin(actorUserId);
        }
    }

    private void validateRegionRoleEligibility(User targetUser, RegionUserRole targetRole) {
        if (targetRole == RegionUserRole.REGION_DIRECTOR && !targetUser.role().canBeRegionDirector()) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "User must have system role REGION_DIRECTOR or GLOBAL_ADMIN to be assigned as a region director"
            );
        }
    }

    private static boolean isValidCoordinates(double lat, double lon) {
        return Double.isFinite(lat)
                && Double.isFinite(lon)
                && lat >= -90.0
                && lat <= 90.0
                && lon >= -180.0
                && lon <= 180.0;
    }

    private Integer determineLevel(@Nullable AdministrativeRegion parent) {
        if (parent == null) {
            return 1;
        }
        if (parent.level() != null) {
            return parent.level() + 1;
        }
        return 2;
    }

    private User resolveActor(UUID actorUserId) {
        return authorizationService.requireActor(actorUserId);
    }

    private String buildMetadata(Map<String, ?> data) {
        try {
            return objectMapper.writeValueAsString(data);
        } catch (IOException e) {
            LOG.error("Failed to serialize audit log metadata: {}", e.getMessage(), e);
            throw new HttpStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to serialize audit metadata");
        }
    }
}
