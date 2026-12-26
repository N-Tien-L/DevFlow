-- Fresh PostgreSQL 17 schema. Domain objects stay separate from Flyway metadata.
SET LOCAL search_path TO public;


CREATE TABLE public.chat_webhook_deliveries (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    destination_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    event_id uuid NOT NULL,
    event_type text NOT NULL,
    task_id uuid,
    correlation_id uuid NOT NULL,
    payload text NOT NULL,
    status text DEFAULT 'PENDING'::text NOT NULL,
    attempts integer DEFAULT 0 NOT NULL,
    next_attempt_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    claim_token uuid,
    lease_until timestamp with time zone,
    last_outcome text,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    finished_at timestamp with time zone,
    CONSTRAINT chat_webhook_deliveries_attempts_check CHECK ((attempts >= 0)),
    CONSTRAINT chat_webhook_deliveries_event_type_check CHECK ((event_type = ANY (ARRAY['ci.task_failed'::text, 'git.pr_opened'::text, 'git.pr_merged'::text, 'risk.deadline_flagged'::text, 'test'::text]))),
    CONSTRAINT chat_webhook_deliveries_payload_check CHECK ((char_length(payload) <= 16384)),
    CONSTRAINT chat_webhook_deliveries_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'PROCESSING'::text, 'SENT'::text, 'FAILED'::text, 'CANCELLED'::text])))
);

CREATE TABLE public.chat_webhook_destination_events (
    destination_id uuid NOT NULL,
    event_type text NOT NULL,
    CONSTRAINT chat_webhook_destination_events_event_type_check CHECK ((event_type = ANY (ARRAY['CI_FAILURE'::text, 'PR_OPENED'::text, 'PR_MERGED'::text, 'DEADLINE_RISK'::text])))
);

CREATE TABLE public.chat_webhook_destinations (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    workspace_id uuid NOT NULL,
    label character varying(80) NOT NULL,
    platform text NOT NULL,
    url_ciphertext text NOT NULL,
    masked_url character varying(255) NOT NULL,
    host character varying(253) NOT NULL,
    url_key_version integer DEFAULT 1 NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    created_by uuid NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    version bigint DEFAULT 0 NOT NULL,
    CONSTRAINT chat_webhook_destinations_label_check CHECK (((char_length(TRIM(BOTH FROM label)) >= 1) AND (char_length(TRIM(BOTH FROM label)) <= 80))),
    CONSTRAINT chat_webhook_destinations_platform_check CHECK ((platform = ANY (ARRAY['SLACK'::text, 'DISCORD'::text, 'TEAMS'::text]))),
    CONSTRAINT chat_webhook_destinations_url_key_version_check CHECK ((url_key_version >= 1)),
    CONSTRAINT chat_webhook_destinations_version_check CHECK ((version >= 0))
);

CREATE TABLE public.notification_channels (
    user_id uuid NOT NULL,
    category text NOT NULL,
    in_app boolean DEFAULT true NOT NULL,
    email_mode text DEFAULT 'OFF'::text NOT NULL,
    CONSTRAINT notification_channels_category_check CHECK ((category = ANY (ARRAY['ASSIGNMENT'::text, 'COMMENT'::text, 'MENTION'::text, 'CI_FAILURE'::text, 'DEADLINE_RISK'::text]))),
    CONSTRAINT notification_channels_email_mode_check CHECK ((email_mode = ANY (ARRAY['OFF'::text, 'IMMEDIATE'::text, 'DAILY'::text])))
);

CREATE TABLE public.notification_device_tokens (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    token character varying(255) NOT NULL,
    platform character varying(16) NOT NULL,
    device_name character varying(120) DEFAULT 'Mobile device'::character varying NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    last_seen_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    revoked_at timestamp with time zone,
    CONSTRAINT ck_notification_device_tokens_platform CHECK (((platform)::text = ANY ((ARRAY['IOS'::character varying, 'ANDROID'::character varying])::text[])))
);

CREATE TABLE public.notification_digest_runs (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    recipient_id uuid NOT NULL,
    local_date date NOT NULL,
    zone_id character varying(100) NOT NULL,
    cutoff_at timestamp with time zone NOT NULL,
    correlation_id uuid NOT NULL,
    status text DEFAULT 'PENDING'::text NOT NULL,
    attempts integer DEFAULT 0 NOT NULL,
    next_attempt_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    claim_token uuid,
    lease_until timestamp with time zone,
    CONSTRAINT notification_digest_runs_attempts_check CHECK ((attempts >= 0)),
    CONSTRAINT notification_digest_runs_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'PROCESSING'::text, 'SENT'::text, 'CANCELLED'::text, 'FAILED'::text])))
);

CREATE TABLE public.notification_email_outbox (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    event_id uuid NOT NULL,
    recipient_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    board_id uuid NOT NULL,
    task_id uuid NOT NULL,
    category text NOT NULL,
    mode text NOT NULL,
    occurred_at timestamp with time zone NOT NULL,
    received_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    digest_run_id uuid,
    correlation_id uuid NOT NULL,
    status text DEFAULT 'PENDING'::text NOT NULL,
    attempts integer DEFAULT 0 NOT NULL,
    next_attempt_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    claim_token uuid,
    lease_until timestamp with time zone,
    CONSTRAINT notification_email_outbox_attempts_check CHECK ((attempts >= 0)),
    CONSTRAINT notification_email_outbox_category_check CHECK ((category = ANY (ARRAY['ASSIGNMENT'::text, 'COMMENT'::text, 'MENTION'::text, 'CI_FAILURE'::text, 'DEADLINE_RISK'::text]))),
    CONSTRAINT notification_email_outbox_check CHECK (((digest_run_id IS NULL) OR (mode = 'DAILY'::text))),
    CONSTRAINT notification_email_outbox_mode_check CHECK ((mode = ANY (ARRAY['IMMEDIATE'::text, 'DAILY'::text]))),
    CONSTRAINT notification_email_outbox_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'PROCESSING'::text, 'SENT'::text, 'CANCELLED'::text, 'FAILED'::text])))
);

CREATE TABLE public.notification_mutes (
    user_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    scope text NOT NULL,
    target_id uuid NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_notification_mutes_scope CHECK ((scope = ANY (ARRAY['WORKSPACE'::text, 'BOARD'::text, 'TASK'::text])))
);

CREATE TABLE public.notification_preferences (
    user_id uuid NOT NULL,
    version bigint DEFAULT 0 NOT NULL,
    zone_id character varying(100) DEFAULT 'UTC'::character varying NOT NULL,
    digest_time time without time zone DEFAULT '08:00:00'::time without time zone NOT NULL,
    digest_cutoff_at timestamp with time zone,
    next_due_at timestamp with time zone,
    digest_retry_after timestamp with time zone,
    push_enabled boolean DEFAULT true NOT NULL,
    quiet_hours_enabled boolean DEFAULT false NOT NULL,
    quiet_hours_start time without time zone DEFAULT '22:00:00'::time without time zone NOT NULL,
    quiet_hours_end time without time zone DEFAULT '07:00:00'::time without time zone NOT NULL,
    critical_bypass_enabled boolean DEFAULT true NOT NULL,
    snooze_until timestamp with time zone,
    CONSTRAINT notification_preferences_version_check CHECK ((version >= 0))
);

CREATE TABLE public.notification_receipts (
    event_id uuid NOT NULL,
    recipient_id uuid NOT NULL,
    received_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
);

CREATE TABLE public.notifications (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    event_id uuid NOT NULL,
    recipient_id uuid NOT NULL,
    workspace_id uuid,
    type character varying(64) NOT NULL,
    title character varying(255) NOT NULL,
    content character varying(4000) NOT NULL,
    reference_id uuid,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    read_at timestamp with time zone,
    CONSTRAINT notifications_title_check CHECK ((length(TRIM(BOTH FROM title)) > 0))
);

ALTER TABLE ONLY public.chat_webhook_deliveries
    ADD CONSTRAINT chat_webhook_deliveries_destination_id_event_id_key UNIQUE (destination_id, event_id);

ALTER TABLE ONLY public.chat_webhook_deliveries
    ADD CONSTRAINT chat_webhook_deliveries_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.chat_webhook_destination_events
    ADD CONSTRAINT chat_webhook_destination_events_pkey PRIMARY KEY (destination_id, event_type);

ALTER TABLE ONLY public.chat_webhook_destinations
    ADD CONSTRAINT chat_webhook_destinations_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.notification_channels
    ADD CONSTRAINT notification_channels_pkey PRIMARY KEY (user_id, category);

ALTER TABLE ONLY public.notification_device_tokens
    ADD CONSTRAINT notification_device_tokens_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.notification_digest_runs
    ADD CONSTRAINT notification_digest_runs_id_recipient_id_key UNIQUE (id, recipient_id);

ALTER TABLE ONLY public.notification_digest_runs
    ADD CONSTRAINT notification_digest_runs_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.notification_digest_runs
    ADD CONSTRAINT notification_digest_runs_recipient_id_local_date_key UNIQUE (recipient_id, local_date);

ALTER TABLE ONLY public.notification_email_outbox
    ADD CONSTRAINT notification_email_outbox_event_id_recipient_id_key UNIQUE (event_id, recipient_id);

ALTER TABLE ONLY public.notification_email_outbox
    ADD CONSTRAINT notification_email_outbox_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.notification_mutes
    ADD CONSTRAINT notification_mutes_pkey PRIMARY KEY (user_id, workspace_id, scope, target_id);

ALTER TABLE ONLY public.notification_preferences
    ADD CONSTRAINT notification_preferences_pkey PRIMARY KEY (user_id);

ALTER TABLE ONLY public.notification_receipts
    ADD CONSTRAINT notification_receipts_pkey PRIMARY KEY (event_id, recipient_id);

ALTER TABLE ONLY public.notifications
    ADD CONSTRAINT notifications_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.notification_device_tokens
    ADD CONSTRAINT uq_notification_device_tokens_user_token UNIQUE (user_id, token);

ALTER TABLE ONLY public.notifications
    ADD CONSTRAINT uq_notifications_event_recipient UNIQUE (event_id, recipient_id);

CREATE INDEX idx_chat_webhook_deliveries_due ON public.chat_webhook_deliveries USING btree (next_attempt_at, id) WHERE (status = 'PENDING'::text);

CREATE INDEX idx_chat_webhook_deliveries_lease ON public.chat_webhook_deliveries USING btree (lease_until, id) WHERE (status = 'PROCESSING'::text);

CREATE INDEX idx_chat_webhook_deliveries_retention ON public.chat_webhook_deliveries USING btree (finished_at, id) WHERE (status = ANY (ARRAY['SENT'::text, 'FAILED'::text, 'CANCELLED'::text]));

CREATE INDEX idx_chat_webhook_deliveries_ws ON public.chat_webhook_deliveries USING btree (workspace_id);

CREATE INDEX idx_chat_webhook_destinations_ws_enabled ON public.chat_webhook_destinations USING btree (workspace_id) WHERE enabled;

CREATE INDEX idx_digest_due ON public.notification_digest_runs USING btree (next_attempt_at) WHERE (status = 'PENDING'::text);

CREATE INDEX idx_digest_lease ON public.notification_digest_runs USING btree (lease_until) WHERE (status = 'PROCESSING'::text);

CREATE INDEX idx_email_daily ON public.notification_email_outbox USING btree (recipient_id, received_at) WHERE (status = 'PENDING'::text);

CREATE INDEX idx_email_digest ON public.notification_email_outbox USING btree (digest_run_id, recipient_id);

CREATE INDEX idx_email_due ON public.notification_email_outbox USING btree (next_attempt_at) WHERE ((mode = 'IMMEDIATE'::text) AND (status = 'PENDING'::text));

CREATE INDEX idx_email_lease ON public.notification_email_outbox USING btree (lease_until) WHERE (status = 'PROCESSING'::text);

CREATE INDEX idx_email_workspace ON public.notification_email_outbox USING btree (workspace_id);

CREATE INDEX idx_mutes_workspace ON public.notification_mutes USING btree (workspace_id);

CREATE INDEX idx_notification_device_tokens_revoked_at ON public.notification_device_tokens USING btree (revoked_at) WHERE (revoked_at IS NOT NULL);

CREATE INDEX idx_notification_device_tokens_token_active ON public.notification_device_tokens USING btree (token) WHERE (revoked_at IS NULL);

CREATE INDEX idx_notification_device_tokens_user_active ON public.notification_device_tokens USING btree (user_id) WHERE (revoked_at IS NULL);

CREATE INDEX idx_notification_mutes_user_created ON public.notification_mutes USING btree (user_id, created_at DESC);

CREATE INDEX idx_notifications_recipient_created ON public.notifications USING btree (recipient_id, created_at DESC, id DESC);

CREATE INDEX idx_notifications_recipient_read_created ON public.notifications USING btree (recipient_id, read_at, created_at DESC, id DESC);

CREATE INDEX idx_notifications_retention ON public.notifications USING btree (created_at, id);

CREATE INDEX idx_notifications_workspace ON public.notifications USING btree (workspace_id) WHERE (workspace_id IS NOT NULL);

CREATE INDEX idx_preferences_due ON public.notification_preferences USING btree (next_due_at) WHERE (next_due_at IS NOT NULL);

CREATE INDEX idx_receipts_retention ON public.notification_receipts USING btree (received_at);

CREATE INDEX idx_receipts_user ON public.notification_receipts USING btree (recipient_id);

CREATE UNIQUE INDEX uq_chat_webhook_destinations_ws_label ON public.chat_webhook_destinations USING btree (workspace_id, lower((label)::text));

ALTER TABLE ONLY public.chat_webhook_deliveries
    ADD CONSTRAINT chat_webhook_deliveries_destination_id_fkey FOREIGN KEY (destination_id) REFERENCES public.chat_webhook_destinations(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.chat_webhook_destination_events
    ADD CONSTRAINT chat_webhook_destination_events_destination_id_fkey FOREIGN KEY (destination_id) REFERENCES public.chat_webhook_destinations(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.notification_channels
    ADD CONSTRAINT notification_channels_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.notification_preferences(user_id) ON DELETE CASCADE;

ALTER TABLE ONLY public.notification_email_outbox
    ADD CONSTRAINT notification_email_outbox_digest_run_id_recipient_id_fkey FOREIGN KEY (digest_run_id, recipient_id) REFERENCES public.notification_digest_runs(id, recipient_id) ON DELETE CASCADE;

ALTER TABLE ONLY public.notification_email_outbox
    ADD CONSTRAINT notification_email_outbox_event_id_recipient_id_fkey FOREIGN KEY (event_id, recipient_id) REFERENCES public.notification_receipts(event_id, recipient_id) ON DELETE CASCADE;
