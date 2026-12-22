package io.devflow.gitci.internal;

import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Bounded retention for verified delivery history; never touches current connection state. */
@Component
class GitHubDeliveryAttemptCleanup {
    private static final Logger log = LoggerFactory.getLogger(GitHubDeliveryAttemptCleanup.class);
    private static final int BATCH = 1000;
    private static final int MAX_BATCHES = 10;

    private final JdbcTemplate jdbc;
    private final RepositorySecretProperties properties;
    private final WorkspaceWriteFence writeFence;
    private final TransactionTemplate transactions;

    GitHubDeliveryAttemptCleanup(JdbcTemplate jdbc, RepositorySecretProperties properties) {
        this(jdbc, properties, null, WorkspaceWriteFence.legacyBackwardCompatible());
    }

    @Autowired
    GitHubDeliveryAttemptCleanup(JdbcTemplate jdbc, RepositorySecretProperties properties,
                                 PlatformTransactionManager manager, WorkspaceWriteFence writeFence) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.writeFence = writeFence;
        this.transactions = manager == null ? null : new TransactionTemplate(manager);
    }

    @Scheduled(cron = "${devflow.gitci.repository-secrets.cleanup-cron:0 30 4 * * *}", zone = "UTC")
    void clean() {
        if (transactions == null) {
            cleanInTransaction();
        } else {
            transactions.executeWithoutResult(ignored -> cleanInTransaction());
        }
    }

    private void cleanInTransaction() {
        int retentionDays = Math.min(365, Math.max(1, properties.getRetentionDays()));
        var workspaces = new TreeSet<UUID>();
        List<UUID> attemptWorkspaces = jdbc.queryForList("""
                SELECT DISTINCT r.workspace_id FROM github_webhook_delivery_attempts a
                JOIN repositories r ON r.id=a.repository_id
                WHERE a.occurred_at < CURRENT_TIMESTAMP - (? * INTERVAL '1 day')
                ORDER BY r.workspace_id
                """, UUID.class, retentionDays);
        if (attemptWorkspaces != null) workspaces.addAll(attemptWorkspaces);
        List<UUID> repositoryWorkspaces = jdbc.queryForList("""
                SELECT DISTINCT workspace_id FROM repositories
                WHERE previous_secret_valid_until IS NOT NULL
                  AND previous_secret_valid_until <= CURRENT_TIMESTAMP
                ORDER BY workspace_id
                """, UUID.class);
        if (repositoryWorkspaces != null) workspaces.addAll(repositoryWorkspaces);
        if (!workspaces.isEmpty()) writeFence.requireAll(workspaces);

        int removed = 0;
        try {
            for (int batch = 0; batch < MAX_BATCHES; batch++) {
                int count = jdbc.update("DELETE FROM github_webhook_delivery_attempts WHERE id IN "
                        + "(SELECT id FROM github_webhook_delivery_attempts "
                        + "WHERE occurred_at < CURRENT_TIMESTAMP - (? * INTERVAL '1 day') "
                        + "ORDER BY occurred_at LIMIT " + BATCH + " FOR UPDATE SKIP LOCKED)", retentionDays);
                removed += count;
                if (count < BATCH) break;
            }
            if (removed > 0) {
                log.info("GitHub delivery attempt retention removed rows={} retentionDays={}", removed, retentionDays);
            }
        } catch (RuntimeException ex) {
            log.warn("GitHub delivery attempt cleanup failed exceptionType={}", ex.getClass().getSimpleName());
        }

        int cleared = 0;
        try {
            for (int batch = 0; batch < MAX_BATCHES; batch++) {
                int count = jdbc.update("UPDATE repositories "
                        + "SET previous_webhook_secret_ciphertext = NULL, previous_secret_valid_until = NULL, "
                        + "updated_at = CURRENT_TIMESTAMP "
                        + "WHERE id IN (SELECT id FROM repositories "
                        + "WHERE previous_secret_valid_until IS NOT NULL "
                        + "AND previous_secret_valid_until <= CURRENT_TIMESTAMP "
                        + "ORDER BY previous_secret_valid_until LIMIT " + BATCH + " FOR UPDATE SKIP LOCKED)");
                cleared += count;
                if (count < BATCH) break;
            }
            if (cleared > 0) {
                log.info("Expired rotated GitHub webhook secrets cleared rows={}", cleared);
            }
        } catch (RuntimeException ex) {
            log.warn("Expired rotated GitHub webhook secret cleanup failed exceptionType={}",
                    ex.getClass().getSimpleName());
        }
    }
}
