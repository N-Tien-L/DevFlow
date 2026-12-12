-- Board-owned mention references for task comments (T-056). User ids are soft references to Auth.
CREATE TABLE task_comment_mentions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    comment_id UUID NOT NULL,
    user_id UUID NOT NULL,
    start_offset INT NOT NULL,
    end_offset INT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_task_comment_mentions_comment
        FOREIGN KEY (comment_id) REFERENCES task_comments(id) ON DELETE CASCADE,
    CONSTRAINT uq_task_comment_mentions_comment_user UNIQUE (comment_id, user_id),
    CONSTRAINT ck_task_comment_mentions_offsets
        CHECK (start_offset >= 0 AND end_offset > start_offset)
);

CREATE INDEX idx_task_comment_mentions_comment ON task_comment_mentions(comment_id);
CREATE INDEX idx_task_comment_mentions_user ON task_comment_mentions(user_id);
