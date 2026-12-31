package io.devflow.split.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.split.contract.transport.BrokerPublishStatus;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.devflow.split.transport.RabbitMqOutboxRelayWorker;
import io.devflow.split.transport.RabbitMqSplitBroker;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;

class AiCiSummaryJobsIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-12-27T05:00:00Z");
    private static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:17-alpine");
    private static DataSource data;
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void migrate() {
        PG.start();
        data = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE SCHEMA history");
        Flyway.configure().dataSource(data).defaultSchema("public").schemas("history")
                .locations("filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath()).load().migrate();
    }

    @BeforeEach
    void resetJobs() {
        jdbc.execute("TRUNCATE split_ai_ci_summary_jobs, ai_ci_summaries, ai_ci_analyses, split_transport_outbox, split_transport_consumer_retries, split_transport_quarantine, split_transport_receipts, split_transport_cursors CASCADE");
    }

    @Test
    void consumerRetryBudgetTracksFailuresAndClearsOnCommitWithoutBlockingNextMessage() throws Exception {
        var store = new JdbcSplitTransportStore(data, null);
        var clock = new MutableClock();
        var worker = worker(clock, new StubProvider(), NOW.plusSeconds(60));
        var first = failure();
        var second = failure();

        // Mirrors BrokerLoop.deliver(): clearConsumerRetry runs after every committed delivery.
        assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED, worker.consume(first, NOW));
        store.clearConsumerRetry("ai", first.eventId());
        assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED, worker.consume(second, NOW));
        store.clearConsumerRetry("ai", second.eventId());

        // Mirrors BrokerLoop.deliver(): 5 transient failures exhaust the retry budget and quarantine.
        var flaky = failure();
        for (int attempt = 1; attempt <= 4; attempt++) {
            assertEquals(ConsumerDeliveryOutcome.RETRY_SCHEDULED, store.recordConsumerFailure("ai", flaky, NOW));
        }
        assertEquals(ConsumerDeliveryOutcome.QUARANTINED, store.recordConsumerFailure("ai", flaky, NOW));
        assertTrue(store.hasPendingQuarantine("ai", flaky.eventId()));
    }

    @Test
    void aStoredSummaryStartsOneWaitingAnalysisAndNoSummaryStartsNone() throws Exception {
        var clock = new MutableClock();
        var summarized = failure();
        var worker = worker(clock, new StubProvider(), NOW.plusSeconds(60));
        queue(worker, summarized);
        assertTrue(worker.runOne());
        assertEquals("WAITING", jdbc.queryForObject("SELECT state FROM ai_ci_analyses WHERE pipeline_id = ?",
                String.class, summarized.aggregateId()));

        var expired = failure();
        var late = worker(clock, new StubProvider(), NOW);
        queue(late, expired);
        assertTrue(late.runOne());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM ai_ci_analyses", Integer.class));
    }

    @AfterAll
    static void stopPostgres() {
        PG.stop();
    }

    @Test
    void aFallbackTextIsReplacedOnceWithoutASecondEvent() throws Exception {
        var clock = new MutableClock();
        var provider = new StubProvider();
        var jobs = worker(clock, provider, NOW.plusSeconds(60));
        var event = failure();
        queue(jobs, event);
        assertTrue(jobs.runOne());
        jobs.refresh(event.workspaceId(), event.aggregateId());
        assertEquals(1, provider.submissions.get(), "a real summary is never repeated");

        jdbc.update("UPDATE ai_ci_summaries SET source = 'FALLBACK', summary_markdown = ? WHERE pipeline_id = ?",
                io.devflow.ai.internal.ci.CiFailureSummarizerService.FALLBACK_SUMMARY, event.aggregateId().toString());
        jobs.refresh(UUID.randomUUID(), event.aggregateId());
        assertEquals(1, provider.submissions.get(), "another workspace changes nothing");
        jobs.refresh(event.workspaceId(), event.aggregateId());
        jobs.refresh(event.workspaceId(), event.aggregateId());
        assertEquals(2, provider.submissions.get());
        assertEquals("LLM Build failed.", jdbc.queryForObject(
                "SELECT source || ' ' || summary_markdown FROM ai_ci_summaries WHERE pipeline_id = ?", String.class,
                event.aggregateId().toString()));
        assertEquals(1, outboxCount(event));

        jdbc.update("UPDATE ai_ci_summaries SET source = 'FALLBACK', summary_markdown = ? WHERE pipeline_id = ?",
                io.devflow.ai.internal.ci.CiFailureSummarizerService.FALLBACK_SUMMARY, event.aggregateId().toString());
        clock.advance(Duration.ofSeconds(61));
        jobs.refresh(event.workspaceId(), event.aggregateId());
        assertEquals(2, provider.submissions.get(), "an expired log is never sent");
    }

    @Test
    void expiredExcerptNeverReachesProvider() throws Exception {
        var event = failure();
        var clock = new MutableClock();
        var provider = new StubProvider();
        var worker = worker(clock, provider, NOW);
        queue(worker, event);
        assertTrue(worker.runOne());
        assertEquals("EXCERPT_UNAVAILABLE", status(event));
        assertEquals(0, provider.submissions.get());
        assertNoOutput(event);
    }

    @Test
    void providerTimeoutKeepsUncertainAttemptWithoutRetryingThePaidCall() throws Exception {
        var event = failure();
        var clock = new MutableClock();
        StubProvider provider = new StubProvider() {
            @Override
            String complete() throws InterruptedException {
                new CountDownLatch(1).await();
                return "unreachable";
            }
        };
        var worker = worker(clock, provider, NOW.plusSeconds(60));
        queue(worker, event);
        assertTrue(worker.runOne());
        assertEquals("UNCERTAIN", status(event));
        assertNoOutput(event);
        clock.advance(Duration.ofMinutes(2));
        assertTrue(worker.runOne());
        assertEquals(provider.submittedKey.get(), provider.lookedUpKey.get());
        assertEquals(1, provider.submissions.get());
        assertEquals("UNCERTAIN", status(event));
        assertNoOutput(event);
        provider.reconciled = Optional.of("The provider recovered the original result.");
        clock.advance(Duration.ofMinutes(2));
        assertTrue(worker.runOne());
        assertEquals("COMPLETE", status(event));
        assertEquals(1, provider.submissions.get());
        assertEquals(1, outboxCount(event));
    }

    @Test
    void interruptionAfterSubmissionRecoversUsingTheOriginalAttemptKey() throws Exception {
        var event = failure();
        var clock = new MutableClock();
        StubProvider crashed = new StubProvider() {
            @Override
            String complete() {
                throw new AssertionError("simulated process termination");
            }
        };
        var firstWorker = worker(clock, crashed, NOW.plusSeconds(60));
        queue(firstWorker, event);
        assertThrows(AssertionError.class, firstWorker::runOne);
        assertEquals("IN_FLIGHT", status(event));
        assertNoOutput(event);

        var restarted = new StubProvider();
        clock.advance(Duration.ofMinutes(2));
        var replacement = worker(clock, restarted, NOW.plusSeconds(60));
        assertTrue(replacement.runOne());
        assertEquals("UNCERTAIN", status(event));
        assertEquals(0, restarted.submissions.get());
        assertEquals(crashed.submittedKey.get(), restarted.lookedUpKey.get());
        restarted.reconciled = Optional.of("The original request completed.");
        clock.advance(Duration.ofMinutes(2));
        assertTrue(replacement.runOne());
        assertEquals("COMPLETE", status(event));
        assertEquals(0, restarted.submissions.get());
        assertEquals(1, outboxCount(event));
    }

    @Test
    void brokerAcknowledgesOneDurableJobAndRelaysOneRedactedSummary() throws Exception {
        try (var rabbit = new RabbitMQContainer("rabbitmq:3.13-management-alpine")) {
            rabbit.start();
            var store = new JdbcSplitTransportStore(data, null);
            var clock = new MutableClock();
            StubProvider provider = new StubProvider() {
                @Override
                String complete() {
                    return "Build failed. Authorization: Bearer github_pat_ThisCanaryMustNeverPersist000000";
                }
            };
            var worker = worker(clock, provider, NOW.plusSeconds(60));
            var event = failure();
            try (var broker = new RabbitMqSplitBroker(
                    rabbit.getHost(), rabbit.getAmqpPort(), rabbit.getAdminUsername(), rabbit.getAdminPassword(), 5000)) {
                broker.declareAndBindDestinationQueue("ai");
                broker.declareAndBindDestinationQueue("notification");
                var unreadableBoardEvent = new SplitEventEnvelope(UUID.randomUUID(), "task.created", 1, NOW,
                        UUID.randomUUID(), UUID.randomUUID(), event.workspaceId(), UUID.randomUUID(),
                        "board", "ai", 1, "{}");
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(unreadableBoardEvent));
                assertEquals(ConsumerDeliveryOutcome.QUARANTINED,
                        broker.consumeOne("ai", incoming -> consumeUnchecked(worker, incoming)));
                assertEquals(1, jdbc.queryForObject("""
                        SELECT count(*) FROM split_transport_quarantine WHERE event_id = ?
                        AND reason = 'INVALID_TASK_EVENT'
                        """, Integer.class, unreadableBoardEvent.eventId()));
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(event));
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                        broker.consumeOne("ai", incoming -> consumeUnchecked(worker, incoming)));
                assertEquals("PENDING", status(event));
                assertEquals(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED, worker.consume(event, NOW));
                assertTrue(worker.runOne());
                assertEquals("COMPLETE", status(event));
                assertEquals(1, outboxCount(event));
                assertTrue(new RabbitMqOutboxRelayWorker(store, broker, clock).relayOne());
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                        broker.consumeOne("notification", summary -> {
                            assertEquals("ci.failure_summarized", summary.eventType());
                            assertEquals(event.aggregateId(), summary.aggregateId());
                            assertEquals(event.workspaceId(), summary.workspaceId());
                            assertTrue(summary.payloadJson().contains("Build failed"));
                            assertTrue(!summary.payloadJson().contains("ThisCanaryMustNeverPersist"));
                            return ConsumerDeliveryOutcome.COMMITTED_AND_ACKED;
                        }));
            }
        }
    }

    private static ConsumerDeliveryOutcome consumeUnchecked(AiCiSummaryJobs worker, SplitEventEnvelope incoming) {
        try {
            return worker.consume(incoming, NOW);
        } catch (java.sql.SQLException failure) {
            throw new AssertionError(failure);
        }
    }

    private static AiCiSummaryJobs worker(MutableClock clock, StubProvider provider, Instant expiresAt) {
        return new AiCiSummaryJobs(data, new JdbcSplitTransportStore(data, null),
                signal -> Optional.of(new AiCiSummaryJobs.Excerpt("Compiler failed", expiresAt)),
                provider, clock, Duration.ofMillis(500));
    }

    private static void queue(AiCiSummaryJobs worker, SplitEventEnvelope event) throws Exception {
        assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED, worker.consume(event, NOW));
    }

    private static String status(SplitEventEnvelope event) {
        return jdbc.queryForObject("SELECT state FROM split_ai_ci_summary_jobs WHERE pipeline_id = ?",
                String.class, event.aggregateId());
    }

    private static int outboxCount(SplitEventEnvelope event) {
        return jdbc.queryForObject("SELECT count(*) FROM split_transport_outbox WHERE aggregate_id = ?",
                Integer.class, event.aggregateId());
    }

    private static void assertNoOutput(SplitEventEnvelope event) {
        assertEquals(0, outboxCount(event));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM ai_ci_summaries WHERE pipeline_id = ?",
                Integer.class, event.aggregateId().toString()));
    }

    private static SplitEventEnvelope failure() {
        UUID pipeline = UUID.randomUUID();
        UUID failure = UUID.randomUUID();
        return new SplitEventEnvelope(UUID.randomUUID(), "ci.failure_detected", 1, NOW,
                UUID.randomUUID(), pipeline, UUID.randomUUID(), pipeline, "gitci", "ai", 1,
                """
                {"pipelineId":"%s","failureId":"%s","repositoryId":"%s","rawLogReference":"ci-log:%s",
                 "providerRunId":"5001","runAttempt":1,"repo":"devflow/ci","commitSha":"%s"}
                """.formatted(pipeline, failure, UUID.randomUUID(), failure, "a".repeat(40)));
    }

    private static class StubProvider implements AiCiSummaryJobs.Provider {
        private final AtomicInteger submissions = new AtomicInteger();
        private final AtomicReference<UUID> submittedKey = new AtomicReference<>();
        private final AtomicReference<UUID> lookedUpKey = new AtomicReference<>();
        private Optional<String> reconciled = Optional.empty();

        @Override
        public String id() { return "test-provider"; }

        @Override
        public boolean billable() { return true; }

        @Override
        public String summarize(UUID key, AiCiSummaryJobs.Signal signal, String excerpt) throws InterruptedException {
            submittedKey.set(key);
            submissions.incrementAndGet();
            return complete();
        }

        String complete() throws InterruptedException { return "Build failed."; }

        @Override
        public Optional<String> reconcile(UUID key) {
            lookedUpKey.set(key);
            return reconciled;
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now = NOW;

        void advance(Duration elapsed) { now = now.plus(elapsed); }

        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) {
            if (ZoneOffset.UTC.equals(zone)) return this;
            throw new UnsupportedOperationException();
        }
    }
}
