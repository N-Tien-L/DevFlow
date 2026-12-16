CREATE TABLE chat_webhook_destinations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL,
    label VARCHAR(80) NOT NULL CHECK (char_length(trim(label)) BETWEEN 1 AND 80),
    platform TEXT NOT NULL CHECK (platform IN ('SLACK', 'DISCORD', 'TEAMS')),
    url_ciphertext TEXT NOT NULL,
    masked_url VARCHAR(255) NOT NULL,
    host VARCHAR(253) NOT NULL,
    url_key_version INTEGER NOT NULL DEFAULT 1 CHECK (url_key_version >= 1),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_by UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0)
);
CREATE UNIQUE INDEX uq_chat_webhook_destinations_ws_label
    ON chat_webhook_destinations(workspace_id, lower(label));
CREATE INDEX idx_chat_webhook_destinations_ws_enabled
    ON chat_webhook_destinations(workspace_id) WHERE enabled;

CREATE TABLE chat_webhook_destination_events (
    destination_id UUID NOT NULL REFERENCES chat_webhook_destinations(id) ON DELETE CASCADE,
    event_type TEXT NOT NULL CHECK (event_type IN ('CI_FAILURE', 'PR_OPENED', 'PR_MERGED', 'DEADLINE_RISK')),
    PRIMARY KEY (destination_id, event_type)
);

CREATE TABLE chat_webhook_deliveries (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    destination_id UUID NOT NULL REFERENCES chat_webhook_destinations(id) ON DELETE CASCADE,
    workspace_id UUID NOT NULL,
    event_id UUID NOT NULL,
    event_type TEXT NOT NULL CHECK (event_type IN ('ci.task_failed', 'git.pr_opened', 'git.pr_merged', 'risk.deadline_flagged', 'test')),
    task_id UUID,
    correlation_id UUID NOT NULL,
    payload TEXT NOT NULL CHECK (char_length(payload) <= 16384),
    status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'PROCESSING', 'SENT', 'FAILED', 'CANCELLED')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    claim_token UUID,
    lease_until TIMESTAMPTZ,
    last_outcome TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at TIMESTAMPTZ,
    UNIQUE (destination_id, event_id)
);
CREATE INDEX idx_chat_webhook_deliveries_due
    ON chat_webhook_deliveries(next_attempt_at, id) WHERE status = 'PENDING';
CREATE INDEX idx_chat_webhook_deliveries_lease
    ON chat_webhook_deliveries(lease_until, id) WHERE status = 'PROCESSING';
CREATE INDEX idx_chat_webhook_deliveries_ws
    ON chat_webhook_deliveries(workspace_id);
CREATE INDEX idx_chat_webhook_deliveries_retention
    ON chat_webhook_deliveries(finished_at, id) WHERE status IN ('SENT', 'FAILED', 'CANCELLED');
