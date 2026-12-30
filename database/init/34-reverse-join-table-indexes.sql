CREATE INDEX IF NOT EXISTS idx_organization_regions_region_org
    ON organization_regions (region_id, organization_id);

CREATE INDEX IF NOT EXISTS idx_region_users_region_user
    ON region_users (region_id, user_id);

CREATE INDEX IF NOT EXISTS idx_shifts_location_id
    ON shifts (location_id)
    WHERE location_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_organization_users_org_user
    ON organization_users (organization_id, user_id);

DROP INDEX IF EXISTS idx_org_users_lookup;

CREATE INDEX IF NOT EXISTS idx_project_users_project_user
    ON project_users (project_id, user_id);
