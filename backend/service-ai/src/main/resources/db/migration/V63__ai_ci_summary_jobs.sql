CREATE TABLE split_ai_ci_summary_jobs (
    workspace_id UUID NOT NULL,
    pipeline_id UUID NOT NULL,
    failure_id UUID NOT NULL,
    provider_run_id VARCHAR(255) NOT NULL,
    run_attempt INTEGER NOT NULL CHECK (run_attempt > 0),
    repo VARCHAR(255) NOT NULL,
    commit_sha VARCHAR(64) NOT NULL,
    correlation_id UUID NOT NULL,
    cause_id UUID NOT NULL,
    attempt_key UUID NOT NULL UNIQUE DEFAULT gen_random_uuid(),
    state TEXT NOT NULL CHECK (state IN (
        'PENDING', 'READING', 'IN_FLIGHT', 'UNCERTAIN', 'EXCERPT_UNAVAILABLE', 'OUTPUT_REJECTED', 'COMPLETE')),
    provider_id VARCHAR(100),
    claim_token UUID,
    lease_until TIMESTAMPTZ,
    read_attempts INTEGER NOT NULL DEFAULT 0 CHECK (read_attempts BETWEEN 0 AND 5),
    next_attempt_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (workspace_id, pipeline_id),
    CHECK ((state IN ('READING', 'IN_FLIGHT')) = (claim_token IS NOT NULL AND lease_until IS NOT NULL)),
    CHECK (state NOT IN ('IN_FLIGHT', 'UNCERTAIN', 'OUTPUT_REJECTED', 'COMPLETE') OR provider_id IS NOT NULL)
);

CREATE INDEX split_ai_ci_summary_due ON split_ai_ci_summary_jobs (state, next_attempt_at);
CREATE INDEX split_ai_ci_summary_leases ON split_ai_ci_summary_jobs (state, lease_until)
    WHERE state IN ('READING', 'IN_FLIGHT');
