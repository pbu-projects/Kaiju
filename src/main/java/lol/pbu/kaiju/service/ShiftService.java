package lol.pbu.kaiju.service;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.Sort;
import lol.pbu.kaiju.domain.Shift;
import lol.pbu.kaiju.domain.ShiftSlot;
import lol.pbu.kaiju.model.ShiftSlotView;
import lol.pbu.kaiju.model.ShiftView;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface ShiftService {

    @NonNull
    CursoredPage<Shift> getShifts(@NonNull CursoredPageable pageable);

    @NonNull
    CursoredPage<Shift> getActiveShifts(@NonNull CursoredPageable pageable);

    @NonNull
    CursoredPage<ShiftView> getShiftViews(@Nullable UUID projectId, @NonNull CursoredPageable pageable);

    @NonNull
    CursoredPage<ShiftView> getActiveShiftViews(@Nullable UUID projectId, @NonNull CursoredPageable pageable);

    @NonNull
    CursoredPage<ShiftView> toShiftViews(@NonNull CursoredPage<Shift> page);

    @NonNull
    List<ShiftView> toShiftViews(@NonNull List<Shift> shifts);

    @NonNull
    List<Shift> getShiftsForProject(@NonNull UUID projectId, @NonNull Sort sort);

    @NonNull
    ShiftView toShiftView(@NonNull Shift shift);

    @NonNull
    Map<UUID, Long> getBookedCountsByShiftIds(@NonNull List<UUID> shiftIds);

    @Nullable
    Integer computeRemainingSpots(
            @Nullable Integer capacity,
            @Nullable UUID entityId,
            @NonNull Map<UUID, Long> bookedCounts
    );

    @NonNull
    Optional<Shift> getShiftById(@NonNull UUID id);

    @NonNull
    Shift createShift(@NonNull Shift shift, @NonNull UUID actorUserId);

    @NonNull
    Shift updateShift(@NonNull UUID id, @NonNull Shift shift, @NonNull UUID actorUserId);

    void deleteShift(@NonNull UUID id, @NonNull UUID actorUserId);

    @NonNull
    List<ShiftSlotView> getShiftSlots(@NonNull UUID shiftId);

    @NonNull
    ShiftSlotView createShiftSlot(@NonNull UUID shiftId, @NonNull ShiftSlot slot, @NonNull UUID actorUserId);

    @NonNull
    ShiftSlotView updateShiftSlot(
            @NonNull UUID shiftId,
            @NonNull UUID slotId,
            @NonNull ShiftSlot slot,
            @NonNull UUID actorUserId
    );

    void deleteShiftSlot(@NonNull UUID shiftId, @NonNull UUID slotId, @NonNull UUID actorUserId);
}
