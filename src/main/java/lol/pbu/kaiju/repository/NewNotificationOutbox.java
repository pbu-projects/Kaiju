package lol.pbu.kaiju.repository;

import io.micronaut.core.annotation.Nullable;
import lol.pbu.kaiju.model.NotificationEventType;
import lol.pbu.kaiju.notification.EmailMessage;

import java.time.OffsetDateTime;
import java.util.UUID;

public record NewNotificationOutbox(
        NotificationEventType eventType,
        @Nullable UUID signupId,
        @Nullable String dedupeKey,
        EmailMessage message,
        OffsetDateTime nextRetryAt
) {
}
