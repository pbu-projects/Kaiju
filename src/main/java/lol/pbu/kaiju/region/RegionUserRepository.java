package lol.pbu.kaiju.region;

import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.repository.PageableRepository;
import org.jspecify.annotations.NonNull;

import java.util.List;
import java.util.UUID;

import static io.micronaut.data.model.query.builder.sql.Dialect.POSTGRES;

@JdbcRepository(dialect = POSTGRES)
public interface RegionUserRepository extends PageableRepository<RegionUser, RegionUserId> {
    @NonNull
    CursoredPage<RegionUser> findAll(@NonNull CursoredPageable pageable);

    List<RegionUser> findByIdRegionId(@NonNull UUID regionId);

    @Query(value = """
        SELECT EXISTS (
            SELECT 1
            FROM region_users ru
            JOIN users u ON u.id = ru.user_id
            WHERE ru.region_id = :regionId
              AND ru.user_id = :userId
              AND ru.role = 'REGION_DIRECTOR'
              AND u.deleted_at IS NULL
              AND u.role IN ('REGION_DIRECTOR', 'GLOBAL_ADMIN')
        ) AND NOT EXISTS (
            SELECT 1
            FROM region_users ru
            JOIN users u ON u.id = ru.user_id
            WHERE ru.region_id = :regionId
              AND ru.user_id <> :userId
              AND ru.role = 'REGION_DIRECTOR'
              AND u.deleted_at IS NULL
              AND u.role IN ('REGION_DIRECTOR', 'GLOBAL_ADMIN')
        )
    """, nativeQuery = true)
    boolean isSoleActiveDirector(@NonNull UUID regionId, @NonNull UUID userId);

    @Query("UPDATE region_users SET role = :role WHERE user_id = :userId AND region_id = :regionId")
    long updateRole(@NonNull UUID userId, @NonNull UUID regionId, @NonNull RegionUserRole role);

    long removeById(@NonNull RegionUserId id);

    @Query(value = """
        SELECT ru.user_id,
               ru.role AS region_role,
               r.id AS region_id,
               r.name AS region_name,
               r.level AS region_level,
               0.0::double precision AS distance_meters
        FROM region_users ru
        JOIN users u ON u.id = ru.user_id
        JOIN administrative_regions r ON r.id = ru.region_id
        WHERE ru.region_id = :regionId
          AND ru.role IN ('REGION_AGENT', 'REGION_DIRECTOR')
          AND u.deleted_at IS NULL
          AND u.role IN ('REGION_AGENT', 'REGION_DIRECTOR', 'GLOBAL_ADMIN')
        ORDER BY CASE WHEN ru.role = 'REGION_AGENT' THEN 0 ELSE 1 END ASC, u.id ASC
    """, nativeQuery = true)
    List<RegionSpecialist> findActiveSpecialistsInRegion(@NonNull UUID regionId);

    @Query(value = """
        SELECT user_id,
               region_role,
               region_id,
               region_name,
               region_level,
               distance_meters
        FROM (
            SELECT ru.user_id,
                   ru.role AS region_role,
                   r.id AS region_id,
                   r.name AS region_name,
                   r.level AS region_level,
                   ST_Distance(r.geom, p.pt) AS distance_meters,
                   ST_Covers(r.geom, p.pt) AS covers,
                   COALESCE(r.area_sq_m, ST_Area(r.geom)) AS area_sq_m
            FROM region_users ru
            JOIN users u ON u.id = ru.user_id
            JOIN administrative_regions r ON r.id = ru.region_id
            CROSS JOIN (SELECT ST_SetSRID(ST_Point(:lon, :lat), 4326)::geography AS pt) p
            WHERE ru.role IN ('REGION_AGENT', 'REGION_DIRECTOR')
              AND u.deleted_at IS NULL
              AND u.role IN ('REGION_AGENT', 'REGION_DIRECTOR', 'GLOBAL_ADMIN')
        ) candidates
        ORDER BY
            CASE WHEN covers THEN 0 ELSE 1 END ASC,
            CASE WHEN covers THEN region_level ELSE NULL END DESC NULLS LAST,
            distance_meters ASC,
            area_sq_m ASC,
            CASE WHEN region_role = 'REGION_AGENT' THEN 0 ELSE 1 END ASC,
            user_id ASC,
            region_id ASC
        LIMIT :limit
    """, nativeQuery = true)
    List<RegionSpecialist> findNearestActiveSpecialists(double lat, double lon, int limit);
}
