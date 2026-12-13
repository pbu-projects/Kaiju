package lol.pbu.kaiju.model;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum NotificationEventType {
    BOOKING_CONFIRMED,
    BOOKING_CANCELLED,
    SHIFT_REMINDER
}
