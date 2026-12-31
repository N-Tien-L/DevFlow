-- A file can belong to a comment. Older files belong to none (ci-ai-flow-redesign).
ALTER TABLE task_attachments
    ADD COLUMN comment_id UUID REFERENCES task_comments(id) ON DELETE SET NULL;
CREATE INDEX idx_task_attachments_comment ON task_attachments (comment_id) WHERE comment_id IS NOT NULL;
