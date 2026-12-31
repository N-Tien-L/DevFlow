-- One stored analysis for each failed run, its settings and its daily count (ci-ai-flow-redesign).
CREATE TABLE ai_ci_analyses (
    pipeline_id         UUID         PRIMARY KEY,
    workspace_id        UUID         NOT NULL,
    failure_id          UUID,
    group_id            UUID,
    state               VARCHAR(16)  NOT NULL,
    reason              VARCHAR(32),
    -- The run whose row holds the text when the group already had one.
    source_pipeline_id  UUID         REFERENCES ai_ci_analyses (pipeline_id) ON DELETE SET NULL,
    content             TEXT,
    model               VARCHAR(255),
    last_attempt_failed BOOLEAN      NOT NULL DEFAULT FALSE,
    attempts            INTEGER      NOT NULL DEFAULT 0,
    due_at              TIMESTAMPTZ,
    lease_until         TIMESTAMPTZ,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_ai_ci_analyses_state
        CHECK (state IN ('WAITING', 'RUNNING', 'READY', 'TEAM_FIX', 'SKIPPED', 'FAILED')),
    CONSTRAINT ck_ai_ci_analyses_ready
        CHECK (state <> 'READY' OR content IS NOT NULL OR source_pipeline_id IS NOT NULL)
);
CREATE INDEX idx_ai_ci_analyses_due ON ai_ci_analyses (due_at) WHERE state = 'WAITING';
CREATE INDEX idx_ai_ci_analyses_group ON ai_ci_analyses (workspace_id, group_id);

CREATE TABLE ai_ci_analysis_settings (
    workspace_id UUID        PRIMARY KEY,
    enabled      BOOLEAN     NOT NULL,
    daily_limit  INTEGER     NOT NULL CONSTRAINT ck_ai_ci_analysis_settings_limit CHECK (daily_limit BETWEEN 1 AND 500),
    language     VARCHAR(2)  NOT NULL CONSTRAINT ck_ai_ci_analysis_settings_language CHECK (language IN ('vi', 'en')),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE ai_ci_analysis_days (
    workspace_id UUID    NOT NULL,
    day          DATE    NOT NULL,
    used         INTEGER NOT NULL CHECK (used >= 0),
    PRIMARY KEY (workspace_id, day)
);
