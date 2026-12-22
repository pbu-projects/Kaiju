package lol.pbu.kaiju.config;

import io.micronaut.data.exceptions.DataAccessException;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.hateoas.JsonError;
import io.micronaut.http.server.exceptions.ExceptionHandler;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.shared.SqlErrors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Optional;

@Produces
@Singleton
public class DataAccessExceptionHandler implements ExceptionHandler<DataAccessException, HttpResponse<JsonError>> {

    private static final Logger LOG = LoggerFactory.getLogger(DataAccessExceptionHandler.class);
    private static final List<String> CURSOR_CONVERSION_ERROR_PREFIXES = List.of(
            "Cannot convert type ",
            "Invalid UUID: ",
            "Invalid time: "
    );
    private static final String INVALID_CURSOR_MESSAGE = "Invalid cursor value";
    private static final String DUPLICATE_RESOURCE_MESSAGE = "Resource already exists";
    private static final String RESOURCE_IN_USE_MESSAGE = "Resource cannot be deleted because it is referenced by other records";
    private static final String MISSING_REFERENCE_MESSAGE = "Referenced resource does not exist";
    private static final String INTERNAL_ERROR_MESSAGE = "Internal server error";

    @Override
    public HttpResponse<JsonError> handle(HttpRequest request, DataAccessException exception) {
        if (exception.getCause() instanceof IllegalArgumentException cause) {
            Optional<HttpResponse<JsonError>> pagination = IllegalArgumentExceptionHandler.toPaginationBadRequest(request, cause);
            if (pagination.isPresent()) {
                return pagination.get();
            }
        }
        if (isCursorConversionError(request, exception)) {
            return HttpResponse.badRequest(new JsonError(INVALID_CURSOR_MESSAGE));
        }
        if (SqlErrors.isUniqueViolation(exception)) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("Unique constraint violation on {} {}: {}", request.getMethod(), request.getPath(), SqlErrors.summarize(exception));
            }
            return HttpResponse.status(HttpStatus.CONFLICT).body(new JsonError(DUPLICATE_RESOURCE_MESSAGE));
        }
        if (SqlErrors.isForeignKeyViolation(exception)) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("Foreign key violation on {} {}: {}", request.getMethod(), request.getPath(), SqlErrors.summarize(exception));
            }
            if (request.getMethod() == HttpMethod.DELETE) {
                return HttpResponse.status(HttpStatus.CONFLICT).body(new JsonError(RESOURCE_IN_USE_MESSAGE));
            }
            return HttpResponse.badRequest(new JsonError(MISSING_REFERENCE_MESSAGE));
        }
        if (LOG.isErrorEnabled()) {
            LOG.error("Database error on {} {}: {}", request.getMethod(), request.getPath(), SqlErrors.summarize(exception));
        }
        return HttpResponse.serverError(new JsonError(INTERNAL_ERROR_MESSAGE));
    }

    private static boolean isCursorConversionError(HttpRequest<?> request, DataAccessException exception) {
        return request.getMethod() == HttpMethod.GET
                && request.getParameters().contains("cursor")
                && exception.getCause() instanceof DataAccessException cause
                && cause.getMessage() != null
                && CURSOR_CONVERSION_ERROR_PREFIXES.stream().anyMatch(cause.getMessage()::startsWith);
    }
}
