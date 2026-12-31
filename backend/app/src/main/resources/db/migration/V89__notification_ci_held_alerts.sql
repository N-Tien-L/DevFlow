-- Alerts about a failed run wait for the analysis, so that people are told once (ci-ai-flow-redesign).
CREATE TABLE ci_held_alerts (
    event_id     UUID         PRIMARY KEY,
    workspace_id UUID         NOT NULL,
    pipeline_id  UUID         NOT NULL,
    task_id      UUID         NOT NULL,
    -- What is needed to send the alert later, as the runner stores it.
    payload      TEXT         NOT NULL,
    due_at       TIMESTAMPTZ  NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_ci_held_alerts_due ON ci_held_alerts (due_at);
CREATE INDEX idx_ci_held_alerts_pipeline ON ci_held_alerts (workspace_id, pipeline_id);

-- The result can arrive before the alert. Rows are deleted after a day.
CREATE TABLE ci_analysis_results (
    workspace_id UUID        NOT NULL,
    pipeline_id  UUID        NOT NULL,
    result       VARCHAR(32) NOT NULL,
    repeated     BOOLEAN     NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (workspace_id, pipeline_id)
);
