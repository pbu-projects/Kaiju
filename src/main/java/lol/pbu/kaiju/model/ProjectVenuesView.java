package lol.pbu.kaiju.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.micronaut.serde.annotation.Serdeable;

import java.util.List;
import java.util.UUID;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS;

@Serdeable
public record ProjectVenuesView(
        UUID projectId,
        @JsonInclude(ALWAYS)
        List<VenueScheduleView> venues,
        @JsonInclude(ALWAYS)
        List<VenueShiftView> virtualShifts
) {
    public ProjectVenuesView {
        venues = venues != null ? venues : List.of();
        virtualShifts = virtualShifts != null ? virtualShifts : List.of();
    }
}
