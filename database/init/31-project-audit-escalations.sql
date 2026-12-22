ALTER TABLE project_audit_logs
    ALTER COLUMN actor_id DROP NOT NULL;

DO $$
DECLARE
    constraint_name TEXT;
BEGIN
    FOR constraint_name IN
        SELECT con.conname
        FROM pg_constraint con
        JOIN pg_class cls ON cls.oid = con.conrelid
        JOIN pg_attribute att ON att.attrelid = cls.oid AND att.attnum = ANY (con.conkey)
        WHERE cls.relname = 'project_audit_logs'
          AND con.conrelid = 'project_audit_logs'::regclass
          AND con.contype = 'c'
          AND att.attname = 'action'
    LOOP
        EXECUTE format('ALTER TABLE project_audit_logs DROP CONSTRAINT %I', constraint_name);
    END LOOP;
END $$;

ALTER TABLE project_audit_logs
    DROP CONSTRAINT IF EXISTS chk_project_audit_logs_actor_required;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'chk_project_audit_logs_action'
          AND conrelid = 'project_audit_logs'::regclass
    ) THEN
        ALTER TABLE project_audit_logs
            ADD CONSTRAINT chk_project_audit_logs_action CHECK (
                action IN ('CREATED', 'APPROVED', 'REJECTED', 'EDITED', 'ESCALATED')
            );
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'chk_project_audit_logs_actor_required'
          AND conrelid = 'project_audit_logs'::regclass
    ) THEN
        ALTER TABLE project_audit_logs
            ADD CONSTRAINT chk_project_audit_logs_actor_required CHECK (
                (actor_id IS NULL AND action = 'ESCALATED')
                OR (actor_id IS NOT NULL AND action <> 'ESCALATED')
            );
    END IF;
END $$;
