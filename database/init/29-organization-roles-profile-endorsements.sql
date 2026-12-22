ALTER TABLE organizations
    ADD COLUMN IF NOT EXISTS slug VARCHAR(120),
    ADD COLUMN IF NOT EXISTS description TEXT,
    ADD COLUMN IF NOT EXISTS contact_email VARCHAR(255),
    ADD COLUMN IF NOT EXISTS contact_phone VARCHAR(50),
    ADD COLUMN IF NOT EXISTS organization_type VARCHAR(32) NOT NULL DEFAULT 'PARTNER'
        CHECK (organization_type IN ('PARTNER', 'PERSONAL_WORKSPACE'));

CREATE UNIQUE INDEX IF NOT EXISTS idx_organizations_slug_lower
    ON organizations (LOWER(slug))
    WHERE slug IS NOT NULL;

DO $$
DECLARE
    constraint_name TEXT;
BEGIN
    FOR constraint_name IN
        SELECT con.conname
        FROM pg_constraint con
        JOIN pg_class cls ON cls.oid = con.conrelid
        JOIN pg_attribute att ON att.attrelid = cls.oid AND att.attnum = ANY (con.conkey)
        WHERE cls.relname = 'organization_users'
          AND con.conrelid = 'organization_users'::regclass
          AND con.contype = 'c'
          AND att.attname = 'role'
    LOOP
        EXECUTE format('ALTER TABLE organization_users DROP CONSTRAINT %I', constraint_name);
    END LOOP;
END $$;

ALTER TABLE organization_users
    ADD CONSTRAINT chk_organization_users_role CHECK (
        role IN ('LEAD_ORG_ADMIN', 'ORG_ADMIN', 'ORG_MANAGER', 'ORG_SPONSOR', 'ORG_MEMBER')
    );

CREATE UNIQUE INDEX IF NOT EXISTS idx_org_users_single_lead_admin
    ON organization_users (organization_id)
    WHERE role = 'LEAD_ORG_ADMIN';

CREATE TABLE IF NOT EXISTS organization_endorsements
(
    id                        UUID PRIMARY KEY     DEFAULT gen_random_uuid(),
    endorsing_organization_id UUID        NOT NULL REFERENCES organizations (id) ON DELETE CASCADE,
    endorsed_organization_id  UUID        NOT NULL REFERENCES organizations (id) ON DELETE CASCADE,
    status                    VARCHAR(32) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'REVOKED')),
    message                   TEXT,
    decision_reason           TEXT,
    requested_by_user_id      UUID REFERENCES users (id) ON DELETE SET NULL,
    decided_by_user_id        UUID REFERENCES users (id) ON DELETE SET NULL,
    created_at                TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at                TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    decided_at                TIMESTAMPTZ,
    CONSTRAINT chk_org_endorsement_not_self CHECK (endorsing_organization_id <> endorsed_organization_id),
    CONSTRAINT uq_org_endorsement_pair UNIQUE (endorsing_organization_id, endorsed_organization_id)
);

CREATE INDEX IF NOT EXISTS idx_org_endorsements_endorsing_status
    ON organization_endorsements (endorsing_organization_id, status);

CREATE INDEX IF NOT EXISTS idx_org_endorsements_endorsed_status
    ON organization_endorsements (endorsed_organization_id, status);
