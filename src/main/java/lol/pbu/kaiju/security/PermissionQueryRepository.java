package lol.pbu.kaiju.security;

import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.repository.GenericRepository;
import lol.pbu.kaiju.user.User;
import org.jspecify.annotations.NonNull;

import java.util.UUID;

import static io.micronaut.data.model.query.builder.sql.Dialect.POSTGRES;

@JdbcRepository(dialect = POSTGRES)
public interface PermissionQueryRepository extends GenericRepository<User, UUID> {

    @Query("""
        SELECT EXISTS (
            SELECT 1 FROM organizations 
            WHERE id = :organizationId AND verification_status = 'VERIFIED'
              AND (verification_expires_at IS NULL OR verification_expires_at > NOW())
        )
    """)
    boolean isOrgVerified(UUID organizationId);

    @Query("""
        SELECT EXISTS (
            SELECT 1 FROM organization_users 
            WHERE user_id = :userId AND organization_id = :organizationId AND role IN ('ORG_MANAGER', 'ORG_ADMIN', 'LEAD_ORG_ADMIN')
        )
    """)
    boolean isOrgManager(UUID userId, UUID organizationId);

    @Query("""
        SELECT EXISTS (
            SELECT 1 FROM organization_users 
            WHERE user_id = :userId AND organization_id = :organizationId
        )
    """)
    boolean isAnyOrgMember(UUID userId, UUID organizationId);

    @Query("""
        SELECT NOT ST_IsEmpty(ST_GeomFromWKB(:wkb, 4326))
           AND NOT EXISTS (
            SELECT 1 FROM ST_Dump(ST_GeomFromWKB(:wkb, 4326)) d
            WHERE NOT EXISTS (
                SELECT 1 FROM administrative_regions r
                JOIN organization_regions or_reg ON or_reg.region_id = r.id
                WHERE or_reg.organization_id = :organizationId
                  AND ST_Intersects(r.geom, d.geom)
            )
        )
    """)
    boolean areAllPointsInOrgRegion(UUID organizationId, byte[] wkb);

    @Query("""
        SELECT NOT ST_IsEmpty(ST_GeomFromWKB(:wkb, 4326))
           AND NOT EXISTS (
            SELECT 1 FROM ST_Dump(ST_GeomFromWKB(:wkb, 4326)) d
            WHERE NOT EXISTS (
                SELECT 1 FROM administrative_regions r
                JOIN region_users ru ON ru.region_id = r.id
                WHERE ru.user_id = :userId
                  AND ST_Intersects(r.geom, d.geom)
            )
        )
    """)
    boolean areAllPointsInAgentAssignedRegion(UUID userId, byte[] wkb);

    @Query("""
        SELECT NOT ST_IsEmpty(ST_GeomFromWKB(:wkb, 4326))
           AND NOT EXISTS (
            SELECT 1 FROM ST_Dump(ST_GeomFromWKB(:wkb, 4326)) d
            WHERE NOT EXISTS (
                SELECT 1 FROM administrative_regions r
                WHERE r.id = :regionId
                  AND ST_Intersects(r.geom, d.geom)
            )
        )
    """)
    boolean areAllPointsInRegion(UUID regionId, byte[] wkb);

    @Query("""
        SELECT EXISTS (
            SELECT 1 FROM project_users 
            WHERE user_id = :userId AND project_id = :projectId AND role = 'PROJECT_SPONSOR'
        )
    """)
    boolean isProjectSponsor(UUID userId, UUID projectId);

    @Query("""
        SELECT EXISTS (
            SELECT 1 FROM organization_users 
            WHERE user_id = :userId AND organization_id = :organizationId AND role IN ('ORG_ADMIN', 'LEAD_ORG_ADMIN')
        )
    """)
    boolean isOrgAdmin(UUID userId, UUID organizationId);

    @Query("""
        SELECT EXISTS (
            SELECT 1 FROM organization_users 
            WHERE user_id = :userId AND organization_id = :organizationId AND role = 'LEAD_ORG_ADMIN'
        )
    """)
    boolean isLeadOrgAdmin(UUID userId, UUID organizationId);

    @Query("""
        SELECT EXISTS (
            SELECT 1
            FROM region_users ru
            JOIN administrative_regions r ON r.id = ru.region_id
            WHERE ru.user_id = :actorUserId
              AND ru.role IN ('REGION_DIRECTOR', 'REGION_AGENT')
              AND (
                  EXISTS (
                      SELECT 1
                      FROM organization_regions org_reg
                      WHERE org_reg.organization_id = :organizationId
                        AND org_reg.region_id = ru.region_id
                  )
                  OR EXISTS (
                      SELECT 1
                      FROM organization_locations ol
                      JOIN locations l ON l.id = ol.location_id
                      WHERE ol.organization_id = :organizationId
                        AND ST_Intersects(r.geom, l.geom)
                  )
              )
        )
    """)
    boolean isOrgInRegionalReviewerJurisdiction(@NonNull UUID actorUserId, @NonNull UUID organizationId);

    @Query("""
        SELECT EXISTS (
            SELECT 1 FROM organization_regions 
            WHERE organization_id = :organizationId AND region_id = :regionId
        )
    """)
    boolean isOrgInRegion(UUID organizationId, UUID regionId);

    @Query("""
        SELECT EXISTS (
            SELECT 1 FROM region_users 
            WHERE user_id = :userId AND region_id = :regionId AND role IN ('REGION_DIRECTOR', 'REGION_AGENT')
        )
    """)
    boolean isUserInRegion(UUID userId, UUID regionId);

    @Query("""
        SELECT EXISTS (
            SELECT 1 FROM region_users ru
            JOIN users u ON u.id = ru.user_id
            WHERE ru.user_id = :userId
              AND ru.region_id = :regionId
              AND ru.role = 'REGION_DIRECTOR'
              AND u.deleted_at IS NULL
              AND u.role IN ('REGION_DIRECTOR', 'GLOBAL_ADMIN')
        )
    """)
    boolean isRegionDirector(UUID userId, UUID regionId);

    @Query("""
        SELECT EXISTS (
            SELECT 1 FROM projects p
            JOIN project_locations pl ON pl.project_id = p.id
            JOIN locations l ON l.id = pl.location_id
            JOIN region_users ru ON ru.user_id = :regionalAdminId AND ru.role IN ('REGION_AGENT', 'REGION_DIRECTOR')
            JOIN administrative_regions r ON r.id = ru.region_id
            WHERE p.id = :projectId AND ST_Intersects(r.geom, l.geom)
            -- Check that ALL locations of the project are within the admin's region
            GROUP BY p.id
            HAVING COUNT(DISTINCT l.id) = (
                SELECT COUNT(*) FROM project_locations pl2 WHERE pl2.project_id = p.id
            )
        )
    """)
    boolean hasJurisdictionOverAllProjectLocations(@NonNull UUID regionalAdminId, @NonNull UUID projectId);

    @Query("SELECT COUNT(*) FROM project_locations WHERE project_id = :projectId")
    long countProjectLocations(@NonNull UUID projectId);

    @Query("""
        SELECT EXISTS (
            SELECT 1 FROM projects p
            JOIN region_users ru ON ru.user_id = :regionalAdminId AND ru.role = 'REGION_DIRECTOR'
            JOIN users u ON u.id = ru.user_id
            WHERE p.id = :projectId
              AND u.deleted_at IS NULL
              AND u.role IN ('REGION_DIRECTOR', 'GLOBAL_ADMIN')
              AND (
                  (p.managing_region_id IS NOT NULL AND ru.region_id = p.managing_region_id)
                  OR (
                      p.managing_region_id IS NULL
                      AND p.organization_id IS NOT NULL
                      AND EXISTS (
                          SELECT 1 FROM organization_regions or_reg
                          JOIN organizations o ON o.id = or_reg.organization_id
                          WHERE or_reg.organization_id = p.organization_id
                            AND or_reg.region_id = ru.region_id
                            AND o.verification_status = 'VERIFIED'
                            AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW())
                      )
                  )
              )
        )
    """)
    boolean isVirtualProjectInDirectorJurisdiction(@NonNull UUID regionalAdminId, @NonNull UUID projectId);

    @Query("""
        SELECT EXISTS (
            SELECT 1 FROM organization_regions or_reg
            JOIN organizations o ON o.id = or_reg.organization_id
            JOIN region_users ru ON ru.region_id = or_reg.region_id
            WHERE or_reg.organization_id = :organizationId
              AND ru.user_id = :regionalAdminId
              AND ru.role = 'REGION_DIRECTOR'
              AND o.verification_status = 'VERIFIED'
              AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW())
        )
    """)
    boolean isVerifiedOrgInDirectorRegion(@NonNull UUID regionalAdminId, @NonNull UUID organizationId);

    // Planar ST_Covers avoids PostGIS 3.5.2 geodesic false negatives on box edges while staying accurate at city/county scale.
    @Query("""
        SELECT NOT ST_IsEmpty(ST_GeomFromWKB(:wkb, 4326))
           AND NOT EXISTS (
            SELECT 1 FROM ST_Dump(ST_GeomFromWKB(:wkb, 4326)) d
            WHERE NOT COALESCE((
                SELECT ST_Covers(ST_Union(r.geom::geometry), d.geom)
                FROM administrative_regions r
                JOIN organization_regions or_reg ON or_reg.region_id = r.id
                WHERE or_reg.organization_id = :organizationId
                  AND ST_Intersects(r.geom, d.geom::geography)
            ), FALSE)
        )
    """)
    boolean areAllBoundariesInOrgRegion(UUID organizationId, byte[] wkb);

    @Query("""
        SELECT NOT ST_IsEmpty(ST_GeomFromWKB(:wkb, 4326))
           AND NOT EXISTS (
            SELECT 1 FROM ST_Dump(ST_GeomFromWKB(:wkb, 4326)) d
            WHERE NOT COALESCE((
                SELECT ST_Covers(ST_Union(r.geom::geometry), d.geom)
                FROM administrative_regions r
                JOIN region_users ru ON ru.region_id = r.id
                JOIN users u ON u.id = ru.user_id
                WHERE ru.user_id = :userId
                  AND ru.role IN ('REGION_AGENT', 'REGION_DIRECTOR')
                  AND u.deleted_at IS NULL
                  AND u.role IN ('REGION_AGENT', 'REGION_DIRECTOR', 'GLOBAL_ADMIN')
                  AND ST_Intersects(r.geom, d.geom::geography)
            ), FALSE)
        )
    """)
    boolean areAllBoundariesInAgentAssignedRegion(UUID userId, byte[] wkb);

    @Query("""
        SELECT NOT ST_IsEmpty(ST_GeomFromWKB(:wkb, 4326))
           AND NOT EXISTS (
            SELECT 1 FROM ST_Dump(ST_GeomFromWKB(:wkb, 4326)) d
            WHERE NOT COALESCE((
                SELECT ST_Covers(ST_Union(r.geom::geometry), d.geom)
                FROM administrative_regions r
                JOIN region_users ru ON ru.region_id = r.id
                JOIN users u ON u.id = ru.user_id
                WHERE ru.user_id = :userId
                  AND ru.role = 'REGION_DIRECTOR'
                  AND u.deleted_at IS NULL
                  AND u.role IN ('REGION_DIRECTOR', 'GLOBAL_ADMIN')
                  AND ST_Intersects(r.geom, d.geom::geography)
            ), FALSE)
        )
    """)
    boolean areAllBoundariesInDirectorAssignedRegion(UUID userId, byte[] wkb);

    @Query("""
        SELECT NOT ST_IsEmpty(ST_GeomFromWKB(:wkb, 4326))
           AND NOT EXISTS (
            SELECT 1 FROM ST_Dump(ST_GeomFromWKB(:wkb, 4326)) d
            WHERE NOT EXISTS (
                SELECT 1 FROM administrative_regions r
                WHERE r.id = :regionId
                  AND ST_Intersects(r.geom, d.geom::geography)
                  AND ST_Covers(r.geom::geometry, d.geom)
            )
        )
    """)
    boolean areAllBoundariesInRegion(UUID regionId, byte[] wkb);

    @Query("""
        SELECT NOT EXISTS (
            SELECT 1 FROM project_boundaries pb
            JOIN boundaries b ON b.id = pb.boundary_id
            WHERE pb.project_id = :projectId
              AND NOT COALESCE((
                  SELECT ST_Covers(ST_Union(r.geom::geometry), b.geom::geometry)
                  FROM administrative_regions r
                  JOIN region_users ru ON ru.region_id = r.id
                  JOIN users u ON u.id = ru.user_id
                  WHERE ru.user_id = :regionalAdminId
                    AND ru.role IN ('REGION_AGENT', 'REGION_DIRECTOR')
                    AND u.deleted_at IS NULL
                    AND u.role IN ('REGION_AGENT', 'REGION_DIRECTOR', 'GLOBAL_ADMIN')
                    AND ST_Intersects(r.geom, b.geom)
              ), FALSE)
        )
    """)
    boolean hasJurisdictionOverAllProjectBoundaries(@NonNull UUID regionalAdminId, @NonNull UUID projectId);

    @Query("""
        SELECT NOT EXISTS (
            SELECT 1 FROM project_boundaries pb
            JOIN boundaries b ON b.id = pb.boundary_id
            WHERE pb.project_id = :projectId
              AND NOT COALESCE((
                  SELECT ST_Covers(ST_Union(r.geom::geometry), b.geom::geometry)
                  FROM administrative_regions r
                  JOIN region_users ru ON ru.region_id = r.id
                  JOIN users u ON u.id = ru.user_id
                  WHERE ru.user_id = :regionalAdminId
                    AND ru.role = 'REGION_DIRECTOR'
                    AND u.deleted_at IS NULL
                    AND u.role IN ('REGION_DIRECTOR', 'GLOBAL_ADMIN')
                    AND ST_Intersects(r.geom, b.geom)
              ), FALSE)
        )
    """)
    boolean hasDirectorJurisdictionOverAllProjectBoundaries(@NonNull UUID regionalAdminId, @NonNull UUID projectId);

    @Query("""
        SELECT EXISTS (
            SELECT 1
            FROM organizations o
            JOIN region_users ru ON ru.user_id = :actorUserId
            JOIN users u ON u.id = ru.user_id
            JOIN administrative_regions r ON r.id = ru.region_id
            WHERE o.id = :organizationId
              AND o.organization_type <> 'PERSONAL_WORKSPACE'
              AND o.verification_status = 'VERIFIED'
              AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW())
              AND ru.role IN ('REGION_AGENT', 'REGION_DIRECTOR')
              AND u.deleted_at IS NULL
              AND u.role IN ('REGION_AGENT', 'REGION_DIRECTOR', 'GLOBAL_ADMIN')
              AND (
                  EXISTS (
                      SELECT 1
                      FROM organization_regions org_reg
                      WHERE org_reg.organization_id = o.id
                        AND org_reg.region_id = ru.region_id
                  )
                  OR EXISTS (
                      SELECT 1
                      FROM organization_locations ol
                      JOIN locations l ON l.id = ol.location_id
                      WHERE ol.organization_id = o.id
                        AND ST_Intersects(r.geom, l.geom)
                  )
              )
        )
    """)
    boolean isEligibleReassignmentTargetForRegionalReviewer(@NonNull UUID actorUserId, @NonNull UUID organizationId);

    @Query("""
        SELECT EXISTS (
            SELECT 1
            FROM organizations o
            JOIN region_users ru ON ru.user_id = :actorUserId
            JOIN users u ON u.id = ru.user_id
            JOIN organization_regions org_reg ON org_reg.organization_id = o.id
                AND org_reg.region_id = ru.region_id
            WHERE o.id = :organizationId
              AND o.organization_type <> 'PERSONAL_WORKSPACE'
              AND o.verification_status = 'VERIFIED'
              AND (o.verification_expires_at IS NULL OR o.verification_expires_at > NOW())
              AND ru.role = 'REGION_DIRECTOR'
              AND u.deleted_at IS NULL
              AND u.role IN ('REGION_DIRECTOR', 'GLOBAL_ADMIN')
        )
    """)
    boolean isEligibleReassignmentTargetForRegionDirector(@NonNull UUID actorUserId, @NonNull UUID organizationId);
}
