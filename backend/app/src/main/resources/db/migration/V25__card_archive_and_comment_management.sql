ALTER TABLE tasks
    ADD COLUMN is_archived boolean NOT NULL DEFAULT false,
    ADD COLUMN archived_at timestamptz,
    ADD COLUMN archived_by uuid,
    ADD CONSTRAINT ck_tasks_archive_metadata CHECK (
        (is_archived AND archived_at IS NOT NULL)
        OR (NOT is_archived AND archived_at IS NULL AND archived_by IS NULL)
    );

CREATE INDEX idx_tasks_archived_list ON tasks (column_id, archived_at DESC, id) WHERE is_archived;
CREATE INDEX idx_tasks_archived_by ON tasks (archived_by) WHERE archived_by IS NOT NULL;

ALTER TABLE task_comments
    ADD COLUMN edited_at timestamptz,
    ADD COLUMN version bigint NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_task_comments_version CHECK (version >= 0);

ALTER TABLE board_audit_events
    ADD COLUMN comment_id uuid,
    ADD COLUMN comment_operation varchar(16),
    ADD CONSTRAINT ck_board_audit_comment_metadata CHECK (
        (comment_id IS NULL AND comment_operation IS NULL)
        OR (comment_id IS NOT NULL AND comment_operation IS NOT NULL
            AND comment_operation IN ('EDIT', 'DELETE') AND resource_type = 'TASK' AND action = 'UPDATE')
    );
