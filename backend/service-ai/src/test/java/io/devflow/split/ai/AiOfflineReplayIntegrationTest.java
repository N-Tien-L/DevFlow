package io.devflow.split.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/** T-085 task 10.2: offline operator replay of quarantined AI events. */
class AiOfflineReplayIntegrationTest {

    private static final Instant BASE = Instant.parse("2026-12-27T10:00:00Z");

    @TempDir
    Path files;

    @Test
    void replayQueuesTheSummaryJobReleasesParkedEventsAndKeepsUnreadableEventsQuarantined() throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:17-alpine")
                .withUsername("postgres").withDatabaseName("devflow_ai")) {
            pg.start();
            var ds = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            var jdbc = new JdbcTemplate(ds);
            jdbc.execute("CREATE SCHEMA history");
            jdbc.execute("CREATE EXTENSION pgcrypto");
            Flyway.configure().dataSource(ds)
                    .locations("filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath())
                    .schemas("history").defaultSchema("public").load().migrate();

            var store = new JdbcSplitTransportStore(ds, null);
            var jobs = new AiCiSummaryJobs(ds, store, signal -> Optional.empty(), null,
                    Clock.systemUTC(), Duration.ofSeconds(15));
            UUID workspace = UUID.randomUUID();
            UUID pipeline = UUID.randomUUID();
            var first = failure(workspace, pipeline, 1);
            var second = failure(workspace, pipeline, 2);
            store.quarantine("ai", first, "CONSUMER_RETRY_EXHAUSTED", 5, BASE);
            jobs.consume(second, BASE);

            Path expected = Files.writeString(files.resolve("expected"), "right-token");
            Path wrong = Files.writeString(files.resolve("wrong"), "wrong-token");
            assertEquals(3, replay(ds, expected, wrong, first));
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM split_ai_ci_summary_jobs", Integer.class));

            assertEquals(0, replay(ds, expected, expected, first));
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM split_ai_ci_summary_jobs", Integer.class));
            assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM split_transport_receipts", Integer.class));
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM split_transport_parked", Integer.class));

            UUID task = UUID.randomUUID();
            var unreadable = new SplitEventEnvelope(UUID.randomUUID(), "task.created", 1, BASE, UUID.randomUUID(),
                    UUID.randomUUID(), workspace, task, "board", "ai", 1, "{\"taskId\":\"" + workspace + "\"}");
            jobs.consume(unreadable, BASE);
            assertEquals(3, replay(ds, expected, expected, unreadable));
            assertEquals(List.of("DENIED_403", "REPLAYED_COMMITTED_AND_ACKED", "REQUARANTINED_422"),
                    jdbc.queryForList("SELECT outcome FROM split_transport_replay_audit ORDER BY ctid", String.class));
        }
    }

    private static SplitEventEnvelope failure(UUID workspace, UUID pipeline, long sequence) {
        UUID failure = UUID.randomUUID();
        String payload = """
                {"pipelineId":"%s","failureId":"%s","providerRunId":"5001","runAttempt":1,
                 "repo":"devflow/smoke","commitSha":"%s","rawLogReference":"ci-log:%s"}
                """.formatted(pipeline, failure, "a".repeat(40), failure);
        return new SplitEventEnvelope(UUID.randomUUID(), "ci.failure_detected", 1, BASE, UUID.randomUUID(),
                UUID.randomUUID(), workspace, pipeline, "gitci", "ai", sequence, payload);
    }

    private static int replay(javax.sql.DataSource ds, Path expected, Path presented, SplitEventEnvelope event)
            throws Exception {
        return AiOfflineReplayCommand.run(ds, expected, new String[] {
            "replay", "--event-id", event.eventId().toString(), "--operator", "tester",
            "--reason", "rehearsal", "--token-file", presented.toString()});
    }
}
