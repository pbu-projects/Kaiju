package lol.pbu.kaiju.config

import io.micronaut.data.exceptions.DataAccessException
import io.micronaut.http.HttpMethod
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import org.postgresql.util.PSQLException
import org.postgresql.util.PSQLState
import spock.lang.Specification
import spock.lang.Unroll

import java.sql.SQLException

class GlobalExceptionHandlerSpec extends Specification {

    IllegalArgumentExceptionHandler illegalArgumentExceptionHandler = new IllegalArgumentExceptionHandler()
    DataAccessExceptionHandler dataAccessExceptionHandler = new DataAccessExceptionHandler()

    @Unroll
    def "IllegalArgumentExceptionHandler returns 400 for safe pagination prefix '#message' on #uri"(
            String uri,
            String message
    ) {
        when:
        def response = illegalArgumentExceptionHandler.handle(
                HttpRequest.GET(uri),
                new IllegalArgumentException(message)
        )

        then:
        verifyAll(response) {
            status == HttpStatus.BAD_REQUEST
            body().message == message
        }

        where:
        uri                       | message
        "/projects?sort=unknown"  | "Cannot sort on non-existent property path: unknownField"
        "/projects?cursor=abc"    | "The cursor must match the sorting size (2)"
    }

    def "IllegalArgumentExceptionHandler sanitizes Invalid UUID string errors to 400 on GET with cursor"() {
        when:
        def response = illegalArgumentExceptionHandler.handle(
                HttpRequest.GET("/projects?cursor=secret-value"),
                new IllegalArgumentException("Invalid UUID string: secret-value")
        )

        then:
        verifyAll(response) {
            status == HttpStatus.BAD_REQUEST
            body().message == "Invalid UUID value"
            !body().message.contains("secret-value")
        }
    }

    @Unroll
    def "IllegalArgumentExceptionHandler returns safe 500 for pagination message '#message' on #label"(
            String label,
            HttpRequest<?> request,
            String message
    ) {
        when:
        def response = illegalArgumentExceptionHandler.handle(request, new IllegalArgumentException(message))

        then:
        verifyAll(response) {
            status == HttpStatus.INTERNAL_SERVER_ERROR
            body().message == "Internal server error"
            !body().message.contains("secret")
            !body().message.contains("Cannot sort")
            !body().message.contains("The cursor")
        }

        where:
        label                           | request                                            | message
        "cursor-less GET UUID error"    | HttpRequest.GET("/projects")                       | "Invalid UUID string: secret-value"
        "POST with cursor UUID error"   | HttpRequest.POST("/projects?cursor=secret-value", [:]) | "Invalid UUID string: secret-value"
        "sort-less GET sort error"      | HttpRequest.GET("/projects")                       | "Cannot sort on non-existent property path: secret"
        "POST with sort error"          | HttpRequest.POST("/projects?sort=secret", [:])     | "Cannot sort on non-existent property path: secret"
        "cursor-less GET cursor size"   | HttpRequest.GET("/projects")                       | "The cursor must match the sorting size (2)"
        "POST with cursor size error"   | HttpRequest.POST("/projects?cursor=abc", [:])      | "The cursor must match the sorting size (2)"
    }

    @Unroll
    def "IllegalArgumentExceptionHandler returns 400 for spatial validation message '#message'"(String message) {
        when:
        def response = illegalArgumentExceptionHandler.handle(
                HttpRequest.GET("/projects/search-by-location"),
                new IllegalArgumentException(message)
        )

        then:
        verifyAll(response) {
            status == HttpStatus.BAD_REQUEST
            body().message == message
        }

        where:
        message << [
                "A polygon requires at least 3 coordinates.",
                "A polygon requires at least 3 vertices forming a closed ring.",
                "A polygon cannot exceed 10000 vertices.",
                "Polygon coordinates must not contain null elements.",
                "Coordinate values must be finite numbers.",
                "Coordinate out of WGS84 bounds: longitude must be in [-180, 180] and latitude in [-90, 90]."
        ]
    }

    @Unroll
    def "IllegalArgumentExceptionHandler returns safe 500 for '#label'"(String label, IllegalArgumentException exception) {
        when:
        def response = illegalArgumentExceptionHandler.handle(HttpRequest.POST("/projects", [:]), exception)

        then:
        verifyAll(response) {
            status == HttpStatus.INTERNAL_SERVER_ERROR
            body().message == "Internal server error"
            !body().message.contains("secret")
            !body().message.contains("bad number")
        }

        where:
        label                          | exception
        "unrelated message"            | new IllegalArgumentException("secret internal detail")
        "null message"                 | new IllegalArgumentException((String) null)
        "blank message"                | new IllegalArgumentException("   ")
        "NumberFormatException subclass" | new NumberFormatException("bad number")
    }

    @Unroll
    def "DataAccessExceptionHandler maps 23505 (#exceptionType) on #method to 409 Conflict without SQL or PII leak"(
            String exceptionType,
            HttpMethod method,
            SQLException sqlException
    ) {
        given:
        def wrapped = new DataAccessException(
                "Error executing SQL [INSERT INTO users(email) VALUES ('alice@example.com')]",
                sqlException
        )
        def request = HttpRequest.create(method, "/users")

        when:
        def response = dataAccessExceptionHandler.handle(request, wrapped)

        then:
        verifyAll(response) {
            status == HttpStatus.CONFLICT
            body().message == "Resource already exists"
            !body().message.contains("alice@example.com")
            !body().message.contains("users")
            !body().message.contains("INSERT")
        }

        where:
        [exceptionSpec, method] << [
                [
                        [type: "PSQLException", ex: new PSQLException("ERROR: duplicate key value violates unique constraint \"users_email_key\" Detail: Key (email)=(alice@example.com) already exists.", PSQLState.UNIQUE_VIOLATION)],
                        [type: "SQLException", ex: new SQLException("duplicate key alice@example.com on table users", "23505")]
                ],
                [HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE]
        ].combinations()
        exceptionType = exceptionSpec.type
        sqlException = exceptionSpec.ex as SQLException
    }

    def "DataAccessExceptionHandler maps 23503 on DELETE to 409 Conflict without SQL leak"() {
        given:
        def sqlException = new PSQLException(
                "ERROR: update or delete on table \"locations\" violates foreign key constraint \"shifts_location_id_fkey\" on table \"shifts\"",
                PSQLState.FOREIGN_KEY_VIOLATION
        )
        def wrapped = new DataAccessException("DELETE FROM locations WHERE id = ?", sqlException)

        when:
        def response = dataAccessExceptionHandler.handle(HttpRequest.DELETE("/locations/123"), wrapped)

        then:
        verifyAll(response) {
            status == HttpStatus.CONFLICT
            body().message == "Resource cannot be deleted because it is referenced by other records"
            !body().message.contains("locations")
            !body().message.contains("shifts")
            !body().message.contains("DELETE")
        }
    }

    @Unroll
    def "DataAccessExceptionHandler maps 23503 on #method to 400 Bad Request without SQL leak"(HttpMethod method) {
        given:
        def sqlException = new PSQLException(
                "ERROR: insert or update on table \"projects\" violates foreign key constraint \"projects_organization_id_fkey\"",
                PSQLState.FOREIGN_KEY_VIOLATION
        )
        def wrapped = new DataAccessException("INSERT INTO projects ...", sqlException)

        when:
        def response = dataAccessExceptionHandler.handle(HttpRequest.create(method, "/projects"), wrapped)

        then:
        verifyAll(response) {
            status == HttpStatus.BAD_REQUEST
            body().message == "Referenced resource does not exist"
            !body().message.contains("projects")
            !body().message.contains("INSERT")
        }

        where:
        method << [HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH]
    }

    @Unroll
    def "DataAccessExceptionHandler returns safe 500 for '#label'"(String label, DataAccessException exception) {
        when:
        def response = dataAccessExceptionHandler.handle(HttpRequest.POST("/projects", [:]), exception)

        then:
        verifyAll(response) {
            status == HttpStatus.INTERNAL_SERVER_ERROR
            body().message == "Internal server error"
            !body().message.contains("SELECT")
            !body().message.contains("WKB")
            !body().message.contains("secret")
        }

        where:
        label                               | exception
        "SQLState 23502 not-null"           | new DataAccessException("SELECT secret", new SQLException("null value in column", "23502"))
        "SQLState 23514 check violation"    | new DataAccessException("SELECT secret", new SQLException("check constraint", "23514"))
        "SQLState 40001 serialization"      | new DataAccessException("SELECT secret", new SQLException("could not serialize", "40001"))
        "SQLState 08006 connection failure" | new DataAccessException("SELECT secret", new SQLException("connection closed", "08006"))
        "SQLState XX000 internal error"     | new DataAccessException("SELECT secret", new SQLException("internal error", "XX000"))
        "plain DataAccessException"         | new DataAccessException("SELECT * FROM secret_table")
        "wrapped JtsPointConverter error"   | new DataAccessException("Error reading WKB", new IllegalArgumentException("Expected Point geometry, got Polygon"))
        "wrapped non-pagination IllegalArg" | new DataAccessException("Error executing query", new IllegalArgumentException("secret internal cause"))
    }

    @Unroll
    def "DataAccessExceptionHandler handles wrapped pagination IllegalArgumentException '#causeMessage' on #label"(
            String label,
            HttpRequest<?> request,
            String causeMessage,
            HttpStatus expectedStatus,
            String expectedMessage
    ) {
        given:
        def wrapped = new DataAccessException(
                "Error executing SQL [SELECT * FROM projects]",
                new IllegalArgumentException(causeMessage)
        )

        when:
        def response = dataAccessExceptionHandler.handle(request, wrapped)

        then:
        verifyAll(response) {
            status == expectedStatus
            body().message == expectedMessage
            !body().message.contains("secret-value")
            !body().message.contains("SELECT")
        }

        where:
        label                          | request                                            | causeMessage                                       | expectedStatus                   | expectedMessage
        "GET with cursor UUID"         | HttpRequest.GET("/projects?cursor=secret-value")   | "Invalid UUID string: secret-value"                | HttpStatus.BAD_REQUEST           | "Invalid UUID value"
        "GET with cursor size"         | HttpRequest.GET("/projects?cursor=abc")            | "The cursor must match the sorting size (2)"       | HttpStatus.BAD_REQUEST           | "The cursor must match the sorting size (2)"
        "GET with sort error"          | HttpRequest.GET("/projects?sort=unknown")          | "Cannot sort on non-existent property path: secret" | HttpStatus.BAD_REQUEST          | "Cannot sort on non-existent property path: secret"
        "cursor-less GET UUID"         | HttpRequest.GET("/projects")                       | "Invalid UUID string: secret-value"                | HttpStatus.INTERNAL_SERVER_ERROR | "Internal server error"
        "POST with cursor UUID"        | HttpRequest.POST("/projects?cursor=secret-value", [:]) | "Invalid UUID string: secret-value"            | HttpStatus.INTERNAL_SERVER_ERROR | "Internal server error"
        "sort-less GET sort error"     | HttpRequest.GET("/projects")                       | "Cannot sort on non-existent property path: secret" | HttpStatus.INTERNAL_SERVER_ERROR | "Internal server error"
        "POST with sort error"         | HttpRequest.POST("/projects?sort=unknown", [:])    | "Cannot sort on non-existent property path: secret" | HttpStatus.INTERNAL_SERVER_ERROR | "Internal server error"
    }
}
