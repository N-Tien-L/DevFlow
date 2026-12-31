-- Git & CI owns these tables. Workspace, actor, board and task IDs remain soft references.
ALTER TABLE repositories
    ADD COLUMN connection_mode VARCHAR(8) NOT NULL DEFAULT 'MANUAL',
    ADD COLUMN installation_id BIGINT CHECK (installation_id > 0),
    ADD COLUMN app_access VARCHAR(16) CHECK (app_access IN ('ACTIVE','SUSPENDED','REMOVED','UNAVAILABLE')),
    ADD COLUMN binding_revision BIGINT NOT NULL DEFAULT 0 CHECK (binding_revision >= 0),
    ADD COLUMN delivery_mode_started_at TIMESTAMPTZ NOT NULL DEFAULT '-infinity',
    ADD COLUMN draft_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN opt_in_revision BIGINT NOT NULL DEFAULT 0 CHECK (opt_in_revision >= 0),
    ADD COLUMN manual_ping_required BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN removal_pending BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN removal_installation_id BIGINT CHECK (removal_installation_id > 0),
    ADD COLUMN removal_repository_id BIGINT CHECK (removal_repository_id > 0),
    ADD CONSTRAINT uq_repository_scope UNIQUE (id, workspace_id),
    DROP CONSTRAINT ck_repositories_secret_source;

-- Retain the managed/previous secret checks and both legacy manual forms.
ALTER TABLE repositories ADD CONSTRAINT ck_repositories_secret_source CHECK (
    (connection_mode = 'MANUAL' AND installation_id IS NULL AND app_access IS NULL
        AND (webhook_secret_ciphertext IS NOT NULL
             OR (remote_repo_id IS NOT NULL AND webhook_secret_ref IS NOT NULL)))
    OR (connection_mode = 'APP' AND provider = 'GITHUB' AND board_id IS NOT NULL
        AND installation_id IS NOT NULL AND app_access IS NOT NULL AND binding_revision > 0
        AND remote_repo_id IS NOT NULL AND remote_repo_id ~ '^[1-9][0-9]{0,18}$'
        AND (length(remote_repo_id) < 19 OR remote_repo_id <= '9223372036854775807')
        AND webhook_secret_ref IS NULL AND webhook_secret_ciphertext IS NULL)
);
ALTER TABLE repositories ADD CONSTRAINT ck_repository_draft_opt_in CHECK (
    NOT draft_enabled OR (connection_mode = 'APP' AND app_access = 'ACTIVE' AND opt_in_revision > 0)
);
ALTER TABLE repositories ADD CONSTRAINT ck_repository_manual_ping CHECK (
    NOT manual_ping_required OR (connection_mode = 'MANUAL' AND webhook_secret_ciphertext IS NOT NULL
        AND remote_repo_id IS NOT NULL AND provider = 'GITHUB')
);
ALTER TABLE repositories ADD CONSTRAINT ck_repository_removal CHECK (
    (NOT removal_pending AND removal_installation_id IS NULL AND removal_repository_id IS NULL)
    OR (removal_pending AND connection_mode = 'MANUAL' AND provider = 'GITHUB'
        AND removal_installation_id IS NOT NULL AND removal_repository_id IS NOT NULL)
);
CREATE UNIQUE INDEX uq_github_active_repository ON repositories(remote_repo_id)
    WHERE connection_mode = 'APP' AND app_access = 'ACTIVE';
CREATE INDEX idx_github_installation ON repositories(installation_id, remote_repo_id)
    WHERE connection_mode = 'APP';
CREATE INDEX idx_github_removal ON repositories(removal_installation_id, removal_repository_id)
    WHERE removal_pending;

-- App-wide deduplication, independent of individual workspace bindings. No raw webhook data.
CREATE TABLE github_app_lifecycle_receipts (
    delivery_id VARCHAR(128) PRIMARY KEY CHECK (delivery_id ~ '^[a-zA-Z0-9-]+$'),
    payload_sha256 VARCHAR(64) NOT NULL UNIQUE CHECK (payload_sha256 ~ '^[0-9a-f]{64}$'),
    received_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_app_receipt_time ON github_app_lifecycle_receipts(received_at);

-- Installation rows (repository_id=0) serialize bind and lifecycle commits and fence provider
-- checks in flight. Other rows retain exact removals even when no local repository is bound.
CREATE TABLE github_app_lifecycle_evidence (
    installation_id BIGINT NOT NULL CHECK (installation_id > 0),
    repository_id BIGINT NOT NULL CHECK (repository_id >= 0),
    generation BIGINT NOT NULL DEFAULT 0 CHECK (generation >= 0),
    removed BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (installation_id, repository_id)
);

-- A redirect consumes its state once. A draft grant is scoped to a single task and repository.
CREATE TABLE github_app_flows (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL,
    actor_id UUID NOT NULL,
    intent VARCHAR(12) NOT NULL CHECK (intent IN ('SETUP','INSTALL','DRAFT')),
    state_hash VARCHAR(64) NOT NULL UNIQUE CHECK (state_hash ~ '^[0-9a-f]{64}$'),
    browser_hash VARCHAR(64) NOT NULL CHECK (browser_hash ~ '^[0-9a-f]{64}$'),
    continuation_hash VARCHAR(64) UNIQUE CHECK (continuation_hash ~ '^[0-9a-f]{64}$'),
    consumed_at TIMESTAMPTZ,
    repository_id UUID,
    task_id UUID,
    verifier_envelope BYTEA CHECK (octet_length(verifier_envelope) BETWEEN 1 AND 4096),
    token_envelope BYTEA CHECK (octet_length(token_envelope) BETWEEN 1 AND 16384),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (repository_id,workspace_id) REFERENCES repositories(id,workspace_id) ON DELETE CASCADE,
    CHECK ((intent = 'DRAFT' AND repository_id IS NOT NULL AND task_id IS NOT NULL)
        OR (intent <> 'DRAFT' AND task_id IS NULL)),
    CHECK (expires_at > created_at AND expires_at <= created_at +
        CASE WHEN intent = 'DRAFT' THEN interval '15 minutes' ELSE interval '10 minutes' END),
    CHECK (consumed_at IS NULL OR (consumed_at >= created_at AND consumed_at < expires_at)),
    CHECK (token_envelope IS NULL OR (consumed_at IS NOT NULL AND intent <> 'SETUP')),
    UNIQUE (id,expires_at,repository_id,task_id)
);
CREATE INDEX idx_app_flow_expiry ON github_app_flows(expires_at);
CREATE INDEX idx_app_flow_actor ON github_app_flows(actor_id);
CREATE INDEX idx_app_flow_workspace ON github_app_flows(workspace_id);
CREATE INDEX idx_app_flow_task ON github_app_flows(task_id);
CREATE INDEX idx_app_flow_repo ON github_app_flows(repository_id);

-- Actor and workspace come from the grant. Deleting it also destroys the reviewed bytes.
CREATE TABLE github_draft_previews (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    flow_id UUID NOT NULL,
    repository_id UUID NOT NULL,
    task_id UUID NOT NULL,
    grant_expires_at TIMESTAMPTZ NOT NULL,
    pipeline_id UUID NOT NULL,
    run_attempt INTEGER NOT NULL CHECK (run_attempt > 0),
    binding_revision BIGINT NOT NULL CHECK (binding_revision > 0),
    opt_in_revision BIGINT NOT NULL CHECK (opt_in_revision > 0),
    base_ref VARCHAR(1024) NOT NULL CHECK (btrim(base_ref) <> ''),
    base_sha VARCHAR(40) NOT NULL CHECK (base_sha ~ '^[0-9a-f]{40}$'),
    base_tree_sha VARCHAR(40) NOT NULL CHECK (base_tree_sha ~ '^[0-9a-f]{40}$'),
    digest VARCHAR(64) NOT NULL CHECK (digest ~ '^[0-9a-f]{64}$'),
    file_count SMALLINT NOT NULL CHECK (file_count BETWEEN 1 AND 10),
    diff_bytes INTEGER NOT NULL CHECK (diff_bytes BETWEEN 1 AND 100000),
    patch_envelope BYTEA CHECK (octet_length(patch_envelope) BETWEEN 1 AND 4194304),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (flow_id,grant_expires_at,repository_id,task_id)
        REFERENCES github_app_flows(id,expires_at,repository_id,task_id) ON DELETE CASCADE,
    CHECK (expires_at > created_at AND expires_at <= grant_expires_at
        AND expires_at <= created_at + interval '15 minutes')
);
CREATE INDEX idx_draft_flow ON github_draft_previews(flow_id);
CREATE INDEX idx_draft_expiry ON github_draft_previews(expires_at);

-- No FK to transient preview content. The operation owns only reconciliation metadata.
-- Head ref is derived from the operation UUID. created_at fixes the commit timestamp.
CREATE TABLE github_draft_operations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    preview_id UUID NOT NULL UNIQUE,
    workspace_id UUID NOT NULL,
    repository_id UUID NOT NULL,
    task_id UUID NOT NULL,
    actor_id UUID NOT NULL,
    binding_revision BIGINT NOT NULL CHECK (binding_revision > 0),
    base_sha VARCHAR(40) NOT NULL CHECK (base_sha ~ '^[0-9a-f]{40}$'),
    expected_tree_sha VARCHAR(40) CHECK (expected_tree_sha ~ '^[0-9a-f]{40}$'),
    expected_commit_sha VARCHAR(40) CHECK (expected_commit_sha ~ '^[0-9a-f]{40}$'),
    pr_number BIGINT CHECK (pr_number > 0),
    base_ref VARCHAR(1024),
    digest VARCHAR(64) CHECK (digest ~ '^[0-9a-f]{64}$'),
    pr_url VARCHAR(320) CHECK (pr_url ~ '^https://github[.]com/[A-Za-z0-9-]+/[A-Za-z0-9_.-]+/pull/[1-9][0-9]*$'),
    reconciliation_from VARCHAR(32) CHECK (reconciliation_from IN
        ('TREE_PENDING', 'COMMIT_PENDING', 'REF_PENDING', 'PR_PENDING')),
    CHECK (pr_url IS NULL OR (pr_number IS NOT NULL AND stage = 'SUCCEEDED')),
    stage VARCHAR(32) NOT NULL CHECK (btrim(stage) <> ''),
    lease_epoch BIGINT NOT NULL DEFAULT 0 CHECK (lease_epoch >= 0),
    lease_until TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    resume_until TIMESTAMPTZ NOT NULL,
    terminal_at TIMESTAMPTZ,
    FOREIGN KEY (repository_id,workspace_id) REFERENCES repositories(id,workspace_id) ON DELETE CASCADE,
    CHECK (resume_until > created_at AND resume_until <= created_at + interval '15 minutes'),
    CHECK (terminal_at IS NULL OR terminal_at >= created_at)
);
CREATE INDEX idx_draft_op_retention ON github_draft_operations((coalesce(terminal_at,resume_until)));
CREATE INDEX idx_draft_op_actor ON github_draft_operations(actor_id);
CREATE INDEX idx_draft_op_task ON github_draft_operations(task_id);
CREATE INDEX idx_draft_op_repo ON github_draft_operations(repository_id);

-- Authorization is single-use. A redirect creates a new flow rather than recycling state.
CREATE FUNCTION github_guard_app_flow() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF (NEW.id, NEW.workspace_id, NEW.actor_id, NEW.intent, NEW.state_hash, NEW.browser_hash,
        NEW.repository_id, NEW.task_id, NEW.created_at, NEW.expires_at)
        IS DISTINCT FROM
       (OLD.id, OLD.workspace_id, OLD.actor_id, OLD.intent, OLD.state_hash, OLD.browser_hash,
        OLD.repository_id, OLD.task_id, OLD.created_at, OLD.expires_at)
       OR (OLD.consumed_at IS NOT NULL AND NEW.consumed_at IS DISTINCT FROM OLD.consumed_at)
    THEN
        RAISE EXCEPTION 'GitHub authorization scope is immutable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER trg_github_app_flow BEFORE UPDATE ON github_app_flows
    FOR EACH ROW EXECUTE FUNCTION github_guard_app_flow();

-- A different patch requires a different preview and fresh consent. Cancellation only erases bytes.
CREATE FUNCTION github_guard_preview() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.patch_envelope IS NOT NULL AND NEW.patch_envelope IS NULL
        AND (to_jsonb(NEW) - 'patch_envelope') = (to_jsonb(OLD) - 'patch_envelope')
    THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'Reviewed draft is immutable' USING ERRCODE = '23514';
END;
$$;
CREATE TRIGGER trg_github_preview BEFORE UPDATE ON github_draft_previews
    FOR EACH ROW EXECUTE FUNCTION github_guard_preview();

CREATE FUNCTION github_guard_operation() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF (NEW.id, NEW.preview_id, NEW.workspace_id, NEW.repository_id, NEW.task_id, NEW.actor_id,
        NEW.binding_revision, NEW.base_sha, NEW.created_at, NEW.resume_until, NEW.base_ref, NEW.digest)
        IS DISTINCT FROM
       (OLD.id, OLD.preview_id, OLD.workspace_id, OLD.repository_id, OLD.task_id, OLD.actor_id,
        OLD.binding_revision, OLD.base_sha, OLD.created_at, OLD.resume_until, OLD.base_ref, OLD.digest)
       OR (OLD.pr_url IS NOT NULL AND NEW.pr_url IS DISTINCT FROM OLD.pr_url)
       OR (OLD.pr_number IS NOT NULL AND NEW.pr_number IS DISTINCT FROM OLD.pr_number)
       OR (OLD.terminal_at IS NOT NULL AND NEW.terminal_at IS DISTINCT FROM OLD.terminal_at)
       OR NEW.lease_epoch < OLD.lease_epoch
    THEN
        RAISE EXCEPTION 'Draft scope, deadline or fence violation' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER trg_github_draft_operation BEFORE UPDATE ON github_draft_operations
    FOR EACH ROW EXECUTE FUNCTION github_guard_operation();
