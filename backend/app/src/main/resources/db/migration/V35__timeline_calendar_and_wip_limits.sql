-- DevFlow T-074: Task start date for Timeline (Gantt) and Calendar scheduling,
-- and per-column soft WIP limits.
-- Table ownership: Board module owns tasks and columns.

ALTER TABLE tasks
    ADD COLUMN start_date TIMESTAMPTZ NULL,
    ADD CONSTRAINT ck_tasks_schedule_range
        CHECK (start_date IS NULL OR due_date IS NULL OR start_date <= due_date);

CREATE INDEX idx_tasks_schedule_dates
    ON tasks (column_id, start_date, due_date)
    WHERE is_archived = FALSE AND (start_date IS NOT NULL OR due_date IS NOT NULL);

ALTER TABLE columns
    ADD COLUMN wip_limit INTEGER NULL,
    ADD CONSTRAINT ck_columns_wip_limit
        CHECK (wip_limit IS NULL OR (wip_limit >= 1 AND wip_limit <= 500));
