package io.devflow.gitci.internal;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The retention of the monolith's workers for the split stack, which runs its own workers. Creating those beans
 * here would also start their polling. Everything is removed by age or because nothing uses it, so no job asks Auth.
 */
class GitCiRetentionJobs {
    private static final Logger log = LoggerFactory.getLogger(GitCiRetentionJobs.class);
    private static final int BATCH = 1000;
    private static final int MAX_BATCHES = 20;
    private final JdbcTemplate jdbc;
    private final MeterRegistry metrics;
    private final GitDomainEventOutbox outbox;
    private final CiFailureEventOutbox failures;
    private final CiFailureClusterStore clusters;

    GitCiRetentionJobs(JdbcTemplate jdbc, PlatformTransactionManager transactions, ApplicationEventPublisher events,
            MeterRegistry metrics, CiClusterDatabase database) {
        this.jdbc = jdbc;
        this.metrics = metrics;
        outbox = new GitDomainEventOutbox(jdbc, transactions, events, metrics, false);
        failures = new CiFailureEventOutbox(jdbc, transactions, new GitHubActionsProperties(), events, metrics);
        clusters = new CiFailureClusterStore(jdbc, transactions, database, 0.85);
    }

    @Scheduled(cron = "${devflow.gitci.outbox.cleanup-cron:0 15 4 * * *}", zone = "UTC")
    void cleanOutbox() {
        run("outbox", () -> {
            outbox.cleanPublished();
            // An event and its deliveries are written together, so a delivery without its event is a leftover.
            int removed = BATCH;
            for (int batch = 0; batch < MAX_BATCHES && removed == BATCH; batch++) {
                removed = jdbc.update("""
                        DELETE FROM split_transport_deliveries WHERE id IN (
                            SELECT d.id FROM split_transport_deliveries d
                            WHERE NOT EXISTS (SELECT 1 FROM git_domain_event_outbox o WHERE o.id = d.event_id)
                              AND NOT EXISTS (SELECT 1 FROM ci_failure_event_outbox o WHERE o.id = d.event_id)
                              AND NOT EXISTS (SELECT 1 FROM split_ci_task_failed_intents i WHERE i.event_id = d.event_id)
                            LIMIT ? FOR UPDATE OF d SKIP LOCKED)
                        """, BATCH);
            }
        });
    }

    @Scheduled(initialDelayString = "${devflow.gitci.ci.retention-poll-ms:60000}",
               fixedDelayString = "${devflow.gitci.ci.retention-poll-ms:60000}")
    void expireFailureLogs() {
        run("failure_logs", failures::purge);
    }

    @Scheduled(initialDelayString = "${devflow.gitci.clustering.retention-ms:60000}",
               fixedDelayString = "${devflow.gitci.clustering.retention-ms:60000}")
    void removeEmptyClusters() {
        run("clusters", clusters::purge);
    }

    private void run(String job, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException failure) {
            metrics.counter("devflow.gitci.retention.errors", "job", job).increment();
            log.warn("GitCI retention failed job={} exceptionType={}", job, failure.getClass().getSimpleName());
        }
    }
}
