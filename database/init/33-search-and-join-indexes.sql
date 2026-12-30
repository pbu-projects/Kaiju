CREATE INDEX IF NOT EXISTS idx_organizations_name_lower_trim
    ON organizations (LOWER(BTRIM(name)));

CREATE INDEX IF NOT EXISTS idx_organization_locations_location_org
    ON organization_locations (location_id, organization_id);

CREATE INDEX IF NOT EXISTS idx_project_locations_location_project
    ON project_locations (location_id, project_id);
