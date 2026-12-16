package lol.pbu.kaiju.notification;

import io.micronaut.core.annotation.Nullable;

public record OrganizerSignupAlertView(
        String projectTitle,
        String organizationName,
        @Nullable String volunteerName,
        @Nullable String volunteerEmail,
        boolean guestSignup,
        int groupSize,
        @Nullable String slotTitle,
        String dateRangeLabel,
        String timeRangeLabel,
        boolean virtualShift,
        @Nullable String locationName,
        @Nullable String locationAddress,
        String directoryUrl
) {
}
