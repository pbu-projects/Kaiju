ALTER TABLE shift_signups
    ALTER COLUMN user_id DROP NOT NULL;

ALTER TABLE shift_signups
    ADD COLUMN IF NOT EXISTS guest_name VARCHAR(150),
    ADD COLUMN IF NOT EXISTS guest_email VARCHAR(255),
    ADD COLUMN IF NOT EXISTS group_size INTEGER NOT NULL DEFAULT 1 CHECK (group_size >= 1),
    ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(128),
    ADD COLUMN IF NOT EXISTS management_token_hash VARCHAR(128),
    ADD COLUMN IF NOT EXISTS cancelled_at TIMESTAMPTZ;

ALTER TABLE shift_signups
    ADD CONSTRAINT chk_shift_signups_participant CHECK (
        (user_id IS NOT NULL AND guest_name IS NULL AND guest_email IS NULL)
        OR (user_id IS NULL AND guest_name IS NOT NULL AND btrim(guest_name) <> '' AND guest_email IS NOT NULL AND btrim(guest_email) <> '')
    ),
    ADD CONSTRAINT chk_shift_signups_idempotency_key_non_blank CHECK (
        idempotency_key IS NULL OR btrim(idempotency_key) <> ''
    ),
    ADD CONSTRAINT chk_shift_signups_management_token_hash_non_blank CHECK (
        management_token_hash IS NULL OR btrim(management_token_hash) <> ''
    );

ALTER TABLE shift_signups
    DROP CONSTRAINT IF EXISTS shift_signups_shift_id_user_id_key;

CREATE UNIQUE INDEX IF NOT EXISTS uq_shift_signups_active_shift_user
    ON shift_signups (shift_id, user_id)
    WHERE user_id IS NOT NULL AND slot_id IS NULL AND status IN ('REGISTERED', 'ATTENDED');

CREATE UNIQUE INDEX IF NOT EXISTS uq_shift_signups_active_slot_user
    ON shift_signups (slot_id, user_id)
    WHERE user_id IS NOT NULL AND slot_id IS NOT NULL AND status IN ('REGISTERED', 'ATTENDED');

CREATE UNIQUE INDEX IF NOT EXISTS uq_shift_signups_active_shift_guest
    ON shift_signups (shift_id, LOWER(guest_email))
    WHERE guest_email IS NOT NULL AND slot_id IS NULL AND status IN ('REGISTERED', 'ATTENDED');

CREATE UNIQUE INDEX IF NOT EXISTS uq_shift_signups_active_slot_guest
    ON shift_signups (slot_id, LOWER(guest_email))
    WHERE guest_email IS NOT NULL AND slot_id IS NOT NULL AND status IN ('REGISTERED', 'ATTENDED');

CREATE UNIQUE INDEX IF NOT EXISTS uq_shift_signups_idempotency_key
    ON shift_signups (shift_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_shift_signups_management_token_hash
    ON shift_signups (management_token_hash)
    WHERE management_token_hash IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_shift_signups_guest_email
    ON shift_signups (LOWER(guest_email))
    WHERE guest_email IS NOT NULL;
