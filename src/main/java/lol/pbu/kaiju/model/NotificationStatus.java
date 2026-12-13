package lol.pbu.kaiju.model;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum NotificationStatus {
    PENDING,
    PROCESSING,
    SENT,
    FAILED
}
