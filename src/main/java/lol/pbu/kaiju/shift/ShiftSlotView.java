package lol.pbu.kaiju.shift;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import lol.pbu.kaiju.project.ContributionType;

import java.time.OffsetDateTime;
import java.util.UUID;

@Serdeable
public record ShiftSlotView(
        UUID id,
        UUID shiftId,
        @Nullable String title,
        OffsetDateTime startTime,
        OffsetDateTime endTime,
        @Nullable Integer capacity,
        @Nullable Integer remainingSpots,
        @Nullable ContributionType contributionType
) {
    public static ShiftSlotView from(ShiftSlot slot, @Nullable Integer remainingSpots) {
        return new ShiftSlotView(
                slot.id(),
                slot.shift() != null ? slot.shift().id() : null,
                slot.title(),
                slot.startTime(),
                slot.endTime(),
                slot.capacity(),
                remainingSpots,
                slot.contributionType()
        );
    }
}
