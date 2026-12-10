package lol.pbu.kaiju.repository;

import io.micronaut.data.annotation.Join;
import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.repository.CrudRepository;
import lol.pbu.kaiju.domain.ShiftSlot;
import lol.pbu.kaiju.model.ShiftSlotSignupCount;
import org.jspecify.annotations.NonNull;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static io.micronaut.data.annotation.Join.Type.LEFT_FETCH;
import static io.micronaut.data.model.query.builder.sql.Dialect.POSTGRES;

@JdbcRepository(dialect = POSTGRES)
public interface ShiftSlotRepository extends CrudRepository<ShiftSlot, UUID> {

    @NonNull
    @Join("shift")
    @Join("shift.project")
    @Join("shift.project.organization")
    @Join(value = "shift.location", type = LEFT_FETCH)
    List<ShiftSlot> findByShiftIdOrderByStartTimeAscAndIdAsc(@NonNull UUID shiftId);

    @NonNull
    @Join("shift")
    @Join("shift.project")
    @Join("shift.project.organization")
    @Join(value = "shift.location", type = LEFT_FETCH)
    List<ShiftSlot> findByShiftIdInOrderByStartTimeAscAndIdAsc(@NonNull List<UUID> shiftIds);

    @Query("""
            SELECT EXISTS (
                SELECT 1 FROM shift_slots
                WHERE shift_id = :shiftId
                  AND (start_time < :startTime OR end_time > :endTime)
            )
            """)
    boolean existsOutOfBoundsSlot(
            @NonNull UUID shiftId,
            @NonNull OffsetDateTime startTime,
            @NonNull OffsetDateTime endTime
    );

    @NonNull
    @Join("shift")
    @Join("shift.project")
    @Join("shift.project.organization")
    @Join(value = "shift.location", type = LEFT_FETCH)
    Optional<ShiftSlot> findByIdAndShiftId(@NonNull UUID id, @NonNull UUID shiftId);

    @Query("SELECT id FROM shift_slots WHERE id = :slotId AND shift_id = :shiftId FOR UPDATE")
    Optional<UUID> lockByIdAndShiftIdForUpdate(@NonNull UUID slotId, @NonNull UUID shiftId);

    @Override
    @NonNull
    @Join("shift")
    @Join("shift.project")
    @Join("shift.project.organization")
    @Join(value = "shift.location", type = LEFT_FETCH)
    Optional<ShiftSlot> findById(@NonNull UUID id);

    @Query("""
            SELECT ss.slot_id AS slot_id, COALESCE(SUM(ss.group_size), 0) AS count
            FROM shift_signups ss
            LEFT JOIN users u ON u.id = ss.user_id
            WHERE ss.slot_id IN (:slotIds)
              AND ss.status IN ('REGISTERED', 'ATTENDED')
              AND (ss.user_id IS NULL OR u.deleted_at IS NULL)
            GROUP BY ss.slot_id
            """)
    List<ShiftSlotSignupCount> countActiveSignupsBySlotIds(@NonNull List<UUID> slotIds);

    long removeByIdAndShiftId(@NonNull UUID id, @NonNull UUID shiftId);
}
