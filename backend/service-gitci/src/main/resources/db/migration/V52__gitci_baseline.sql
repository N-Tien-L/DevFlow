-- Fresh PostgreSQL 17 schema. Domain objects stay separate from Flyway metadata.
SET LOCAL search_path TO public;


CREATE TABLE public.ci_failed_task_links (
    pipeline_id uuid NOT NULL,
    task_id uuid NOT NULL
);

CREATE TABLE public.ci_failure_cluster_jobs (
    failure_id uuid NOT NULL,
    event_id uuid NOT NULL,
    correlation_id uuid NOT NULL,
    status text DEFAULT 'PENDING'::text NOT NULL,
    attempts integer DEFAULT 0 NOT NULL,
    next_attempt_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    claim_token uuid,
    lease_until timestamp with time zone,
    CONSTRAINT ci_failure_cluster_jobs_attempts_check CHECK ((attempts >= 0)),
    CONSTRAINT ci_failure_cluster_jobs_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'PROCESSING'::text, 'ASSIGNED'::text, 'SKIPPED'::text, 'FAILED'::text])))
);

CREATE TABLE public.ci_failure_clusters (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    repository_id uuid NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    member_count integer DEFAULT 0 NOT NULL,
    centroid_dimensions integer,
    centroid_model_key character varying(255),
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ci_failure_clusters_centroid_dimensions_check CHECK (((centroid_dimensions IS NULL) OR ((centroid_dimensions >= 1) AND (centroid_dimensions <= 1536)))),
    CONSTRAINT ci_failure_clusters_member_count_check CHECK ((member_count >= 0)),
    CONSTRAINT ck_failure_cluster_centroid_no_vector CHECK (((centroid_dimensions IS NULL) AND (centroid_model_key IS NULL)))
);

CREATE TABLE public.ci_failure_event_outbox (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    pipeline_id uuid NOT NULL,
    failure_id uuid NOT NULL,
    repository_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    provider_run_id character varying(100) NOT NULL,
    run_attempt integer NOT NULL,
    repo character varying(255) NOT NULL,
    commit_sha character varying(64) NOT NULL,
    occurred_at timestamp with time zone NOT NULL,
    status character varying(16) DEFAULT 'PENDING'::character varying NOT NULL,
    attempts integer DEFAULT 0 NOT NULL,
    next_attempt_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    claim_token uuid,
    lease_until timestamp with time zone,
    published_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ci_failure_event_outbox_attempts_check CHECK (((attempts >= 0) AND (attempts <= 8))),
    CONSTRAINT ci_failure_event_outbox_check CHECK (((((status)::text = 'PROCESSING'::text) AND (claim_token IS NOT NULL) AND (lease_until IS NOT NULL)) OR (((status)::text <> 'PROCESSING'::text) AND (claim_token IS NULL) AND (lease_until IS NULL)))),
    CONSTRAINT ci_failure_event_outbox_check1 CHECK ((((status)::text = 'PUBLISHED'::text) = (published_at IS NOT NULL))),
    CONSTRAINT ci_failure_event_outbox_commit_sha_check CHECK ((((commit_sha)::text ~ '^([0-9a-f]{40}|[0-9a-f]{64})$'::text) AND ((commit_sha)::text !~ '^0+$'::text))),
    CONSTRAINT ci_failure_event_outbox_provider_run_id_check CHECK (((provider_run_id)::text ~ '^[1-9][0-9]*$'::text)),
    CONSTRAINT ci_failure_event_outbox_run_attempt_check CHECK ((run_attempt > 0)),
    CONSTRAINT ci_failure_event_outbox_status_check CHECK (((status)::text = ANY ((ARRAY['PENDING'::character varying, 'PROCESSING'::character varying, 'PUBLISHED'::character varying, 'FAILED'::character varying])::text[])))
);

CREATE TABLE public.ci_failures (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    pipeline_id uuid NOT NULL,
    failure_key character varying(200) NOT NULL,
    stage_name character varying(100) NOT NULL,
    job_name character varying(100) NOT NULL,
    error_summary text,
    raw_log_snippet text,
    raw_log_reference character varying(2048),
    ai_summary text,
    related_task_id uuid,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    log_status character varying(24) DEFAULT 'LEGACY'::character varying NOT NULL,
    log_error_code character varying(48),
    log_ready_at timestamp with time zone,
    log_expires_at timestamp with time zone,
    log_truncated boolean DEFAULT false NOT NULL,
    log_bytes integer,
    log_digest character varying(64),
    log_event_id uuid,
    cluster_id uuid,
    normalized_hash character varying(64),
    normalization_version integer,
    model_key character varying(255),
    match_method text,
    similarity double precision,
    assigned_at timestamp with time zone,
    CONSTRAINT ci_failures_match_method_check CHECK ((match_method = ANY (ARRAY['SEED'::text, 'VECTOR'::text, 'STACK_HASH'::text]))),
    CONSTRAINT ci_failures_normalization_version_check CHECK ((normalization_version > 0)),
    CONSTRAINT ci_failures_normalized_hash_check CHECK (((normalized_hash)::text ~ '^[0-9a-f]{64}$'::text)),
    CONSTRAINT ci_failures_similarity_check CHECK (((similarity >= ('-1'::integer)::double precision) AND (similarity <= (1)::double precision))),
    CONSTRAINT ck_ci_failures_ai_summary_size CHECK ((octet_length(ai_summary) <= 16384)),
    CONSTRAINT ck_ci_failures_error_size CHECK ((octet_length(error_summary) <= 8192)),
    CONSTRAINT ck_ci_failures_job CHECK ((btrim((job_name)::text) <> ''::text)),
    CONSTRAINT ck_ci_failures_key CHECK ((btrim((failure_key)::text) <> ''::text)),
    CONSTRAINT ck_ci_failures_snippet_size CHECK ((octet_length(raw_log_snippet) <= 16384)),
    CONSTRAINT ck_ci_failures_stage CHECK ((btrim((stage_name)::text) <> ''::text)),
    CONSTRAINT ck_ci_log_error_code CHECK (((log_error_code)::text ~ '^[A-Z0-9_]+$'::text)),
    CONSTRAINT ck_ci_log_ready CHECK ((((log_status)::text <> 'READY'::text) OR ((raw_log_snippet IS NOT NULL) AND (raw_log_snippet ~ '[^[:space:]]'::text) AND (raw_log_reference IS NOT NULL) AND ((raw_log_reference)::text = ('ci-log:'::text || (id)::text)) AND (log_bytes IS NOT NULL) AND (log_bytes = octet_length(raw_log_snippet)) AND (log_digest IS NOT NULL) AND ((log_digest)::text ~ '^[0-9a-f]{64}$'::text) AND (log_ready_at IS NOT NULL) AND (log_expires_at IS NOT NULL) AND (log_expires_at > log_ready_at) AND (log_event_id IS NOT NULL) AND (log_error_code IS NULL)))),
    CONSTRAINT ck_ci_log_status CHECK (((log_status)::text = ANY ((ARRAY['LEGACY'::character varying, 'PENDING'::character varying, 'FETCHING'::character varying, 'READY'::character varying, 'RETRY_WAIT'::character varying, 'FAILED'::character varying, 'PERMISSION_DENIED'::character varying, 'UNAVAILABLE'::character varying, 'EXPIRED'::character varying])::text[]))),
    CONSTRAINT ck_failure_match CHECK ((((NOT (match_method IS DISTINCT FROM 'VECTOR'::text)) = (similarity IS NOT NULL)) AND ((cluster_id IS NULL) OR ((normalized_hash IS NOT NULL) AND (match_method IS NOT NULL) AND (assigned_at IS NOT NULL)))))
);

COMMENT ON COLUMN public.ci_failures.pipeline_id IS 'Internal UUID of a ci_pipelines attempt, not its external pipeline_id.';

COMMENT ON COLUMN public.ci_failures.raw_log_snippet IS 'Bounded snippet; ingestion must redact secrets before persistence.';

COMMENT ON COLUMN public.ci_failures.ai_summary IS 'GitCI-owned projection; AI supplies updates through domain events.';

CREATE TABLE public.ci_log_fetch_jobs (
    pipeline_id uuid NOT NULL,
    failure_id uuid NOT NULL,
    status character varying(16) DEFAULT 'PENDING'::character varying NOT NULL,
    attempts integer DEFAULT 0 NOT NULL,
    not_found_attempts integer DEFAULT 0 NOT NULL,
    next_attempt_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    claim_token uuid,
    lease_until timestamp with time zone,
    error_code character varying(48),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ci_log_fetch_jobs_attempts_check CHECK (((attempts >= 0) AND (attempts <= 8))),
    CONSTRAINT ci_log_fetch_jobs_check CHECK (((((status)::text = 'PROCESSING'::text) AND (claim_token IS NOT NULL) AND (lease_until IS NOT NULL)) OR (((status)::text <> 'PROCESSING'::text) AND (claim_token IS NULL) AND (lease_until IS NULL)))),
    CONSTRAINT ci_log_fetch_jobs_error_code_check CHECK (((error_code)::text ~ '^[A-Z0-9_]+$'::text)),
    CONSTRAINT ci_log_fetch_jobs_not_found_attempts_check CHECK (((not_found_attempts >= 0) AND (not_found_attempts <= 3))),
    CONSTRAINT ci_log_fetch_jobs_status_check CHECK (((status)::text = ANY ((ARRAY['PENDING'::character varying, 'PROCESSING'::character varying, 'DONE'::character varying, 'FAILED'::character varying])::text[])))
);

CREATE TABLE public.ci_pipelines (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    repository_id uuid NOT NULL,
    pipeline_id character varying(100) NOT NULL,
    run_attempt integer DEFAULT 1 NOT NULL,
    commit_sha character varying(64) NOT NULL,
    branch character varying(255),
    status character varying(50) NOT NULL,
    provider_status character varying(50),
    provider_conclusion character varying(50),
    started_at timestamp with time zone,
    finished_at timestamp with time zone,
    provider_updated_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    failure_event_enqueued boolean DEFAULT false NOT NULL,
    CONSTRAINT ck_ci_pipelines_attempt CHECK ((run_attempt > 0)),
    CONSTRAINT ck_ci_pipelines_branch CHECK (((branch IS NULL) OR ((branch)::text ~ '[^[:space:]]'::text))),
    CONSTRAINT ck_ci_pipelines_run_id CHECK ((btrim((pipeline_id)::text) <> ''::text)),
    CONSTRAINT ck_ci_pipelines_sha CHECK ((((commit_sha)::text ~ '^([0-9a-f]{40}|[0-9a-f]{64})$'::text) AND ((commit_sha)::text !~ '^0+$'::text))),
    CONSTRAINT ck_ci_pipelines_status CHECK (((status)::text = ANY ((ARRAY['PENDING'::character varying, 'RUNNING'::character varying, 'SUCCESS'::character varying, 'FAILED'::character varying, 'CANCELLED'::character varying, 'SKIPPED'::character varying, 'TIMED_OUT'::character varying, 'ACTION_REQUIRED'::character varying, 'NEUTRAL'::character varying, 'STALE'::character varying, 'UNKNOWN'::character varying])::text[]))),
    CONSTRAINT ck_ci_pipelines_time_order CHECK (((started_at IS NULL) OR (finished_at IS NULL) OR (finished_at >= started_at)))
);

COMMENT ON COLUMN public.ci_pipelines.pipeline_id IS 'External provider run ID, scoped by repository and run_attempt.';

CREATE TABLE public.git_commit_task_links (
    commit_id uuid NOT NULL,
    task_id uuid NOT NULL,
    source_kind character varying(16) NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT git_commit_task_links_source_kind_check CHECK (((source_kind)::text = ANY ((ARRAY['MESSAGE'::character varying, 'BRANCH'::character varying, 'LEGACY'::character varying])::text[])))
);

CREATE TABLE public.git_commits (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    repository_id uuid NOT NULL,
    sha character varying(64) NOT NULL,
    message text NOT NULL,
    author_name character varying(255),
    author_email character varying(255),
    task_id uuid,
    committed_at timestamp with time zone NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_git_commits_author_email CHECK (((author_email IS NULL) OR (btrim((author_email)::text) <> ''::text))),
    CONSTRAINT ck_git_commits_author_name CHECK (((author_name IS NULL) OR (btrim((author_name)::text) <> ''::text))),
    CONSTRAINT ck_git_commits_message_size CHECK ((octet_length(message) <= 65536)),
    CONSTRAINT ck_git_commits_sha CHECK ((((sha)::text ~ '^([0-9a-f]{40}|[0-9a-f]{64})$'::text) AND ((sha)::text !~ '^0+$'::text)))
);

COMMENT ON COLUMN public.git_commits.task_id IS 'Compatibility mirror: populated only for exactly one association; link table is authoritative.';

CREATE TABLE public.git_domain_event_outbox (
    id uuid NOT NULL,
    repository_id uuid NOT NULL,
    task_id uuid NOT NULL,
    event_type character varying(32) NOT NULL,
    git_object_key character varying(64) NOT NULL,
    repo character varying(512) NOT NULL,
    pr_url character varying(1024),
    author character varying(39),
    occurred_at timestamp with time zone NOT NULL,
    status character varying(16) DEFAULT 'PENDING'::character varying NOT NULL,
    attempts integer DEFAULT 0 NOT NULL,
    next_attempt_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    claim_token uuid,
    lease_until timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    published_at timestamp with time zone,
    workspace_id uuid NOT NULL,
    actor_github_id bigint,
    CONSTRAINT ck_git_outbox_actor_github_id CHECK (((actor_github_id IS NULL) OR ((actor_github_id > 0) AND ((event_type)::text <> 'git.commit_linked'::text)))),
    CONSTRAINT git_domain_event_outbox_attempts_check CHECK ((attempts >= 0)),
    CONSTRAINT git_domain_event_outbox_check CHECK ((((status)::text = 'PROCESSING'::text) = ((claim_token IS NOT NULL) AND (lease_until IS NOT NULL)))),
    CONSTRAINT git_domain_event_outbox_check1 CHECK ((((status)::text = 'PUBLISHED'::text) = (published_at IS NOT NULL))),
    CONSTRAINT git_domain_event_outbox_check2 CHECK (((((event_type)::text = 'git.commit_linked'::text) AND (pr_url IS NULL)) OR (((event_type)::text = ANY ((ARRAY['git.pr_opened'::character varying, 'git.pr_merged'::character varying])::text[])) AND (pr_url IS NOT NULL) AND (author IS NULL)))),
    CONSTRAINT git_domain_event_outbox_event_type_check CHECK (((event_type)::text = ANY ((ARRAY['git.commit_linked'::character varying, 'git.pr_opened'::character varying, 'git.pr_merged'::character varying])::text[]))),
    CONSTRAINT git_domain_event_outbox_status_check CHECK (((status)::text = ANY ((ARRAY['PENDING'::character varying, 'PROCESSING'::character varying, 'PUBLISHED'::character varying, 'FAILED'::character varying])::text[])))
);

CREATE TABLE public.git_pull_request_task_links (
    pull_request_id uuid NOT NULL,
    task_id uuid NOT NULL,
    source_kind character varying(16) NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT git_pull_request_task_links_source_kind_check CHECK (((source_kind)::text = ANY ((ARRAY['TITLE'::character varying, 'BRANCH'::character varying, 'LEGACY'::character varying])::text[])))
);

CREATE TABLE public.github_webhook_delivery_attempts (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    repository_id uuid NOT NULL,
    delivery_id character varying(128) NOT NULL,
    event_name character varying(64) NOT NULL,
    outcome character varying(16) NOT NULL,
    occurred_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_github_attempt_delivery CHECK (((delivery_id)::text ~ '^[A-Za-z0-9-]{1,128}$'::text)),
    CONSTRAINT ck_github_attempt_event CHECK (((event_name)::text ~ '^[a-z0-9_]{1,64}$'::text)),
    CONSTRAINT ck_github_attempt_outcome CHECK (((outcome)::text = ANY ((ARRAY['PROCESSED'::character varying, 'FAILED'::character varying])::text[])))
);

COMMENT ON TABLE public.github_webhook_delivery_attempts IS 'Bounded verified GitHub delivery outcomes for connection health; no payloads or signatures.';

CREATE TABLE public.github_webhook_receipts (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    repository_id uuid NOT NULL,
    delivery_id character varying(128) NOT NULL,
    payload_sha256 character varying(64) NOT NULL,
    event_name character varying(64) NOT NULL,
    status character varying(16) NOT NULL,
    completed_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT ck_github_receipt_delivery CHECK (((delivery_id)::text ~ '^[A-Za-z0-9-]{1,128}$'::text)),
    CONSTRAINT ck_github_receipt_digest CHECK (((payload_sha256)::text ~ '^[0-9a-f]{64}$'::text)),
    CONSTRAINT ck_github_receipt_event CHECK (((event_name)::text ~ '^[a-z0-9_]{1,64}$'::text)),
    CONSTRAINT ck_github_receipt_status CHECK (((((status)::text = 'PROCESSING'::text) AND (completed_at IS NULL)) OR (((status)::text = 'COMPLETED'::text) AND (completed_at IS NOT NULL))))
);

CREATE TABLE public.pull_requests (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    repository_id uuid NOT NULL,
    pr_number integer NOT NULL,
    title character varying(255) NOT NULL,
    source_branch character varying(255) NOT NULL,
    target_branch character varying(255) NOT NULL,
    status character varying(50) NOT NULL,
    task_id uuid,
    pr_url character varying(512) NOT NULL,
    provider_updated_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    source_fingerprint character varying(64),
    head_sha character varying(64),
    head_sha_updated_at timestamp with time zone,
    CONSTRAINT ck_pull_requests_head_sha CHECK (((head_sha IS NULL) OR (((head_sha)::text ~ '^([0-9a-f]{40}|[0-9a-f]{64})$'::text) AND ((head_sha)::text !~ '^0+$'::text)))),
    CONSTRAINT ck_pull_requests_number CHECK ((pr_number > 0)),
    CONSTRAINT ck_pull_requests_source_branch CHECK ((btrim((source_branch)::text) <> ''::text)),
    CONSTRAINT ck_pull_requests_status CHECK (((status)::text = ANY ((ARRAY['OPEN'::character varying, 'MERGED'::character varying, 'CLOSED'::character varying])::text[]))),
    CONSTRAINT ck_pull_requests_target_branch CHECK ((btrim((target_branch)::text) <> ''::text)),
    CONSTRAINT ck_pull_requests_title CHECK ((btrim((title)::text) <> ''::text)),
    CONSTRAINT ck_pull_requests_url CHECK ((btrim((pr_url)::text) <> ''::text))
);

COMMENT ON COLUMN public.pull_requests.task_id IS 'Compatibility mirror: populated only for exactly one association; link table is authoritative.';

CREATE TABLE public.repositories (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    workspace_id uuid NOT NULL,
    provider character varying(50) NOT NULL,
    remote_repo_id character varying(100),
    name character varying(255) NOT NULL,
    repository_url character varying(2048) NOT NULL,
    webhook_secret_ref character varying(255),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    board_id uuid,
    webhook_secret_ciphertext text,
    previous_webhook_secret_ciphertext text,
    webhook_secret_key_version integer,
    previous_secret_valid_until timestamp with time zone,
    CONSTRAINT ck_repositories_managed_secret CHECK ((((webhook_secret_ciphertext IS NULL) AND (previous_webhook_secret_ciphertext IS NULL) AND (webhook_secret_key_version IS NULL) AND (previous_secret_valid_until IS NULL)) OR ((webhook_secret_ciphertext IS NOT NULL) AND (btrim(webhook_secret_ciphertext) <> ''::text) AND (webhook_secret_key_version IS NOT NULL) AND (webhook_secret_key_version > 0)))),
    CONSTRAINT ck_repositories_name_not_blank CHECK ((btrim((name)::text) <> ''::text)),
    CONSTRAINT ck_repositories_previous_secret CHECK ((((previous_webhook_secret_ciphertext IS NULL) AND (previous_secret_valid_until IS NULL)) OR ((previous_webhook_secret_ciphertext IS NOT NULL) AND (previous_secret_valid_until IS NOT NULL)))),
    CONSTRAINT ck_repositories_provider CHECK (((provider)::text = ANY ((ARRAY['GITHUB'::character varying, 'GITLAB'::character varying])::text[]))),
    CONSTRAINT ck_repositories_remote_not_blank CHECK ((btrim((remote_repo_id)::text) <> ''::text)),
    CONSTRAINT ck_repositories_secret_ref_not_blank CHECK ((btrim((webhook_secret_ref)::text) <> ''::text)),
    CONSTRAINT ck_repositories_secret_source CHECK (((webhook_secret_ciphertext IS NOT NULL) OR ((remote_repo_id IS NOT NULL) AND (webhook_secret_ref IS NOT NULL) AND (btrim((webhook_secret_ref)::text) <> ''::text)))),
    CONSTRAINT ck_repositories_url_not_blank CHECK ((btrim((repository_url)::text) <> ''::text))
);

COMMENT ON COLUMN public.repositories.webhook_secret_ref IS 'Opaque reference to deployment-managed key material; not a plaintext secret or arbitrary URL/file path.';

COMMENT ON COLUMN public.repositories.board_id IS 'Soft reference to a Board-owned board; no cross-module foreign key.';

COMMENT ON COLUMN public.repositories.webhook_secret_ciphertext IS 'Versioned AES-GCM envelope (key version, nonce, ciphertext); never plaintext.';

COMMENT ON COLUMN public.repositories.previous_webhook_secret_ciphertext IS 'Previous rotation envelope accepted until previous_secret_valid_until.';

ALTER TABLE ONLY public.ci_failed_task_links
    ADD CONSTRAINT ci_failed_task_links_pkey PRIMARY KEY (pipeline_id, task_id);

ALTER TABLE ONLY public.ci_failure_cluster_jobs
    ADD CONSTRAINT ci_failure_cluster_jobs_event_id_key UNIQUE (event_id);

ALTER TABLE ONLY public.ci_failure_cluster_jobs
    ADD CONSTRAINT ci_failure_cluster_jobs_pkey PRIMARY KEY (failure_id);

ALTER TABLE ONLY public.ci_failure_clusters
    ADD CONSTRAINT ci_failure_clusters_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.ci_failure_event_outbox
    ADD CONSTRAINT ci_failure_event_outbox_pipeline_id_key UNIQUE (pipeline_id);

ALTER TABLE ONLY public.ci_failure_event_outbox
    ADD CONSTRAINT ci_failure_event_outbox_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.ci_failures
    ADD CONSTRAINT ci_failures_log_event_id_key UNIQUE (log_event_id);

ALTER TABLE ONLY public.ci_failures
    ADD CONSTRAINT ci_failures_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.ci_log_fetch_jobs
    ADD CONSTRAINT ci_log_fetch_jobs_pkey PRIMARY KEY (pipeline_id);

ALTER TABLE ONLY public.ci_pipelines
    ADD CONSTRAINT ci_pipelines_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.git_commit_task_links
    ADD CONSTRAINT git_commit_task_links_pkey PRIMARY KEY (commit_id, task_id);

ALTER TABLE ONLY public.git_commits
    ADD CONSTRAINT git_commits_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.git_domain_event_outbox
    ADD CONSTRAINT git_domain_event_outbox_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.git_pull_request_task_links
    ADD CONSTRAINT git_pull_request_task_links_pkey PRIMARY KEY (pull_request_id, task_id);

ALTER TABLE ONLY public.github_webhook_delivery_attempts
    ADD CONSTRAINT github_webhook_delivery_attempts_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.github_webhook_receipts
    ADD CONSTRAINT github_webhook_receipts_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.pull_requests
    ADD CONSTRAINT pull_requests_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.repositories
    ADD CONSTRAINT repositories_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.ci_failures
    ADD CONSTRAINT uq_ci_failure_attempt_id UNIQUE (pipeline_id, id);

ALTER TABLE ONLY public.ci_failures
    ADD CONSTRAINT uq_ci_failures_pipeline_key UNIQUE (pipeline_id, failure_key);

ALTER TABLE ONLY public.ci_pipelines
    ADD CONSTRAINT uq_ci_pipelines_repo_run_attempt UNIQUE (repository_id, pipeline_id, run_attempt);

ALTER TABLE ONLY public.git_commits
    ADD CONSTRAINT uq_git_commits_repo_sha UNIQUE (repository_id, sha);

ALTER TABLE ONLY public.git_domain_event_outbox
    ADD CONSTRAINT uq_git_domain_event UNIQUE (repository_id, event_type, git_object_key, task_id);

ALTER TABLE ONLY public.github_webhook_delivery_attempts
    ADD CONSTRAINT uq_github_attempt_delivery UNIQUE (repository_id, delivery_id);

ALTER TABLE ONLY public.github_webhook_receipts
    ADD CONSTRAINT uq_github_receipt_delivery UNIQUE (repository_id, delivery_id);

ALTER TABLE ONLY public.github_webhook_receipts
    ADD CONSTRAINT uq_github_receipt_payload UNIQUE (repository_id, payload_sha256);

ALTER TABLE ONLY public.pull_requests
    ADD CONSTRAINT uq_pr_repo_number UNIQUE (repository_id, pr_number);

ALTER TABLE ONLY public.repositories
    ADD CONSTRAINT uq_repositories_workspace_provider_remote UNIQUE (workspace_id, provider, remote_repo_id);

CREATE INDEX idx_ci_event_active ON public.ci_failure_event_outbox USING btree (repository_id) WHERE ((status)::text = ANY ((ARRAY['PENDING'::character varying, 'PROCESSING'::character varying])::text[]));

CREATE INDEX idx_ci_event_leases ON public.ci_failure_event_outbox USING btree (lease_until, id) WHERE ((status)::text = 'PROCESSING'::text);

CREATE INDEX idx_ci_event_pending ON public.ci_failure_event_outbox USING btree (next_attempt_at, id) WHERE ((status)::text = 'PENDING'::text);

CREATE INDEX idx_ci_event_published ON public.ci_failure_event_outbox USING btree (published_at, id) WHERE ((status)::text = 'PUBLISHED'::text);

CREATE INDEX idx_ci_failed_task_links_task ON public.ci_failed_task_links USING btree (task_id);

CREATE INDEX idx_ci_failure_hash ON public.ci_failures USING btree (normalization_version, normalized_hash) WHERE (normalized_hash IS NOT NULL);

CREATE INDEX idx_ci_failure_members ON public.ci_failures USING btree (cluster_id, assigned_at, id) WHERE (cluster_id IS NOT NULL);

CREATE INDEX idx_ci_failures_related_task ON public.ci_failures USING btree (related_task_id);

CREATE INDEX idx_ci_log_expiry ON public.ci_failures USING btree (log_expires_at, id) WHERE ((log_status)::text = 'READY'::text);

CREATE INDEX idx_ci_log_fetch_active ON public.ci_log_fetch_jobs USING btree (pipeline_id) WHERE ((status)::text = ANY ((ARRAY['PENDING'::character varying, 'PROCESSING'::character varying])::text[]));

CREATE INDEX idx_ci_log_fetch_leases ON public.ci_log_fetch_jobs USING btree (lease_until, pipeline_id) WHERE ((status)::text = 'PROCESSING'::text);

CREATE INDEX idx_ci_log_fetch_pending ON public.ci_log_fetch_jobs USING btree (next_attempt_at, pipeline_id) WHERE ((status)::text = 'PENDING'::text);

CREATE INDEX idx_ci_pipelines_repo_commit ON public.ci_pipelines USING btree (repository_id, commit_sha);

CREATE INDEX idx_ci_pipelines_repo_status ON public.ci_pipelines USING btree (repository_id, status);

CREATE INDEX idx_cluster_due ON public.ci_failure_cluster_jobs USING btree (next_attempt_at, failure_id) WHERE (status = 'PENDING'::text);

CREATE INDEX idx_cluster_leases ON public.ci_failure_cluster_jobs USING btree (lease_until) WHERE (status = 'PROCESSING'::text);

CREATE INDEX idx_failure_clusters_repository ON public.ci_failure_clusters USING btree (repository_id, id);

CREATE INDEX idx_git_commit_links_task ON public.git_commit_task_links USING btree (task_id);

CREATE INDEX idx_git_commits_task_id ON public.git_commits USING btree (task_id);

CREATE INDEX idx_git_pr_links_task ON public.git_pull_request_task_links USING btree (task_id);

CREATE INDEX idx_github_attempt_occurred ON public.github_webhook_delivery_attempts USING btree (occurred_at);

CREATE INDEX idx_github_attempt_repo_occurred ON public.github_webhook_delivery_attempts USING btree (repository_id, occurred_at DESC);

CREATE INDEX idx_github_receipt_created_at ON public.github_webhook_receipts USING btree (created_at);

CREATE INDEX idx_pull_requests_repo_head_sha ON public.pull_requests USING btree (repository_id, head_sha) WHERE (head_sha IS NOT NULL);

CREATE INDEX idx_pull_requests_repo_status ON public.pull_requests USING btree (repository_id, status);

CREATE INDEX idx_pull_requests_task_id ON public.pull_requests USING btree (task_id);

CREATE INDEX idx_repositories_workspace_provider ON public.repositories USING btree (workspace_id, provider);

CREATE INDEX ix_git_outbox_claim_token ON public.git_domain_event_outbox USING btree (claim_token) WHERE ((status)::text = 'PROCESSING'::text);

CREATE INDEX ix_git_outbox_lease ON public.git_domain_event_outbox USING btree (lease_until) WHERE ((status)::text = 'PROCESSING'::text);

CREATE INDEX ix_git_outbox_pending ON public.git_domain_event_outbox USING btree (next_attempt_at, created_at) WHERE ((status)::text = 'PENDING'::text);

CREATE INDEX ix_git_outbox_published ON public.git_domain_event_outbox USING btree (published_at) WHERE ((status)::text = 'PUBLISHED'::text);

CREATE INDEX ix_git_outbox_task ON public.git_domain_event_outbox USING btree (task_id);

CREATE UNIQUE INDEX uq_repositories_pending_canonical ON public.repositories USING btree (provider, lower((name)::text)) WHERE (((provider)::text = 'GITHUB'::text) AND (remote_repo_id IS NULL) AND (webhook_secret_ciphertext IS NOT NULL));

ALTER TABLE ONLY public.ci_failed_task_links
    ADD CONSTRAINT ci_failed_task_links_pipeline_id_fkey FOREIGN KEY (pipeline_id) REFERENCES public.ci_pipelines(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.ci_failure_cluster_jobs
    ADD CONSTRAINT ci_failure_cluster_jobs_failure_id_fkey FOREIGN KEY (failure_id) REFERENCES public.ci_failures(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.ci_failure_clusters
    ADD CONSTRAINT ci_failure_clusters_repository_id_fkey FOREIGN KEY (repository_id) REFERENCES public.repositories(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.ci_failure_event_outbox
    ADD CONSTRAINT ci_failure_event_outbox_pipeline_id_failure_id_fkey FOREIGN KEY (pipeline_id, failure_id) REFERENCES public.ci_failures(pipeline_id, id) ON DELETE CASCADE;

ALTER TABLE ONLY public.ci_failure_event_outbox
    ADD CONSTRAINT ci_failure_event_outbox_repository_id_fkey FOREIGN KEY (repository_id) REFERENCES public.repositories(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.ci_failures
    ADD CONSTRAINT ci_failures_cluster_id_fkey FOREIGN KEY (cluster_id) REFERENCES public.ci_failure_clusters(id) ON DELETE SET NULL;

ALTER TABLE ONLY public.ci_log_fetch_jobs
    ADD CONSTRAINT ci_log_fetch_jobs_pipeline_id_failure_id_fkey FOREIGN KEY (pipeline_id, failure_id) REFERENCES public.ci_failures(pipeline_id, id) ON DELETE CASCADE;

ALTER TABLE ONLY public.ci_failures
    ADD CONSTRAINT fk_ci_failures_pipeline FOREIGN KEY (pipeline_id) REFERENCES public.ci_pipelines(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.ci_pipelines
    ADD CONSTRAINT fk_ci_pipelines_repository FOREIGN KEY (repository_id) REFERENCES public.repositories(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.git_commits
    ADD CONSTRAINT fk_git_commits_repository FOREIGN KEY (repository_id) REFERENCES public.repositories(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.pull_requests
    ADD CONSTRAINT fk_pull_requests_repository FOREIGN KEY (repository_id) REFERENCES public.repositories(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.git_commit_task_links
    ADD CONSTRAINT git_commit_task_links_commit_id_fkey FOREIGN KEY (commit_id) REFERENCES public.git_commits(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.git_domain_event_outbox
    ADD CONSTRAINT git_domain_event_outbox_repository_id_fkey FOREIGN KEY (repository_id) REFERENCES public.repositories(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.git_pull_request_task_links
    ADD CONSTRAINT git_pull_request_task_links_pull_request_id_fkey FOREIGN KEY (pull_request_id) REFERENCES public.pull_requests(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.github_webhook_delivery_attempts
    ADD CONSTRAINT github_webhook_delivery_attempts_repository_id_fkey FOREIGN KEY (repository_id) REFERENCES public.repositories(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.github_webhook_receipts
    ADD CONSTRAINT github_webhook_receipts_repository_id_fkey FOREIGN KEY (repository_id) REFERENCES public.repositories(id) ON DELETE CASCADE;

-- Only the offline administrator installs extensions.
DO $migration$
BEGIN
    IF EXISTS (SELECT FROM pg_extension WHERE extname = 'vector') THEN
        ALTER TABLE public.ci_failures ADD COLUMN embedding public.vector(1536);
        ALTER TABLE public.ci_failure_clusters DROP CONSTRAINT ck_failure_cluster_centroid_no_vector;
    END IF;
END
$migration$;
DO $migration$
DECLARE
    v_schema TEXT;
BEGIN
    SELECT tn.nspname
    INTO v_schema
    FROM pg_attribute a
    JOIN pg_class c ON c.oid = a.attrelid
    JOIN pg_namespace cn ON cn.oid = c.relnamespace
    JOIN pg_type t ON t.oid = a.atttypid
    JOIN pg_namespace tn ON tn.oid = t.typnamespace
    JOIN pg_extension e ON e.extnamespace = t.typnamespace AND e.extname = 'vector'
    WHERE cn.nspname = current_schema()
      AND c.relname = 'ci_failures'
      AND a.attname = 'embedding'
      AND NOT a.attisdropped
      AND t.typname = 'vector'
      AND a.atttypmod = 1536;

    IF v_schema IS NOT NULL THEN
        EXECUTE format($sql$
            ALTER TABLE ci_failure_clusters
                ADD COLUMN centroid %1$I.vector(1536),
                ADD COLUMN centroid_sum %1$I.vector(1536),
                ADD CONSTRAINT ck_failure_cluster_centroid CHECK (
                    (centroid IS NULL AND centroid_sum IS NULL AND centroid_dimensions IS NULL AND centroid_model_key IS NULL)
                    OR (centroid IS NOT NULL AND centroid_sum IS NOT NULL AND centroid_dimensions IS NOT NULL
                        AND centroid_model_key IS NOT NULL AND btrim(centroid_model_key) <> '' AND member_count >= 1)
                )
        $sql$, v_schema);

        EXECUTE format($sql$
            CREATE INDEX idx_failure_clusters_centroid_hnsw
                ON ci_failure_clusters USING hnsw (centroid %1$I.vector_cosine_ops)
                WHERE centroid IS NOT NULL
        $sql$, v_schema);
    END IF;
END
$migration$;
