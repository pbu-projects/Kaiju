package lol.pbu.kaiju.shift;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.micronaut.serde.annotation.Serdeable;
import lol.pbu.kaiju.location.Location;
import lol.pbu.kaiju.project.Project;
import lol.pbu.kaiju.tag.Tag;
import org.jspecify.annotations.Nullable;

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
        @Nullable String timezone,
        List<Tag> tags,
        @JsonInclude(ALWAYS)
        List<ShiftSlotView> slots
) {
    public ShiftView {
        tags = tags != null ? tags : List.of();
        slots = slots != null ? slots : List.of();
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
        Project project = shift.project() != null
                ? shift.project().withoutOrganizationLocations()
                : null;
        return new ShiftView(
                shift.id(),
                project,
                shift.isVirtual(),
                shift.location(),
                shift.startTime(),
                shift.endTime(),
                shift.capacity(),
                remainingSpots,
                shift.effectiveTimezone(),
                tags != null ? tags : List.of(),
                slots != null ? slots : List.of()
        );
    }
}
