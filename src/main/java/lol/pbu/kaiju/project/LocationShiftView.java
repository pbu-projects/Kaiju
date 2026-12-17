package lol.pbu.kaiju.project;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import lol.pbu.kaiju.shift.ShiftSlotView;
import lol.pbu.kaiju.shift.ShiftView;
import lol.pbu.kaiju.tag.Tag;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS;

@Serdeable
public record LocationShiftView(
        UUID id,
        boolean isVirtual,
        OffsetDateTime startTime,
        OffsetDateTime endTime,
        @Nullable Integer capacity,
        @Nullable Integer remainingSpots,
        @JsonInclude(ALWAYS)
        List<Tag> tags,
        @JsonInclude(ALWAYS)
        List<ShiftSlotView> slots
) {
    public LocationShiftView {
        tags = tags != null ? tags : List.of();
        slots = slots != null ? slots : List.of();
    }

    public LocationShiftView(
            UUID id,
            boolean isVirtual,
            OffsetDateTime startTime,
            OffsetDateTime endTime,
            @Nullable Integer capacity,
            @Nullable Integer remainingSpots,
            List<Tag> tags
    ) {
        this(id, isVirtual, startTime, endTime, capacity, remainingSpots, tags, List.of());
    }

    public static LocationShiftView from(ShiftView shiftView) {
        return new LocationShiftView(
                shiftView.id(),
                shiftView.isVirtual(),
                shiftView.startTime(),
                shiftView.endTime(),
                shiftView.capacity(),
                shiftView.remainingSpots(),
                shiftView.tags(),
                shiftView.slots()
        );
    }
}
