-- One shared AI summary for each task and language. input_hash says what it was made from, so a changed task shows it as old.
CREATE TABLE ai_task_summaries (
    task_id       UUID        NOT NULL,
    language      VARCHAR(2)  NOT NULL CONSTRAINT ck_ai_task_summaries_language CHECK (language IN ('vi', 'en')),
    workspace_id  UUID        NOT NULL,
    input_hash    VARCHAR(64),
    content       TEXT,
    created_at    TIMESTAMPTZ,
    -- Whoever holds the claim is asking the model now. A crashed claim ends by itself.
    claim_id      UUID,
    claimed_until TIMESTAMPTZ,
    PRIMARY KEY (task_id, language),
    CONSTRAINT ck_ai_task_summaries_content CHECK ((content IS NULL) = (input_hash IS NULL)
        AND (content IS NULL) = (created_at IS NULL)),
    CONSTRAINT ck_ai_task_summaries_claim CHECK ((claim_id IS NULL) = (claimed_until IS NULL))
);
CREATE INDEX idx_ai_task_summaries_workspace ON ai_task_summaries (workspace_id);
