-- DevFlow T-077: Task comment emoji reactions.
-- Table ownership: Board module owns task_comment_reactions.
-- Cross-module user references (user_id) remain soft UUIDs without FK to auth tables.

CREATE TABLE task_comment_reactions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    comment_id UUID NOT NULL,
    user_id UUID NOT NULL,
    emoji VARCHAR(32) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_task_comment_reactions_comment
        FOREIGN KEY (comment_id) REFERENCES task_comments(id) ON DELETE CASCADE,
    CONSTRAINT uq_task_comment_reaction
        UNIQUE (comment_id, user_id, emoji),
    CONSTRAINT ck_task_comment_reactions_emoji
        CHECK (emoji IN ('THUMBS_UP', 'HEART', 'LAUGH', 'HOORAY', 'ROCKET', 'EYES'))
);

CREATE INDEX idx_task_comment_reactions_comment_emoji
    ON task_comment_reactions (comment_id, emoji);

CREATE INDEX idx_task_comment_reactions_user
    ON task_comment_reactions (user_id);
