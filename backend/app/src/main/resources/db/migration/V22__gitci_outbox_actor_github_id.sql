-- DevFlow T-049: Git actor attribution (gitci module owns git_domain_event_outbox).
-- The webhook sender's numeric GitHub id for PR rows (sender.type = User only). Resolved to a DevFlow user through
-- AuthApi when the row is published; never copied into any event, API response or log line.
ALTER TABLE git_domain_event_outbox ADD COLUMN actor_github_id BIGINT NULL;
ALTER TABLE git_domain_event_outbox ADD CONSTRAINT ck_git_outbox_actor_github_id
    CHECK (actor_github_id IS NULL OR (actor_github_id > 0 AND event_type <> 'git.commit_linked'));
