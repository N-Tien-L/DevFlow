-- T-085 W6.3: tasks that Board deleted for good. A late or replayed event of one of them stores nothing.
CREATE TABLE split_removed_tasks (
    task_id      UUID        PRIMARY KEY,
    workspace_id UUID        NOT NULL,
    removed_at   TIMESTAMPTZ NOT NULL
);
