CREATE TABLE notification_preferences (
    user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    zone_id VARCHAR(100) NOT NULL DEFAULT 'UTC',
    digest_time TIME NOT NULL DEFAULT '08:00',
    digest_cutoff_at TIMESTAMPTZ,
    next_due_at TIMESTAMPTZ,
    digest_retry_after TIMESTAMPTZ
);
CREATE INDEX idx_preferences_due ON notification_preferences(next_due_at) WHERE next_due_at IS NOT NULL;

-- GitCI owns the task-link snapshot used to publish the committed CI failure.
CREATE TABLE ci_failed_task_links (
    pipeline_id UUID NOT NULL REFERENCES ci_pipelines(id) ON DELETE CASCADE,
    task_id UUID NOT NULL,
    PRIMARY KEY (pipeline_id, task_id)
);
CREATE INDEX idx_ci_failed_task_links_task ON ci_failed_task_links(task_id);

CREATE TABLE notification_channels (
    user_id UUID NOT NULL REFERENCES notification_preferences(user_id) ON DELETE CASCADE,
    category TEXT NOT NULL CHECK (category IN ('ASSIGNMENT','COMMENT','MENTION','CI_FAILURE','DEADLINE_RISK')),
    in_app BOOLEAN NOT NULL DEFAULT TRUE,
    email_mode TEXT NOT NULL DEFAULT 'OFF' CHECK (email_mode IN ('OFF','IMMEDIATE','DAILY')),
    PRIMARY KEY (user_id, category)
);

CREATE TABLE notification_mutes (
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    workspace_id UUID NOT NULL,
    scope TEXT NOT NULL CHECK (scope IN ('BOARD','TASK')),
    target_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (user_id, workspace_id, scope, target_id)
);
CREATE INDEX idx_mutes_workspace ON notification_mutes(workspace_id);

CREATE TABLE notification_receipts (
    event_id UUID NOT NULL,
    recipient_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    received_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (event_id, recipient_id)
);
INSERT INTO notification_receipts(event_id, recipient_id, received_at)
SELECT event_id, recipient_id, created_at FROM notifications;
CREATE INDEX idx_receipts_retention ON notification_receipts(received_at);
CREATE INDEX idx_receipts_user ON notification_receipts(recipient_id);

CREATE TABLE notification_digest_runs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    recipient_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    local_date DATE NOT NULL,
    zone_id VARCHAR(100) NOT NULL,
    cutoff_at TIMESTAMPTZ NOT NULL,
    correlation_id UUID NOT NULL,
    status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','PROCESSING','SENT','CANCELLED','FAILED')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    claim_token UUID,
    lease_until TIMESTAMPTZ,
    UNIQUE (recipient_id, local_date),
    UNIQUE (id, recipient_id)
);
CREATE INDEX idx_digest_due ON notification_digest_runs(next_attempt_at) WHERE status='PENDING';
CREATE INDEX idx_digest_lease ON notification_digest_runs(lease_until) WHERE status='PROCESSING';

CREATE TABLE notification_email_outbox (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    event_id UUID NOT NULL,
    recipient_id UUID NOT NULL,
    workspace_id UUID NOT NULL,
    board_id UUID NOT NULL,
    task_id UUID NOT NULL,
    category TEXT NOT NULL CHECK (category IN ('ASSIGNMENT','COMMENT','MENTION','CI_FAILURE','DEADLINE_RISK')),
    mode TEXT NOT NULL CHECK (mode IN ('IMMEDIATE','DAILY')),
    occurred_at TIMESTAMPTZ NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    digest_run_id UUID,
    correlation_id UUID NOT NULL,
    status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','PROCESSING','SENT','CANCELLED','FAILED')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    claim_token UUID,
    lease_until TIMESTAMPTZ,
    UNIQUE (event_id, recipient_id),
    FOREIGN KEY (event_id, recipient_id) REFERENCES notification_receipts(event_id, recipient_id) ON DELETE CASCADE,
    FOREIGN KEY (digest_run_id, recipient_id) REFERENCES notification_digest_runs(id, recipient_id) ON DELETE CASCADE,
    CHECK (digest_run_id IS NULL OR mode='DAILY')
);
CREATE INDEX idx_email_due ON notification_email_outbox(next_attempt_at) WHERE mode='IMMEDIATE' AND status='PENDING';
CREATE INDEX idx_email_lease ON notification_email_outbox(lease_until) WHERE status='PROCESSING';
CREATE INDEX idx_email_daily ON notification_email_outbox(recipient_id, received_at) WHERE status='PENDING';
CREATE INDEX idx_email_digest ON notification_email_outbox(digest_run_id, recipient_id);
CREATE INDEX idx_email_workspace ON notification_email_outbox(workspace_id);
