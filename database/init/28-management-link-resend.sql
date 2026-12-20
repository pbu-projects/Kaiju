CREATE TABLE IF NOT EXISTS shift_signup_recovery_tokens
(
    id         UUID PRIMARY KEY      DEFAULT gen_random_uuid(),
    signup_id  UUID         NOT NULL REFERENCES shift_signups (id) ON DELETE CASCADE,
    token_hash VARCHAR(128) NOT NULL UNIQUE CHECK (btrim(token_hash) <> ''),
    expires_at TIMESTAMPTZ  NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_shift_signup_recovery_tokens_signup_id
    ON shift_signup_recovery_tokens (signup_id);

CREATE INDEX IF NOT EXISTS idx_shift_signup_recovery_tokens_expires_at
    ON shift_signup_recovery_tokens (expires_at);

ALTER TABLE notification_outbox
    ADD COLUMN IF NOT EXISTS shift_id UUID REFERENCES shifts (id) ON DELETE CASCADE;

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
            'ORG_ENDORSEMENT_UPDATED',
            'MANAGEMENT_LINK_RESEND'
        )
    );

CREATE INDEX IF NOT EXISTS idx_notification_outbox_resend_lookup
    ON notification_outbox (LOWER(recipient_email), created_at DESC)
    WHERE event_type = 'MANAGEMENT_LINK_RESEND';

CREATE INDEX IF NOT EXISTS idx_notification_outbox_resend_shift_lookup
    ON notification_outbox (shift_id, LOWER(recipient_email), created_at DESC)
    WHERE event_type = 'MANAGEMENT_LINK_RESEND';
