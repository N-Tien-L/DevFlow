-- T-066: Task dependency links (blocks / blocked by) and task estimation fields (issue_type, story_points).
-- Board owns tasks, task_links, and board_audit_events. Cross-module user references (created_by) are soft UUIDs.

ALTER TABLE tasks
    ADD COLUMN issue_type VARCHAR(20) NOT NULL DEFAULT 'TASK',
    ADD COLUMN story_points INT NULL,
    ADD CONSTRAINT ck_tasks_issue_type
        CHECK (issue_type IN ('TASK', 'BUG', 'FEATURE', 'CHORE')),
    ADD CONSTRAINT ck_tasks_story_points
        CHECK (story_points IS NULL OR story_points IN (1, 2, 3, 5, 8, 13, 21));

CREATE TABLE task_links (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    board_id UUID NOT NULL,
    blocker_task_id UUID NOT NULL,
    blocked_task_id UUID NOT NULL,
    created_by UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_task_links_board
        FOREIGN KEY (board_id) REFERENCES boards(id) ON DELETE CASCADE,
    CONSTRAINT fk_task_links_blocker_task
        FOREIGN KEY (blocker_task_id) REFERENCES tasks(id) ON DELETE CASCADE,
    CONSTRAINT fk_task_links_blocked_task
        FOREIGN KEY (blocked_task_id) REFERENCES tasks(id) ON DELETE CASCADE,
    CONSTRAINT uq_task_links_edge UNIQUE (blocker_task_id, blocked_task_id),
    CONSTRAINT ck_task_links_no_self CHECK (blocker_task_id <> blocked_task_id)
);

CREATE INDEX idx_task_links_board ON task_links (board_id);
CREATE INDEX idx_task_links_blocked ON task_links (blocked_task_id);
CREATE INDEX idx_task_links_blocker ON task_links (blocker_task_id);
CREATE INDEX idx_task_links_created_by ON task_links (created_by) WHERE created_by IS NOT NULL;

ALTER TABLE board_audit_events
    DROP CONSTRAINT ck_board_audit_action;

ALTER TABLE board_audit_events
    ADD CONSTRAINT ck_board_audit_action
        CHECK (action IN ('CREATE', 'UPDATE', 'ARCHIVE', 'RESTORE', 'DELETE', 'REORDER', 'MOVE', 'LINK_CREATED', 'LINK_DELETED'));
