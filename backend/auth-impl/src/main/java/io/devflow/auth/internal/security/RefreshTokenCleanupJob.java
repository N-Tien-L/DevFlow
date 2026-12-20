package io.devflow.auth.internal.security;

import io.devflow.auth.internal.repository.RefreshTokenRepository;
import io.devflow.auth.internal.support.AuthMetrics;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Daily purge of expired refresh-token records. Used but unexpired rows are kept so reuse
 * detection remains effective until the token's original expiry.
 */
@Component
public class RefreshTokenCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(RefreshTokenCleanupJob.class);

    private final RefreshTokenRepository refreshTokenRepository;
    private final AuthMetrics metrics;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public RefreshTokenCleanupJob(
            RefreshTokenRepository refreshTokenRepository,
            AuthMetrics metrics,
            Clock clock,
            PlatformTransactionManager transactionManager) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.metrics = metrics;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Scheduled(cron = "${devflow.auth.refresh-purge-cron:0 30 3 * * *}", zone = "UTC")
    public void purge() {
        int removed;
        try {
            removed = transaction.execute(status -> refreshTokenRepository.deleteExpired(clock.instant()));
        } catch (DataAccessException | TransactionException failure) {
            metrics.cleanupFailed("refresh_token");
            log.warn("Refresh-token cleanup failed");
            return;
        }
        metrics.purged("refresh_token", removed);
        if (removed > 0) {
            log.info("Refresh-token cleanup removed {} expired tokens", removed);
        }
    }
}
