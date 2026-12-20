package lol.pbu.kaiju.shift;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lol.pbu.kaiju.shared.Text;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Serdeable
@ValidTimeRange
@ValidShiftLocation
public record CreateShiftRequest(
        @NotNull(message = "Shift project is required.")
        UUID projectId,

        boolean isVirtual,

        @Nullable
        UUID locationId,

        @NotNull(message = "Shift start time is required.")
        OffsetDateTime startTime,

        @NotNull(message = "Shift end time is required.")
        OffsetDateTime endTime,

        @Nullable
        @Min(value = 1, message = "Shift capacity must be at least 1.")
        Integer capacity,

        @Nullable
        @Size(max = 64, message = "Shift timezone must be at most 64 characters.")
        @ValidTimeZone
        String timezone,

        @Nullable
        @Size(max = 50, message = "A shift cannot have more than 50 tags.")
        List<UUID> tagIds
) implements ShiftTimeRange, ShiftLocation {
    public CreateShiftRequest {
        timezone = Text.normalize(timezone);
    }

    public CreateShiftRequest(
            UUID projectId,
            boolean isVirtual,
            @Nullable UUID locationId,
            OffsetDateTime startTime,
            OffsetDateTime endTime,
            @Nullable List<UUID> tagIds
    ) {
        this(projectId, isVirtual, locationId, startTime, endTime, null, null, tagIds);
    }

    public CreateShiftRequest(
            UUID projectId,
            boolean isVirtual,
            @Nullable UUID locationId,
            OffsetDateTime startTime,
            OffsetDateTime endTime,
            @Nullable Integer capacity,
            @Nullable List<UUID> tagIds
    ) {
        this(projectId, isVirtual, locationId, startTime, endTime, capacity, null, tagIds);
    }
}
