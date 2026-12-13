CREATE TABLE IF NOT EXISTS notification_outbox
(
    id              UUID PRIMARY KEY      DEFAULT gen_random_uuid(),
    event_type      VARCHAR(64)  NOT NULL CHECK (
        event_type IN ('BOOKING_CONFIRMED', 'BOOKING_CANCELLED', 'SHIFT_REMINDER')
    ),
    signup_id       UUID REFERENCES shift_signups (id) ON DELETE CASCADE,
    dedupe_key      VARCHAR(255),
    recipient_email VARCHAR(255) NOT NULL,
    subject         VARCHAR(512) NOT NULL,
    body_text       TEXT,
    body_html       TEXT,
    status          VARCHAR(16)  NOT NULL DEFAULT 'PENDING' CHECK (
        status IN ('PENDING', 'PROCESSING', 'SENT', 'FAILED')
    ),
    attempt_count   INTEGER      NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    next_retry_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    locked_until    TIMESTAMPTZ,
    last_error      TEXT,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    sent_at         TIMESTAMPTZ
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_notification_outbox_dedupe_key
    ON notification_outbox (dedupe_key)
    WHERE dedupe_key IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_notification_outbox_poll
    ON notification_outbox (status, next_retry_at, locked_until)
    WHERE status IN ('PENDING', 'FAILED', 'PROCESSING');

CREATE INDEX IF NOT EXISTS idx_notification_outbox_signup_id
    ON notification_outbox (signup_id)
    WHERE signup_id IS NOT NULL;
