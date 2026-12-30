package lol.pbu.kaiju.shared;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.data.model.Sort;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

public final class PageRequests {

    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 100;
    private static final String PAGE_NUMBER_MIN_ERROR = "Page number must be at least 0.";
    private static final String PAGE_SIZE_MIN_ERROR = "Page size must be at least 1.";

    private PageRequests() {
    }

    public static CursoredPageable resolvePageable(@Nullable CursoredPageable pageable, String sortField) {
        if (pageable == null) {
            return CursoredPageable.from(DEFAULT_PAGE_SIZE, Sort.of(Sort.Order.asc(sortField)));
        }
        Sort resolvedSort = pageable.isSorted() ? pageable.getSort() : Sort.of(Sort.Order.asc(sortField));
        if (pageable.isUnpaged()) {
            return CursoredPageable.from(
                    0,
                    null,
                    Pageable.Mode.CURSOR_NEXT,
                    DEFAULT_PAGE_SIZE,
                    resolvedSort,
                    pageable.requestTotal()
            );
        }
        if (pageable.getNumber() < 0) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, PAGE_NUMBER_MIN_ERROR);
        }
        if (pageable.getSize() < 1) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, PAGE_SIZE_MIN_ERROR);
        }
        int resolvedSize = Math.min(pageable.getSize(), MAX_PAGE_SIZE);
        if (resolvedSize != pageable.getSize() || !pageable.isSorted()) {
            return CursoredPageable.from(
                    pageable.getNumber(),
                    pageable.cursor().orElse(null),
                    pageable.getMode(),
                    resolvedSize,
                    resolvedSort,
                    pageable.requestTotal()
            );
        }
        return pageable;
    }

    public static CursoredPageable resolvePageable(
            @Nullable CursoredPageable pageable,
            String defaultSortField,
            Set<String> allowedSortFields
    ) {
        CursoredPageable resolved = resolvePageable(pageable, defaultSortField);
        resolved.getSort().getOrderBy().stream()
                .map(Sort.Order::getProperty)
                .filter(property -> !allowedSortFields.contains(property))
                .findFirst()
                .ifPresent(property -> {
                    throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Unsupported sort field: " + property);
                });
        return resolved;
    }

    @NonNull
    public static Pageable normalizePageable(@Nullable Pageable pageable) {
        if (pageable == null || pageable.isUnpaged()) {
            return Pageable.from(0, DEFAULT_PAGE_SIZE);
        }
        if (pageable.getNumber() < 0) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, PAGE_NUMBER_MIN_ERROR);
        }
        if (pageable.getSize() < 1) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, PAGE_SIZE_MIN_ERROR);
        }
        int cappedSize = Math.min(pageable.getSize(), MAX_PAGE_SIZE);
        if (pageable.getMode() != Pageable.Mode.OFFSET
                || !pageable.getSort().getOrderBy().isEmpty()
                || cappedSize != pageable.getSize()) {
            return Pageable.from(pageable.getNumber(), cappedSize);
        }
        return pageable;
    }

    /**
     * Batch-hydrates a cursor page using a separate ID lookup and aligns cursors by index.
     */
    public static <S, T> CursoredPage<T> hydrateCursoredPage(
            CursoredPage<S> page,
            Function<S, UUID> rowIdExtractor,
            Function<Collection<UUID>, List<T>> batchLoader,
            Function<T, UUID> entityIdExtractor
    ) {
        Long totalSize = page.hasTotalSize() ? page.getTotalSize() : null;
        if (page.isEmpty()) {
            return CursoredPage.of(List.of(), page.getPageable(), List.of(), totalSize);
        }
        List<S> rows = page.getContent();
        List<UUID> ids = rows.stream()
                .map(rowIdExtractor)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return CursoredPage.of(List.of(), page.getPageable(), List.of(), totalSize);
        }
        Map<UUID, T> byId = batchLoader.apply(ids).stream()
                .collect(Collectors.toMap(
                        entityIdExtractor,
                        Function.identity(),
                        (existing, ignored) -> existing
                ));
        record HydratedEntry<E>(E item, Pageable.Cursor cursor) {
        }
        List<HydratedEntry<T>> entries = IntStream.range(0, rows.size())
                .mapToObj(i -> {
                    UUID id = rowIdExtractor.apply(rows.get(i));
                    T item = id != null ? byId.get(id) : null;
                    Optional<Pageable.Cursor> cursor = page.getCursor(i);
                    return item != null && cursor.isPresent()
                            ? new HydratedEntry<>(item, cursor.get())
                            : null;
                })
                .filter(Objects::nonNull)
                .toList();
        List<T> hydrated = entries.stream().map(HydratedEntry::item).toList();
        List<Pageable.Cursor> alignedCursors = entries.stream().map(HydratedEntry::cursor).toList();
        return CursoredPage.of(hydrated, page.getPageable(), alignedCursors, totalSize);
    }

    /**
     * Batch-hydrates an offset page using a separate ID lookup while keeping the original order.
     */
    @NonNull
    public static <T> Page<T> hydratePage(
            @NonNull Page<T> page,
            @NonNull Function<T, UUID> idExtractor,
            @NonNull Function<Collection<UUID>, List<T>> batchLoader
    ) {
        if (page.isEmpty()) {
            return page;
        }
        List<T> rows = page.getContent();
        List<UUID> ids = rows.stream()
                .map(idExtractor)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return page;
        }
        Map<UUID, T> byId = batchLoader.apply(ids).stream()
                .collect(Collectors.toMap(
                        idExtractor,
                        Function.identity(),
                        (existing, ignored) -> existing
                ));
        List<T> hydrated = rows.stream()
                .map(idExtractor)
                .filter(Objects::nonNull)
                .map(byId::get)
                .filter(Objects::nonNull)
                .toList();
        Long totalSize = page.hasTotalSize() ? page.getTotalSize() : null;
        return Page.of(hydrated, page.getPageable(), totalSize);
    }
}
