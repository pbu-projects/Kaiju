package lol.pbu.kaiju.model;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import lol.pbu.kaiju.domain.ShiftSignup;

import java.time.OffsetDateTime;
import java.util.UUID;

@Serdeable
public record ShiftSignupView(
        UUID id,
        UUID shiftId,
        @Nullable UUID slotId,
        @Nullable UUID userId,
        @Nullable String guestName,
        @Nullable String guestEmail,
        int groupSize,
        SignupStatus status,
        OffsetDateTime createdAt,
        @Nullable String managementToken
) {
    public static ShiftSignupView from(ShiftSignup signup) {
        return from(signup, null);
    }

    public static ShiftSignupView from(ShiftSignup signup, @Nullable String managementToken) {
        return new ShiftSignupView(
                signup.id(),
                signup.shift() != null ? signup.shift().id() : null,
                signup.slot() != null ? signup.slot().id() : null,
                signup.user() != null ? signup.user().id() : null,
                signup.guestName(),
                signup.guestEmail(),
                signup.groupSize(),
                signup.status(),
                signup.createdAt(),
                managementToken
        );
    }
}
