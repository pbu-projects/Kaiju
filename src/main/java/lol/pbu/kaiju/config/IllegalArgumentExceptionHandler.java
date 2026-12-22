package lol.pbu.kaiju.config;

import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.hateoas.JsonError;
import io.micronaut.http.server.exceptions.ExceptionHandler;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.shared.SpatialMappingService;
import lol.pbu.kaiju.shared.SqlErrors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;

@Produces
@Singleton
public class IllegalArgumentExceptionHandler implements ExceptionHandler<IllegalArgumentException, HttpResponse<JsonError>> {

    private static final Logger LOG = LoggerFactory.getLogger(IllegalArgumentExceptionHandler.class);
    private static final String INVALID_UUID_PREFIX = "Invalid UUID string:";
    private static final String INVALID_UUID_MESSAGE = "Invalid UUID value";
    private static final String INVALID_SORT_PREFIX = "Cannot sort on non-existent property path:";
    private static final String INVALID_CURSOR_SIZE_PREFIX = "The cursor must match the sorting size";
    private static final String INTERNAL_ERROR_MESSAGE = "Internal server error";

    @Override
    public HttpResponse<JsonError> handle(HttpRequest request, IllegalArgumentException exception) {
        Optional<HttpResponse<JsonError>> pagination = toPaginationBadRequest(request, exception);
        if (pagination.isPresent()) {
            return pagination.get();
        }
        if (SpatialMappingService.isValidationMessage(exception.getMessage())) {
            return HttpResponse.badRequest(new JsonError(exception.getMessage()));
        }
        if (LOG.isErrorEnabled()) {
            LOG.error("Unhandled IllegalArgumentException on {} {}: {}", request.getMethod(), request.getPath(), SqlErrors.summarize(exception));
        }
        return HttpResponse.serverError(new JsonError(INTERNAL_ERROR_MESSAGE));
    }

    static Optional<HttpResponse<JsonError>> toPaginationBadRequest(
            HttpRequest<?> request,
            IllegalArgumentException exception
    ) {
        String message = exception.getMessage();
        if (request.getMethod() != HttpMethod.GET || message == null) {
            return Optional.empty();
        }
        if (request.getParameters().contains("cursor")) {
            if (message.startsWith(INVALID_UUID_PREFIX)) {
                return Optional.of(HttpResponse.badRequest(new JsonError(INVALID_UUID_MESSAGE)));
            }
            if (message.startsWith(INVALID_CURSOR_SIZE_PREFIX)) {
                return Optional.of(HttpResponse.badRequest(new JsonError(message)));
            }
        }
        if (request.getParameters().contains("sort") && message.startsWith(INVALID_SORT_PREFIX)) {
            return Optional.of(HttpResponse.badRequest(new JsonError(message)));
        }
        return Optional.empty();
    }
}
