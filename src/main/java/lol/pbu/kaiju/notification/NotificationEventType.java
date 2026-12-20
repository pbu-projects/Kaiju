package lol.pbu.kaiju.notification;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum NotificationEventType {
    BOOKING_CONFIRMED,
    BOOKING_CANCELLED,
    SHIFT_REMINDER,
    ORGANIZER_SIGNUP_ALERT,
    PROJECT_CANCELLED,
    REVIEW_ASSIGNED,
    ORG_ENDORSEMENT_UPDATED,
    MANAGEMENT_LINK_RESEND
}
