package lol.pbu.kaiju.database

import org.flywaydb.core.Flyway
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import spock.lang.Shared
import spock.lang.Specification

import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.Statement
import java.util.regex.Pattern

class ProductionMigrationSpec extends Specification {

    private static final Pattern INSERT_TARGET_PATTERN =
        Pattern.compile('(?i)\\bINSERT\\s+INTO\\s+(?:public\\.)?"?([a-zA-Z0-9_]+)"?')
    private static final Pattern COPY_STATEMENT_PATTERN =
        Pattern.compile('(?i)(?:^|[;\\n])\\s*COPY\\s+')
    private static final Set<String> EXCLUDED_TABLES =
        ['flyway_schema_history', 'spatial_ref_sys', 'timezone_boundaries'] as Set
    private static final String ORG_USERS_PKEY = "organization_users_pkey"

    @Shared
    PostgreSQLContainer<?> postgres

    def setupSpec() {
        postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:15-3.5").asCompatibleSubstituteFor("postgres")
        )
        postgres.start()
    }

    def cleanupSpec() {
        postgres?.stop()
    }

    def "production migrations apply cleanly with empty app tables and no seed data"() {
        given:
        Path initDir = Path.of("database/init")
        Path packagedMigrationDir = Path.of("build/resources/main/db/migration")
        Path packagedSeedDir = Path.of("build/resources/main/db/seed")

        List<String> expectedScripts = Files.list(initDir).withCloseable { stream ->
            stream
                .filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".sql") }
                .map { it.fileName.toString() }
                .sorted()
                .toList()
        }

        List<Path> packagedSqlFiles = Files.list(packagedMigrationDir).withCloseable { stream ->
            stream
                .filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".sql") }
                .sorted()
                .toList()
        }

        when:
        Flyway flyway = configureFlyway()
        def migrateResult = flyway.migrate()
        def appliedMigrations = flyway.info().applied()

        Map<String, Long> appTableRowCounts = [:]
        long timezoneBoundaryCount = -1L

        openConnection().withCloseable { conn ->
            conn.createStatement().withCloseable { stmt ->
                appTableRowCounts = readAppTables(stmt).collectEntries { tableName ->
                    [(tableName): countRows(stmt, tableName)]
                }
                timezoneBoundaryCount = countRows(stmt, "timezone_boundaries")
            }
        }

        List<String> disallowedInserts = []
        List<String> copyStatements = []
        List<String> testEmailMatches = []

        packagedSqlFiles.each { sqlFile ->
            String filename = sqlFile.fileName.toString()
            String content = Files.readString(sqlFile)
            String lower = content.toLowerCase(Locale.ROOT)

            def insertMatcher = INSERT_TARGET_PATTERN.matcher(content)
            while (insertMatcher.find()) {
                String targetTable = insertMatcher.group(1)
                if (!"timezone_boundaries".equalsIgnoreCase(targetTable)) {
                    disallowedInserts.add("${filename}:${targetTable}".toString())
                }
            }

            if (COPY_STATEMENT_PATTERN.matcher(content).find()) {
                copyStatements.add(filename)
            }

            if (lower.contains("@kaiju.local") || lower.contains("@example.")) {
                testEmailMatches.add(filename)
            }
        }

        then:
        verifyAll {
            Files.notExists(packagedSeedDir)
            !expectedScripts.isEmpty()
            packagedSqlFiles.collect { it.fileName.toString() }.sort() == expectedScripts
            migrateResult.migrationsExecuted == expectedScripts.size()
            appliedMigrations.collect { it.script }.sort() == expectedScripts
            !appTableRowCounts.isEmpty()
            appTableRowCounts.findAll { it.value != 0L }.isEmpty()
            timezoneBoundaryCount == 11L
            disallowedInserts.isEmpty()
            copyStatements.isEmpty()
            testEmailMatches.isEmpty()
        }
    }

    def "search and join indexes exist and are valid"() {
        given: "migrations have been applied to the test database"
        configureFlyway().migrate()

        Map<String, List<String>> expectedIndexes = [
            idx_organizations_name_lower_trim      : ["lower(btrim((name)::text))"],
            idx_organization_locations_location_org: ["(location_id, organization_id)"],
            idx_project_locations_location_project : ["(location_id, project_id)"],
            idx_shifts_project_location_end_time   : ["(project_id, location_id, end_time)"],
            idx_organization_regions_region_org    : ["on public.organization_regions", "(region_id, organization_id)"],
            idx_region_users_region_user           : ["on public.region_users", "(region_id, user_id)"],
            idx_shifts_location_id                 : ["on public.shifts", "(location_id)", "where (location_id is not null)"],
            idx_organization_users_org_user        : ["on public.organization_users", "(organization_id, user_id)"],
            idx_project_users_project_user         : ["on public.project_users", "(project_id, user_id)"],
            idx_admin_regions_country_level        : ["on public.administrative_regions", "lower((country_code)::text), level"],
            (ORG_USERS_PKEY)                       : ["on public.organization_users", "(user_id, organization_id)"]
        ]

        when: "querying pg_indexes joined with pg_index"
        Map<String, Map> foundIndexes = openConnection().withCloseable { conn ->
            readIndexes(conn, expectedIndexes.keySet())
        }
        Map<String, String> indexProblems = expectedIndexes.findResults { name, fragments ->
            Map info = foundIndexes[name]
            if (info == null) {
                return [(name): "missing"]
            }
            if (!info.indisvalid) {
                return [(name): "invalid"]
            }
            String defLower = (info.indexdef as String ?: "").toLowerCase(Locale.ROOT)
            List<String> missingFragments = fragments.findAll { !defLower.contains(it) }
            return missingFragments ? [(name): "missing ${missingFragments}"] : null
        }.collectEntries()

        then: "every expected index exists, is valid, and has the right definition"
        verifyAll {
            foundIndexes.keySet() == expectedIndexes.keySet()
            indexProblems.isEmpty()
        }
    }

    def "duplicate organization_users lookup index is removed"() {
        given: "migrations have been applied to the test database"
        configureFlyway().migrate()

        when: "checking pg_indexes for the removed duplicate index and primary key"
        Map<String, Map> foundIndexes = openConnection().withCloseable { conn ->
            readIndexes(conn, ["idx_org_users_lookup", ORG_USERS_PKEY])
        }
        Map pkey = foundIndexes[ORG_USERS_PKEY]

        then: "the duplicate lookup index is gone and the primary key stays valid"
        verifyAll {
            !foundIndexes.containsKey("idx_org_users_lookup")
            pkey != null
            pkey?.indisvalid == true
        }
    }

    private Connection openConnection() {
        return DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
    }

    private Flyway configureFlyway() {
        return Flyway.configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration")
            .sqlMigrationPrefix("")
            .sqlMigrationSeparator("-")
            .validateOnMigrate(true)
            .failOnMissingLocations(true)
            .load()
    }

    private static Map<String, Map> readIndexes(Connection conn, Collection<String> indexNames) {
        Map<String, Map> found = [:]
        String sql = """
            SELECT idx.indexname, idx.indexdef, i.indisvalid
            FROM pg_indexes idx
            JOIN pg_namespace n ON n.nspname = idx.schemaname
            JOIN pg_class c ON c.relname = idx.indexname AND c.relnamespace = n.oid
            JOIN pg_index i ON i.indexrelid = c.oid
            WHERE idx.schemaname = 'public'
              AND idx.indexname = ANY (?)
            """.stripIndent()
        conn.prepareStatement(sql).withCloseable { stmt ->
            stmt.setArray(1, conn.createArrayOf("text", indexNames.toArray()))
            stmt.executeQuery().withCloseable { rs ->
                while (rs.next()) {
                    found[rs.getString("indexname")] = [
                        indexdef  : rs.getString("indexdef"),
                        indisvalid: rs.getBoolean("indisvalid")
                    ]
                }
            }
        }
        return found
    }

    private List<String> readAppTables(Statement stmt) {
        List<String> tables = []
        stmt.executeQuery(
            """
            SELECT table_name
            FROM information_schema.tables
            WHERE table_schema = 'public'
              AND table_type = 'BASE TABLE'
            ORDER BY table_name
            """.stripIndent()
        ).withCloseable { rs ->
            while (rs.next()) {
                tables.add(rs.getString("table_name"))
            }
        }
        return tables.findAll { !EXCLUDED_TABLES.contains(it) }
    }

    private long countRows(Statement stmt, String tableName) {
        stmt.executeQuery("SELECT COUNT(*) FROM public.\"${tableName}\"").withCloseable { rs ->
            rs.next()
            return rs.getLong(1)
        }
    }
}
