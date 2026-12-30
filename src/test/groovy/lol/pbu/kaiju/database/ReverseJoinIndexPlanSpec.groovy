package lol.pbu.kaiju.database

import io.micronaut.data.annotation.Query
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.organization.OrganizationUserRepository
import lol.pbu.kaiju.region.RegionUserRepository
import spock.lang.Unroll

import java.sql.Connection
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

class ReverseJoinIndexPlanSpec extends BaseControllerSpec {

    private static final String KEY_USER_ID = "userId"
    private static final String KEY_ORG_ID = "organizationId"
    private static final String KEY_REGION_ID = "regionId"
    private static final String KEY_LOCATION_ID = "locationId"
    private static final String KEY_PROJECT_ID = "projectId"

    private static final String ORG_REGIONS_BY_REGION_SQL =
            "SELECT organization_id FROM organization_regions WHERE region_id = :regionId"

    private static final String REGION_SPECIALISTS_SQL =
            RegionUserRepository.getMethod("findActiveSpecialistsInRegion", UUID)
                    .getAnnotation(Query).value()

    private static final String SHIFTS_BY_LOCATION_SQL =
            "SELECT id FROM shifts WHERE location_id = :locationId"

    private static final String ORG_SOLE_ADMIN_SQL =
            OrganizationUserRepository.getMethod("isSoleActiveAdmin", UUID, UUID)
                    .getAnnotation(Query).value()

    private static final String ORG_USERS_BY_USER_SQL =
            "SELECT organization_id FROM organization_users WHERE user_id = :userId"

    private static final String PROJECT_USERS_BY_PROJECT_SQL =
            "SELECT user_id FROM project_users WHERE project_id = :projectId"

    @Unroll
    def "database uses #expectedIndex when looking up #lookupLabel"() {
        given: "seeded join rows inside a rolled-back transaction"
        String plan = ""

        when: "running EXPLAIN with seqscan disabled after ANALYZE"
        rawDataSource.connection.withCloseable { Connection conn ->
            boolean prevAutoCommit = conn.autoCommit
            conn.autoCommit = false
            try {
                Map<String, UUID> targetIds = seedReverseJoinFixtures(conn)
                prepareReverseJoinPlanSession(conn)
                plan = explainNamedQuery(conn, querySql, targetIds.subMap(paramKeys))
            } finally {
                conn.rollback()
                conn.autoCommit = prevAutoCommit
            }
        }

        then: "PostgreSQL picks the expected index"
        verifyAll {
            !plan.isBlank()
            plan.contains(expectedIndex)
        }

        where:
        lookupLabel                    | querySql                     | paramKeys                | expectedIndex
        "organizations in a region"    | ORG_REGIONS_BY_REGION_SQL    | [KEY_REGION_ID]          | "idx_organization_regions_region_org"
        "reviewers assigned to region" | REGION_SPECIALISTS_SQL       | [KEY_REGION_ID]          | "idx_region_users_region_user"
        "shifts at a venue"            | SHIFTS_BY_LOCATION_SQL       | [KEY_LOCATION_ID]        | "idx_shifts_location_id"
        "sole admin in organization"   | ORG_SOLE_ADMIN_SQL           | [KEY_ORG_ID, KEY_USER_ID]| "idx_organization_users_org_user"
        "organizations for a user"     | ORG_USERS_BY_USER_SQL        | [KEY_USER_ID]            | "organization_users_pkey"
        "sponsors on a project"        | PROJECT_USERS_BY_PROJECT_SQL | [KEY_PROJECT_ID]         | "idx_project_users_project_user"
    }

    private static Map<String, UUID> seedReverseJoinFixtures(Connection conn) {
        List<Map<String, Object>> rows = (0..60).collect { int idx ->
            [
                    idx           : idx,
                    userId        : UUID.randomUUID(),
                    organizationId: UUID.randomUUID(),
                    regionId      : UUID.randomUUID(),
                    locationId    : UUID.randomUUID(),
                    projectId     : UUID.randomUUID(),
                    shiftId       : UUID.randomUUID()
            ]
        }

        insertParents(conn, rows)
        insertShiftsAndJoins(conn, rows)

        Map<String, Object> target = rows[0]
        return [
                (KEY_USER_ID)    : target.userId as UUID,
                (KEY_ORG_ID)     : target.organizationId as UUID,
                (KEY_REGION_ID)  : target.regionId as UUID,
                (KEY_LOCATION_ID): target.locationId as UUID,
                (KEY_PROJECT_ID) : target.projectId as UUID
        ]
    }

    private static void insertParents(Connection conn, List<Map<String, Object>> rows) {
        conn.prepareStatement(
                "INSERT INTO users (id, email, role) VALUES (?, ?, 'REGION_AGENT')"
        ).withCloseable { stmt ->
            rows.each { row ->
                stmt.setObject(1, row.userId)
                stmt.setString(2, "plan-user-${row.idx}-${row.userId}@example.com")
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
        conn.prepareStatement(
                "INSERT INTO organizations (id, name, is_public, verification_status, organization_type) VALUES (?, ?, TRUE, 'VERIFIED', 'PARTNER')"
        ).withCloseable { stmt ->
            rows.each { row ->
                stmt.setObject(1, row.organizationId)
                stmt.setString(2, "Plan Join Org ${row.idx}")
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
        conn.prepareStatement(
                "INSERT INTO administrative_regions (id, name, geom) VALUES (?, ?, ST_GeographyFromText('POLYGON((-105.2 39.6, -104.8 39.6, -104.8 39.9, -105.2 39.9, -105.2 39.6))'))"
        ).withCloseable { stmt ->
            rows.each { row ->
                stmt.setObject(1, row.regionId)
                stmt.setString(2, "Plan Join Region ${row.idx}")
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
        conn.prepareStatement(
                "INSERT INTO locations (id, name, address_line, city, country_code, geom) VALUES (?, ?, '1 Main', 'Denver', 'US', ST_GeographyFromText('POINT(-104.9903 39.7392)'))"
        ).withCloseable { stmt ->
            rows.each { row ->
                stmt.setObject(1, row.locationId)
                stmt.setString(2, "Plan Join Loc ${row.idx}")
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
        conn.prepareStatement(
                "INSERT INTO projects (id, organization_id, title, description, project_type, status) VALUES (?, ?, ?, 'Description with at least twenty characters.', 'STANDARD', 'ACTIVE')"
        ).withCloseable { stmt ->
            rows.each { row ->
                stmt.setObject(1, row.projectId)
                stmt.setObject(2, row.organizationId)
                stmt.setString(3, "Plan Join Project ${row.idx}")
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
    }

    private static void insertShiftsAndJoins(Connection conn, List<Map<String, Object>> rows) {
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(ChronoUnit.SECONDS)
        conn.prepareStatement(
                "INSERT INTO shifts (id, project_id, is_virtual, location_id, start_time, end_time, capacity) VALUES (?, ?, FALSE, ?, ?, ?, 10)"
        ).withCloseable { stmt ->
            rows.each { row ->
                stmt.setObject(1, row.shiftId)
                stmt.setObject(2, row.projectId)
                stmt.setObject(3, row.locationId)
                stmt.setObject(4, start)
                stmt.setObject(5, start.plusHours(2))
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
        conn.prepareStatement(
                "INSERT INTO organization_regions (organization_id, region_id) VALUES (?, ?)"
        ).withCloseable { stmt ->
            rows.each { row ->
                stmt.setObject(1, row.organizationId)
                stmt.setObject(2, row.regionId)
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
        conn.prepareStatement(
                "INSERT INTO region_users (user_id, region_id, role) VALUES (?, ?, 'REGION_AGENT')"
        ).withCloseable { stmt ->
            rows.each { row ->
                stmt.setObject(1, row.userId)
                stmt.setObject(2, row.regionId)
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
        conn.prepareStatement(
                "INSERT INTO organization_users (user_id, organization_id, role) VALUES (?, ?, 'ORG_ADMIN')"
        ).withCloseable { stmt ->
            rows.each { row ->
                stmt.setObject(1, row.userId)
                stmt.setObject(2, row.organizationId)
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
        conn.prepareStatement(
                "INSERT INTO project_users (user_id, project_id, role) VALUES (?, ?, 'PROJECT_SPONSOR')"
        ).withCloseable { stmt ->
            rows.each { row ->
                stmt.setObject(1, row.userId)
                stmt.setObject(2, row.projectId)
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
    }

    private static void prepareReverseJoinPlanSession(Connection conn) {
        conn.createStatement().withCloseable { stmt ->
            stmt.execute("ANALYZE users")
            stmt.execute("ANALYZE organizations")
            stmt.execute("ANALYZE administrative_regions")
            stmt.execute("ANALYZE locations")
            stmt.execute("ANALYZE projects")
            stmt.execute("ANALYZE shifts")
            stmt.execute("ANALYZE organization_regions")
            stmt.execute("ANALYZE region_users")
            stmt.execute("ANALYZE organization_users")
            stmt.execute("ANALYZE project_users")
            stmt.execute("SET LOCAL enable_seqscan = off")
        }
    }
}
