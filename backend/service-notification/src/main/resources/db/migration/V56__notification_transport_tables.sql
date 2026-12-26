-- T-085 D4 Task 6.2: Notification local transport and fixture idempotency tables (separate from Appendix B domain catalog).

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

CREATE TABLE split_transport_quarantine (
    id              UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    consumer        TEXT        NOT NULL,
    destination     TEXT        NOT NULL,
    event_id        UUID        NOT NULL,
    event_type      TEXT        NOT NULL,
    workspace_id    UUID        NOT NULL,
    aggregate_id    UUID        NOT NULL,
    producer        TEXT        NOT NULL,
    sequence_number BIGINT      NOT NULL,
    correlation_id  UUID        NOT NULL,
    causation_id    UUID        NOT NULL,
    schema_version  INT         NOT NULL,
    occurred_at     TIMESTAMPTZ NOT NULL,
    payload_json    JSONB       NOT NULL,
    reason          TEXT        NOT NULL,
    attempts        INT         NOT NULL DEFAULT 0,
    quarantined_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    replayed_at     TIMESTAMPTZ,
    UNIQUE (consumer, event_id)
);

CREATE TABLE split_transport_replay_audit (
    id              UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    consumer        TEXT        NOT NULL,
    event_id        UUID        NOT NULL,
    operator_id     TEXT        NOT NULL,
    reason          TEXT        NOT NULL,
    correlation_id  UUID        NOT NULL,
    outcome         TEXT        NOT NULL,
    requested_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE split_fixture_idempotency (
    environment     TEXT        NOT NULL,
    fixture_version TEXT        NOT NULL,
    logical_key     TEXT        NOT NULL,
    resource_id     UUID        NOT NULL,
    resource_key    TEXT,
    operator_id     TEXT        NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (environment, fixture_version, logical_key)
);
