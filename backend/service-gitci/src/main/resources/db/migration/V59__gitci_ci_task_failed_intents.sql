-- T-085 D5 Task 7.2: Durable per-task ci.task_failed intents (separate from Appendix B domain catalog).

CREATE TABLE split_ci_task_failed_intents (
    event_id        UUID        PRIMARY KEY,
    pipeline_id     UUID        NOT NULL,
    task_id         UUID        NOT NULL,
    repository_id   UUID        NOT NULL,
    workspace_id    UUID        NOT NULL,
    provider_run_id TEXT        NOT NULL,
    run_attempt     INT         NOT NULL CHECK (run_attempt > 0),
    repo            TEXT        NOT NULL,
    commit_sha      TEXT        NOT NULL,
    correlation_id  UUID        NOT NULL,
    causation_id    UUID        NOT NULL,
    occurred_at     TIMESTAMPTZ NOT NULL,
    status          TEXT        NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'PUBLISHED', 'FAILED')),
    published_at    TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (pipeline_id, task_id)
);

CREATE INDEX idx_split_ci_task_failed_intents_pending
    ON split_ci_task_failed_intents (status, created_at)
    WHERE status = 'PENDING';
