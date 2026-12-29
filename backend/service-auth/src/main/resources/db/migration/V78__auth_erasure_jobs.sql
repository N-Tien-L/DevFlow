-- T-085 W6.5 and W6.6: what the other services still have to erase after a deletion in Auth.

CREATE TABLE split_erasure_jobs (
    id          UUID        PRIMARY KEY,
    kind        TEXT        NOT NULL CHECK (kind IN ('WORKSPACE', 'USER')),
    subject_id  UUID        NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL,
    UNIQUE (kind, subject_id)
);

-- One row for each service, so that a stopped one holds up none of the others.
CREATE TABLE split_erasure_steps (
    job_id          UUID        NOT NULL REFERENCES split_erasure_jobs (id) ON DELETE CASCADE,
    participant     TEXT        NOT NULL CHECK (participant IN ('board', 'gitci', 'ai', 'notification')),
    passes          SMALLINT    NOT NULL DEFAULT 0 CHECK (passes BETWEEN 0 AND 2),
    attempts        INTEGER     NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at TIMESTAMPTZ NOT NULL,
    lease           UUID,
    lease_until     TIMESTAMPTZ,
    PRIMARY KEY (job_id, participant),
    CHECK ((lease IS NULL) = (lease_until IS NULL))
);

CREATE INDEX idx_split_erasure_steps_due ON split_erasure_steps (participant, next_attempt_at) WHERE passes < 2;
