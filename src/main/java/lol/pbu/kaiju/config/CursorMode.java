package lol.pbu.kaiju.config;

import io.micronaut.data.model.Pageable;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Allowed cursor pagination directions exposed in the HTTP API.
 */
@Schema(description = "Cursor pagination direction.")
public enum CursorMode {
    CURSOR_NEXT(Pageable.Mode.CURSOR_NEXT),
    CURSOR_PREVIOUS(Pageable.Mode.CURSOR_PREVIOUS);

    private final Pageable.Mode pageableMode;

    CursorMode(Pageable.Mode pageableMode) {
        this.pageableMode = pageableMode;
    }

    public Pageable.Mode toPageableMode() {
        return pageableMode;
    }
}
