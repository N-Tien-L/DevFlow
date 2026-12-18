-- DevFlow T-064: Workspace settings (default_board_id), Auth workspace security audit log,
-- 90-day anonymous workspace erasure receipts, Board & Notification indexes for audit/erasure,
-- and one-time cleanup of pre-V20 unservable ai_ci_summaries rows with workspace_id IS NULL.

-- 1. Auth: nullable soft default board hint on workspaces.
ALTER TABLE workspaces
    ADD COLUMN default_board_id UUID;

-- 2. Auth: privacy-safe workspace security audit events (opaque UUIDs and field names only; zero PII).
CREATE TABLE workspace_security_audit_events (
    id             UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id   UUID        NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
    action         VARCHAR(64) NOT NULL,
    resource_type  VARCHAR(32) NOT NULL,
    resource_id    UUID,
    actor_kind     VARCHAR(32) NOT NULL,
    actor_id       UUID,
    subject_id     UUID,
    changed_fields TEXT,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_ws_sec_audit_action CHECK (action IN (
        'WORKSPACE_SETTINGS_UPDATED',
        'WORKSPACE_MEMBER_ROLE_CHANGED',
        'WORKSPACE_MEMBER_REMOVED',
        'WORKSPACE_OWNERSHIP_TRANSFERRED',
        'WORKSPACE_INVITATION_CREATED',
        'WORKSPACE_INVITATION_REVOKED',
        'WORKSPACE_INVITATION_ACCEPTED'
    )),
    CONSTRAINT ck_ws_sec_audit_actor_kind CHECK (actor_kind IN ('USER', 'DELETED_USER'))
);

CREATE INDEX idx_ws_sec_audit_ws_created_id
    ON workspace_security_audit_events (workspace_id, created_at DESC, id DESC);

CREATE INDEX idx_ws_sec_audit_actor_id
    ON workspace_security_audit_events (actor_id)
    WHERE actor_id IS NOT NULL;

CREATE INDEX idx_ws_sec_audit_subject_id
    ON workspace_security_audit_events (subject_id)
    WHERE subject_id IS NOT NULL;

-- 3. Auth: minimal 90-day unattributed workspace erasure receipts (no actor, workspace ID, name, or IP).
CREATE TABLE workspace_erasure_receipts (
    id            UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    erased_on_utc DATE        NOT NULL,
    action        VARCHAR(64) NOT NULL,
    expires_at    TIMESTAMPTZ NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_ws_erasure_receipts_action CHECK (action = 'WORKSPACE_DELETED')
);

CREATE INDEX idx_ws_erasure_receipts_expires
    ON workspace_erasure_receipts (expires_at);

-- 4. Board: keyset audit pagination index matching (workspace_id, created_at DESC, id DESC).
CREATE INDEX idx_board_audit_workspace_created_id
    ON board_audit_events (workspace_id, created_at DESC, id DESC);

-- 5. Notification: partial index for synchronous workspace erasure on notifications.
CREATE INDEX idx_notifications_workspace
    ON notifications (workspace_id)
    WHERE workspace_id IS NOT NULL;

-- 6. AI: remove pre-V20 legacy ai_ci_summaries rows with workspace_id IS NULL (already unservable).
DELETE FROM ai_ci_summaries
WHERE workspace_id IS NULL;
