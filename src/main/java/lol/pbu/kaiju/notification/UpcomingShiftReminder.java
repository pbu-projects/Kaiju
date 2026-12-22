package lol.pbu.kaiju.notification;

import org.jspecify.annotations.Nullable;

import java.time.OffsetDateTime;
import java.util.UUID;

public record UpcomingShiftReminder(
        UUID signupId,
        String recipientEmail,
        @Nullable String guestName,
        int groupSize,
        String projectTitle,
        @Nullable String preparationNotes,
        String organizationName,
        @Nullable String organizationWebsiteUrl,
        @Nullable String slotTitle,
        OffsetDateTime startTime,
        OffsetDateTime endTime,
        boolean virtualShift,
        @Nullable String locationName,
        @Nullable String addressLine,
        @Nullable String city,
        @Nullable String stateProvince,
        @Nullable String postalCode,
        @Nullable String countryCode,
        @Nullable String timezone,
        @Nullable String accessibilityNotes
) {
}
