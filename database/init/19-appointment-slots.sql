CREATE TABLE IF NOT EXISTS shift_slots
(
    id                UUID PRIMARY KEY     DEFAULT gen_random_uuid(),
    shift_id          UUID        NOT NULL REFERENCES shifts (id) ON DELETE CASCADE,
    title             VARCHAR(150),
    start_time        TIMESTAMPTZ NOT NULL,
    end_time          TIMESTAMPTZ NOT NULL,
    capacity          INTEGER     CHECK (capacity IS NULL OR capacity >= 1),
    contribution_type VARCHAR(40) CHECK (
        contribution_type IS NULL OR contribution_type IN (
            'IN_PERSON',
            'REMOTE',
            'DONATION',
            'GROUP_PROJECT',
            'SKILL_BASED',
            'EVENT_SUPPORT'
        )
    ),
    CONSTRAINT chk_shift_slots_time_range CHECK (end_time > start_time),
    CONSTRAINT uq_shift_slots_id_shift UNIQUE (id, shift_id)
);

CREATE INDEX IF NOT EXISTS idx_shift_slots_shift_id
    ON shift_slots (shift_id, start_time, id);

ALTER TABLE shift_signups
    ADD COLUMN IF NOT EXISTS slot_id UUID;

ALTER TABLE shift_signups
    ADD CONSTRAINT fk_shift_signups_slot_shift
        FOREIGN KEY (slot_id, shift_id) REFERENCES shift_slots (id, shift_id) ON DELETE CASCADE;

CREATE INDEX IF NOT EXISTS idx_shift_signups_slot_status
    ON shift_signups (slot_id, status);
