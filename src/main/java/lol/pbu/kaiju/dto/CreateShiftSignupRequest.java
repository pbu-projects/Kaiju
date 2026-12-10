package lol.pbu.kaiju.dto;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lol.pbu.kaiju.domain.Location;

import java.util.Locale;
import java.util.UUID;

@Serdeable
public record CreateShiftSignupRequest(
        @Nullable
        UUID slotId,

        @Nullable
        @Size(max = 150, message = "Guest name must be at most 150 characters.")
        String guestName,

        @Nullable
        @Email(message = "Guest email must be a valid email address.")
        @Size(max = 255, message = "Guest email must be at most 255 characters.")
        String guestEmail,

        @Nullable
        @Min(value = 1, message = "Group size must be at least 1.")
        Integer groupSize
) {
    public CreateShiftSignupRequest {
        guestName = Location.normalizeText(guestName);
        String normalizedEmail = Location.normalizeText(guestEmail);
        guestEmail = normalizedEmail != null ? normalizedEmail.toLowerCase(Locale.ROOT) : null;
        groupSize = groupSize != null ? groupSize : 1;
    }
}
