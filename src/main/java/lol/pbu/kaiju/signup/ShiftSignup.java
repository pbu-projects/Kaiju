package lol.pbu.kaiju.signup;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.DateCreated;
import io.micronaut.data.annotation.GeneratedValue;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.data.annotation.Relation;
import io.micronaut.serde.annotation.Serdeable;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.ValidationException;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lol.pbu.kaiju.shared.Text;
import lol.pbu.kaiju.shift.Shift;
import lol.pbu.kaiju.shift.ShiftSlot;
import lol.pbu.kaiju.user.User;

import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import static io.micronaut.data.annotation.Relation.Kind.MANY_TO_ONE;

@Serdeable
@MappedEntity("shift_signups")
public record ShiftSignup(
        @Id
        @GeneratedValue
        UUID id,

        @Relation(MANY_TO_ONE)
        @NotNull(message = "Signup shift is required.")
        @JsonIgnore
        @Schema(hidden = true)
        Shift shift,

        @Relation(MANY_TO_ONE)
        @Nullable
        @JsonIgnore
        @Schema(hidden = true)
        ShiftSlot slot,

        @Relation(MANY_TO_ONE)
        @Nullable
        @JsonIgnore
        @Schema(hidden = true)
        User user,

        @Nullable
        @Size(max = 150, message = "Guest name must be at most 150 characters.")
        String guestName,

        @Nullable
        @Email(message = "Guest email must be a valid email address.")
        @Size(max = 255, message = "Guest email must be at most 255 characters.")
        String guestEmail,

        @NotNull(message = "Group size is required.")
        @Min(value = 1, message = "Group size must be at least 1.")
        Integer groupSize,

        @NotNull(message = "Signup status is required.")
        SignupStatus status,

        @Nullable
        @Size(max = 128, message = "Idempotency key must be at most 128 characters.")
        String idempotencyKey,

        @Nullable
        @JsonIgnore
        @Schema(hidden = true)
        @Size(max = 128, message = "Management token hash must be at most 128 characters.")
        String managementTokenHash,

        @DateCreated
        OffsetDateTime createdAt,

        @Nullable
        OffsetDateTime cancelledAt
) {
    public ShiftSignup {
        guestName = Text.normalize(guestName);
        String normalizedEmail = Text.normalize(guestEmail);
        guestEmail = normalizedEmail != null ? normalizedEmail.toLowerCase(Locale.ROOT) : null;
        idempotencyKey = Text.normalize(idempotencyKey);
        managementTokenHash = Text.normalize(managementTokenHash);
        groupSize = groupSize != null ? groupSize : 1;
        status = status != null ? status : SignupStatus.REGISTERED;

        validateShiftAndSlot(shift, slot);
        validateLengths(groupSize, guestName, guestEmail, idempotencyKey, managementTokenHash);
        validateParticipant(user, guestName, guestEmail);
    }

    private static void validateShiftAndSlot(Shift shift, @Nullable ShiftSlot slot) {
        if (shift == null) {
            throw new ValidationException("Signup shift is required.");
        }
        if (slot != null && slot.shift() != null && slot.shift().id() != null && shift.id() != null
                && !Objects.equals(slot.shift().id(), shift.id())) {
            throw new ValidationException("Signup slot must belong to the signup shift.");
        }
    }

    private static void validateLengths(
            int groupSize,
            @Nullable String guestName,
            @Nullable String guestEmail,
            @Nullable String idempotencyKey,
            @Nullable String managementTokenHash
    ) {
        if (groupSize < 1) {
            throw new ValidationException("Group size must be at least 1.");
        }
        validateMaxLength(guestName, 150, "Guest name must be at most 150 characters.");
        validateMaxLength(guestEmail, 255, "Guest email must be at most 255 characters.");
        validateMaxLength(idempotencyKey, 128, "Idempotency key must be at most 128 characters.");
        validateMaxLength(managementTokenHash, 128, "Management token hash must be at most 128 characters.");
    }

    private static void validateMaxLength(@Nullable String value, int maxLength, String message) {
        if (value != null && value.length() > maxLength) {
            throw new ValidationException(message);
        }
    }

    private static void validateParticipant(@Nullable User user, @Nullable String guestName, @Nullable String guestEmail) {
        if (user != null && (guestName != null || guestEmail != null)) {
            throw new ValidationException("Signup cannot have both a registered user and guest details.");
        }
        if (user == null && (guestName == null || guestEmail == null)) {
            throw new ValidationException("Either a registered user or both guest name and guest email are required.");
        }
    }

    public static ShiftSignup forUser(
            Shift shift,
            @Nullable ShiftSlot slot,
            User user,
            @Nullable Integer groupSize,
            @Nullable String idempotencyKey
    ) {
        return new ShiftSignup(
                null,
                shift,
                slot,
                user,
                null,
                null,
                groupSize,
                SignupStatus.REGISTERED,
                idempotencyKey,
                null,
                null,
                null
        );
    }

    public static ShiftSignup forGuest(
            Shift shift,
            @Nullable ShiftSlot slot,
            String guestName,
            String guestEmail,
            @Nullable Integer groupSize,
            @Nullable String idempotencyKey,
            @Nullable String managementTokenHash
    ) {
        return new ShiftSignup(
                null,
                shift,
                slot,
                null,
                guestName,
                guestEmail,
                groupSize,
                SignupStatus.REGISTERED,
                idempotencyKey,
                managementTokenHash,
                null,
                null
        );
    }

    public ShiftSignup withId(@Nullable UUID newId) {
        return new ShiftSignup(
                newId,
                this.shift(),
                this.slot(),
                this.user(),
                this.guestName(),
                this.guestEmail(),
                this.groupSize(),
                this.status(),
                this.idempotencyKey(),
                this.managementTokenHash(),
                this.createdAt(),
                this.cancelledAt()
        );
    }

    public ShiftSignup withStatus(SignupStatus newStatus, @Nullable OffsetDateTime newCancelledAt) {
        return new ShiftSignup(
                this.id(),
                this.shift(),
                this.slot(),
                this.user(),
                this.guestName(),
                this.guestEmail(),
                this.groupSize(),
                newStatus,
                this.idempotencyKey(),
                this.managementTokenHash(),
                this.createdAt(),
                newCancelledAt
        );
    }

    public ShiftSignup withManagementTokenHash(@Nullable String newManagementTokenHash) {
        return new ShiftSignup(
                this.id(),
                this.shift(),
                this.slot(),
                this.user(),
                this.guestName(),
                this.guestEmail(),
                this.groupSize(),
                this.status(),
                this.idempotencyKey(),
                newManagementTokenHash,
                this.createdAt(),
                this.cancelledAt()
        );
    }

    public ShiftSignup claimedBy(User newUser) {
        return new ShiftSignup(
                this.id(),
                this.shift(),
                this.slot(),
                newUser,
                null,
                null,
                this.groupSize(),
                this.status(),
                this.idempotencyKey(),
                null,
                this.createdAt(),
                this.cancelledAt()
        );
    }
}
