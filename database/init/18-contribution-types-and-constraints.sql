ALTER TABLE projects
    ADD COLUMN IF NOT EXISTS image_url VARCHAR(500),
    ADD COLUMN IF NOT EXISTS slug VARCHAR(200),
    ADD COLUMN IF NOT EXISTS min_age INTEGER,
    ADD COLUMN IF NOT EXISTS max_group_size INTEGER,
    ADD COLUMN IF NOT EXISTS physical_demand VARCHAR(32),
    ADD COLUMN IF NOT EXISTS preparation_notes TEXT;

ALTER TABLE projects
    ADD CONSTRAINT chk_projects_min_age CHECK (min_age IS NULL OR min_age >= 0),
    ADD CONSTRAINT chk_projects_max_group_size CHECK (max_group_size IS NULL OR max_group_size >= 1),
    ADD CONSTRAINT chk_projects_physical_demand CHECK (
        physical_demand IS NULL OR physical_demand IN ('LOW', 'MODERATE', 'HIGH')
    );

CREATE UNIQUE INDEX IF NOT EXISTS uq_projects_slug_active
    ON projects (LOWER(slug))
    WHERE slug IS NOT NULL AND deleted_at IS NULL;

CREATE TABLE IF NOT EXISTS project_contributions
(
    id                UUID PRIMARY KEY     DEFAULT gen_random_uuid(),
    project_id        UUID        NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    contribution_type VARCHAR(40) NOT NULL CHECK (
        contribution_type IN (
            'IN_PERSON',
            'REMOTE',
            'DONATION',
            'GROUP_PROJECT',
            'SKILL_BASED',
            'EVENT_SUPPORT'
        )
    ),
    availability_unit VARCHAR(24) NOT NULL DEFAULT 'SPOT' CHECK (
        availability_unit IN ('SPOT', 'SLOT', 'ITEM', 'HOURS')
    ),
    title             VARCHAR(150),
    description       TEXT,
    UNIQUE NULLS NOT DISTINCT (project_id, contribution_type, title)
);

CREATE INDEX IF NOT EXISTS idx_project_contributions_project_id
    ON project_contributions (project_id);
