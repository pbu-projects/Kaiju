package lol.pbu.kaiju.shared;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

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

    @NonNull
    public static String escapeSqlLike(@NonNull String value) {
        return value.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
