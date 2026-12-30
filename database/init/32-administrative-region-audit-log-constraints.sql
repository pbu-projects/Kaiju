-- BOUNDARY_INGEST allows both system syncs (actor_id IS NULL) and admin-triggered syncs (actor_id IS NOT NULL);
-- human CREATE, UPDATE, and DELETE actions always require actor_id.
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'chk_admin_region_audit_logs_actor_required'
          AND conrelid = 'administrative_region_audit_logs'::regclass
    ) THEN
        ALTER TABLE administrative_region_audit_logs
            ADD CONSTRAINT chk_admin_region_audit_logs_actor_required CHECK (
                actor_id IS NOT NULL OR action = 'BOUNDARY_INGEST'
            );
    END IF;
END $$;
