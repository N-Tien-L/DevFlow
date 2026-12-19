package io.devflow.auth.internal.security;

import io.devflow.auth.internal.repository.RefreshTokenRepository;
import io.devflow.auth.internal.support.AuthMetrics;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Daily purge of expired refresh-token records. Used but unexpired rows are kept so reuse
 * detection remains effective until the token's original expiry.
 */
@Component
public class RefreshTokenCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(RefreshTokenCleanupJob.class);

    private final RefreshTokenRepository refreshTokenRepository;
    private final AuthMetrics metrics;
    private final Clock clock;

    public RefreshTokenCleanupJob(
            RefreshTokenRepository refreshTokenRepository,
            AuthMetrics metrics,
            Clock clock) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Scheduled(cron = "${devflow.auth.refresh-purge-cron:0 30 3 * * *}", zone = "UTC")
    @Transactional
    public void purge() {
        int removed = refreshTokenRepository.deleteExpired(clock.instant());
        metrics.purged("refresh_token", removed);
        if (removed > 0) {
            log.info("Refresh-token cleanup removed {} expired tokens", removed);
        }
    }
}
