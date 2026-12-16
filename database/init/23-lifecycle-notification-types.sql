ALTER TABLE notification_outbox
    DROP CONSTRAINT IF EXISTS notification_outbox_event_type_check;

ALTER TABLE notification_outbox
    ADD CONSTRAINT notification_outbox_event_type_check CHECK (
        event_type IN (
            'BOOKING_CONFIRMED',
            'BOOKING_CANCELLED',
            'SHIFT_REMINDER',
            'ORGANIZER_SIGNUP_ALERT',
            'PROJECT_CANCELLED',
            'REVIEW_ASSIGNED',
            'ORG_ENDORSEMENT_UPDATED'
        )
    );
