package lol.pbu.kaiju.database

import org.flywaydb.core.Flyway
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import spock.lang.Shared
import spock.lang.Specification

import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.util.regex.Pattern

class ProductionMigrationSpec extends Specification {

    private static final Pattern INSERT_TARGET_PATTERN =
        Pattern.compile('(?i)\\bINSERT\\s+INTO\\s+(?:public\\.)?"?([a-zA-Z0-9_]+)"?')
    private static final Pattern COPY_STATEMENT_PATTERN =
        Pattern.compile('(?i)(?:^|[;\\n])\\s*COPY\\s+')
    private static final Set<String> EXCLUDED_TABLES =
        ['flyway_schema_history', 'spatial_ref_sys', 'timezone_boundaries'] as Set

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
        Flyway flyway = Flyway.configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration")
            .sqlMigrationPrefix("")
            .sqlMigrationSeparator("-")
            .validateOnMigrate(true)
            .failOnMissingLocations(true)
            .load()
        def migrateResult = flyway.migrate()
        def appliedMigrations = flyway.info().applied()

        Map<String, Long> appTableRowCounts = [:]
        long timezoneBoundaryCount = -1L

        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).withCloseable { conn ->
            List<String> appTables = []
            conn.createStatement().withCloseable { stmt ->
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
                        String tableName = rs.getString("table_name")
                        if (!EXCLUDED_TABLES.contains(tableName)) {
                            appTables.add(tableName)
                        }
                    }
                }

                appTables.each { tableName ->
                    stmt.executeQuery("SELECT COUNT(*) FROM public.\"${tableName}\"").withCloseable { rs ->
                        rs.next()
                        appTableRowCounts[tableName] = rs.getLong(1)
                    }
                }

                stmt.executeQuery("SELECT COUNT(*) FROM public.timezone_boundaries").withCloseable { rs ->
                    rs.next()
                    timezoneBoundaryCount = rs.getLong(1)
                }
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
}
