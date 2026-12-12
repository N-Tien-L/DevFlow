-- DevFlow T-037: deadline risk detection (ai module, design D3, D4, D7).
-- Both tables belong to the AI module and hold raw ids of Board/Auth rows, never foreign keys (module-boundaries 3.2).

-- Completion pace: one row per task currently in a DONE column, as observed from task.status_changed.
-- Rows are removed when the task leaves DONE and purged after the retention period (default 30 days).
CREATE TABLE ai_task_completions (
    task_id      UUID PRIMARY KEY,
    workspace_id UUID        NOT NULL,
    completed_at TIMESTAMPTZ NOT NULL
);

-- Serves the per-workspace pace count: completed_at > now - pace window.
CREATE INDEX idx_ai_task_completions_workspace_completed ON ai_task_completions (workspace_id, completed_at);

-- Flag de-duplication: the highest severity already published per task, due date and assignee. The conditional upsert
-- on this primary key decides races between concurrent scans; a new due date or a new assignee is a new row and is
-- evaluated afresh, so a reassigned task alerts its new assignee.
CREATE TABLE ai_deadline_risk_flags (
    task_id       UUID        NOT NULL,
    due_date      TIMESTAMPTZ NOT NULL,
    assignee_id   UUID        NOT NULL,
    workspace_id  UUID        NOT NULL,
    severity      VARCHAR(10) NOT NULL,
    severity_rank SMALLINT    NOT NULL,
    flagged_at    TIMESTAMPTZ NOT NULL,
    CONSTRAINT pk_ai_deadline_risk_flags PRIMARY KEY (task_id, due_date, assignee_id),
    CONSTRAINT ck_ai_deadline_risk_flags_severity CHECK (
        (severity = 'LOW' AND severity_rank = 1)
        OR (severity = 'MEDIUM' AND severity_rank = 2)
        OR (severity = 'HIGH' AND severity_rank = 3))
);

-- Serves the cleanup on workspace.deleted.
CREATE INDEX idx_ai_deadline_risk_flags_workspace ON ai_deadline_risk_flags (workspace_id);
