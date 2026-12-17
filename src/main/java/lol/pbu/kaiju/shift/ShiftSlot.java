package lol.pbu.kaiju.shift;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.GeneratedValue;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.data.annotation.Relation;
import io.micronaut.serde.annotation.Serdeable;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.ValidationException;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lol.pbu.kaiju.project.ContributionType;
import lol.pbu.kaiju.shared.Text;

import java.time.OffsetDateTime;
import java.util.UUID;

import static io.micronaut.data.annotation.Relation.Kind.MANY_TO_ONE;

@Serdeable
@MappedEntity("shift_slots")
public record ShiftSlot(
        @Id
        @GeneratedValue
        UUID id,

        @Relation(MANY_TO_ONE)
        @NotNull(message = "Slot shift is required.")
        @JsonIgnore
        @Schema(hidden = true)
        Shift shift,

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
) {
    public ShiftSlot {
        title = Text.normalize(title);
        if (title != null && title.length() > 150) {
            throw new ValidationException("Slot title must be at most 150 characters.");
        }
        if (startTime == null || endTime == null) {
            throw new ValidationException("Slot start time and end time are required.");
        }
        if (!startTime.isBefore(endTime)) {
            throw new ValidationException("Slot end time must be after start time.");
        }
        if (capacity != null && capacity < 1) {
            throw new ValidationException("Slot capacity must be at least 1.");
        }
    }

    public static ShiftSlot forCreation(
            @Nullable String title,
            OffsetDateTime startTime,
            OffsetDateTime endTime,
            @Nullable Integer capacity,
            @Nullable ContributionType contributionType
    ) {
        return new ShiftSlot(null, null, title, startTime, endTime, capacity, contributionType);
    }

    public ShiftSlot withId(@Nullable UUID newId) {
        return new ShiftSlot(
                newId,
                this.shift(),
                this.title(),
                this.startTime(),
                this.endTime(),
                this.capacity(),
                this.contributionType()
        );
    }

    public ShiftSlot withShift(@Nullable Shift newShift) {
        return new ShiftSlot(
                this.id(),
                newShift,
                this.title(),
                this.startTime(),
                this.endTime(),
                this.capacity(),
                this.contributionType()
        );
    }

    public ShiftSlot withUpdatedDetails(
            @Nullable String newTitle,
            OffsetDateTime newStartTime,
            OffsetDateTime newEndTime,
            @Nullable Integer newCapacity,
            @Nullable ContributionType newContributionType
    ) {
        return new ShiftSlot(
                this.id(),
                this.shift(),
                newTitle,
                newStartTime,
                newEndTime,
                newCapacity,
                newContributionType
        );
    }
}
