CREATE TABLE split_ci_summary_projection (
    workspace_id UUID NOT NULL,
    pipeline_id UUID NOT NULL,
    summary VARCHAR(4000),
    PRIMARY KEY (workspace_id, pipeline_id)
);

ALTER TABLE notifications ADD COLUMN ci_pipeline_id UUID;

CREATE INDEX split_ci_inbox_pipeline ON notifications (workspace_id, ci_pipeline_id)
    WHERE type = 'ci.task_failed';
