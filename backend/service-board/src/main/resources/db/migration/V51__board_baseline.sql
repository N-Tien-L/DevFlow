-- Fresh PostgreSQL 17 schema. Domain objects stay separate from Flyway metadata.
SET LOCAL search_path TO public;

CREATE OR REPLACE FUNCTION public.board_assign_task_key()
 RETURNS trigger
 LANGUAGE plpgsql
AS $function$
DECLARE workspace UUID; allocated INT;
BEGIN
    IF NEW.column_id IS NULL THEN RAISE EXCEPTION 'TASK_COLUMN_REQUIRED' USING ERRCODE='23502'; END IF;
    SELECT b.workspace_id INTO workspace FROM columns c JOIN boards b ON b.id=c.board_id WHERE c.id=NEW.column_id;
    IF NOT FOUND THEN RAISE EXCEPTION 'TASK_COLUMN_NOT_FOUND' USING ERRCODE='23503'; END IF;
    IF TG_OP='INSERT' THEN
        INSERT INTO board_task_key_counters(workspace_id,last_number) VALUES(workspace,1)
        ON CONFLICT(workspace_id) DO UPDATE SET last_number=board_task_key_counters.last_number+1
            WHERE board_task_key_counters.last_number < 9999
        RETURNING last_number INTO allocated;
        IF allocated IS NULL THEN RAISE EXCEPTION 'TASK_KEY_RANGE_EXHAUSTED' USING ERRCODE='23514'; END IF;
        NEW.key_workspace_id := workspace;
        NEW.task_number := allocated;
    ELSIF NEW.key_workspace_id IS DISTINCT FROM OLD.key_workspace_id
          OR NEW.task_number IS DISTINCT FROM OLD.task_number OR workspace <> OLD.key_workspace_id THEN
        RAISE EXCEPTION 'TASK_KEY_IMMUTABLE' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $function$
;
CREATE OR REPLACE FUNCTION public.board_guard_key_parent()
 RETURNS trigger
 LANGUAGE plpgsql
AS $function$
BEGIN
    IF TG_TABLE_NAME='boards' THEN
        IF NEW.workspace_id IS DISTINCT FROM OLD.workspace_id THEN
            RAISE EXCEPTION 'BOARD_WORKSPACE_IMMUTABLE' USING ERRCODE='23514';
        END IF;
    ELSE
        IF NEW.board_id IS DISTINCT FROM OLD.board_id THEN
            RAISE EXCEPTION 'COLUMN_BOARD_IMMUTABLE' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END $function$
;

CREATE TABLE public.attachment_deletion_outbox (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    object_key character varying(512) NOT NULL,
    workspace_id uuid NOT NULL,
    attempts integer DEFAULT 0 NOT NULL,
    next_attempt_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    last_error character varying(120),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_attachment_deletion_outbox_attempts CHECK ((attempts >= 0))
);

CREATE TABLE public.board_account_cleanup_jobs (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    kind character varying(16) NOT NULL,
    subject_id uuid NOT NULL,
    lock_user_id uuid NOT NULL,
    attempts integer DEFAULT 0 NOT NULL,
    next_attempt_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    last_error character varying(100),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_board_account_cleanup_jobs_attempts CHECK ((attempts >= 0)),
    CONSTRAINT ck_board_account_cleanup_jobs_kind CHECK (((kind)::text = ANY ((ARRAY['USER'::character varying, 'WORKSPACE'::character varying])::text[])))
);

CREATE TABLE public.board_audit_events (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    actor_id uuid,
    action character varying(32) NOT NULL,
    resource_type character varying(16) NOT NULL,
    resource_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    correlation_id uuid NOT NULL,
    client_ip character varying(45),
    changed_fields text NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    source_column_id uuid,
    destination_column_id uuid,
    cause character varying(16) DEFAULT 'MANUAL'::character varying NOT NULL,
    source_event_id uuid,
    comment_id uuid,
    comment_operation character varying(16),
    CONSTRAINT ck_board_audit_action CHECK (((action)::text = ANY ((ARRAY['CREATE'::character varying, 'UPDATE'::character varying, 'ARCHIVE'::character varying, 'RESTORE'::character varying, 'DELETE'::character varying, 'REORDER'::character varying, 'MOVE'::character varying, 'LINK_CREATED'::character varying, 'LINK_DELETED'::character varying])::text[]))),
    CONSTRAINT ck_board_audit_cause_actor CHECK (((((cause)::text = 'MANUAL'::text) AND (actor_id IS NOT NULL) AND (source_event_id IS NULL)) OR (((cause)::text = 'GIT'::text) AND ((action)::text = 'MOVE'::text) AND ((resource_type)::text = 'TASK'::text) AND (actor_id IS NULL) AND (source_event_id IS NOT NULL)))),
    CONSTRAINT ck_board_audit_comment_metadata CHECK ((((comment_id IS NULL) AND (comment_operation IS NULL)) OR ((comment_id IS NOT NULL) AND (comment_operation IS NOT NULL) AND ((comment_operation)::text = ANY ((ARRAY['EDIT'::character varying, 'DELETE'::character varying])::text[])) AND ((resource_type)::text = 'TASK'::text) AND ((action)::text = 'UPDATE'::text)))),
    CONSTRAINT ck_board_audit_resource_type CHECK (((resource_type)::text = ANY ((ARRAY['BOARD'::character varying, 'COLUMN'::character varying, 'TASK'::character varying])::text[]))),
    CONSTRAINT ck_board_audit_task_move_columns CHECK (((((action)::text = 'MOVE'::text) AND ((resource_type)::text = 'TASK'::text) AND (source_column_id IS NOT NULL) AND (destination_column_id IS NOT NULL)) OR (((action)::text <> 'MOVE'::text) AND (source_column_id IS NULL) AND (destination_column_id IS NULL))))
);

CREATE TABLE public.board_automation_executions (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    board_id uuid NOT NULL,
    rule_id uuid,
    trigger_task_id uuid,
    depth integer DEFAULT 0 NOT NULL,
    status character varying(32) NOT NULL,
    reason character varying(255),
    executed_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_board_automation_executions_depth CHECK ((depth >= 0)),
    CONSTRAINT ck_board_automation_executions_status CHECK (((status)::text = ANY ((ARRAY['SUCCEEDED'::character varying, 'FAILED'::character varying, 'SKIPPED_DEPTH_LIMIT'::character varying])::text[])))
);

CREATE TABLE public.board_automation_rules (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    board_id uuid NOT NULL,
    name character varying(120) NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    trigger_type character varying(40) NOT NULL,
    trigger_config_json text DEFAULT '{}'::text NOT NULL,
    action_type character varying(40) NOT NULL,
    action_config_json text DEFAULT '{}'::text NOT NULL,
    created_by uuid NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_board_automation_rules_action_type CHECK (((action_type)::text = ANY ((ARRAY['MOVE_TO_COLUMN'::character varying, 'SET_PRIORITY'::character varying, 'ASSIGN_USER'::character varying, 'ADD_LABEL'::character varying, 'ADD_COMMENT'::character varying])::text[]))),
    CONSTRAINT ck_board_automation_rules_name_nonblank CHECK ((length(btrim((name)::text)) > 0)),
    CONSTRAINT ck_board_automation_rules_trigger_type CHECK (((trigger_type)::text = ANY ((ARRAY['TASK_CREATED'::character varying, 'TASK_MOVED_TO_COLUMN'::character varying, 'TASK_MOVED_TO_CATEGORY'::character varying, 'TASK_PRIORITY_CHANGED'::character varying, 'TASK_ASSIGNED'::character varying, 'CHECKLIST_COMPLETED'::character varying])::text[])))
);

CREATE TABLE public.board_custom_fields (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    board_id uuid NOT NULL,
    name character varying(80) NOT NULL,
    field_type character varying(16) NOT NULL,
    options_json text,
    required boolean DEFAULT false NOT NULL,
    "position" integer DEFAULT 0 NOT NULL,
    created_by uuid NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_board_custom_fields_name_nonblank CHECK ((length(btrim((name)::text)) > 0)),
    CONSTRAINT ck_board_custom_fields_position_nonneg CHECK (("position" >= 0)),
    CONSTRAINT ck_board_custom_fields_select_options CHECK (((((field_type)::text = 'SELECT'::text) AND (options_json IS NOT NULL)) OR (((field_type)::text <> 'SELECT'::text) AND (options_json IS NULL)))),
    CONSTRAINT ck_board_custom_fields_type CHECK (((field_type)::text = ANY ((ARRAY['TEXT'::character varying, 'NUMBER'::character varying, 'SELECT'::character varying, 'DATE'::character varying])::text[])))
);

CREATE TABLE public.board_draft_save_receipts (
    workspace_id uuid NOT NULL,
    actor_id uuid NOT NULL,
    idempotency_key uuid NOT NULL,
    request_fingerprint character varying(64) NOT NULL,
    board_id uuid NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    expires_at timestamp with time zone NOT NULL
);

CREATE TABLE public.board_filter_presets (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    board_id uuid NOT NULL,
    owner_user_id uuid NOT NULL,
    scope character varying(16) NOT NULL,
    name character varying(80) NOT NULL,
    criteria_json text NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_board_filter_presets_name_nonblank CHECK ((length(btrim((name)::text)) > 0)),
    CONSTRAINT ck_board_filter_presets_scope CHECK (((scope)::text = ANY ((ARRAY['USER'::character varying, 'BOARD'::character varying])::text[])))
);

CREATE TABLE public.board_git_event_receipts (
    event_id uuid NOT NULL,
    task_id uuid NOT NULL,
    repository_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    event_type character varying(32) NOT NULL,
    fingerprint character varying(64) NOT NULL,
    outcome character varying(32) NOT NULL,
    received_at timestamp with time zone NOT NULL,
    processed_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT board_git_event_receipts_event_type_check CHECK (((event_type)::text = ANY ((ARRAY['git.commit_linked'::character varying, 'git.pr_opened'::character varying, 'git.pr_merged'::character varying])::text[]))),
    CONSTRAINT board_git_event_receipts_outcome_check CHECK (((outcome)::text = ANY ((ARRAY['APPLIED'::character varying, 'NOOP'::character varying, 'STALE_MANUAL'::character varying, 'ARCHIVED'::character varying, 'SKIPPED_TARGET_MISSING'::character varying, 'SKIPPED_TARGET_AMBIGUOUS'::character varying])::text[])))
);

CREATE TABLE public.board_recurring_task_runs (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    recurring_task_id uuid NOT NULL,
    scheduled_for timestamp with time zone NOT NULL,
    task_id uuid,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);

CREATE TABLE public.board_recurring_tasks (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    board_id uuid NOT NULL,
    column_id uuid NOT NULL,
    template_id uuid,
    title character varying(255) NOT NULL,
    description text,
    priority character varying(20) DEFAULT 'MEDIUM'::character varying NOT NULL,
    issue_type character varying(20) DEFAULT 'TASK'::character varying NOT NULL,
    story_points integer,
    assignee_id uuid,
    cadence character varying(20) NOT NULL,
    interval_value integer DEFAULT 1 NOT NULL,
    day_of_week integer,
    day_of_month integer,
    next_run_at timestamp with time zone NOT NULL,
    last_run_at timestamp with time zone,
    enabled boolean DEFAULT true NOT NULL,
    created_by uuid NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_board_recurring_tasks_cadence CHECK (((cadence)::text = ANY ((ARRAY['DAILY'::character varying, 'WEEKLY'::character varying, 'MONTHLY'::character varying])::text[]))),
    CONSTRAINT ck_board_recurring_tasks_day_of_month CHECK (((((cadence)::text = 'MONTHLY'::text) AND (day_of_month IS NOT NULL) AND ((day_of_month >= 1) AND (day_of_month <= 28))) OR (((cadence)::text <> 'MONTHLY'::text) AND (day_of_month IS NULL)))),
    CONSTRAINT ck_board_recurring_tasks_day_of_week CHECK (((((cadence)::text = 'WEEKLY'::text) AND (day_of_week IS NOT NULL) AND ((day_of_week >= 1) AND (day_of_week <= 7))) OR (((cadence)::text <> 'WEEKLY'::text) AND (day_of_week IS NULL)))),
    CONSTRAINT ck_board_recurring_tasks_interval CHECK (((((cadence)::text = 'DAILY'::text) AND ((interval_value >= 1) AND (interval_value <= 30))) OR (((cadence)::text = ANY ((ARRAY['WEEKLY'::character varying, 'MONTHLY'::character varying])::text[])) AND ((interval_value >= 1) AND (interval_value <= 12))))),
    CONSTRAINT ck_board_recurring_tasks_issue_type CHECK (((issue_type)::text = ANY ((ARRAY['TASK'::character varying, 'BUG'::character varying, 'FEATURE'::character varying, 'CHORE'::character varying])::text[]))),
    CONSTRAINT ck_board_recurring_tasks_priority CHECK (((priority)::text = ANY ((ARRAY['LOW'::character varying, 'MEDIUM'::character varying, 'HIGH'::character varying, 'URGENT'::character varying])::text[]))),
    CONSTRAINT ck_board_recurring_tasks_story_points CHECK (((story_points IS NULL) OR (story_points = ANY (ARRAY[1, 2, 3, 5, 8, 13, 21])))),
    CONSTRAINT ck_board_recurring_tasks_title_nonblank CHECK ((length(btrim((title)::text)) > 0))
);

CREATE TABLE public.board_task_key_counters (
    workspace_id uuid NOT NULL,
    last_number integer NOT NULL,
    CONSTRAINT board_task_key_counters_last_number_check CHECK (((last_number >= 1) AND (last_number <= 9999)))
);

CREATE TABLE public.board_task_templates (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    board_id uuid NOT NULL,
    name character varying(120) NOT NULL,
    description_template text,
    default_issue_type character varying(20) DEFAULT 'TASK'::character varying NOT NULL,
    default_priority character varying(20) DEFAULT 'MEDIUM'::character varying NOT NULL,
    default_story_points integer,
    checklist_items_json text DEFAULT '[]'::text NOT NULL,
    built_in_key character varying(32),
    created_by uuid NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_board_task_templates_built_in_key CHECK (((built_in_key IS NULL) OR ((built_in_key)::text = ANY ((ARRAY['BUG'::character varying, 'FEATURE'::character varying])::text[])))),
    CONSTRAINT ck_board_task_templates_issue_type CHECK (((default_issue_type)::text = ANY ((ARRAY['TASK'::character varying, 'BUG'::character varying, 'FEATURE'::character varying, 'CHORE'::character varying])::text[]))),
    CONSTRAINT ck_board_task_templates_name_nonblank CHECK ((length(btrim((name)::text)) > 0)),
    CONSTRAINT ck_board_task_templates_priority CHECK (((default_priority)::text = ANY ((ARRAY['LOW'::character varying, 'MEDIUM'::character varying, 'HIGH'::character varying, 'URGENT'::character varying])::text[]))),
    CONSTRAINT ck_board_task_templates_story_points CHECK (((default_story_points IS NULL) OR (default_story_points = ANY (ARRAY[1, 2, 3, 5, 8, 13, 21]))))
);

CREATE TABLE public.boards (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    workspace_id uuid NOT NULL,
    name character varying(255) NOT NULL,
    description text,
    is_archived boolean DEFAULT false NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);

CREATE TABLE public.columns (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    board_id uuid NOT NULL,
    name character varying(100) NOT NULL,
    "position" integer NOT NULL,
    status_category character varying(50) NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    wip_limit integer,
    CONSTRAINT ck_columns_position_non_negative CHECK (("position" >= 0)),
    CONSTRAINT ck_columns_status_category CHECK (((status_category)::text = ANY ((ARRAY['TODO'::character varying, 'IN_PROGRESS'::character varying, 'IN_REVIEW'::character varying, 'DONE'::character varying])::text[]))),
    CONSTRAINT ck_columns_wip_limit CHECK (((wip_limit IS NULL) OR ((wip_limit >= 1) AND (wip_limit <= 500))))
);

CREATE TABLE public.sprints (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    board_id uuid NOT NULL,
    name character varying(120) NOT NULL,
    goal text,
    status character varying(20) DEFAULT 'PLANNED'::character varying NOT NULL,
    start_date date,
    end_date date,
    started_at timestamp with time zone,
    completed_at timestamp with time zone,
    created_by uuid,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_sprints_date_range CHECK (((start_date IS NULL) OR (end_date IS NULL) OR (end_date >= start_date))),
    CONSTRAINT ck_sprints_name_nonblank CHECK ((length(btrim((name)::text)) > 0)),
    CONSTRAINT ck_sprints_status CHECK (((status)::text = ANY ((ARRAY['PLANNED'::character varying, 'ACTIVE'::character varying, 'COMPLETED'::character varying])::text[])))
);

CREATE TABLE public.task_assignees (
    task_id uuid NOT NULL,
    user_id uuid NOT NULL,
    "position" integer DEFAULT 0 NOT NULL,
    assigned_at timestamp with time zone DEFAULT now() NOT NULL
);

CREATE TABLE public.task_attachments (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    object_key character varying(512) NOT NULL,
    original_filename character varying(255) NOT NULL,
    content_type character varying(127) NOT NULL,
    byte_size bigint NOT NULL,
    status character varying(20) NOT NULL,
    uploader_id uuid NOT NULL,
    expires_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_task_attachments_size CHECK ((byte_size > 0)),
    CONSTRAINT ck_task_attachments_status CHECK (((status)::text = ANY ((ARRAY['PENDING'::character varying, 'READY'::character varying])::text[])))
);

CREATE TABLE public.task_checklist_items (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid NOT NULL,
    title character varying(255) NOT NULL,
    is_completed boolean DEFAULT false NOT NULL,
    "position" integer NOT NULL,
    created_by uuid,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_task_checklist_position_non_negative CHECK (("position" >= 0)),
    CONSTRAINT ck_task_checklist_title_nonblank CHECK ((length(btrim((title)::text)) > 0))
);

CREATE TABLE public.task_comment_mentions (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    comment_id uuid NOT NULL,
    user_id uuid NOT NULL,
    start_offset integer NOT NULL,
    end_offset integer NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_task_comment_mentions_offsets CHECK (((start_offset >= 0) AND (end_offset > start_offset)))
);

CREATE TABLE public.task_comment_reactions (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    comment_id uuid NOT NULL,
    user_id uuid NOT NULL,
    emoji character varying(32) NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_task_comment_reactions_emoji CHECK (((emoji)::text = ANY ((ARRAY['THUMBS_UP'::character varying, 'HEART'::character varying, 'LAUGH'::character varying, 'HOORAY'::character varying, 'ROCKET'::character varying, 'EYES'::character varying])::text[])))
);

CREATE TABLE public.task_comments (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid NOT NULL,
    author_id uuid NOT NULL,
    content text NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    edited_at timestamp with time zone,
    version bigint DEFAULT 0 NOT NULL,
    CONSTRAINT ck_task_comments_version CHECK ((version >= 0))
);

CREATE TABLE public.task_custom_field_values (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid NOT NULL,
    field_id uuid NOT NULL,
    text_value character varying(500),
    number_value numeric(18,4),
    select_value character varying(100),
    date_value date,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_task_custom_field_values_single_typed_column CHECK (((((
CASE
    WHEN (text_value IS NOT NULL) THEN 1
    ELSE 0
END +
CASE
    WHEN (number_value IS NOT NULL) THEN 1
    ELSE 0
END) +
CASE
    WHEN (select_value IS NOT NULL) THEN 1
    ELSE 0
END) +
CASE
    WHEN (date_value IS NOT NULL) THEN 1
    ELSE 0
END) = 1))
);

CREATE TABLE public.task_links (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    board_id uuid NOT NULL,
    blocker_task_id uuid NOT NULL,
    blocked_task_id uuid NOT NULL,
    created_by uuid,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_task_links_no_self CHECK ((blocker_task_id <> blocked_task_id))
);

CREATE TABLE public.task_status_transitions (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    board_id uuid NOT NULL,
    task_id uuid NOT NULL,
    from_category character varying(50),
    to_category character varying(50) NOT NULL,
    occurred_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_task_status_transitions_from_category CHECK (((from_category IS NULL) OR ((from_category)::text = ANY ((ARRAY['TODO'::character varying, 'IN_PROGRESS'::character varying, 'IN_REVIEW'::character varying, 'DONE'::character varying])::text[])))),
    CONSTRAINT ck_task_status_transitions_to_category CHECK (((to_category)::text = ANY ((ARRAY['TODO'::character varying, 'IN_PROGRESS'::character varying, 'IN_REVIEW'::character varying, 'DONE'::character varying])::text[])))
);

CREATE TABLE public.task_tag_mappings (
    task_id uuid NOT NULL,
    tag_id uuid NOT NULL
);

CREATE TABLE public.task_tags (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    board_id uuid NOT NULL,
    name character varying(50) NOT NULL,
    color character varying(20) NOT NULL,
    CONSTRAINT ck_task_tags_color_hex CHECK (((color)::text ~ '^#[0-9A-Fa-f]{6}$'::text)),
    CONSTRAINT ck_task_tags_name_trimmed CHECK ((((name)::text = btrim((name)::text)) AND (btrim((name)::text) <> ''::text)))
);

CREATE TABLE public.task_watchers (
    task_id uuid NOT NULL,
    user_id uuid NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);

CREATE TABLE public.tasks (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    column_id uuid NOT NULL,
    title character varying(255) NOT NULL,
    description text,
    "position" integer NOT NULL,
    priority character varying(50) DEFAULT 'MEDIUM'::character varying NOT NULL,
    assignee_id uuid,
    due_date timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    version bigint DEFAULT 0 NOT NULL,
    key_workspace_id uuid NOT NULL,
    task_number integer NOT NULL,
    last_manual_status_changed_at timestamp with time zone,
    is_archived boolean DEFAULT false NOT NULL,
    archived_at timestamp with time zone,
    archived_by uuid,
    issue_type character varying(20) DEFAULT 'TASK'::character varying NOT NULL,
    story_points integer,
    sprint_id uuid,
    backlog_rank character varying(64) COLLATE pg_catalog."C",
    start_date timestamp with time zone,
    CONSTRAINT ck_tasks_archive_metadata CHECK (((is_archived AND (archived_at IS NOT NULL)) OR ((NOT is_archived) AND (archived_at IS NULL) AND (archived_by IS NULL)))),
    CONSTRAINT ck_tasks_backlog_rank_format CHECK (((backlog_rank IS NULL) OR (((length((backlog_rank)::text) >= 1) AND (length((backlog_rank)::text) <= 64)) AND ((backlog_rank)::text ~ '^[0-9a-z]+$'::text)))),
    CONSTRAINT ck_tasks_issue_type CHECK (((issue_type)::text = ANY ((ARRAY['TASK'::character varying, 'BUG'::character varying, 'FEATURE'::character varying, 'CHORE'::character varying])::text[]))),
    CONSTRAINT ck_tasks_number CHECK (((task_number >= 1) AND (task_number <= 9999))),
    CONSTRAINT ck_tasks_position_non_negative CHECK (("position" >= 0)),
    CONSTRAINT ck_tasks_priority CHECK (((priority)::text = ANY ((ARRAY['LOW'::character varying, 'MEDIUM'::character varying, 'HIGH'::character varying, 'URGENT'::character varying])::text[]))),
    CONSTRAINT ck_tasks_schedule_range CHECK (((start_date IS NULL) OR (due_date IS NULL) OR (start_date <= due_date))),
    CONSTRAINT ck_tasks_story_points CHECK (((story_points IS NULL) OR (story_points = ANY (ARRAY[1, 2, 3, 5, 8, 13, 21]))))
);

ALTER TABLE ONLY public.attachment_deletion_outbox
    ADD CONSTRAINT attachment_deletion_outbox_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.board_account_cleanup_jobs
    ADD CONSTRAINT board_account_cleanup_jobs_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.board_audit_events
    ADD CONSTRAINT board_audit_events_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.board_automation_executions
    ADD CONSTRAINT board_automation_executions_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.board_automation_rules
    ADD CONSTRAINT board_automation_rules_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.board_custom_fields
    ADD CONSTRAINT board_custom_fields_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.board_draft_save_receipts
    ADD CONSTRAINT board_draft_save_receipts_pkey PRIMARY KEY (workspace_id, actor_id, idempotency_key);

ALTER TABLE ONLY public.board_filter_presets
    ADD CONSTRAINT board_filter_presets_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.board_git_event_receipts
    ADD CONSTRAINT board_git_event_receipts_pkey PRIMARY KEY (event_id);

ALTER TABLE ONLY public.board_recurring_task_runs
    ADD CONSTRAINT board_recurring_task_runs_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.board_recurring_tasks
    ADD CONSTRAINT board_recurring_tasks_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.board_task_key_counters
    ADD CONSTRAINT board_task_key_counters_pkey PRIMARY KEY (workspace_id);

ALTER TABLE ONLY public.board_task_templates
    ADD CONSTRAINT board_task_templates_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.boards
    ADD CONSTRAINT boards_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.columns
    ADD CONSTRAINT columns_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.task_tag_mappings
    ADD CONSTRAINT pk_task_tag_mappings PRIMARY KEY (task_id, tag_id);

ALTER TABLE ONLY public.task_watchers
    ADD CONSTRAINT pk_task_watchers PRIMARY KEY (task_id, user_id);

ALTER TABLE ONLY public.sprints
    ADD CONSTRAINT sprints_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.task_assignees
    ADD CONSTRAINT task_assignees_pkey PRIMARY KEY (task_id, user_id);

ALTER TABLE ONLY public.task_attachments
    ADD CONSTRAINT task_attachments_object_key_key UNIQUE (object_key);

ALTER TABLE ONLY public.task_attachments
    ADD CONSTRAINT task_attachments_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.task_checklist_items
    ADD CONSTRAINT task_checklist_items_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.task_comment_mentions
    ADD CONSTRAINT task_comment_mentions_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.task_comment_reactions
    ADD CONSTRAINT task_comment_reactions_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.task_comments
    ADD CONSTRAINT task_comments_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.task_custom_field_values
    ADD CONSTRAINT task_custom_field_values_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.task_links
    ADD CONSTRAINT task_links_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.task_status_transitions
    ADD CONSTRAINT task_status_transitions_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.task_tags
    ADD CONSTRAINT task_tags_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.tasks
    ADD CONSTRAINT tasks_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.board_account_cleanup_jobs
    ADD CONSTRAINT uq_board_account_cleanup_jobs_subject UNIQUE (kind, subject_id);

ALTER TABLE ONLY public.board_recurring_task_runs
    ADD CONSTRAINT uq_recurring_task_run UNIQUE (recurring_task_id, scheduled_for);

ALTER TABLE ONLY public.task_comment_mentions
    ADD CONSTRAINT uq_task_comment_mentions_comment_user UNIQUE (comment_id, user_id);

ALTER TABLE ONLY public.task_comment_reactions
    ADD CONSTRAINT uq_task_comment_reaction UNIQUE (comment_id, user_id, emoji);

ALTER TABLE ONLY public.task_custom_field_values
    ADD CONSTRAINT uq_task_custom_field_value UNIQUE (task_id, field_id);

ALTER TABLE ONLY public.task_links
    ADD CONSTRAINT uq_task_links_edge UNIQUE (blocker_task_id, blocked_task_id);

ALTER TABLE ONLY public.tasks
    ADD CONSTRAINT uq_tasks_workspace_number UNIQUE (key_workspace_id, task_number);

CREATE INDEX idx_attachment_deletion_outbox_due ON public.attachment_deletion_outbox USING btree (next_attempt_at, created_at);

CREATE INDEX idx_board_account_cleanup_jobs_due ON public.board_account_cleanup_jobs USING btree (next_attempt_at);

CREATE INDEX idx_board_audit_resource_created ON public.board_audit_events USING btree (resource_type, resource_id, created_at DESC);

CREATE INDEX idx_board_audit_workspace_created ON public.board_audit_events USING btree (workspace_id, created_at DESC);

CREATE INDEX idx_board_audit_workspace_created_id ON public.board_audit_events USING btree (workspace_id, created_at DESC, id DESC);

CREATE INDEX idx_board_automation_executions_board_executed ON public.board_automation_executions USING btree (board_id, executed_at DESC, id DESC);

CREATE INDEX idx_board_automation_executions_rule ON public.board_automation_executions USING btree (rule_id) WHERE (rule_id IS NOT NULL);

CREATE INDEX idx_board_automation_executions_task ON public.board_automation_executions USING btree (trigger_task_id) WHERE (trigger_task_id IS NOT NULL);

CREATE INDEX idx_board_automation_rules_board_created ON public.board_automation_rules USING btree (board_id, created_at, id);

CREATE INDEX idx_board_automation_rules_board_enabled_trigger ON public.board_automation_rules USING btree (board_id, trigger_type) WHERE (enabled = true);

CREATE INDEX idx_board_automation_rules_created_by ON public.board_automation_rules USING btree (created_by);

CREATE INDEX idx_board_custom_fields_board_position ON public.board_custom_fields USING btree (board_id, "position", id);

CREATE INDEX idx_board_custom_fields_created_by ON public.board_custom_fields USING btree (created_by);

CREATE INDEX idx_board_draft_save_receipts_board ON public.board_draft_save_receipts USING btree (board_id);

CREATE INDEX idx_board_draft_save_receipts_expires ON public.board_draft_save_receipts USING btree (expires_at);

CREATE INDEX idx_board_filter_presets_board_scope_owner ON public.board_filter_presets USING btree (board_id, scope, owner_user_id);

CREATE INDEX idx_board_filter_presets_owner ON public.board_filter_presets USING btree (owner_user_id);

CREATE INDEX idx_board_git_receipt_task ON public.board_git_event_receipts USING btree (task_id);

CREATE INDEX idx_board_recurring_task_runs_schedule_created ON public.board_recurring_task_runs USING btree (recurring_task_id, created_at DESC, id DESC);

CREATE INDEX idx_board_recurring_task_runs_task ON public.board_recurring_task_runs USING btree (task_id) WHERE (task_id IS NOT NULL);

CREATE INDEX idx_board_recurring_tasks_assignee ON public.board_recurring_tasks USING btree (assignee_id) WHERE (assignee_id IS NOT NULL);

CREATE INDEX idx_board_recurring_tasks_board_created ON public.board_recurring_tasks USING btree (board_id, created_at, id);

CREATE INDEX idx_board_recurring_tasks_created_by ON public.board_recurring_tasks USING btree (created_by);

CREATE INDEX idx_board_recurring_tasks_due ON public.board_recurring_tasks USING btree (next_run_at, id) WHERE (enabled = true);

CREATE INDEX idx_board_task_templates_board_created ON public.board_task_templates USING btree (board_id, created_at, id);

CREATE INDEX idx_board_task_templates_created_by ON public.board_task_templates USING btree (created_by);

CREATE INDEX idx_boards_workspace ON public.boards USING btree (workspace_id);

CREATE INDEX idx_columns_board_position ON public.columns USING btree (board_id, "position");

CREATE INDEX idx_sprints_board_status_created ON public.sprints USING btree (board_id, status, created_at, id);

CREATE INDEX idx_sprints_created_by ON public.sprints USING btree (created_by) WHERE (created_by IS NOT NULL);

CREATE INDEX idx_tag_mappings_tag ON public.task_tag_mappings USING btree (tag_id);

CREATE INDEX idx_task_assignees_user_id ON public.task_assignees USING btree (user_id);

CREATE INDEX idx_task_attachments_pending_expires ON public.task_attachments USING btree (status, expires_at) WHERE ((status)::text = 'PENDING'::text);

CREATE INDEX idx_task_attachments_task_status_created ON public.task_attachments USING btree (task_id, status, created_at, id);

CREATE INDEX idx_task_attachments_workspace_status ON public.task_attachments USING btree (workspace_id, status);

CREATE INDEX idx_task_checklist_items_task_position ON public.task_checklist_items USING btree (task_id, "position");

CREATE INDEX idx_task_comment_mentions_comment ON public.task_comment_mentions USING btree (comment_id);

CREATE INDEX idx_task_comment_mentions_user ON public.task_comment_mentions USING btree (user_id);

CREATE INDEX idx_task_comment_reactions_comment_emoji ON public.task_comment_reactions USING btree (comment_id, emoji);

CREATE INDEX idx_task_comment_reactions_user ON public.task_comment_reactions USING btree (user_id);

CREATE INDEX idx_task_comments_task_created ON public.task_comments USING btree (task_id, created_at);

CREATE INDEX idx_task_custom_field_values_field ON public.task_custom_field_values USING btree (field_id);

CREATE INDEX idx_task_custom_field_values_task ON public.task_custom_field_values USING btree (task_id);

CREATE INDEX idx_task_links_blocked ON public.task_links USING btree (blocked_task_id);

CREATE INDEX idx_task_links_blocker ON public.task_links USING btree (blocker_task_id);

CREATE INDEX idx_task_links_board ON public.task_links USING btree (board_id);

CREATE INDEX idx_task_links_created_by ON public.task_links USING btree (created_by) WHERE (created_by IS NOT NULL);

CREATE INDEX idx_task_status_transitions_board_occurred ON public.task_status_transitions USING btree (board_id, occurred_at, id);

CREATE INDEX idx_task_status_transitions_task_occurred ON public.task_status_transitions USING btree (task_id, occurred_at, id);

CREATE INDEX idx_task_tags_board ON public.task_tags USING btree (board_id);

CREATE INDEX idx_task_watchers_user ON public.task_watchers USING btree (user_id);

CREATE INDEX idx_tasks_active_assignee_due ON public.tasks USING btree (assignee_id, due_date, id) WHERE ((is_archived = false) AND (assignee_id IS NOT NULL));

CREATE INDEX idx_tasks_archived_by ON public.tasks USING btree (archived_by) WHERE (archived_by IS NOT NULL);

CREATE INDEX idx_tasks_archived_list ON public.tasks USING btree (column_id, archived_at DESC, id) WHERE is_archived;

CREATE INDEX idx_tasks_assignee ON public.tasks USING btree (assignee_id);

CREATE INDEX idx_tasks_backlog_rank ON public.tasks USING btree (backlog_rank) WHERE ((sprint_id IS NULL) AND (NOT is_archived));

CREATE INDEX idx_tasks_column_position ON public.tasks USING btree (column_id, "position");

CREATE INDEX idx_tasks_description_trgm_active ON public.tasks USING gin (lower(description) public.gin_trgm_ops) WHERE (is_archived = false);

CREATE INDEX idx_tasks_due_date ON public.tasks USING btree (due_date);

CREATE INDEX idx_tasks_schedule_dates ON public.tasks USING btree (column_id, start_date, due_date) WHERE ((is_archived = false) AND ((start_date IS NOT NULL) OR (due_date IS NOT NULL)));

CREATE INDEX idx_tasks_sprint_archived ON public.tasks USING btree (sprint_id, is_archived) WHERE (sprint_id IS NOT NULL);

CREATE INDEX idx_tasks_title_trgm_active ON public.tasks USING gin (lower((title)::text) public.gin_trgm_ops) WHERE (is_archived = false);

CREATE UNIQUE INDEX uq_board_custom_fields_board_name ON public.board_custom_fields USING btree (board_id, lower((name)::text));

CREATE UNIQUE INDEX uq_board_filter_presets_board ON public.board_filter_presets USING btree (board_id, lower((name)::text)) WHERE ((scope)::text = 'BOARD'::text);

CREATE UNIQUE INDEX uq_board_filter_presets_user ON public.board_filter_presets USING btree (board_id, owner_user_id, lower((name)::text)) WHERE ((scope)::text = 'USER'::text);

CREATE UNIQUE INDEX uq_board_task_templates_board_builtin ON public.board_task_templates USING btree (board_id, built_in_key) WHERE (built_in_key IS NOT NULL);

CREATE UNIQUE INDEX uq_board_task_templates_board_name ON public.board_task_templates USING btree (board_id, lower(btrim((name)::text)));

CREATE UNIQUE INDEX uq_sprints_one_active_per_board ON public.sprints USING btree (board_id) WHERE ((status)::text = 'ACTIVE'::text);

CREATE UNIQUE INDEX uq_task_tags_board_lower_name ON public.task_tags USING btree (board_id, lower((name)::text));

CREATE TRIGGER board_key_parent BEFORE UPDATE OF workspace_id ON public.boards FOR EACH ROW EXECUTE FUNCTION public.board_guard_key_parent();

CREATE TRIGGER board_task_key BEFORE INSERT OR UPDATE ON public.tasks FOR EACH ROW EXECUTE FUNCTION public.board_assign_task_key();

CREATE TRIGGER column_key_parent BEFORE UPDATE OF board_id ON public.columns FOR EACH ROW EXECUTE FUNCTION public.board_guard_key_parent();

ALTER TABLE ONLY public.board_draft_save_receipts
    ADD CONSTRAINT board_draft_save_receipts_board_id_fkey FOREIGN KEY (board_id) REFERENCES public.boards(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.board_filter_presets
    ADD CONSTRAINT board_filter_presets_board_id_fkey FOREIGN KEY (board_id) REFERENCES public.boards(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.board_git_event_receipts
    ADD CONSTRAINT board_git_event_receipts_task_id_fkey FOREIGN KEY (task_id) REFERENCES public.tasks(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.board_automation_executions
    ADD CONSTRAINT fk_board_automation_executions_board FOREIGN KEY (board_id) REFERENCES public.boards(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.board_automation_executions
    ADD CONSTRAINT fk_board_automation_executions_rule FOREIGN KEY (rule_id) REFERENCES public.board_automation_rules(id) ON DELETE SET NULL;

ALTER TABLE ONLY public.board_automation_executions
    ADD CONSTRAINT fk_board_automation_executions_task FOREIGN KEY (trigger_task_id) REFERENCES public.tasks(id) ON DELETE SET NULL;

ALTER TABLE ONLY public.board_automation_rules
    ADD CONSTRAINT fk_board_automation_rules_board FOREIGN KEY (board_id) REFERENCES public.boards(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.board_custom_fields
    ADD CONSTRAINT fk_board_custom_fields_board FOREIGN KEY (board_id) REFERENCES public.boards(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.board_recurring_task_runs
    ADD CONSTRAINT fk_board_recurring_task_runs_schedule FOREIGN KEY (recurring_task_id) REFERENCES public.board_recurring_tasks(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.board_recurring_task_runs
    ADD CONSTRAINT fk_board_recurring_task_runs_task FOREIGN KEY (task_id) REFERENCES public.tasks(id) ON DELETE SET NULL;

ALTER TABLE ONLY public.board_recurring_tasks
    ADD CONSTRAINT fk_board_recurring_tasks_board FOREIGN KEY (board_id) REFERENCES public.boards(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.board_recurring_tasks
    ADD CONSTRAINT fk_board_recurring_tasks_column FOREIGN KEY (column_id) REFERENCES public.columns(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.board_recurring_tasks
    ADD CONSTRAINT fk_board_recurring_tasks_template FOREIGN KEY (template_id) REFERENCES public.board_task_templates(id) ON DELETE SET NULL;

ALTER TABLE ONLY public.board_task_templates
    ADD CONSTRAINT fk_board_task_templates_board FOREIGN KEY (board_id) REFERENCES public.boards(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.columns
    ADD CONSTRAINT fk_columns_board FOREIGN KEY (board_id) REFERENCES public.boards(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.sprints
    ADD CONSTRAINT fk_sprints_board FOREIGN KEY (board_id) REFERENCES public.boards(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task_attachments
    ADD CONSTRAINT fk_task_attachments_task FOREIGN KEY (task_id) REFERENCES public.tasks(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task_checklist_items
    ADD CONSTRAINT fk_task_checklist_items_task FOREIGN KEY (task_id) REFERENCES public.tasks(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task_comment_mentions
    ADD CONSTRAINT fk_task_comment_mentions_comment FOREIGN KEY (comment_id) REFERENCES public.task_comments(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task_comment_reactions
    ADD CONSTRAINT fk_task_comment_reactions_comment FOREIGN KEY (comment_id) REFERENCES public.task_comments(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task_comments
    ADD CONSTRAINT fk_task_comments_task FOREIGN KEY (task_id) REFERENCES public.tasks(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task_custom_field_values
    ADD CONSTRAINT fk_task_custom_field_values_field FOREIGN KEY (field_id) REFERENCES public.board_custom_fields(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task_custom_field_values
    ADD CONSTRAINT fk_task_custom_field_values_task FOREIGN KEY (task_id) REFERENCES public.tasks(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task_links
    ADD CONSTRAINT fk_task_links_blocked_task FOREIGN KEY (blocked_task_id) REFERENCES public.tasks(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task_links
    ADD CONSTRAINT fk_task_links_blocker_task FOREIGN KEY (blocker_task_id) REFERENCES public.tasks(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task_links
    ADD CONSTRAINT fk_task_links_board FOREIGN KEY (board_id) REFERENCES public.boards(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task_status_transitions
    ADD CONSTRAINT fk_task_status_transitions_board FOREIGN KEY (board_id) REFERENCES public.boards(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task_status_transitions
    ADD CONSTRAINT fk_task_status_transitions_task FOREIGN KEY (task_id) REFERENCES public.tasks(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task_tag_mappings
    ADD CONSTRAINT fk_task_tag_mappings_tag FOREIGN KEY (tag_id) REFERENCES public.task_tags(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task_tag_mappings
    ADD CONSTRAINT fk_task_tag_mappings_task FOREIGN KEY (task_id) REFERENCES public.tasks(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task_tags
    ADD CONSTRAINT fk_task_tags_board FOREIGN KEY (board_id) REFERENCES public.boards(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.task_watchers
    ADD CONSTRAINT fk_task_watchers_task FOREIGN KEY (task_id) REFERENCES public.tasks(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.tasks
    ADD CONSTRAINT fk_tasks_column FOREIGN KEY (column_id) REFERENCES public.columns(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.tasks
    ADD CONSTRAINT fk_tasks_sprint FOREIGN KEY (sprint_id) REFERENCES public.sprints(id) ON DELETE SET NULL;

ALTER TABLE ONLY public.task_assignees
    ADD CONSTRAINT task_assignees_task_id_fkey FOREIGN KEY (task_id) REFERENCES public.tasks(id) ON DELETE CASCADE;
