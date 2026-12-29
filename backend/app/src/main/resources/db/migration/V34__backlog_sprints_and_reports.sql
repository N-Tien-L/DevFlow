-- DevFlow T-069: Product backlog LexoRank ordering, sprint lifecycle with single-active-sprint
-- enforcement, and durable task status transition tracking for advanced progress & workload reports.
-- Table ownership: Board module owns sprints, tasks, and task_status_transitions.
-- Cross-module user references (sprints.created_by) remain soft UUIDs without FK to auth tables.

CREATE TABLE sprints (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    board_id UUID NOT NULL,
    name VARCHAR(120) NOT NULL,
    goal TEXT,
    status VARCHAR(20) NOT NULL DEFAULT 'PLANNED',
    start_date DATE,
    end_date DATE,
    started_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    created_by UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_sprints_board
        FOREIGN KEY (board_id) REFERENCES boards(id) ON DELETE CASCADE,
    CONSTRAINT ck_sprints_name_nonblank
        CHECK (length(btrim(name)) > 0),
    CONSTRAINT ck_sprints_status
        CHECK (status IN ('PLANNED', 'ACTIVE', 'COMPLETED')),
    CONSTRAINT ck_sprints_date_range
        CHECK (start_date IS NULL OR end_date IS NULL OR end_date >= start_date)
);

CREATE INDEX idx_sprints_board_status_created
    ON sprints (board_id, status, created_at ASC, id ASC);

CREATE UNIQUE INDEX uq_sprints_one_active_per_board
    ON sprints (board_id)
    WHERE status = 'ACTIVE';

CREATE INDEX idx_sprints_created_by
    ON sprints (created_by)
    WHERE created_by IS NOT NULL;

ALTER TABLE tasks
    ADD COLUMN sprint_id UUID NULL,
    ADD COLUMN backlog_rank VARCHAR(64) COLLATE "C" NULL,
    ADD CONSTRAINT fk_tasks_sprint
        FOREIGN KEY (sprint_id) REFERENCES sprints(id) ON DELETE SET NULL,
    ADD CONSTRAINT ck_tasks_backlog_rank_format
        CHECK (backlog_rank IS NULL OR (length(backlog_rank) BETWEEN 1 AND 64 AND backlog_rank ~ '^[0-9a-z]+$'));

CREATE INDEX idx_tasks_sprint_archived
    ON tasks (sprint_id, is_archived)
    WHERE sprint_id IS NOT NULL;

CREATE INDEX idx_tasks_backlog_rank
    ON tasks (backlog_rank)
    WHERE sprint_id IS NULL AND NOT is_archived;

-- Deterministically backfill existing tasks with spaced 6-char base-36 LexoRank keys
-- ('000010', '000020', ...) partitioned per board in existing column/position display order.
WITH ranked AS (
    SELECT t.id,
           ROW_NUMBER() OVER (
               PARTITION BY c.board_id
               ORDER BY c.position ASC, c.id ASC, t.position ASC, t.id ASC
           )::BIGINT * 36 AS v
    FROM tasks t
    JOIN columns c ON c.id = t.column_id
    WHERE t.backlog_rank IS NULL
),
chars AS (
    SELECT '0123456789abcdefghijklmnopqrstuvwxyz' AS alphabet
)
UPDATE tasks t
SET backlog_rank =
      substr(chars.alphabet, ((r.v / 60466176) % 36)::INT + 1, 1)
   || substr(chars.alphabet, ((r.v / 1679616)  % 36)::INT + 1, 1)
   || substr(chars.alphabet, ((r.v / 46656)    % 36)::INT + 1, 1)
   || substr(chars.alphabet, ((r.v / 1296)     % 36)::INT + 1, 1)
   || substr(chars.alphabet, ((r.v / 36)       % 36)::INT + 1, 1)
   || substr(chars.alphabet, ( r.v             % 36)::INT + 1, 1)
FROM ranked r
CROSS JOIN chars
WHERE t.id = r.id;

CREATE TABLE task_status_transitions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    board_id UUID NOT NULL,
    task_id UUID NOT NULL,
    from_category VARCHAR(50) NULL,
    to_category VARCHAR(50) NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_task_status_transitions_board
        FOREIGN KEY (board_id) REFERENCES boards(id) ON DELETE CASCADE,
    CONSTRAINT fk_task_status_transitions_task
        FOREIGN KEY (task_id) REFERENCES tasks(id) ON DELETE CASCADE,
    CONSTRAINT ck_task_status_transitions_from_category
        CHECK (from_category IS NULL OR from_category IN ('TODO', 'IN_PROGRESS', 'IN_REVIEW', 'DONE')),
    CONSTRAINT ck_task_status_transitions_to_category
        CHECK (to_category IN ('TODO', 'IN_PROGRESS', 'IN_REVIEW', 'DONE'))
);

CREATE INDEX idx_task_status_transitions_board_occurred
    ON task_status_transitions (board_id, occurred_at ASC, id ASC);

CREATE INDEX idx_task_status_transitions_task_occurred
    ON task_status_transitions (task_id, occurred_at ASC, id ASC);

-- Backfill one initial (NULL -> current status_category, tasks.created_at) transition for existing tasks.
INSERT INTO task_status_transitions (board_id, task_id, from_category, to_category, occurred_at)
SELECT c.board_id, t.id, NULL, c.status_category, t.created_at
FROM tasks t
JOIN columns c ON c.id = t.column_id;
