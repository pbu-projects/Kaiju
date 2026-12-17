package lol.pbu.kaiju.notification;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum NotificationStatus {
    PENDING,
    PROCESSING,
    SENT,
    FAILED
}
