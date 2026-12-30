package lol.pbu.kaiju.shared;

import io.micronaut.data.jdbc.runtime.JdbcOperations;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Batch inserts join-table links using PostgreSQL array unnesting.
 */
public final class BatchInserts {

    private BatchInserts() {
    }

    public static void insertJoinIds(
            @NonNull JdbcOperations jdbcOperations,
            @NonNull String sql,
            @NonNull UUID parentId,
            @Nullable Collection<UUID> childIds
    ) {
        if (childIds == null || childIds.isEmpty()) {
            return;
        }
        List<UUID> sortedIds = childIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .toList();
        if (sortedIds.isEmpty()) {
            return;
        }
        jdbcOperations.execute(connection -> {
            Array idArray = connection.createArrayOf("uuid", sortedIds.toArray(UUID[]::new));
            try (PreparedStatement stmt = connection.prepareStatement(sql)) {
                stmt.setObject(1, parentId);
                stmt.setArray(2, idArray);
                stmt.executeUpdate();
                return null;
            } finally {
                idArray.free();
            }
        });
    }
}
