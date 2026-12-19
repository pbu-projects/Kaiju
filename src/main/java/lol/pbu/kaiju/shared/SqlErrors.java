package lol.pbu.kaiju.shared;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.sql.SQLException;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Safe error summary helpers that omit database detail values.
 */
public final class SqlErrors {

    private SqlErrors() {
    }

    @NonNull
    public static Optional<String> findSqlState(@Nullable Throwable throwable) {
        return sqlExceptions(throwable)
                .map(SQLException::getSQLState)
                .filter(state -> state != null && !state.isBlank())
                .findFirst();
    }

    public static boolean hasSqlState(@Nullable Throwable throwable, @Nullable String expectedSqlState) {
        if (expectedSqlState == null) {
            return false;
        }
        return sqlExceptions(throwable)
                .map(SQLException::getSQLState)
                .anyMatch(expectedSqlState::equals);
    }

    @NonNull
    public static String summarize(@NonNull Throwable throwable) {
        String className = throwable.getClass().getSimpleName();
        return findSqlState(throwable)
                .map(sqlState -> className + " (SQLState " + sqlState + ")")
                .orElse(className);
    }

    private static Stream<SQLException> sqlExceptions(@Nullable Throwable throwable) {
        return Stream.iterate(throwable, Objects::nonNull, Throwable::getCause)
                .filter(SQLException.class::isInstance)
                .map(SQLException.class::cast);
    }
}
