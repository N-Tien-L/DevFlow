-- M-022: an OWNER can disconnect a GitHub repository (GitCI owns this table).
-- The row stays because commits, pull requests and CI runs shown on tasks cascade from it. Its secrets are erased and
-- its webhook is refused; connecting the same repository again in the same workspace reuses the row.
ALTER TABLE repositories ADD COLUMN disconnected_at TIMESTAMPTZ;

ALTER TABLE repositories DROP CONSTRAINT ck_repositories_secret_source;
ALTER TABLE repositories ADD CONSTRAINT ck_repositories_secret_source CHECK (
    (disconnected_at IS NOT NULL
        AND webhook_secret_ciphertext IS NULL
        AND previous_webhook_secret_ciphertext IS NULL)
    OR (disconnected_at IS NULL
        AND (webhook_secret_ciphertext IS NOT NULL
            OR (remote_repo_id IS NOT NULL AND webhook_secret_ref IS NOT NULL AND btrim(webhook_secret_ref) <> '')))
);

COMMENT ON COLUMN repositories.disconnected_at IS
    'Set when an OWNER disconnects the repository: secrets erased, webhook refused, Git history kept.';
