package lol.pbu.kaiju.signup;

import io.micronaut.data.jdbc.runtime.JdbcOperations;
import jakarta.inject.Singleton;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

@Singleton
class RecoveryTokenRepository {

    private static final String DELETE_EXPIRED_FOR_SIGNUP_SQL = """
            DELETE FROM shift_signup_recovery_tokens
            WHERE signup_id = ?
              AND expires_at <= NOW()
            """;

    private static final String INSERT_RECOVERY_TOKEN_SQL = """
            INSERT INTO shift_signup_recovery_tokens (id, signup_id, token_hash, expires_at)
            SELECT ?, ss.id, ?, ?
            FROM shift_signups ss
            WHERE ss.id = ?
              AND ss.user_id IS NULL
              AND ss.status = 'REGISTERED'
            """;

    private static final String DELETE_BY_SIGNUP_IDS_SQL =
            "DELETE FROM shift_signup_recovery_tokens WHERE signup_id = ANY(?)";

    private final JdbcOperations jdbcOperations;

    RecoveryTokenRepository(JdbcOperations jdbcOperations) {
        this.jdbcOperations = jdbcOperations;
    }

    boolean insertRecoveryToken(UUID id, UUID signupId, String tokenHash, OffsetDateTime expiresAt) {
        OffsetDateTime utcExpiresAt = expiresAt.withOffsetSameInstant(ZoneOffset.UTC);
        return Boolean.TRUE.equals(jdbcOperations.execute(connection -> {
            try (PreparedStatement deleteStmt = connection.prepareStatement(DELETE_EXPIRED_FOR_SIGNUP_SQL)) {
                deleteStmt.setObject(1, signupId);
                deleteStmt.executeUpdate();
            }
            try (PreparedStatement insertStmt = connection.prepareStatement(INSERT_RECOVERY_TOKEN_SQL)) {
                insertStmt.setObject(1, id);
                insertStmt.setString(2, tokenHash);
                insertStmt.setObject(3, utcExpiresAt);
                insertStmt.setObject(4, signupId);
                return insertStmt.executeUpdate() > 0;
            }
        }));
    }

    int deleteBySignupIds(List<UUID> signupIds) {
        if (signupIds == null || signupIds.isEmpty()) {
            return 0;
        }
        Integer deleted = jdbcOperations.execute(connection -> {
            Array idArray = connection.createArrayOf("uuid", signupIds.toArray());
            try (PreparedStatement stmt = connection.prepareStatement(DELETE_BY_SIGNUP_IDS_SQL)) {
                stmt.setArray(1, idArray);
                return stmt.executeUpdate();
            } finally {
                idArray.free();
            }
        });
        return deleted != null ? deleted : 0;
    }
}
