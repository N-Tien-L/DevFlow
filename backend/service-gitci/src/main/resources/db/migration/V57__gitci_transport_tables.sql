-- T-085 D4 Task 6.2: GitCI local transport and fixture idempotency tables (separate from Appendix B domain catalog).

CREATE TABLE split_transport_deliveries (
    id              UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    event_id        UUID        NOT NULL,
    destination     TEXT        NOT NULL,
    sequence_number BIGINT      NOT NULL,
    status          TEXT        NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'CONFIRMED', 'QUARANTINED')),
    attempt_count   INT         NOT NULL DEFAULT 0,
    lease_owner     TEXT,
    lease_expires_at TIMESTAMPTZ,
    last_error      TEXT,
    confirmed_at    TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (event_id, destination)
);

CREATE INDEX idx_split_gitci_deliveries_pending
    ON split_transport_deliveries (status, lease_expires_at)
    WHERE status = 'PENDING';

CREATE TABLE split_transport_sequences (
    producer        TEXT        NOT NULL,
    workspace_id    UUID        NOT NULL,
    aggregate_id    UUID        NOT NULL,
    destination     TEXT        NOT NULL,
    last_sequence   BIGINT      NOT NULL DEFAULT 0,
    PRIMARY KEY (producer, workspace_id, aggregate_id, destination)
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
