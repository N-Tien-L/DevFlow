package io.devflow.gitci.internal;

import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Removes only old completed receipts, in bounded batches. */
@Component
class GitHubWebhookReceiptCleanup {
    private static final Logger log = LoggerFactory.getLogger(GitHubWebhookReceiptCleanup.class);
    private final JdbcTemplate jdbc;
    private final GitHubWebhookProperties properties;
    private final WorkspaceWriteFence writeFence;
    private final TransactionTemplate transactions;

    GitHubWebhookReceiptCleanup(JdbcTemplate jdbc, GitHubWebhookProperties properties) {
        this(jdbc, properties, null, WorkspaceWriteFence.legacyBackwardCompatible());
    }

    @Autowired
    GitHubWebhookReceiptCleanup(JdbcTemplate jdbc, GitHubWebhookProperties properties,
                                PlatformTransactionManager manager, WorkspaceWriteFence writeFence) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.writeFence = writeFence;
        this.transactions = manager == null ? null : new TransactionTemplate(manager);
    }

    @Scheduled(cron = "${devflow.gitci.github-webhook.cleanup-cron:0 0 4 * * *}", zone = "UTC")
    void clean() {
        if (!properties.isEnabled()) return;
        if (transactions == null) {
            cleanInTransaction();
        } else {
            transactions.executeWithoutResult(ignored -> cleanInTransaction());
        }
    }

    private void cleanInTransaction() {
        try {
            List<UUID> workspaces = jdbc.queryForList("""
                    SELECT DISTINCT r.workspace_id FROM github_webhook_receipts rr
                    JOIN repositories r ON r.id=rr.repository_id
                    WHERE rr.status = 'COMPLETED'
                      AND rr.created_at < CURRENT_TIMESTAMP - INTERVAL '7 days'
                    ORDER BY r.workspace_id
                    """, UUID.class);
            if (workspaces != null && !workspaces.isEmpty()) writeFence.requireAll(workspaces);
            jdbc.update("DELETE FROM github_webhook_receipts WHERE id IN "
                    + "(SELECT id FROM github_webhook_receipts WHERE status = 'COMPLETED' "
                    + "AND created_at < CURRENT_TIMESTAMP - INTERVAL '7 days' "
                    + "ORDER BY created_at LIMIT 1000 FOR UPDATE SKIP LOCKED)");
        } catch (WorkspaceWriteDeniedException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("GitHub webhook receipt cleanup failed");
        }
    }
}
