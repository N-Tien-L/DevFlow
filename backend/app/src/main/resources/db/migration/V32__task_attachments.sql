-- DevFlow T-067: task file/image attachments metadata and durable deletion outbox.
-- Table ownership: Board module owns both task_attachments and attachment_deletion_outbox.
-- Cross-module workspace_id and uploader_id stay soft references (no FK to auth tables).

CREATE TABLE task_attachments (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    task_id UUID NOT NULL,
    workspace_id UUID NOT NULL,
    object_key VARCHAR(512) NOT NULL UNIQUE,
    original_filename VARCHAR(255) NOT NULL,
    content_type VARCHAR(127) NOT NULL,
    byte_size BIGINT NOT NULL,
    status VARCHAR(20) NOT NULL,
    uploader_id UUID NOT NULL,
    expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_task_attachments_task FOREIGN KEY (task_id) REFERENCES tasks(id) ON DELETE CASCADE,
    CONSTRAINT ck_task_attachments_size CHECK (byte_size > 0),
    CONSTRAINT ck_task_attachments_status CHECK (status IN ('PENDING', 'READY'))
);

CREATE INDEX idx_task_attachments_task_status_created
    ON task_attachments (task_id, status, created_at, id);

CREATE INDEX idx_task_attachments_workspace_status
    ON task_attachments (workspace_id, status);

CREATE INDEX idx_task_attachments_pending_expires
    ON task_attachments (status, expires_at)
    WHERE status = 'PENDING';

CREATE TABLE attachment_deletion_outbox (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    object_key VARCHAR(512) NOT NULL,
    workspace_id UUID NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_error VARCHAR(120),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_attachment_deletion_outbox_attempts CHECK (attempts >= 0)
);

CREATE INDEX idx_attachment_deletion_outbox_due
    ON attachment_deletion_outbox (next_attempt_at, created_at);
