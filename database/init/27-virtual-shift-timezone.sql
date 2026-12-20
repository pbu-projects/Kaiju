ALTER TABLE shifts
    ADD COLUMN IF NOT EXISTS timezone VARCHAR(64);

ALTER TABLE shifts
    ADD CONSTRAINT enforce_virtual_shift_timezone CHECK (
        timezone IS NULL OR (is_virtual = TRUE AND BTRIM(timezone) <> '')
    );
