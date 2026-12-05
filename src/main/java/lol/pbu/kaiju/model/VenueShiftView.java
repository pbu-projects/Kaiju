package lol.pbu.kaiju.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import lol.pbu.kaiju.domain.Tag;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS;

@Serdeable
public record VenueShiftView(
        UUID id,
        boolean isVirtual,
        OffsetDateTime startTime,
        OffsetDateTime endTime,
        @Nullable Integer capacity,
        @Nullable Integer remainingSpots,
        @JsonInclude(ALWAYS)
        List<Tag> tags
) {
    public VenueShiftView {
        tags = tags != null ? tags : List.of();
    }

    public static VenueShiftView from(ShiftView shiftView) {
        return new VenueShiftView(
                shiftView.id(),
                shiftView.isVirtual(),
                shiftView.startTime(),
                shiftView.endTime(),
                shiftView.capacity(),
                shiftView.remainingSpots(),
                shiftView.tags()
        );
    }
}
