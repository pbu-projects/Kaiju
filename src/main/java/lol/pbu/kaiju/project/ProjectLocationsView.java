package lol.pbu.kaiju.project;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.micronaut.serde.annotation.Serdeable;

import java.util.List;
import java.util.UUID;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS;

@Serdeable
public record ProjectLocationsView(
        UUID projectId,
        @JsonInclude(ALWAYS)
        List<LocationScheduleView> locations,
        @JsonInclude(ALWAYS)
        List<LocationShiftView> virtualShifts
) {
    public ProjectLocationsView {
        locations = locations != null ? locations : List.of();
        virtualShifts = virtualShifts != null ? virtualShifts : List.of();
    }
}
