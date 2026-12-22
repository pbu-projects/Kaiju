-- Project moderation, escalation, and rejection reasons
ALTER TABLE projects
    ADD COLUMN IF NOT EXISTS rejection_reason TEXT,
    ADD COLUMN IF NOT EXISTS moderation_tier VARCHAR(32),
    ADD COLUMN IF NOT EXISTS escalation_deadline_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS escalated_at TIMESTAMPTZ;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'chk_projects_moderation_tier'
          AND conrelid = 'projects'::regclass
    ) THEN
        ALTER TABLE projects
            ADD CONSTRAINT chk_projects_moderation_tier
                CHECK (moderation_tier IS NULL OR moderation_tier IN ('TIER_1', 'TIER_2', 'HQ'));
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'chk_projects_rejection_reason_length'
          AND conrelid = 'projects'::regclass
    ) THEN
        ALTER TABLE projects
            ADD CONSTRAINT chk_projects_rejection_reason_length
                CHECK (rejection_reason IS NULL OR char_length(rejection_reason) <= 1000);
    END IF;
END $$;

ALTER TABLE project_audit_logs
    ADD COLUMN IF NOT EXISTS reason TEXT;

UPDATE projects
SET moderation_tier = CASE WHEN managing_region_id IS NOT NULL THEN 'TIER_1' ELSE 'HQ' END,
    escalation_deadline_at = CASE
        WHEN managing_region_id IS NOT NULL THEN COALESCE(created_at, NOW()) + INTERVAL '48 hours'
        ELSE NULL
    END
WHERE deleted_at IS NULL
  AND status IN ('PENDING', 'PENDING_UPDATE')
  AND moderation_tier IS NULL;

CREATE INDEX IF NOT EXISTS idx_projects_moderation_escalation_due
    ON projects (escalation_deadline_at, id)
    WHERE deleted_at IS NULL
      AND status IN ('PENDING', 'PENDING_UPDATE')
      AND escalation_deadline_at IS NOT NULL
      AND (moderation_tier IS NULL OR moderation_tier <> 'HQ');
