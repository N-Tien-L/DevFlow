package io.devflow.gitci.internal;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Runs even with onboarding and publication disabled. Never performs provider calls. */
@Component
public class GitHubAppCleanup {
    private static final Logger log = LoggerFactory.getLogger(GitHubAppCleanup.class);
    private final JdbcTemplate jdbc;
    private final WorkspaceWriteFence fence;
    private final TransactionTemplate transactions;

    GitHubAppCleanup(JdbcTemplate jdbc, WorkspaceWriteFence fence, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.fence = fence;
        this.transactions = new TransactionTemplate(manager);
    }

    @Scheduled(cron = "${devflow.gitci.github-app.cleanup-cron:*/30 * * * * *}", zone = "UTC")
    public void clean() {
        try {
            // Discover candidates without holding row locks across Auth lifecycle decisions.
            var scopes = jdbc.queryForList("""
                    SELECT workspace_id FROM (
                        SELECT workspace_id, expires_at AS due FROM github_app_flows WHERE expires_at <= now()
                        UNION ALL
                        SELECT f.workspace_id, p.expires_at FROM github_draft_previews p
                            JOIN github_app_flows f ON f.id=p.flow_id WHERE p.expires_at <= now()
                        UNION ALL
                        SELECT workspace_id, coalesce(terminal_at,resume_until) + interval '720 hours'
                            FROM github_draft_operations
                            WHERE coalesce(terminal_at,resume_until) <= now() - interval '720 hours'
                    ) candidates GROUP BY workspace_id ORDER BY min(due),workspace_id LIMIT 64
                    """, UUID.class);
            int removed = 0;
            for (UUID scope : scopes) {
                try {
                    removed += transactions.execute(status -> purge(scope));
                } catch (WorkspaceWriteDeniedException denied) {
                    // Erasure has priority and deletes its own rows.
                    log.warn("GitHub App retention skipped a denied workspace");
                }
            }
            // App lifecycle receipts contain no workspace identity.
            removed += jdbc.update("""
                    DELETE FROM github_app_lifecycle_receipts WHERE delivery_id IN (
                        SELECT delivery_id FROM github_app_lifecycle_receipts
                        WHERE received_at <= now() - interval '24 hours'
                        ORDER BY received_at LIMIT 1000 FOR UPDATE SKIP LOCKED)
                    """);
            if (removed > 0) log.info("GitHub App retention removed rows={}", removed);
        } catch (RuntimeException ex) {
            log.warn("GitHub App retention failed exceptionType={}", ex.getClass().getSimpleName());
        }
    }

    private int purge(UUID workspace) {
        fence.require(workspace);
        int removed = jdbc.update("""
                DELETE FROM github_app_flows WHERE id IN (
                    SELECT id FROM github_app_flows WHERE workspace_id=? AND expires_at <= now()
                    ORDER BY expires_at LIMIT 256 FOR UPDATE SKIP LOCKED)
                """, workspace);
        removed += jdbc.update("""
                DELETE FROM github_draft_previews WHERE id IN (
                    SELECT p.id FROM github_draft_previews p JOIN github_app_flows f ON f.id=p.flow_id
                    WHERE f.workspace_id=? AND p.expires_at <= now()
                    ORDER BY p.expires_at LIMIT 256 FOR UPDATE OF p SKIP LOCKED)
                """, workspace);
        return removed + jdbc.update("""
                DELETE FROM github_draft_operations WHERE id IN (
                    SELECT id FROM github_draft_operations WHERE workspace_id=?
                        AND coalesce(terminal_at,resume_until) <= now() - interval '720 hours'
                    ORDER BY coalesce(terminal_at,resume_until) LIMIT 256 FOR UPDATE SKIP LOCKED)
                """, workspace);
    }
}
