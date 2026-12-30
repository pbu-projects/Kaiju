package lol.pbu.kaiju.organization;

import io.micronaut.data.annotation.Join;
import io.micronaut.data.annotation.Query;
import io.micronaut.data.annotation.TypeDef;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.DataType;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.data.repository.PageableRepository;
import lol.pbu.kaiju.converter.JtsPointConverter;
import org.jspecify.annotations.NonNull;
import org.locationtech.jts.geom.Point;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static io.micronaut.data.annotation.Join.Type.LEFT_FETCH;
import static io.micronaut.data.model.query.builder.sql.Dialect.POSTGRES;

/**
 * Reads and writes organization records.
 * Links in {@code organization_locations} are managed by {@link OrganizationService},
 * not by direct {@code save} or {@code update} calls here.
 */
@JdbcRepository(dialect = POSTGRES)
public interface OrganizationRepository extends PageableRepository<Organization, UUID> {
    @Override
    @Join(value = "locations", type = LEFT_FETCH)
    @NonNull
    Optional<Organization> findById(@NonNull UUID id);

    @NonNull
    @Join(value = "locations", type = LEFT_FETCH)
    List<Organization> findByIdIn(@NonNull Collection<UUID> ids);

    @Query("DELETE FROM organization_locations WHERE organization_id = :organizationId")
    void deleteOrganizationLocations(@NonNull UUID organizationId);

    @Query("SELECT id FROM organizations WHERE id = :id FOR UPDATE")
    Optional<UUID> lockByIdForUpdate(@NonNull UUID id);

    @Query("SELECT CAST(pg_advisory_xact_lock(hashtextextended('organization-hierarchy', 0)) AS TEXT)")
    String lockHierarchy();

    @Query(value = """
        WITH RECURSIVE ancestors (id, parent_id, path) AS (
            SELECT id, parent_id, ARRAY[id]
            FROM organizations
            WHERE id = :candidateParentId
            UNION ALL
            SELECT o.id, o.parent_id, a.path || o.id
            FROM organizations o
            JOIN ancestors a ON o.id = a.parent_id
            WHERE NOT (o.id = ANY(a.path))
        )
        SELECT EXISTS (SELECT 1 FROM ancestors WHERE id = :organizationId)
    """, nativeQuery = true)
    boolean isAncestor(@NonNull UUID organizationId, @NonNull UUID candidateParentId);

    @NonNull
    CursoredPage<Organization> findAll(@NonNull CursoredPageable pageable);

    boolean existsBySlugIgnoreCase(@NonNull String slug);

    boolean existsBySlugIgnoreCaseAndIdNot(@NonNull String slug, @NonNull UUID id);

    @Query(value = """
        SELECT o.id, o.name, o.website_url, o.logo_url, o.parent_id, o.is_public, o.verification_status, o.verification_expires_at,
               o.slug, o.description, o.contact_email, o.contact_phone, o.organization_type
        FROM organizations o
        WHERE LOWER(TRIM(o.name)) = LOWER(TRIM(:searchTerm))
          AND o.is_public = TRUE
          AND o.organization_type = 'PARTNER'
          AND o.verification_status = 'VERIFIED'
          AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW())
        ORDER BY o.name ASC
    """, countQuery = """
        SELECT COUNT(*)
        FROM organizations o
        WHERE LOWER(TRIM(o.name)) = LOWER(TRIM(:searchTerm))
          AND o.is_public = TRUE
          AND o.organization_type = 'PARTNER'
          AND o.verification_status = 'VERIFIED'
          AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW())
    """)
    Page<Organization> searchByNameExact(@NonNull String searchTerm, @NonNull Pageable pageable);

    @Query(value = """
        SELECT o.id, o.name, o.website_url, o.logo_url, o.parent_id, o.is_public, o.verification_status, o.verification_expires_at,
               o.slug, o.description, o.contact_email, o.contact_phone, o.organization_type
        FROM organizations o
        WHERE o.is_public = TRUE
          AND o.organization_type = 'PARTNER'
          AND o.verification_status = 'VERIFIED'
          AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW())
          AND (
              o.name ILIKE CONCAT('%', :escapedTerm, '%') ESCAPE '\\'
              OR o.name ILIKE CONCAT('%', :escapedCanonical, '%') ESCAPE '\\'
          )
        ORDER BY
            CASE
                WHEN LOWER(TRIM(o.name)) = LOWER(TRIM(:searchTerm)) THEN 0
                WHEN LOWER(TRIM(o.name)) = LOWER(TRIM(:canonicalTerm)) THEN 0
                WHEN LOWER(TRIM(REGEXP_REPLACE(o.name, '^(The|A|An)\\s+', '', 'i'))) = LOWER(TRIM(:canonicalTerm)) THEN 0
                WHEN LOWER(REGEXP_REPLACE(o.name, '^(The|A|An)\\s+', '', 'i')) LIKE LOWER(CONCAT(:escapedCanonical, '%')) ESCAPE '\\' THEN 1
                WHEN LOWER(o.name) LIKE LOWER(CONCAT(:escapedTerm, '%')) ESCAPE '\\' THEN 1
                WHEN LOWER(o.name) LIKE LOWER(CONCAT('% ', :escapedTerm, '%')) ESCAPE '\\' THEN 2
                WHEN LOWER(o.name) LIKE LOWER(CONCAT('% ', :escapedCanonical, '%')) ESCAPE '\\' THEN 2
                WHEN LOWER(o.name) LIKE LOWER(CONCAT('%', :escapedTerm, '%')) ESCAPE '\\' THEN 3
                WHEN LOWER(o.name) LIKE LOWER(CONCAT('%', :escapedCanonical, '%')) ESCAPE '\\' THEN 3
                ELSE 4
            END ASC,
            LENGTH(REGEXP_REPLACE(o.name, '^(The|A|An)\\s+', '', 'i')) ASC,
            o.name ASC
    """, countQuery = """
        SELECT COUNT(*)
        FROM organizations o
        WHERE o.is_public = TRUE
          AND o.organization_type = 'PARTNER'
          AND o.verification_status = 'VERIFIED'
          AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW())
          AND (
              o.name ILIKE CONCAT('%', :escapedTerm, '%') ESCAPE '\\'
              OR o.name ILIKE CONCAT('%', :escapedCanonical, '%') ESCAPE '\\'
          )
    """)
    Page<Organization> searchByNameRanked(
            @NonNull String searchTerm,
            @NonNull String escapedTerm,
            @NonNull String canonicalTerm,
            @NonNull String escapedCanonical,
            @NonNull Pageable pageable
    );

    @Query(value = """
        SELECT o.id, o.name, o.website_url, o.logo_url, o.parent_id, o.is_public, o.verification_status, o.verification_expires_at,
               o.slug, o.description, o.contact_email, o.contact_phone, o.organization_type
        FROM organizations o
        WHERE o.is_public = TRUE
          AND o.organization_type = 'PARTNER'
          AND o.verification_status = 'VERIFIED'
          AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW())
          AND (
              (o.name % :searchTerm AND similarity(o.name, :searchTerm) >= 0.3)
              OR (o.name % :canonicalTerm AND similarity(o.name, :canonicalTerm) >= 0.3)
          )
        ORDER BY
            GREATEST(similarity(o.name, :searchTerm), similarity(o.name, :canonicalTerm)) DESC,
            LENGTH(REGEXP_REPLACE(o.name, '^(The|A|An)\\s+', '', 'i')) ASC,
            o.name ASC
    """, countQuery = """
        SELECT COUNT(*)
        FROM organizations o
        WHERE o.is_public = TRUE
          AND o.organization_type = 'PARTNER'
          AND o.verification_status = 'VERIFIED'
          AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW())
          AND (
              (o.name % :searchTerm AND similarity(o.name, :searchTerm) >= 0.3)
              OR (o.name % :canonicalTerm AND similarity(o.name, :canonicalTerm) >= 0.3)
          )
    """)
    Page<Organization> searchByNameFuzzy(
            @NonNull String searchTerm,
            @NonNull String canonicalTerm,
            @NonNull Pageable pageable
    );

    @Query(value = """
        SELECT o.id, o.name, o.website_url, o.logo_url, o.parent_id, o.is_public, o.verification_status, o.verification_expires_at,
               o.slug, o.description, o.contact_email, o.contact_phone, o.organization_type
        FROM (
            SELECT DISTINCT ON (o.id)
                o.id, o.name, o.website_url, o.logo_url, o.parent_id, o.is_public, o.verification_status, o.verification_expires_at,
                o.slug, o.description, o.contact_email, o.contact_phone, o.organization_type,
                ST_Distance(l.geom, CAST(:point AS geography)) AS distance
            FROM organizations o
            INNER JOIN organization_locations ol ON o.id = ol.organization_id
            INNER JOIN locations l ON ol.location_id = l.id
            WHERE ST_DWithin(l.geom, CAST(:point AS geography), :radiusMeters)
              AND o.is_public = TRUE
              AND o.organization_type = 'PARTNER'
              AND o.verification_status = 'VERIFIED'
              AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW())
            ORDER BY o.id, distance ASC
        ) o
        ORDER BY o.distance ASC
    """, countQuery = """
        SELECT COUNT(DISTINCT o.id)
        FROM organizations o
        INNER JOIN organization_locations ol ON o.id = ol.organization_id
        INNER JOIN locations l ON ol.location_id = l.id
        WHERE ST_DWithin(l.geom, CAST(:point AS geography), :radiusMeters)
          AND o.is_public = TRUE
          AND o.organization_type = 'PARTNER'
          AND o.verification_status = 'VERIFIED'
          AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW())
    """)
    Page<Organization> searchByLocation(
            @NonNull @TypeDef(type = DataType.OBJECT, converter = JtsPointConverter.class) Point point,
            double radiusMeters,
            @NonNull Pageable pageable
    );

    @Query(value = """
        SELECT o.id, o.name, o.website_url, o.logo_url, o.parent_id, o.is_public, o.verification_status, o.verification_expires_at,
               o.slug, o.description, o.contact_email, o.contact_phone, o.organization_type
        FROM organizations o
        INNER JOIN organization_regions org_r ON o.id = org_r.organization_id
        WHERE org_r.region_id = :regionId
          AND o.is_public = TRUE
          AND o.organization_type = 'PARTNER'
          AND o.verification_status = 'VERIFIED'
          AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW())
        ORDER BY o.name ASC
    """, countQuery = """
        SELECT COUNT(*)
        FROM organizations o
        INNER JOIN organization_regions org_r ON o.id = org_r.organization_id
        WHERE org_r.region_id = :regionId
          AND o.is_public = TRUE
          AND o.organization_type = 'PARTNER'
          AND o.verification_status = 'VERIFIED'
          AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW())
    """)
    Page<Organization> searchByRegion(@NonNull UUID regionId, @NonNull Pageable pageable);

    long removeById(@NonNull UUID id);
}

