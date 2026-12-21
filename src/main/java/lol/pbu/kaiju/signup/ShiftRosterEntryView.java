package lol.pbu.kaiju.signup;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import lol.pbu.kaiju.shift.ShiftSlot;
import lol.pbu.kaiju.user.User;

import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;

/**
 * Safe volunteer or guest signup entry shown to shift organizers.
 */
@Serdeable
public record ShiftRosterEntryView(
        UUID id,
        UUID shiftId,
        @Nullable UUID slotId,
        @Nullable String slotTitle,
        @Nullable UUID userId,
        @Nullable String displayName,
        @Nullable String email,
        boolean isGuest,
        int groupSize,
        SignupStatus status,
        OffsetDateTime createdAt,
        @Nullable OffsetDateTime cancelledAt
) {
    public static ShiftRosterEntryView from(ShiftSignup signup) {
        User user = signup.user();
        boolean guest = user == null;
        UUID userId;
        String displayName;
        String email;
        if (guest) {
            userId = null;
            displayName = signup.guestName();
            email = signup.guestEmail();
        } else if (user.isDeleted()) {
            userId = null;
            displayName = "Deleted user";
            email = null;
        } else {
            userId = user.id();
            displayName = user.email();
            email = user.email();
        }
        ShiftSlot slot = signup.slot();
        return new ShiftRosterEntryView(
                signup.id(),
                signup.shift() != null ? signup.shift().id() : null,
                slot != null ? slot.id() : null,
                slot != null ? slot.title() : null,
                userId,
                displayName,
                email,
                guest,
                Objects.requireNonNullElse(signup.groupSize(), 1),
                signup.status(),
                signup.createdAt(),
                signup.cancelledAt()
        );
    }
}
