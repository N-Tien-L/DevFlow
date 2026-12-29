-- What became of an AI answer (closed-loop-ci-memory). It holds no prompt, no answer, no task and no user.
CREATE TABLE ai_answer_outcomes (
    id           UUID         PRIMARY KEY,
    workspace_id UUID         NOT NULL,
    feature      VARCHAR(32)  NOT NULL,
    model        VARCHAR(255) NOT NULL,
    outcome      VARCHAR(16)  NOT NULL DEFAULT 'SHOWN',
    shown_at     TIMESTAMPTZ  NOT NULL,
    reported_at  TIMESTAMPTZ,
    CONSTRAINT ck_ai_answer_outcomes_feature CHECK (feature IN ('suggested_fix', 'ai_checklist')),
    CONSTRAINT ck_ai_answer_outcomes_outcome CHECK (outcome IN ('SHOWN', 'ACCEPTED', 'CHANGED', 'REJECTED')),
    CONSTRAINT ck_ai_answer_outcomes_reported CHECK ((outcome = 'SHOWN') = (reported_at IS NULL))
);

-- Serves the daily deletion of records older than 90 days.
CREATE INDEX idx_ai_answer_outcomes_shown ON ai_answer_outcomes (shown_at);
