-- Tables without a JPA entity. PostgreSQL gets them from Flyway.
CREATE TABLE IF NOT EXISTS ai_task_summaries (
    task_id       UUID       NOT NULL,
    language      VARCHAR(2) NOT NULL,
    workspace_id  UUID       NOT NULL,
    input_hash    VARCHAR(64),
    content       TEXT,
    created_at    TIMESTAMP WITH TIME ZONE,
    claim_id      UUID,
    claimed_until TIMESTAMP WITH TIME ZONE,
    PRIMARY KEY (task_id, language)
);
