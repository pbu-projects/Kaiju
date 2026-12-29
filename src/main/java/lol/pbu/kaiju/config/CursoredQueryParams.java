package lol.pbu.kaiju.config;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.Explode;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Documents the flat query parameters bound by {@link CursoredPageableRequestArgumentBinder}.
 * If a controller method later adds its own {@link Operation} annotation, it must declare
 * these parameters directly because a method-level {@link Operation} replaces this annotation.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Operation(
        parameters = {
                @Parameter(
                        name = "page",
                        in = ParameterIn.QUERY,
                        required = false,
                        description = "Zero-based page index (defaults to 0).",
                        schema = @Schema(type = "integer", format = "int32", minimum = "0")
                ),
                @Parameter(
                        name = "size",
                        in = ParameterIn.QUERY,
                        required = false,
                        description = "Page size (defaults to 20, capped at 100).",
                        schema = @Schema(type = "integer", format = "int32", minimum = "1", maximum = "100")
                ),
                @Parameter(
                        name = "sort",
                        in = ParameterIn.QUERY,
                        required = false,
                        explode = Explode.TRUE,
                        description = "Sort order as field or field,asc|desc. Repeat up to 5 times.",
                        array = @ArraySchema(schema = @Schema(type = "string"), maxItems = 5)
                ),
                @Parameter(
                        name = "cursor",
                        in = ParameterIn.QUERY,
                        required = false,
                        explode = Explode.TRUE,
                        description = "Cursor elements from a previous page response. Repeat up to 7 times.",
                        array = @ArraySchema(schema = @Schema(type = "string"), maxItems = 7)
                ),
                @Parameter(
                        name = "mode",
                        in = ParameterIn.QUERY,
                        required = false,
                        description = "Cursor direction (defaults to CURSOR_NEXT).",
                        schema = @Schema(implementation = CursorMode.class)
                ),
                @Parameter(
                        name = "requestTotal",
                        in = ParameterIn.QUERY,
                        required = false,
                        description = "Whether to calculate total item count (defaults to true).",
                        schema = @Schema(type = "boolean")
                )
        }
)
public @interface CursoredQueryParams {
}
