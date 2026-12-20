package lol.pbu.kaiju.notification;

import io.micronaut.core.annotation.Nullable;

import java.util.List;

public record ResendLinksEmailView(
        String greeting,
        String projectTitle,
        String organizationName,
        @Nullable String organizationWebsiteUrl,
        String dateRangeLabel,
        String timeRangeLabel,
        boolean virtualShift,
        @Nullable String locationName,
        @Nullable String locationAddress,
        String expiresAtLabel,
        List<BookingLinkItem> links,
        String directoryUrl
) {
    public record BookingLinkItem(
            @Nullable String slotTitle,
            String dateRangeLabel,
            String timeRangeLabel,
            int groupSize,
            String manageUrl
    ) {
    }
}
