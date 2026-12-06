package lol.pbu.kaiju.config;

import io.micronaut.data.exceptions.DataAccessException;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.hateoas.JsonError;
import io.micronaut.http.server.exceptions.ExceptionHandler;
import jakarta.inject.Singleton;

import java.util.List;

@Produces
@Singleton
public class PaginationDataAccessExceptionHandler implements ExceptionHandler<DataAccessException, HttpResponse<JsonError>> {

    private static final List<String> CURSOR_CONVERSION_ERROR_PREFIXES = List.of(
            "Cannot convert type ",
            "Invalid UUID: ",
            "Invalid time: "
    );

    @Override
    public HttpResponse<JsonError> handle(HttpRequest request, DataAccessException exception) {
        if (exception.getCause() instanceof IllegalArgumentException cause) {
            return PaginationExceptionHandler.toBadRequest(cause).orElseThrow(() -> exception);
        }
        if (exception.getCause() instanceof DataAccessException cause) {
            String message = cause.getMessage();
            if (message != null && CURSOR_CONVERSION_ERROR_PREFIXES.stream().anyMatch(message::startsWith)) {
                return HttpResponse.badRequest(new JsonError("Invalid cursor value"));
            }
        }
        throw exception;
    }
}
