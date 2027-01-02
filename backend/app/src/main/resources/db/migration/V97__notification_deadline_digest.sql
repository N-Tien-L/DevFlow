-- Deadline alerts say why, and the lower levels are collected into one alert a day (ai-deadline-risk-alerts).
-- Reason codes with hours, and the tasks of a collected alert. NULL for every other alert and for the old ones.
ALTER TABLE notifications ADD COLUMN details JSONB;

-- MEDIUM and LOW alerts wait here for the digest time of their recipient. A HIGH alert removes its task.
CREATE TABLE deadline_risk_pending (
    recipient_id UUID        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    task_id      UUID        NOT NULL,
    -- The date that was judged. Another date is another alert.
    due_date     TIMESTAMPTZ NOT NULL,
    workspace_id UUID        NOT NULL,
    severity     VARCHAR(16) NOT NULL,
    -- Whether the recipient was an assignee. Everybody else watched the task.
    assigned     BOOLEAN     NOT NULL,
    reasons      JSONB       NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (recipient_id, task_id, due_date),
    CONSTRAINT ck_deadline_risk_pending_severity CHECK (severity IN ('LOW', 'MEDIUM'))
);
CREATE INDEX idx_deadline_risk_pending_created ON deadline_risk_pending (created_at);
CREATE INDEX idx_deadline_risk_pending_workspace ON deadline_risk_pending (workspace_id);
CREATE INDEX idx_deadline_risk_pending_task ON deadline_risk_pending (task_id);
