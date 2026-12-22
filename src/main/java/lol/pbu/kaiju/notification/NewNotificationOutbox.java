package lol.pbu.kaiju.notification;

import org.jspecify.annotations.Nullable;

import java.time.OffsetDateTime;
import java.util.UUID;

public record NewNotificationOutbox(
        NotificationEventType eventType,
        @Nullable UUID signupId,
        @Nullable UUID shiftId,
        @Nullable String dedupeKey,
        EmailMessage message,
        OffsetDateTime nextRetryAt
) {
    public NewNotificationOutbox(
            NotificationEventType eventType,
            @Nullable UUID signupId,
            @Nullable String dedupeKey,
            EmailMessage message,
            OffsetDateTime nextRetryAt
    ) {
        this(eventType, signupId, null, dedupeKey, message, nextRetryAt);
    }
}
