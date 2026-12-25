-- Fresh PostgreSQL 17 schema. Domain objects stay separate from Flyway metadata.
SET LOCAL search_path TO public;


CREATE TABLE public.ai_ci_summaries (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    pipeline_id character varying(255) NOT NULL,
    repo character varying(255),
    commit_sha character varying(64),
    summary_markdown text NOT NULL,
    source character varying(20) DEFAULT 'LLM'::character varying NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    workspace_id uuid,
    provider_run_id character varying(255),
    run_attempt integer,
    CONSTRAINT ck_ai_ci_summaries_source CHECK (((source)::text = ANY ((ARRAY['LLM'::character varying, 'FALLBACK'::character varying])::text[])))
);

CREATE TABLE public.ai_deadline_risk_flags (
    task_id uuid NOT NULL,
    due_date timestamp with time zone NOT NULL,
    assignee_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    severity character varying(10) NOT NULL,
    severity_rank smallint NOT NULL,
    flagged_at timestamp with time zone NOT NULL,
    CONSTRAINT ck_ai_deadline_risk_flags_severity CHECK (((((severity)::text = 'LOW'::text) AND (severity_rank = 1)) OR (((severity)::text = 'MEDIUM'::text) AND (severity_rank = 2)) OR (((severity)::text = 'HIGH'::text) AND (severity_rank = 3))))
);

CREATE TABLE public.ai_task_completions (
    task_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    completed_at timestamp with time zone NOT NULL
);

ALTER TABLE ONLY public.ai_ci_summaries
    ADD CONSTRAINT ai_ci_summaries_pipeline_id_key UNIQUE (pipeline_id);

ALTER TABLE ONLY public.ai_ci_summaries
    ADD CONSTRAINT ai_ci_summaries_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.ai_task_completions
    ADD CONSTRAINT ai_task_completions_pkey PRIMARY KEY (task_id);

ALTER TABLE ONLY public.ai_deadline_risk_flags
    ADD CONSTRAINT pk_ai_deadline_risk_flags PRIMARY KEY (task_id, due_date, assignee_id);

CREATE INDEX idx_ai_ci_summaries_workspace_run ON public.ai_ci_summaries USING btree (workspace_id, provider_run_id, run_attempt DESC, created_at DESC);

CREATE INDEX idx_ai_deadline_risk_flags_workspace ON public.ai_deadline_risk_flags USING btree (workspace_id);

CREATE INDEX idx_ai_task_completions_workspace_completed ON public.ai_task_completions USING btree (workspace_id, completed_at);
