package lol.pbu.kaiju.config;

import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.type.Argument;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.Pageable;
import io.micronaut.data.model.Sort;
import io.micronaut.data.runtime.config.DataConfiguration;
import io.micronaut.http.HttpParameters;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.bind.binders.TypedRequestArgumentBinder;
import io.micronaut.http.exceptions.HttpStatusException;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.util.PageRequests;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Binds {@link CursoredPageable} query parameters (page, size, sort, cursor, mode, requestTotal) from HTTP requests.
 */
@Singleton
public class CursoredPageableRequestArgumentBinder implements TypedRequestArgumentBinder<CursoredPageable> {

    private static final Argument<CursoredPageable> TYPE = Argument.of(CursoredPageable.class);
    private static final String NUMBER_PARAM = "number";
    private static final String CURSOR_PARAM = "cursor";
    private static final String MODE_PARAM = "mode";
    private static final String REQUEST_TOTAL_PARAM = "requestTotal";

    private final DataConfiguration.PageableConfiguration configuration;

    public CursoredPageableRequestArgumentBinder(DataConfiguration.PageableConfiguration configuration) {
        this.configuration = configuration;
    }

    @Override
    public Argument<CursoredPageable> argumentType() {
        return TYPE;
    }

    @Override
    public BindingResult<CursoredPageable> bind(
            ArgumentConversionContext<CursoredPageable> context,
            HttpRequest<?> source
    ) {
        HttpParameters parameters = source.getParameters();
        String pageParam = configuration.getPageParameterName();
        String sizeParam = configuration.getSizeParameterName();
        String sortParam = configuration.getSortParameterName();

        boolean hasAnyParam = parameters.contains(pageParam)
                || parameters.contains(NUMBER_PARAM)
                || parameters.contains(sizeParam)
                || parameters.contains(sortParam)
                || parameters.contains(CURSOR_PARAM)
                || parameters.contains(MODE_PARAM)
                || parameters.contains(REQUEST_TOTAL_PARAM);
        if (!hasAnyParam) {
            return BindingResult.empty();
        }

        int page = parsePageNumber(parameters, pageParam);
        int size = parameters.contains(sizeParam)
                ? parseIntParam(parameters, sizeParam, 1, "Invalid page size")
                : PageRequests.DEFAULT_PAGE_SIZE;
        Pageable.Cursor cursor = parseCursor(parameters);
        Pageable.Mode mode = parseMode(parameters);
        boolean requestTotal = parseRequestTotal(parameters);
        Sort sort = parseSort(parameters, sortParam);

        CursoredPageable bound = CursoredPageable.from(page, cursor, mode, size, sort, requestTotal);
        return () -> Optional.of(bound);
    }

    private int parsePageNumber(HttpParameters parameters, String pageParam) {
        int page = 0;
        boolean hasPageParam = parameters.contains(pageParam);
        if (hasPageParam) {
            page = parseIntParam(parameters, pageParam, 0, "Invalid page number");
        }
        if (!NUMBER_PARAM.equals(pageParam) && parameters.contains(NUMBER_PARAM)) {
            int number = parseIntParam(parameters, NUMBER_PARAM, 0, "Invalid page number");
            if (!hasPageParam) {
                page = number;
            }
        }
        return page;
    }

    private int parseIntParam(HttpParameters parameters, String paramName, int minValue, String errorMessage) {
        String rawValue = parameters.getFirst(paramName, String.class).orElse("");
        try {
            int parsed = Integer.parseInt(rawValue.trim());
            if (parsed < minValue) {
                throw new HttpStatusException(HttpStatus.BAD_REQUEST, errorMessage);
            }
            return parsed;
        } catch (NumberFormatException ex) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, errorMessage);
        }
    }

    private Pageable.Cursor parseCursor(HttpParameters parameters) {
        if (!parameters.contains(CURSOR_PARAM)) {
            return null;
        }
        List<String> rawCursors = parameters.getAll(CURSOR_PARAM);
        if (rawCursors.isEmpty() || rawCursors.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid cursor");
        }
        List<Object> elements = new ArrayList<>(rawCursors);
        return Pageable.Cursor.of(elements);
    }

    private Pageable.Mode parseMode(HttpParameters parameters) {
        if (!parameters.contains(MODE_PARAM)) {
            return Pageable.Mode.CURSOR_NEXT;
        }
        String rawMode = parameters.getFirst(MODE_PARAM, String.class).orElse("");
        if (rawMode.isBlank()) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid pagination mode");
        }
        try {
            Pageable.Mode mode = Pageable.Mode.valueOf(rawMode.trim().toUpperCase(Locale.ENGLISH));
            if (mode != Pageable.Mode.CURSOR_NEXT && mode != Pageable.Mode.CURSOR_PREVIOUS) {
                throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid pagination mode");
            }
            return mode;
        } catch (IllegalArgumentException ex) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid pagination mode");
        }
    }

    private boolean parseRequestTotal(HttpParameters parameters) {
        if (!parameters.contains(REQUEST_TOTAL_PARAM)) {
            return true;
        }
        String rawValue = parameters.getFirst(REQUEST_TOTAL_PARAM, String.class).orElse("").trim();
        if ("true".equalsIgnoreCase(rawValue)) {
            return true;
        }
        if ("false".equalsIgnoreCase(rawValue)) {
            return false;
        }
        throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid requestTotal value");
    }

    private Sort parseSort(HttpParameters parameters, String sortParam) {
        if (!parameters.contains(sortParam)) {
            return Sort.UNSORTED;
        }
        List<String> rawOrders = parameters.getAll(sortParam);
        if (rawOrders.isEmpty()) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid sort parameter");
        }
        List<Sort.Order> orders = rawOrders.stream()
                .map(this::parseSortOrder)
                .toList();
        return Sort.of(orders);
    }

    private Sort.Order parseSortOrder(String rawOrder) {
        if (rawOrder == null || rawOrder.isBlank()) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid sort parameter");
        }
        String[] tokens = configuration.getSortDelimiterPattern().split(rawOrder, -1);
        if (tokens.length > 2) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid sort parameter: " + rawOrder);
        }
        String property = tokens[0].trim();
        if (property.isBlank()) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid sort property");
        }
        if (tokens.length == 1) {
            return new Sort.Order(property, Sort.Order.Direction.ASC, configuration.isSortIgnoreCase());
        }
        String rawDirection = tokens[1].trim();
        if (rawDirection.isBlank()) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid sort direction");
        }
        try {
            Sort.Order.Direction direction = Sort.Order.Direction.valueOf(rawDirection.toUpperCase(Locale.ENGLISH));
            return new Sort.Order(property, direction, configuration.isSortIgnoreCase());
        } catch (IllegalArgumentException ex) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid sort direction: " + rawDirection);
        }
    }
}
