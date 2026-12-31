-- Workflow of a run, fixes that need no approval, and the one question after recovery (ci-ai-flow-redesign).
ALTER TABLE ci_pipelines ADD COLUMN workflow_id BIGINT;
CREATE INDEX idx_ci_pipelines_workflow ON ci_pipelines (repository_id, workflow_id, branch);
-- The first passed run of a branch after a failed one.
CREATE INDEX idx_ci_pipelines_recovery ON ci_pipelines
    (repository_id, workflow_id, branch, (COALESCE(started_at, finished_at, created_at))) WHERE status = 'SUCCESS';

-- "summary" holds the fix. The columns for the approval stay unread, so that the version before can still run.
ALTER TABLE ci_failure_resolutions
    ADD COLUMN sign VARCHAR(200),
    ADD COLUMN cause VARCHAR(500),
    ADD COLUMN reference VARCHAR(200),
    ADD COLUMN verified_at TIMESTAMPTZ;

-- A person said no, or the fix was saved. No user is stored.
CREATE TABLE ci_fix_prompt_dismissals (
    failure_id UUID PRIMARY KEY REFERENCES ci_failures(id) ON DELETE CASCADE,
    dismissed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
