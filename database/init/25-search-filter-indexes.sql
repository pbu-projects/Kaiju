CREATE INDEX IF NOT EXISTS idx_shifts_project_location_end_time
    ON shifts (project_id, location_id, end_time);

CREATE INDEX IF NOT EXISTS idx_shifts_virtual_project_end_time
    ON shifts (project_id, end_time)
    WHERE is_virtual = TRUE;

CREATE INDEX IF NOT EXISTS idx_shift_signups_shift_active_capacity
    ON shift_signups (shift_id, status)
    INCLUDE (group_size, user_id)
    WHERE status IN ('REGISTERED', 'ATTENDED');

CREATE INDEX IF NOT EXISTS idx_shift_signups_slot_active_capacity
    ON shift_signups (slot_id, status)
    INCLUDE (group_size, user_id)
    WHERE slot_id IS NOT NULL AND status IN ('REGISTERED', 'ATTENDED');
