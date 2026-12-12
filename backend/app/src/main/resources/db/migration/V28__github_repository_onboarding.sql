-- DevFlow T-058: self-serve GitHub repository connections owned by GitCI.
-- Existing property-backed rows keep their remote_repo_id and webhook_secret_ref untouched.
-- A self-serve row starts without a numeric provider ID and is bound by a signed ping.
-- Secret material is only ever stored as versioned AES-GCM ciphertext (never plaintext).

ALTER TABLE repositories ALTER COLUMN remote_repo_id DROP NOT NULL;
ALTER TABLE repositories ALTER COLUMN webhook_secret_ref DROP NOT NULL;

ALTER TABLE repositories ADD COLUMN board_id UUID;
ALTER TABLE repositories ADD COLUMN webhook_secret_ciphertext TEXT;
ALTER TABLE repositories ADD COLUMN previous_webhook_secret_ciphertext TEXT;
ALTER TABLE repositories ADD COLUMN webhook_secret_key_version INTEGER;
ALTER TABLE repositories ADD COLUMN previous_secret_valid_until TIMESTAMPTZ;

-- Either a legacy property-backed binding (numeric ID + opaque ref) or a self-serve
-- encrypted secret must be present; a half-configured connection is rejected.
ALTER TABLE repositories ADD CONSTRAINT ck_repositories_secret_source CHECK (
    webhook_secret_ciphertext IS NOT NULL
    OR (remote_repo_id IS NOT NULL AND webhook_secret_ref IS NOT NULL AND btrim(webhook_secret_ref) <> '')
);

ALTER TABLE repositories ADD CONSTRAINT ck_repositories_managed_secret CHECK (
    (webhook_secret_ciphertext IS NULL
        AND previous_webhook_secret_ciphertext IS NULL
        AND webhook_secret_key_version IS NULL
        AND previous_secret_valid_until IS NULL)
    OR (webhook_secret_ciphertext IS NOT NULL
        AND btrim(webhook_secret_ciphertext) <> ''
        AND webhook_secret_key_version IS NOT NULL
        AND webhook_secret_key_version > 0)
);

ALTER TABLE repositories ADD CONSTRAINT ck_repositories_previous_secret CHECK (
    (previous_webhook_secret_ciphertext IS NULL AND previous_secret_valid_until IS NULL)
    OR (previous_webhook_secret_ciphertext IS NOT NULL AND previous_secret_valid_until IS NOT NULL)
);

-- Before a ping binds the numeric ID, canonical owner/name is the connection identity.
CREATE UNIQUE INDEX uq_repositories_pending_canonical
    ON repositories (provider, lower(name))
    WHERE provider = 'GITHUB' AND remote_repo_id IS NULL AND webhook_secret_ciphertext IS NOT NULL;

CREATE INDEX idx_repositories_workspace_provider ON repositories(workspace_id, provider);

-- Verified delivery outcomes only: rows are written after the HMAC has been checked.
-- Payloads, signatures, and secrets must never be stored here.
CREATE TABLE github_webhook_delivery_attempts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repository_id UUID NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
    delivery_id VARCHAR(128) NOT NULL,
    event_name VARCHAR(64) NOT NULL,
    outcome VARCHAR(16) NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_github_attempt_delivery UNIQUE (repository_id, delivery_id),
    CONSTRAINT ck_github_attempt_delivery CHECK (delivery_id ~ '^[A-Za-z0-9-]{1,128}$'),
    CONSTRAINT ck_github_attempt_event CHECK (event_name ~ '^[a-z0-9_]{1,64}$'),
    CONSTRAINT ck_github_attempt_outcome CHECK (outcome IN ('PROCESSED', 'FAILED'))
);

CREATE INDEX idx_github_attempt_repo_occurred
    ON github_webhook_delivery_attempts(repository_id, occurred_at DESC);
CREATE INDEX idx_github_attempt_occurred
    ON github_webhook_delivery_attempts(occurred_at);

COMMENT ON COLUMN repositories.board_id IS
    'Soft reference to a Board-owned board; no cross-module foreign key.';
COMMENT ON COLUMN repositories.webhook_secret_ciphertext IS
    'Versioned AES-GCM envelope (key version, nonce, ciphertext); never plaintext.';
COMMENT ON COLUMN repositories.previous_webhook_secret_ciphertext IS
    'Previous rotation envelope accepted until previous_secret_valid_until.';
COMMENT ON TABLE github_webhook_delivery_attempts IS
    'Bounded verified GitHub delivery outcomes for connection health; no payloads or signatures.';
