package lol.pbu.kaiju.signup;

import io.micronaut.data.annotation.Join;
import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.repository.CrudRepository;
import org.jspecify.annotations.NonNull;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static io.micronaut.data.annotation.Join.Type.LEFT_FETCH;

@JdbcRepository(dialect = Dialect.POSTGRES)
public interface ShiftSignupRepository extends CrudRepository<ShiftSignup, UUID> {

    @Override
    @NonNull
    @Join("shift")
    @Join("shift.project")
    @Join("shift.project.organization")
    @Join(value = "shift.location", type = LEFT_FETCH)
    @Join(value = "slot", type = LEFT_FETCH)
    @Join(value = "slot.shift", type = LEFT_FETCH)
    @Join(value = "slot.shift.project", type = LEFT_FETCH)
    @Join(value = "slot.shift.project.organization", type = LEFT_FETCH)
    @Join(value = "slot.shift.location", type = LEFT_FETCH)
    @Join(value = "user", type = LEFT_FETCH)
    Optional<ShiftSignup> findById(@NonNull UUID id);

    @Join("shift")
    @Join("shift.project")
    @Join("shift.project.organization")
    @Join(value = "shift.location", type = LEFT_FETCH)
    @Join(value = "slot", type = LEFT_FETCH)
    @Join(value = "slot.shift", type = LEFT_FETCH)
    @Join(value = "slot.shift.project", type = LEFT_FETCH)
    @Join(value = "slot.shift.project.organization", type = LEFT_FETCH)
    @Join(value = "slot.shift.location", type = LEFT_FETCH)
    @Join(value = "user", type = LEFT_FETCH)
    Optional<ShiftSignup> findByManagementTokenHash(@NonNull String managementTokenHash);

    @Join("shift")
    @Join("shift.project")
    @Join("shift.project.organization")
    @Join(value = "shift.location", type = LEFT_FETCH)
    @Join(value = "slot", type = LEFT_FETCH)
    @Join(value = "slot.shift", type = LEFT_FETCH)
    @Join(value = "slot.shift.project", type = LEFT_FETCH)
    @Join(value = "slot.shift.project.organization", type = LEFT_FETCH)
    @Join(value = "slot.shift.location", type = LEFT_FETCH)
    @Join(value = "user", type = LEFT_FETCH)
    Optional<ShiftSignup> findByShiftIdAndIdempotencyKey(@NonNull UUID shiftId, @NonNull String idempotencyKey);

    @Join("shift")
    @Join("shift.project")
    @Join("shift.project.organization")
    @Join(value = "shift.location", type = LEFT_FETCH)
    @Join(value = "slot", type = LEFT_FETCH)
    @Join(value = "slot.shift", type = LEFT_FETCH)
    @Join(value = "slot.shift.project", type = LEFT_FETCH)
    @Join(value = "slot.shift.project.organization", type = LEFT_FETCH)
    @Join(value = "slot.shift.location", type = LEFT_FETCH)
    @Join(value = "user", type = LEFT_FETCH)
    List<ShiftSignup> findByShiftIdAndStatus(@NonNull UUID shiftId, @NonNull SignupStatus status);

    @Join("shift")
    @Join("shift.project")
    @Join("shift.project.organization")
    @Join(value = "shift.location", type = LEFT_FETCH)
    @Join(value = "slot", type = LEFT_FETCH)
    @Join(value = "slot.shift", type = LEFT_FETCH)
    @Join(value = "slot.shift.project", type = LEFT_FETCH)
    @Join(value = "slot.shift.project.organization", type = LEFT_FETCH)
    @Join(value = "slot.shift.location", type = LEFT_FETCH)
    @Join(value = "user", type = LEFT_FETCH)
    List<ShiftSignup> findByShiftIdOrderByCreatedAtAscAndIdAsc(@NonNull UUID shiftId);

    @Join("shift")
    @Join("shift.project")
    @Join("shift.project.organization")
    @Join(value = "shift.location", type = LEFT_FETCH)
    @Join(value = "slot", type = LEFT_FETCH)
    @Join(value = "slot.shift", type = LEFT_FETCH)
    @Join(value = "slot.shift.project", type = LEFT_FETCH)
    @Join(value = "slot.shift.project.organization", type = LEFT_FETCH)
    @Join(value = "slot.shift.location", type = LEFT_FETCH)
    @Join(value = "user", type = LEFT_FETCH)
    List<ShiftSignup> findByShiftIdAndStatusOrderByCreatedAtAscAndIdAsc(@NonNull UUID shiftId, @NonNull SignupStatus status);

    @Query("""
            SELECT EXISTS (
                SELECT 1
                FROM shift_signups
                WHERE shift_id = :shiftId
                  AND slot_id IS NULL
                  AND user_id = :userId
                  AND status IN ('REGISTERED', 'ATTENDED')
            )
            """)
    boolean existsActiveShiftSignupForUser(@NonNull UUID shiftId, @NonNull UUID userId);

    @Query("""
            SELECT EXISTS (
                SELECT 1
                FROM shift_signups
                WHERE shift_id = :shiftId
                  AND slot_id = :slotId
                  AND user_id = :userId
                  AND status IN ('REGISTERED', 'ATTENDED')
            )
            """)
    boolean existsActiveSlotSignupForUser(@NonNull UUID shiftId, @NonNull UUID slotId, @NonNull UUID userId);

    @Query("""
            SELECT EXISTS (
                SELECT 1
                FROM shift_signups
                WHERE shift_id = :shiftId
                  AND slot_id IS NULL
                  AND LOWER(guest_email) = LOWER(:guestEmail)
                  AND status IN ('REGISTERED', 'ATTENDED')
            )
            """)
    boolean existsActiveShiftSignupForGuest(@NonNull UUID shiftId, @NonNull String guestEmail);

    @Query("""
            SELECT EXISTS (
                SELECT 1
                FROM shift_signups
                WHERE shift_id = :shiftId
                  AND slot_id = :slotId
                  AND LOWER(guest_email) = LOWER(:guestEmail)
                  AND status IN ('REGISTERED', 'ATTENDED')
            )
            """)
    boolean existsActiveSlotSignupForGuest(@NonNull UUID shiftId, @NonNull UUID slotId, @NonNull String guestEmail);

    @Query("""
            SELECT COALESCE(SUM(ss.group_size), 0)
            FROM shift_signups ss
            LEFT JOIN users u ON u.id = ss.user_id
            WHERE ss.shift_id = :shiftId
              AND ss.status IN ('REGISTERED', 'ATTENDED')
              AND (ss.user_id IS NULL OR u.deleted_at IS NULL)
            """)
    long sumActiveGroupSizeByShiftId(@NonNull UUID shiftId);

    @Query("""
            SELECT COALESCE(SUM(ss.group_size), 0)
            FROM shift_signups ss
            LEFT JOIN users u ON u.id = ss.user_id
            WHERE ss.slot_id = :slotId
              AND ss.status IN ('REGISTERED', 'ATTENDED')
              AND (ss.user_id IS NULL OR u.deleted_at IS NULL)
            """)
    long sumActiveGroupSizeBySlotId(@NonNull UUID slotId);

    @Query("SELECT id FROM shift_signups WHERE id = :id AND shift_id = :shiftId FOR UPDATE")
    Optional<UUID> lockByIdAndShiftIdForUpdate(@NonNull UUID id, @NonNull UUID shiftId);

    @Join("shift")
    @Join("shift.project")
    @Join("shift.project.organization")
    @Join(value = "shift.location", type = LEFT_FETCH)
    @Join(value = "slot", type = LEFT_FETCH)
    @Join(value = "slot.shift", type = LEFT_FETCH)
    @Join(value = "slot.shift.project", type = LEFT_FETCH)
    @Join(value = "slot.shift.project.organization", type = LEFT_FETCH)
    @Join(value = "slot.shift.location", type = LEFT_FETCH)
    @Join(value = "user", type = LEFT_FETCH)
    Optional<ShiftSignup> findByIdAndShiftId(@NonNull UUID id, @NonNull UUID shiftId);

    @Query("SELECT id FROM shift_signups WHERE id = :id AND user_id = :userId FOR UPDATE")
    Optional<UUID> lockByIdAndUserIdForUpdate(@NonNull UUID id, @NonNull UUID userId);

    @Join("shift")
    @Join("shift.project")
    @Join("shift.project.organization")
    @Join(value = "shift.location", type = LEFT_FETCH)
    @Join(value = "slot", type = LEFT_FETCH)
    @Join(value = "slot.shift", type = LEFT_FETCH)
    @Join(value = "slot.shift.project", type = LEFT_FETCH)
    @Join(value = "slot.shift.project.organization", type = LEFT_FETCH)
    @Join(value = "slot.shift.location", type = LEFT_FETCH)
    @Join(value = "user", type = LEFT_FETCH)
    Optional<ShiftSignup> findByIdAndUserId(@NonNull UUID id, @NonNull UUID userId);

    @Query("""
            SELECT id FROM (
                SELECT id
                FROM shift_signups
                WHERE management_token_hash = :tokenHash
                  AND user_id IS NULL
                UNION ALL
                SELECT ss.id
                FROM shift_signup_recovery_tokens rt
                JOIN shift_signups ss ON ss.id = rt.signup_id
                WHERE rt.token_hash = :tokenHash
                  AND rt.expires_at > NOW()
                  AND ss.user_id IS NULL
            ) AS matched
            LIMIT 1
            """)
    Optional<UUID> findActiveSignupIdByTokenHash(@NonNull String tokenHash);

    @Query("SELECT id FROM shifts WHERE id = :shiftId FOR KEY SHARE")
    Optional<UUID> lockShiftForKeyShare(@NonNull UUID shiftId);

    @Query("SELECT id FROM shift_signups WHERE id = :id FOR UPDATE")
    Optional<UUID> lockSignupByIdForUpdate(@NonNull UUID id);

    @Query("""
            SELECT id
            FROM shift_signups
            WHERE shift_id = :shiftId
              AND LOWER(guest_email) = LOWER(:guestEmail)
              AND user_id IS NULL
              AND status = 'REGISTERED'
            ORDER BY id
            FOR UPDATE
            """)
    List<UUID> lockActiveGuestSignupsByShiftIdAndEmailForUpdate(@NonNull UUID shiftId, @NonNull String guestEmail);

    @Query("UPDATE shift_signups SET status = 'CANCELLED', cancelled_at = :cancelledAt WHERE id = :id")
    void markCancelled(@NonNull UUID id, @NonNull OffsetDateTime cancelledAt);

    @Query("SELECT DISTINCT shift_id FROM shift_signups WHERE user_id IS NULL AND LOWER(guest_email) = LOWER(:guestEmail)")
    List<UUID> findUnclaimedShiftIdsByGuestEmail(@NonNull String guestEmail);

    @Query("SELECT id FROM shift_signups WHERE user_id IS NULL AND LOWER(guest_email) = LOWER(:guestEmail) AND shift_id IN (:shiftIds) ORDER BY shift_id, id FOR UPDATE")
    List<UUID> lockUnclaimedByGuestEmailAndShiftIdsForUpdate(@NonNull String guestEmail, @NonNull List<UUID> shiftIds);

    @Join("shift")
    @Join("shift.project")
    @Join("shift.project.organization")
    @Join(value = "shift.location", type = LEFT_FETCH)
    @Join(value = "slot", type = LEFT_FETCH)
    @Join(value = "slot.shift", type = LEFT_FETCH)
    @Join(value = "slot.shift.project", type = LEFT_FETCH)
    @Join(value = "slot.shift.project.organization", type = LEFT_FETCH)
    @Join(value = "slot.shift.location", type = LEFT_FETCH)
    @Join(value = "user", type = LEFT_FETCH)
    List<ShiftSignup> findByIdInOrderByCreatedAtAscAndIdAsc(@NonNull List<UUID> ids);

    @Query("UPDATE shift_signups SET user_id = :userId, guest_name = NULL, guest_email = NULL, management_token_hash = NULL WHERE id = :id")
    void claimForUser(@NonNull UUID id, @NonNull UUID userId);
}
