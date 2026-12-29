-- Multiple assignees per task with preserved display order and backfill from tasks.assignee_id.

CREATE TABLE task_assignees (
    task_id UUID NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
    user_id UUID NOT NULL,
    position INT NOT NULL DEFAULT 0,
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (task_id, user_id)
);

CREATE INDEX idx_task_assignees_user_id ON task_assignees(user_id);

INSERT INTO task_assignees(task_id, user_id, position)
SELECT id, assignee_id, 0
FROM tasks
WHERE assignee_id IS NOT NULL
ON CONFLICT DO NOTHING;
