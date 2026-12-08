package lol.pbu.kaiju.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import lol.pbu.kaiju.domain.Location;
import lol.pbu.kaiju.domain.Project;
import lol.pbu.kaiju.domain.Shift;
import lol.pbu.kaiju.domain.Tag;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS;

@Serdeable
public record ShiftView(
        UUID id,
        Project project,
        boolean isVirtual,
        @Nullable Location location,
        OffsetDateTime startTime,
        OffsetDateTime endTime,
        @Nullable Integer capacity,
        @Nullable Integer remainingSpots,
        List<Tag> tags,
        @JsonInclude(ALWAYS)
        List<ShiftSlotView> slots
) {
    public ShiftView {
        tags = tags != null ? tags : List.of();
        slots = slots != null ? slots : List.of();
    }

    public ShiftView(
            UUID id,
            Project project,
            boolean isVirtual,
            @Nullable Location location,
            OffsetDateTime startTime,
            OffsetDateTime endTime,
            @Nullable Integer capacity,
            @Nullable Integer remainingSpots,
            List<Tag> tags
    ) {
        this(id, project, isVirtual, location, startTime, endTime, capacity, remainingSpots, tags, List.of());
    }

    public static ShiftView from(Shift shift, @Nullable Integer remainingSpots) {
        return from(shift, remainingSpots, shift.tags(), List.of());
    }

    public static ShiftView from(Shift shift, @Nullable Integer remainingSpots, @Nullable List<Tag> tags) {
        return from(shift, remainingSpots, tags, List.of());
    }

    public static ShiftView from(
            Shift shift,
            @Nullable Integer remainingSpots,
            @Nullable List<Tag> tags,
            @Nullable List<ShiftSlotView> slots
    ) {
        return new ShiftView(
                shift.id(),
                shift.project(),
                shift.isVirtual(),
                shift.location(),
                shift.startTime(),
                shift.endTime(),
                shift.capacity(),
                remainingSpots,
                tags != null ? tags : List.of(),
                slots != null ? slots : List.of()
        );
    }
}
