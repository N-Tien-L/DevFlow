-- T-085 W6.2: GitCI consumes its first broker event, task.references_removed from Board.

CREATE TABLE split_transport_receipts (
    consumer        TEXT        NOT NULL,
    event_id        UUID        NOT NULL,
    event_type      TEXT        NOT NULL,
    workspace_id    UUID        NOT NULL,
    aggregate_id    UUID        NOT NULL,
    sequence_number BIGINT      NOT NULL,
    processed_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, event_id)
);

CREATE TABLE split_transport_cursors (
    consumer        TEXT        NOT NULL,
    producer        TEXT        NOT NULL,
    workspace_id    UUID        NOT NULL,
    aggregate_id    UUID        NOT NULL,
    last_sequence   BIGINT      NOT NULL DEFAULT 0,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, producer, workspace_id, aggregate_id)
);

CREATE TABLE split_transport_parked (
    consumer        TEXT        NOT NULL,
    producer        TEXT        NOT NULL,
    workspace_id    UUID        NOT NULL,
    aggregate_id    UUID        NOT NULL,
    sequence_number BIGINT      NOT NULL,
    event_id        UUID        NOT NULL,
    event_type      TEXT        NOT NULL,
    schema_version  INT         NOT NULL,
    occurred_at     TIMESTAMPTZ NOT NULL,
    correlation_id  UUID        NOT NULL,
    causation_id    UUID        NOT NULL,
    payload_json    JSONB       NOT NULL,
    parked_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, producer, workspace_id, aggregate_id, sequence_number)
);

CREATE TABLE split_transport_consumer_retries (
    consumer TEXT NOT NULL,
    event_id UUID NOT NULL,
    attempts INTEGER NOT NULL CHECK (attempts BETWEEN 1 AND 5),
    PRIMARY KEY (consumer, event_id)
);

-- Tasks that Board deleted for good. No webhook may link one of them again.
CREATE TABLE split_removed_tasks (
    task_id      UUID        PRIMARY KEY,
    workspace_id UUID        NOT NULL,
    removed_at   TIMESTAMPTZ NOT NULL
);
