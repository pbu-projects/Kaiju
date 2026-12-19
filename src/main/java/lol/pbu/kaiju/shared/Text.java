package lol.pbu.kaiju.shared;

import io.micronaut.core.annotation.Nullable;

/**
 * Shared text helpers.
 */
public final class Text {

    private Text() {
    }

    @Nullable
    public static String normalize(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    @Nullable
    public static String escapeSqlLike(@Nullable String value) {
        if (value == null) {
            return null;
        }
        return value.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
