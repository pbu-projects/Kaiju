package lol.pbu

import io.micronaut.runtime.EmbeddedApplication
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Specification

import javax.sql.DataSource
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Statement

@MicronautTest
class KaijuSpec extends Specification {

    @Inject
    EmbeddedApplication<?> application

    @Inject
    DataSource dataSource

    void 'test application starts'() {
        expect:
        application.running
    }

    void 'test database container is populated with schema and seed data'() {
        when:
        int userCount = 0
        int projectCount = 0
        String pointWkt = null

        try (Connection connection = dataSource.connection;
             Statement statement = connection.createStatement()) {
            try (ResultSet userRs = statement.executeQuery("SELECT COUNT(*) FROM users")) {
                userRs.next()
                userCount = userRs.getInt(1)
            }

            try (ResultSet projectRs = statement.executeQuery("SELECT COUNT(*) FROM projects")) {
                projectRs.next()
                projectCount = projectRs.getInt(1)
            }

            try (ResultSet postgisRs = statement.executeQuery("SELECT ST_AsText(geom) FROM locations LIMIT 1")) {
                postgisRs.next()
                pointWkt = postgisRs.getString(1)
            }
        }

        then:
        verifyAll {
            userCount > 0
            projectCount > 0
            pointWkt != null
            pointWkt.startsWith("POINT")
        }
    }
}
