package lol.pbu.kaiju.config;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.hateoas.JsonError;
import io.micronaut.http.server.exceptions.ExceptionHandler;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.Optional;

@Produces
@Singleton
public class PaginationExceptionHandler implements ExceptionHandler<IllegalArgumentException, HttpResponse<JsonError>> {

    private static final List<String> PAGINATION_ERROR_PREFIXES = List.of(
            "Cannot sort on non-existent property path:",
            "The cursor must match the sorting size",
            "Invalid UUID string:"
    );

    @Override
    public HttpResponse<JsonError> handle(HttpRequest request, IllegalArgumentException exception) {
        return toBadRequest(exception).orElseThrow(() -> exception);
    }

    static Optional<HttpResponse<JsonError>> toBadRequest(IllegalArgumentException exception) {
        String message = exception.getMessage();
        if (message != null && PAGINATION_ERROR_PREFIXES.stream().anyMatch(message::startsWith)) {
            return Optional.of(HttpResponse.badRequest(new JsonError(message)));
        }
        return Optional.empty();
    }
}
