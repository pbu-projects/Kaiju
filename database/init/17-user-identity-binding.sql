ALTER TABLE users
    ADD COLUMN IF NOT EXISTS issuer VARCHAR(512),
    ADD COLUMN IF NOT EXISTS subject VARCHAR(255),
    ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMPTZ;

ALTER TABLE users
    ADD CONSTRAINT chk_users_identity_pair CHECK ((issuer IS NULL) = (subject IS NULL)),
    ADD CONSTRAINT chk_users_issuer_nonblank CHECK (issuer IS NULL OR btrim(issuer) <> ''),
    ADD CONSTRAINT chk_users_subject_nonblank CHECK (subject IS NULL OR btrim(subject) <> '');

CREATE UNIQUE INDEX IF NOT EXISTS uq_users_issuer_subject
    ON users (issuer, subject)
    WHERE issuer IS NOT NULL AND subject IS NOT NULL;
