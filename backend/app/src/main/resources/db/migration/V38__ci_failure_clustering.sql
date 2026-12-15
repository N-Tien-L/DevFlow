CREATE TABLE ci_failure_clusters (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repository_id UUID NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_failure_clusters_repository ON ci_failure_clusters(repository_id, id);

ALTER TABLE ci_failures
    ADD COLUMN cluster_id UUID REFERENCES ci_failure_clusters(id) ON DELETE SET NULL,
    ADD COLUMN normalized_hash VARCHAR(64) CHECK (normalized_hash ~ '^[0-9a-f]{64}$'),
    ADD COLUMN normalization_version INTEGER CHECK (normalization_version > 0),
    ADD COLUMN model_key VARCHAR(255),
    ADD COLUMN match_method TEXT CHECK (match_method IN ('SEED', 'VECTOR', 'STACK_HASH')),
    ADD COLUMN similarity DOUBLE PRECISION CHECK (similarity BETWEEN -1 AND 1),
    ADD COLUMN assigned_at TIMESTAMPTZ,
    ADD CONSTRAINT ck_failure_match CHECK (
        (match_method IS NOT DISTINCT FROM 'VECTOR') = (similarity IS NOT NULL)
        AND (cluster_id IS NULL OR (normalized_hash IS NOT NULL AND match_method IS NOT NULL AND assigned_at IS NOT NULL))
    );
CREATE INDEX idx_ci_failure_hash ON ci_failures(normalization_version, normalized_hash)
    WHERE normalized_hash IS NOT NULL;
CREATE INDEX idx_ci_failure_members ON ci_failures(cluster_id, assigned_at, id) WHERE cluster_id IS NOT NULL;

CREATE TABLE ci_failure_cluster_jobs (
    failure_id UUID PRIMARY KEY REFERENCES ci_failures(id) ON DELETE CASCADE,
    event_id UUID NOT NULL UNIQUE,
    correlation_id UUID NOT NULL,
    status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','PROCESSING','ASSIGNED','SKIPPED','FAILED')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    claim_token UUID,
    lease_until TIMESTAMPTZ
);
CREATE INDEX idx_cluster_due ON ci_failure_cluster_jobs(next_attempt_at, failure_id) WHERE status='PENDING';
CREATE INDEX idx_cluster_leases ON ci_failure_cluster_jobs(lease_until) WHERE status='PROCESSING';

-- Plain PostgreSQL and restricted roles must still support normalized hash matching.
DO $migration$
BEGIN
    IF EXISTS (SELECT FROM pg_available_extensions WHERE name = 'vector') THEN
        BEGIN
            CREATE EXTENSION IF NOT EXISTS vector;
            ALTER TABLE ci_failures ADD COLUMN embedding vector(1536);
        EXCEPTION WHEN insufficient_privilege THEN
            RAISE WARNING 'Vector provisioning restricted. CI clustering will use normalized hashes.';
        END;
    ELSE
        RAISE WARNING 'Vector extension unavailable. CI clustering will use normalized hashes.';
    END IF;
END
$migration$;
