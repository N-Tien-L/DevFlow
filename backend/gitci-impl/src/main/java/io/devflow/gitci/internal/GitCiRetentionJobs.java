package io.devflow.gitci.internal;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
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
    private static final List<String> QUEUE_GAUGES = List.of("devflow.gitci.outbox.depth",
            "devflow.gitci.outbox.oldest.pending.seconds", "devflow.gitci.outbox.failed.aged",
            "devflow.gitci.ci.outbox.depth", "devflow.gitci.ci.outbox.oldest.seconds");
    private final JdbcTemplate jdbc;
    private final MeterRegistry metrics;
    private final GitDomainEventOutbox outbox;
    private final CiFailureEventOutbox failures;
    private final CiFailureClusterStore clusters;
    private final Map<Gauge, AtomicReference<Double>> queueGauges = new LinkedHashMap<>();

    GitCiRetentionJobs(JdbcTemplate jdbc, PlatformTransactionManager transactions, ApplicationEventPublisher events,
            MeterRegistry metrics, CiClusterDatabase database) {
        this.jdbc = jdbc;
        this.metrics = metrics;
        outbox = new GitDomainEventOutbox(jdbc, transactions, events, metrics, false);
        failures = new CiFailureEventOutbox(jdbc, transactions, new GitHubActionsProperties(), events, metrics);
        clusters = new CiFailureClusterStore(jdbc, transactions, database, 0.85);
        QUEUE_GAUGES.forEach(this::storeInsteadOfQuerying);
    }

    /**
     * The outboxes query the database whenever somebody reads their gauges. With the database down or its pool full,
     * one scrape would wait for every query in turn and the whole service would look dead. So a scrape reads the
     * stored numbers, and {@link #refreshQueueGauges} asks the database.
     */
    private void storeInsteadOfQuerying(String name) {
        for (Gauge querying : List.copyOf(metrics.find(name).gauges())) {
            metrics.remove(querying);
            var stored = new AtomicReference<>(Double.NaN);
            Gauge.builder(name, stored, AtomicReference::get).tags(querying.getId().getTags()).register(metrics);
            queueGauges.put(querying, stored);
        }
    }

    @Scheduled(initialDelayString = "${devflow.gitci.outbox.gauge-refresh-ms:15000}",
               fixedDelayString = "${devflow.gitci.outbox.gauge-refresh-ms:15000}")
    void refreshQueueGauges() {
        boolean reachable = true;
        for (var gauge : queueGauges.entrySet()) {
            // Unknown is NaN. After one failed read the others would only wait for the same database.
            double value = reachable ? gauge.getKey().value() : Double.NaN;
            reachable = !Double.isNaN(value);
            gauge.getValue().set(value);
        }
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
