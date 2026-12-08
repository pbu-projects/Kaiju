package lol.pbu.kaiju.dto;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lol.pbu.kaiju.model.ContributionType;
import lol.pbu.kaiju.validation.ShiftTimeRange;
import lol.pbu.kaiju.validation.ValidTimeRange;

import java.time.OffsetDateTime;

@Serdeable
@ValidTimeRange(message = "Slot start time must be before end time.")
public record CreateShiftSlotRequest(
        @Nullable
        @Size(max = 150, message = "Slot title must be at most 150 characters.")
        String title,

        @NotNull(message = "Slot start time is required.")
        OffsetDateTime startTime,

        @NotNull(message = "Slot end time is required.")
        OffsetDateTime endTime,

        @Nullable
        @Min(value = 1, message = "Slot capacity must be at least 1.")
        Integer capacity,

        @Nullable
        ContributionType contributionType
) implements ShiftTimeRange {
}
