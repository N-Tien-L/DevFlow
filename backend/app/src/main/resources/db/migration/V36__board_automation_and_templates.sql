-- DevFlow T-075: Board Automation Rules (Butler-lite), Task Templates, and Retry-Safe Recurring Tasks.
-- Table ownership: Board module owns board_automation_rules, board_automation_executions,
-- board_task_templates, board_recurring_tasks, and board_recurring_task_runs.
-- Cross-module user references (created_by, assignee_id) remain soft UUIDs without FK to auth tables.

CREATE TABLE board_automation_rules (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    board_id UUID NOT NULL,
    name VARCHAR(120) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    trigger_type VARCHAR(40) NOT NULL,
    trigger_config_json TEXT NOT NULL DEFAULT '{}',
    action_type VARCHAR(40) NOT NULL,
    action_config_json TEXT NOT NULL DEFAULT '{}',
    created_by UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_board_automation_rules_board
        FOREIGN KEY (board_id) REFERENCES boards(id) ON DELETE CASCADE,
    CONSTRAINT ck_board_automation_rules_name_nonblank
        CHECK (length(btrim(name)) > 0),
    CONSTRAINT ck_board_automation_rules_trigger_type
        CHECK (trigger_type IN (
            'TASK_CREATED',
            'TASK_MOVED_TO_COLUMN',
            'TASK_MOVED_TO_CATEGORY',
            'TASK_PRIORITY_CHANGED',
            'TASK_ASSIGNED',
            'CHECKLIST_COMPLETED'
        )),
    CONSTRAINT ck_board_automation_rules_action_type
        CHECK (action_type IN (
            'MOVE_TO_COLUMN',
            'SET_PRIORITY',
            'ASSIGN_USER',
            'ADD_LABEL',
            'ADD_COMMENT'
        ))
);

CREATE INDEX idx_board_automation_rules_board_created
    ON board_automation_rules (board_id, created_at ASC, id ASC);

CREATE INDEX idx_board_automation_rules_board_enabled_trigger
    ON board_automation_rules (board_id, trigger_type)
    WHERE enabled = TRUE;

CREATE INDEX idx_board_automation_rules_created_by
    ON board_automation_rules (created_by);

CREATE TABLE board_automation_executions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    board_id UUID NOT NULL,
    rule_id UUID NULL,
    trigger_task_id UUID NULL,
    depth INTEGER NOT NULL DEFAULT 0,
    status VARCHAR(32) NOT NULL,
    reason VARCHAR(255) NULL,
    executed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_board_automation_executions_board
        FOREIGN KEY (board_id) REFERENCES boards(id) ON DELETE CASCADE,
    CONSTRAINT fk_board_automation_executions_rule
        FOREIGN KEY (rule_id) REFERENCES board_automation_rules(id) ON DELETE SET NULL,
    CONSTRAINT fk_board_automation_executions_task
        FOREIGN KEY (trigger_task_id) REFERENCES tasks(id) ON DELETE SET NULL,
    CONSTRAINT ck_board_automation_executions_depth
        CHECK (depth >= 0),
    CONSTRAINT ck_board_automation_executions_status
        CHECK (status IN ('SUCCEEDED', 'FAILED', 'SKIPPED_DEPTH_LIMIT'))
);

CREATE INDEX idx_board_automation_executions_board_executed
    ON board_automation_executions (board_id, executed_at DESC, id DESC);

CREATE INDEX idx_board_automation_executions_rule
    ON board_automation_executions (rule_id)
    WHERE rule_id IS NOT NULL;

CREATE INDEX idx_board_automation_executions_task
    ON board_automation_executions (trigger_task_id)
    WHERE trigger_task_id IS NOT NULL;

CREATE TABLE board_task_templates (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    board_id UUID NOT NULL,
    name VARCHAR(120) NOT NULL,
    description_template TEXT NULL,
    default_issue_type VARCHAR(20) NOT NULL DEFAULT 'TASK',
    default_priority VARCHAR(20) NOT NULL DEFAULT 'MEDIUM',
    default_story_points INTEGER NULL,
    checklist_items_json TEXT NOT NULL DEFAULT '[]',
    built_in_key VARCHAR(32) NULL,
    created_by UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_board_task_templates_board
        FOREIGN KEY (board_id) REFERENCES boards(id) ON DELETE CASCADE,
    CONSTRAINT ck_board_task_templates_name_nonblank
        CHECK (length(btrim(name)) > 0),
    CONSTRAINT ck_board_task_templates_issue_type
        CHECK (default_issue_type IN ('TASK', 'BUG', 'FEATURE', 'CHORE')),
    CONSTRAINT ck_board_task_templates_priority
        CHECK (default_priority IN ('LOW', 'MEDIUM', 'HIGH', 'URGENT')),
    CONSTRAINT ck_board_task_templates_story_points
        CHECK (default_story_points IS NULL OR default_story_points IN (1, 2, 3, 5, 8, 13, 21)),
    CONSTRAINT ck_board_task_templates_built_in_key
        CHECK (built_in_key IS NULL OR built_in_key IN ('BUG', 'FEATURE'))
);

CREATE UNIQUE INDEX uq_board_task_templates_board_name
    ON board_task_templates (board_id, lower(btrim(name)));

CREATE UNIQUE INDEX uq_board_task_templates_board_builtin
    ON board_task_templates (board_id, built_in_key)
    WHERE built_in_key IS NOT NULL;

CREATE INDEX idx_board_task_templates_board_created
    ON board_task_templates (board_id, created_at ASC, id ASC);

CREATE INDEX idx_board_task_templates_created_by
    ON board_task_templates (created_by);

CREATE TABLE board_recurring_tasks (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    board_id UUID NOT NULL,
    column_id UUID NOT NULL,
    template_id UUID NULL,
    title VARCHAR(255) NOT NULL,
    description TEXT NULL,
    priority VARCHAR(20) NOT NULL DEFAULT 'MEDIUM',
    issue_type VARCHAR(20) NOT NULL DEFAULT 'TASK',
    story_points INTEGER NULL,
    assignee_id UUID NULL,
    cadence VARCHAR(20) NOT NULL,
    interval_value INTEGER NOT NULL DEFAULT 1,
    day_of_week INTEGER NULL,
    day_of_month INTEGER NULL,
    next_run_at TIMESTAMPTZ NOT NULL,
    last_run_at TIMESTAMPTZ NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_by UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_board_recurring_tasks_board
        FOREIGN KEY (board_id) REFERENCES boards(id) ON DELETE CASCADE,
    CONSTRAINT fk_board_recurring_tasks_column
        FOREIGN KEY (column_id) REFERENCES columns(id) ON DELETE CASCADE,
    CONSTRAINT fk_board_recurring_tasks_template
        FOREIGN KEY (template_id) REFERENCES board_task_templates(id) ON DELETE SET NULL,
    CONSTRAINT ck_board_recurring_tasks_title_nonblank
        CHECK (length(btrim(title)) > 0),
    CONSTRAINT ck_board_recurring_tasks_priority
        CHECK (priority IN ('LOW', 'MEDIUM', 'HIGH', 'URGENT')),
    CONSTRAINT ck_board_recurring_tasks_issue_type
        CHECK (issue_type IN ('TASK', 'BUG', 'FEATURE', 'CHORE')),
    CONSTRAINT ck_board_recurring_tasks_story_points
        CHECK (story_points IS NULL OR story_points IN (1, 2, 3, 5, 8, 13, 21)),
    CONSTRAINT ck_board_recurring_tasks_cadence
        CHECK (cadence IN ('DAILY', 'WEEKLY', 'MONTHLY')),
    CONSTRAINT ck_board_recurring_tasks_interval
        CHECK (
            (cadence = 'DAILY' AND interval_value BETWEEN 1 AND 30)
            OR (cadence IN ('WEEKLY', 'MONTHLY') AND interval_value BETWEEN 1 AND 12)
        ),
    CONSTRAINT ck_board_recurring_tasks_day_of_week
        CHECK (
            (cadence = 'WEEKLY' AND day_of_week IS NOT NULL AND day_of_week BETWEEN 1 AND 7)
            OR (cadence <> 'WEEKLY' AND day_of_week IS NULL)
        ),
    CONSTRAINT ck_board_recurring_tasks_day_of_month
        CHECK (
            (cadence = 'MONTHLY' AND day_of_month IS NOT NULL AND day_of_month BETWEEN 1 AND 28)
            OR (cadence <> 'MONTHLY' AND day_of_month IS NULL)
        )
);

CREATE INDEX idx_board_recurring_tasks_due
    ON board_recurring_tasks (next_run_at ASC, id ASC)
    WHERE enabled = TRUE;

CREATE INDEX idx_board_recurring_tasks_board_created
    ON board_recurring_tasks (board_id, created_at ASC, id ASC);

CREATE INDEX idx_board_recurring_tasks_created_by
    ON board_recurring_tasks (created_by);

CREATE INDEX idx_board_recurring_tasks_assignee
    ON board_recurring_tasks (assignee_id)
    WHERE assignee_id IS NOT NULL;

CREATE TABLE board_recurring_task_runs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    recurring_task_id UUID NOT NULL,
    scheduled_for TIMESTAMPTZ NOT NULL,
    task_id UUID NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_board_recurring_task_runs_schedule
        FOREIGN KEY (recurring_task_id) REFERENCES board_recurring_tasks(id) ON DELETE CASCADE,
    CONSTRAINT fk_board_recurring_task_runs_task
        FOREIGN KEY (task_id) REFERENCES tasks(id) ON DELETE SET NULL,
    CONSTRAINT uq_recurring_task_run
        UNIQUE (recurring_task_id, scheduled_for)
);

CREATE INDEX idx_board_recurring_task_runs_schedule_created
    ON board_recurring_task_runs (recurring_task_id, created_at DESC, id DESC);

CREATE INDEX idx_board_recurring_task_runs_task
    ON board_recurring_task_runs (task_id)
    WHERE task_id IS NOT NULL;
