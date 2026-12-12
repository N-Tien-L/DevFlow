package io.devflow.gitci.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Bounded retention for verified delivery history; never touches current connection state. */
@Component
class GitHubDeliveryAttemptCleanup {
    private static final Logger log = LoggerFactory.getLogger(GitHubDeliveryAttemptCleanup.class);
    private static final int BATCH = 1000;
    private static final int MAX_BATCHES = 10;

    private final JdbcTemplate jdbc;
    private final RepositorySecretProperties properties;

    GitHubDeliveryAttemptCleanup(JdbcTemplate jdbc, RepositorySecretProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }

    @Scheduled(cron = "${devflow.gitci.repository-secrets.cleanup-cron:0 30 4 * * *}", zone = "UTC")
    void clean() {
        int retentionDays = Math.min(365, Math.max(1, properties.getRetentionDays()));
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