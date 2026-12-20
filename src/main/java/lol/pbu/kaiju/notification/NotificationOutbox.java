package lol.pbu.kaiju.notification;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.GeneratedValue;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.serde.annotation.Serdeable;

import java.time.OffsetDateTime;
import java.util.UUID;

@Serdeable
@MappedEntity("notification_outbox")
public record NotificationOutbox(
        @Id
        @GeneratedValue
        UUID id,
        NotificationEventType eventType,
        @Nullable UUID signupId,
        @Nullable UUID shiftId,
        @Nullable String dedupeKey,
        String recipientEmail,
        String subject,
        @Nullable String bodyText,
        @Nullable String bodyHtml,
        NotificationStatus status,
        int attemptCount,
        OffsetDateTime nextRetryAt,
        @Nullable OffsetDateTime lockedUntil,
        @Nullable String lastError,
        OffsetDateTime createdAt,
        @Nullable OffsetDateTime sentAt
) {
}
