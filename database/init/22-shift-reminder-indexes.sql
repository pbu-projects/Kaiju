CREATE INDEX IF NOT EXISTS idx_shift_slots_start_time
    ON shift_slots (start_time, id);

CREATE INDEX IF NOT EXISTS idx_shift_signups_registered_shift
    ON shift_signups (shift_id)
    WHERE slot_id IS NULL AND status = 'REGISTERED';

CREATE INDEX IF NOT EXISTS idx_shift_signups_registered_slot
    ON shift_signups (slot_id)
    WHERE slot_id IS NOT NULL AND status = 'REGISTERED';
