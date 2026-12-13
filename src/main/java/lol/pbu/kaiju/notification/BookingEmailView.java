package lol.pbu.kaiju.notification;

import io.micronaut.core.annotation.Nullable;

public record BookingEmailView(
        String greeting,
        String projectTitle,
        String organizationName,
        @Nullable String organizationWebsiteUrl,
        @Nullable String slotTitle,
        String dateRangeLabel,
        String timeRangeLabel,
        boolean virtualShift,
        @Nullable String locationName,
        @Nullable String locationAddress,
        @Nullable String accessibilityNotes,
        int groupSize,
        @Nullable String preparationNotes,
        @Nullable String manageUrl,
        @Nullable String cancelledAtLabel,
        String directoryUrl
) {
}
