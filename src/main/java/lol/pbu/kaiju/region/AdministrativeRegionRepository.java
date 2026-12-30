package lol.pbu.kaiju.region;

import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.data.repository.PageableRepository;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static io.micronaut.data.model.query.builder.sql.Dialect.POSTGRES;

@JdbcRepository(dialect = POSTGRES)
public interface AdministrativeRegionRepository extends PageableRepository<AdministrativeRegion, UUID> {

    @Query("SELECT id FROM administrative_regions WHERE id = :id FOR UPDATE")
    Optional<UUID> lockByIdForUpdate(@NonNull UUID id);

    @NonNull
    CursoredPage<AdministrativeRegion> findAll(@NonNull CursoredPageable pageable);

    long removeById(@NonNull UUID id);

    @Query(value = "DELETE FROM administrative_regions WHERE id = :id RETURNING name", nativeQuery = true)
    Optional<String> deleteAndReturnName(@NonNull UUID id);

    @Query("SELECT CAST(pg_advisory_xact_lock(hashtextextended('administrative-region-hierarchy', 0)) AS TEXT)")
    String lockHierarchy();

    @Query(value = """
        WITH RECURSIVE ancestors (id, parent_region_id, path) AS (
            SELECT id, parent_region_id, ARRAY[id]
            FROM administrative_regions
            WHERE id = :candidateParentId
            UNION ALL
            SELECT r.id, r.parent_region_id, a.path || r.id
            FROM administrative_regions r
            JOIN ancestors a ON r.id = a.parent_region_id
            WHERE NOT (r.id = ANY(a.path))
        )
        SELECT EXISTS (SELECT 1 FROM ancestors WHERE id = :regionId)
    """, nativeQuery = true)
    boolean isAncestor(@NonNull UUID regionId, @NonNull UUID candidateParentId);

    @Query(value = """
        SELECT id, name, level, country_code, state_code, time_zone
        FROM administrative_regions
        WHERE ST_Covers(geom, ST_SetSRID(ST_Point(:lon, :lat), 4326)::geography)
        ORDER BY level DESC NULLS LAST, COALESCE(area_sq_m, ST_Area(geom)) ASC
    """, nativeQuery = true)
    List<CoveringRegion> findCoveringRegions(double lat, double lon);

    String SUBDIVISION_CODE_EXPR =
            "CASE WHEN state_code IS NULL OR BTRIM(state_code) = '' THEN NULL "
                    + "WHEN country_code IS NULL OR BTRIM(country_code) = '' "
                    + "OR STARTS_WITH(UPPER(BTRIM(state_code)), UPPER(BTRIM(country_code)) || '-') "
                    + "THEN UPPER(BTRIM(state_code)) "
                    + "ELSE UPPER(BTRIM(country_code)) || '-' || UPPER(BTRIM(state_code)) END";
    String CITY_SUBDIVISION_CODE_SQL =
            "CASE WHEN r.state_code IS NULL OR BTRIM(r.state_code) = '' THEN NULL "
                    + "WHEN r.country_code IS NULL OR BTRIM(r.country_code) = '' "
                    + "OR STARTS_WITH(UPPER(BTRIM(r.state_code)), UPPER(BTRIM(r.country_code)) || '-') "
                    + "THEN UPPER(BTRIM(r.state_code)) "
                    + "ELSE UPPER(BTRIM(r.country_code)) || '-' || UPPER(BTRIM(r.state_code)) END AS subdivision_code";
    String SUMMARY_COLUMNS =
            "id, name, parent_region_id, level, country_code, state_code, "
                    + SUBDIVISION_CODE_EXPR
                    + " AS subdivision_code, time_zone, geoid";
    String SELECT_SUMMARY_FROM =
            "SELECT " + SUMMARY_COLUMNS + " FROM administrative_regions WHERE ";
    String COUNT_SUMMARY_FROM =
            "SELECT COUNT(*) FROM administrative_regions WHERE ";
    String DEFAULT_SUMMARY_ORDER = " ORDER BY name ASC, id ASC";
    String TRIMMED_LOWER_NAME = "LOWER(BTRIM(name))";
    String LEVEL_AND_STATE_CODE_WHERE = "level = :level AND LOWER(state_code) = LOWER(:stateCode)";
    String SEARCH_SUMMARIES_WHERE =
            "(CAST(:countryCode AS VARCHAR) IS NULL OR LOWER(country_code) = LOWER(CAST(:countryCode AS VARCHAR))) "
                    + "AND (CAST(:level AS INTEGER) IS NULL OR level = CAST(:level AS INTEGER)) "
                    + "AND (CAST(:parentRegionId AS UUID) IS NULL OR parent_region_id = CAST(:parentRegionId AS UUID)) "
                    + "AND (CAST(:queryTerm AS VARCHAR) IS NULL "
                    + "OR " + TRIMMED_LOWER_NAME + " LIKE LOWER(CAST(:prefixPattern AS VARCHAR)) ESCAPE '\\' "
                    + "OR LOWER(BTRIM(state_code)) = LOWER(CAST(:queryTerm AS VARCHAR)) "
                    + "OR LOWER(" + SUBDIVISION_CODE_EXPR + ") = LOWER(CAST(:queryTerm AS VARCHAR)))";
    String COUNTY_STRIPPED_NAME = "LOWER(REGEXP_REPLACE(BTRIM(name), '\\s+Region$', '', 'i'))";
    String COUNTY_MATCH_TAIL = "AND name IS NOT NULL AND ("
            + TRIMMED_LOWER_NAME + " = LOWER(:countyTerm) OR "
            + COUNTY_STRIPPED_NAME + " = LOWER(:countyTerm) OR "
            + TRIMMED_LOWER_NAME + " LIKE LOWER(:prefixPattern) ESCAPE '\\' OR "
            + COUNTY_STRIPPED_NAME + " LIKE LOWER(:prefixPattern) ESCAPE '\\') ORDER BY CASE WHEN "
            + TRIMMED_LOWER_NAME + " = LOWER(:countyTerm) THEN 0 WHEN "
            + COUNTY_STRIPPED_NAME + " = LOWER(:countyTerm) THEN 1 ELSE 2 END, BTRIM(name) ASC, state_code ASC NULLS LAST, id ASC LIMIT 1";
    String CITY_IN_COUNTY_FROM =
            "FROM administrative_regions r "
                    + "JOIN administrative_regions c ON c.id = :countyId "
                    + "WHERE r.level = 3 "
                    + "AND ST_Intersects(c.geom, r.geom) "
                    + "AND NOT ST_Touches(c.geom::geometry, r.geom::geometry)";

    @Query(
            value = SELECT_SUMMARY_FROM + SEARCH_SUMMARIES_WHERE
                    + " ORDER BY level ASC NULLS LAST, BTRIM(name) ASC, id ASC",
            countQuery = COUNT_SUMMARY_FROM + SEARCH_SUMMARIES_WHERE,
            nativeQuery = true
    )
    Page<RegionSummary> searchSummaries(
            @Nullable String countryCode,
            @Nullable Integer level,
            @Nullable UUID parentRegionId,
            @Nullable String queryTerm,
            @Nullable String prefixPattern,
            @NonNull Pageable pageable
    );

    @Query(
            value = SELECT_SUMMARY_FROM + "level = :level" + DEFAULT_SUMMARY_ORDER,
            countQuery = COUNT_SUMMARY_FROM + "level = :level",
            nativeQuery = true
    )
    Page<RegionSummary> findSummariesByLevel(int level, @NonNull Pageable pageable);

    @Query(
            value = SELECT_SUMMARY_FROM + "level = :level AND parent_region_id = :parentRegionId" + DEFAULT_SUMMARY_ORDER,
            countQuery = COUNT_SUMMARY_FROM + "level = :level AND parent_region_id = :parentRegionId",
            nativeQuery = true
    )
    Page<RegionSummary> findSummariesByLevelAndParentRegionId(
            int level,
            @NonNull UUID parentRegionId,
            @NonNull Pageable pageable
    );

    @Query(
            value = SELECT_SUMMARY_FROM + LEVEL_AND_STATE_CODE_WHERE + DEFAULT_SUMMARY_ORDER,
            countQuery = COUNT_SUMMARY_FROM + LEVEL_AND_STATE_CODE_WHERE,
            nativeQuery = true
    )
    Page<RegionSummary> findSummariesByLevelAndStateCode(
            int level,
            @NonNull String stateCode,
            @NonNull Pageable pageable
    );

    @Query(
            value = SELECT_SUMMARY_FROM + LEVEL_AND_STATE_CODE_WHERE + DEFAULT_SUMMARY_ORDER + " LIMIT 1",
            nativeQuery = true
    )
    Optional<RegionSummary> findFirstSummaryByLevelAndStateCode(int level, @NonNull String stateCode);

    @Query(
            value = SELECT_SUMMARY_FROM + "level = 1 "
                    + "AND (LOWER(state_code) = LOWER(:term) OR " + TRIMMED_LOWER_NAME + " = LOWER(:term) OR "
                    + TRIMMED_LOWER_NAME + " LIKE LOWER(:prefixPattern) ESCAPE '\\') "
                    + "ORDER BY CASE WHEN LOWER(state_code) = LOWER(:term) THEN 0 WHEN "
                    + TRIMMED_LOWER_NAME + " = LOWER(:term) THEN 1 ELSE 2 END, BTRIM(name) ASC, id ASC LIMIT 1",
            nativeQuery = true
    )
    Optional<RegionSummary> findStateByTerm(@NonNull String term, @NonNull String prefixPattern);

    @Query(
            value = "SELECT id FROM administrative_regions WHERE level = 2 AND parent_region_id = :parentRegionId "
                    + COUNTY_MATCH_TAIL,
            nativeQuery = true
    )
    Optional<UUID> findMatchingCountyIdInState(
            @NonNull UUID parentRegionId,
            @NonNull String countyTerm,
            @NonNull String prefixPattern
    );

    @Query(
            value = "SELECT id FROM administrative_regions WHERE level = 2 " + COUNTY_MATCH_TAIL,
            nativeQuery = true
    )
    Optional<UUID> findMatchingCountyIdAnyState(@NonNull String countyTerm, @NonNull String prefixPattern);

    Optional<AdministrativeRegion> findByGeoid(String geoid);

    @Query(
            value = "SELECT r.id, r.name, r.parent_region_id, r.level, r.country_code, r.state_code, "
                    + CITY_SUBDIVISION_CODE_SQL + ", r.time_zone, r.geoid "
                    + CITY_IN_COUNTY_FROM + " ORDER BY r.name ASC, r.id ASC",
            countQuery = "SELECT COUNT(*) " + CITY_IN_COUNTY_FROM,
            nativeQuery = true
    )
    Page<RegionSummary> findCitySummariesInCounty(@NonNull UUID countyId, @NonNull Pageable pageable);
}
