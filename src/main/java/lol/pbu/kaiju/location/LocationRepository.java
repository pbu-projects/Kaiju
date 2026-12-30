package lol.pbu.kaiju.location;

import io.micronaut.data.annotation.Query;
import io.micronaut.data.annotation.TypeDef;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.DataType;
import io.micronaut.data.repository.PageableRepository;
import lol.pbu.kaiju.converter.JtsPointConverter;
import org.jspecify.annotations.NonNull;
import org.locationtech.jts.geom.Point;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static io.micronaut.data.model.query.builder.sql.Dialect.POSTGRES;

@JdbcRepository(dialect = POSTGRES)
public interface LocationRepository extends PageableRepository<Location, UUID> {
    @NonNull
    CursoredPage<Location> findAll(@NonNull CursoredPageable pageable);

    @Query("""
            SELECT id, name, address_line, city, state_province, postal_code, country_code, geom, timezone, accessibility_notes
            FROM locations
            WHERE id IN (:ids)
            ORDER BY id
            FOR KEY SHARE
            """)
    @NonNull
    List<Location> findByIdInForKeyShare(@NonNull Collection<UUID> ids);

    long removeById(@NonNull UUID id);

    @Query(value = """
        SELECT tb.tzid
        FROM timezone_boundaries tb
        WHERE ST_Intersects(tb.geom, CAST(:point AS geometry))
        ORDER BY ST_Area(tb.geom::geography) ASC, tb.tzid ASC
        LIMIT 1
    """, nativeQuery = true)
    Optional<String> findTimezoneByPoint(
            @NonNull @TypeDef(type = DataType.OBJECT, converter = JtsPointConverter.class) Point point
    );

    @Query(value = """
        SELECT EXISTS (
            SELECT 1 FROM locations l
            JOIN region_users ru ON ru.user_id = :actorId AND ru.role = 'REGION_DIRECTOR'
            JOIN administrative_regions r ON r.id = ru.region_id
            WHERE l.id = :locationId
              AND ST_Intersects(r.geom, l.geom)
        )
    """, nativeQuery = true)
    boolean isLocationInDirectorRegion(@NonNull UUID actorId, @NonNull UUID locationId);

    @Query(value = """
        SELECT EXISTS (
            SELECT 1 FROM administrative_regions r
            JOIN region_users ru ON ru.region_id = r.id
            WHERE ru.user_id = :actorId
              AND ru.role = 'REGION_DIRECTOR'
              AND ST_Intersects(r.geom, CAST(:point AS geography))
        )
    """, nativeQuery = true)
    boolean isPointInDirectorRegion(
            @NonNull UUID actorId,
            @NonNull @TypeDef(type = DataType.OBJECT, converter = JtsPointConverter.class) Point point
    );
}
