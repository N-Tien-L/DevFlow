package io.devflow.notification.internal;

import io.devflow.auth.api.AuthApi;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

/** Runs the digest of deadline alerts in the monolith. It also sends what waited before collection was turned off. */
@Component
class DeadlineDigestJob {
    private final DeadlineAlertCollector collector;
    private final DeadlineDigest digest;
    private final Clock clock;

    DeadlineDigestJob(DeadlineAlertCollector collector, JdbcTemplate jdbc, PlatformTransactionManager transactions,
            AuthApi auth, NotificationWorkspaceWriteFence fence, NotificationService service, Clock clock,
            MeterRegistry metrics,
            @Value("${devflow.notification.deadline-digest.time-zone:UTC}") ZoneId zone) {
        this.collector = collector;
        this.clock = clock;
        this.digest = new DeadlineDigest(jdbc, transactions, collector.owners(auth, fence), service::announceDigest,
                zone, metrics);
    }

    @Scheduled(fixedDelayString = "${devflow.notification.deadline-digest.sweep-delay:PT1M}")
    public void sweep() {
        if (collector.hasTable()) {
            digest.run(clock.instant());
        }
    }
}
