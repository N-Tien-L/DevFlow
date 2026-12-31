-- One row for each reviewed plan whose tasks were created, so that sending it again creates nothing twice.
CREATE TABLE board_plan_receipts (
    board_id    UUID        NOT NULL REFERENCES boards(id) ON DELETE CASCADE,
    actor_id    UUID        NOT NULL,
    plan_id     UUID        NOT NULL,
    fingerprint VARCHAR(64) NOT NULL,
    task_ids    UUID[]      NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (board_id, actor_id, plan_id)
);
CREATE INDEX idx_board_plan_receipts_created ON board_plan_receipts (created_at);
