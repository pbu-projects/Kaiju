CREATE TABLE IF NOT EXISTS saved_projects
(
    user_id    UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    project_id UUID        NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, project_id)
);

CREATE INDEX IF NOT EXISTS idx_saved_projects_user_created
    ON saved_projects (user_id, created_at DESC, project_id);

CREATE INDEX IF NOT EXISTS idx_saved_projects_project_id
    ON saved_projects (project_id);

CREATE INDEX IF NOT EXISTS idx_shift_signups_user_status_shift
    ON shift_signups (user_id, status, shift_id)
    WHERE user_id IS NOT NULL;
