-- Board-owned task checklist items and watcher subscriptions (T-065).
-- User IDs (created_by, user_id) are soft references to Auth.

CREATE TABLE task_checklist_items (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    task_id UUID NOT NULL,
    title VARCHAR(255) NOT NULL,
    is_completed BOOLEAN NOT NULL DEFAULT FALSE,
    position INT NOT NULL,
    created_by UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_task_checklist_items_task
        FOREIGN KEY (task_id) REFERENCES tasks(id) ON DELETE CASCADE,
    CONSTRAINT ck_task_checklist_position_non_negative CHECK (position >= 0),
    CONSTRAINT ck_task_checklist_title_nonblank CHECK (length(btrim(title)) > 0)
);

CREATE INDEX idx_task_checklist_items_task_position ON task_checklist_items(task_id, position);

CREATE TABLE task_watchers (
    task_id UUID NOT NULL,
    user_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_task_watchers PRIMARY KEY (task_id, user_id),
    CONSTRAINT fk_task_watchers_task
        FOREIGN KEY (task_id) REFERENCES tasks(id) ON DELETE CASCADE
);

CREATE INDEX idx_task_watchers_user ON task_watchers(user_id);
