-- DevFlow T-073: Board-owned idempotency receipts for atomic reviewed-draft board saves.
-- Guarantees retries after a lost response return the already-created board instead of creating a duplicate.

CREATE TABLE board_draft_save_receipts (
    workspace_id        UUID        NOT NULL,
    actor_id            UUID        NOT NULL,
    idempotency_key     UUID        NOT NULL,
    request_fingerprint VARCHAR(64) NOT NULL,
    board_id            UUID        NOT NULL REFERENCES boards(id) ON DELETE CASCADE,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at          TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (workspace_id, actor_id, idempotency_key)
);

CREATE INDEX idx_board_draft_save_receipts_expires
    ON board_draft_save_receipts (expires_at);

CREATE INDEX idx_board_draft_save_receipts_board
    ON board_draft_save_receipts (board_id);
