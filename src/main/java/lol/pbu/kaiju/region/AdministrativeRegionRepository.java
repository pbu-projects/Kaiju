package lol.pbu.kaiju.region;

import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.repository.PageableRepository;
import org.jspecify.annotations.NonNull;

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

    List<AdministrativeRegion> findByLevelOrderByNameAsc(int level);

    List<AdministrativeRegion> findByLevelAndParentRegionIdOrderByNameAsc(Integer level, UUID parentRegionId);

    List<AdministrativeRegion> findByLevelAndStateCodeIgnoreCaseOrderByNameAsc(int level, String stateCode);

    Optional<AdministrativeRegion> findFirstByLevelAndStateCodeIgnoreCase(int level, String stateCode);

    Optional<AdministrativeRegion> findByGeoid(String geoid);

    @Query(value = """
        SELECT r.id, r.name, r.parent_region_id, r.geom, r.level, r.country_code, r.state_code, r.time_zone, r.geoid
        FROM administrative_regions r
        JOIN administrative_regions c ON c.id = :countyId
        WHERE r.level = 3 AND ST_Intersects(c.geom, r.geom) AND NOT ST_Touches(c.geom::geometry, r.geom::geometry)
        ORDER BY r.name ASC
    """, nativeQuery = true)
    List<AdministrativeRegion> findCitiesInCounty(UUID countyId);
}
