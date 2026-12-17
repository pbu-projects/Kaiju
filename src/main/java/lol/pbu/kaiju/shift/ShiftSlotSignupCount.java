package lol.pbu.kaiju.shift;

import io.micronaut.serde.annotation.Serdeable;

import java.util.UUID;

@Serdeable
public record ShiftSlotSignupCount(
        UUID slotId,
        long count
) {
}
