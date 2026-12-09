package lol.pbu.kaiju.model;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public record BookingResult(
        ShiftSignupView signup,
        boolean replayed
) {
}
