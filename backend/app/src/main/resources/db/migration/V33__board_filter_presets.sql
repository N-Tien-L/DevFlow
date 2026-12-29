-- DevFlow T-068: server-persisted user and shared board filter presets.
-- Table ownership: Board module owns board_filter_presets.
-- Cross-module owner_user_id remains a soft reference (no FK to auth.users).

CREATE TABLE board_filter_presets (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    board_id UUID NOT NULL REFERENCES boards(id) ON DELETE CASCADE,
    owner_user_id UUID NOT NULL,
    scope VARCHAR(16) NOT NULL,
    name VARCHAR(80) NOT NULL,
    criteria_json TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_board_filter_presets_scope CHECK (scope IN ('USER', 'BOARD')),
    CONSTRAINT ck_board_filter_presets_name_nonblank CHECK (length(btrim(name)) > 0)
);

CREATE UNIQUE INDEX uq_board_filter_presets_user
    ON board_filter_presets (board_id, owner_user_id, lower(name))
    WHERE scope = 'USER';

CREATE UNIQUE INDEX uq_board_filter_presets_board
    ON board_filter_presets (board_id, lower(name))
    WHERE scope = 'BOARD';

CREATE INDEX idx_board_filter_presets_board_scope_owner
    ON board_filter_presets (board_id, scope, owner_user_id);

CREATE INDEX idx_board_filter_presets_owner
    ON board_filter_presets (owner_user_id);
