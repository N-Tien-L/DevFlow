package io.devflow.split.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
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
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/** The completion pace of the monolith's TaskCompletionTrackingIntegrationTest, fed by ordered Board events. */
class AiTaskEventsIntegrationTest {
    private static final Instant BASE = Instant.parse("2026-12-01T09:00:00Z");
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:17-alpine");
    private static DataSource data;
    private static JdbcTemplate jdbc;

    @TempDir Path files;
    private AiCiSummaryJobs consumer;

    @BeforeAll
    static void migrate() {
        PG.start();
        data = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE SCHEMA history");
        Flyway.configure().dataSource(data).defaultSchema("public").schemas("history")
                .locations("filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath()).load().migrate();
    }

    @AfterAll
    static void stopPostgres() {
        PG.stop();
    }

    @BeforeEach
    void clean() {
        jdbc.execute("TRUNCATE ai_task_completions, split_transport_quarantine, split_transport_receipts,"
                + " split_transport_cursors, split_transport_parked, split_transport_replay_audit CASCADE");
        consumer = new AiCiSummaryJobs(data, new JdbcSplitTransportStore(data, null), signal -> Optional.empty(), null,
                Clock.systemUTC(), Duration.ofSeconds(15));
    }

    @Test
    void aMoveIntoDoneRecordsACompletionAndAMoveOutRemovesIt() throws Exception {
        UUID task = UUID.randomUUID();
        committed(created(task, 1));
        committed(move(task, 2, "IN_REVIEW", "DONE", BASE));

        assertEquals(List.of(BASE), completions(task));
        assertEquals(WORKSPACE, jdbc.queryForObject("SELECT workspace_id FROM ai_task_completions", UUID.class));

        committed(move(task, 3, "DONE", "IN_PROGRESS", BASE.plusSeconds(60)));
        assertEquals(List.of(), completions(task));
        assertEquals(0, count("split_transport_quarantine"));
        assertEquals(3, count("split_transport_receipts"));
    }

    @Test
    void aSecondMoveIntoDoneKeepsOneRowWithTheLatestCompletion() throws Exception {
        UUID task = UUID.randomUUID();
        Instant second = BASE.plus(Duration.ofDays(8));
        committed(move(task, 1, "TODO", "DONE", BASE));
        committed(move(task, 2, "DONE", "TODO", BASE.plusSeconds(10)));
        committed(move(task, 3, "IN_PROGRESS", "DONE", second));
        committed(move(task, 4, "DONE", "DONE", second.plusSeconds(10)));

        assertEquals(List.of(second), completions(task));
    }

    @Test
    void anOlderCompletionNeverMovesTheTimeBack() throws Exception {
        UUID task = UUID.randomUUID();
        committed(move(task, 1, "IN_REVIEW", "DONE", BASE));
        committed(move(task, 2, "TODO", "DONE", BASE.minusSeconds(30)));

        assertEquals(List.of(BASE), completions(task));
    }

    @Test
    void aRepeatedEventRecordsOneCompletion() throws Exception {
        UUID task = UUID.randomUUID();
        var done = move(task, 1, "TODO", "DONE", BASE);
        committed(done);
        committed(move(task, 2, "DONE", "TODO", BASE.plusSeconds(5)));

        assertEquals(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED, consumer.consume(done, BASE));
        assertEquals(List.of(), completions(task), "a late copy must not record a reopened task");
        assertEquals(ConsumerDeliveryOutcome.STALE_SUPPRESSED,
                consumer.consume(move(task, 1, "TODO", "DONE", BASE.plusSeconds(9)), BASE));
        assertEquals(List.of(), completions(task));
    }

    @Test
    void eventsOutOfOrderAreAppliedInBoardsOrder() throws Exception {
        UUID reopened = UUID.randomUUID();
        assertEquals(ConsumerDeliveryOutcome.GAP_PARKED,
                consumer.consume(move(reopened, 3, "DONE", "IN_PROGRESS", BASE.plusSeconds(9)), BASE));
        assertEquals(ConsumerDeliveryOutcome.GAP_PARKED,
                consumer.consume(move(reopened, 2, "IN_REVIEW", "DONE", BASE), BASE));
        committed(created(reopened, 1));
        assertEquals(List.of(), completions(reopened));

        UUID finishedAgain = UUID.randomUUID();
        assertEquals(ConsumerDeliveryOutcome.GAP_PARKED,
                consumer.consume(move(finishedAgain, 3, "IN_PROGRESS", "DONE", BASE.plusSeconds(1)), BASE));
        committed(move(finishedAgain, 1, "TODO", "DONE", BASE.minusSeconds(60)));
        committed(move(finishedAgain, 2, "DONE", "IN_PROGRESS", BASE));
        assertEquals(List.of(BASE.plusSeconds(1)), completions(finishedAgain));
        assertEquals(0, count("split_transport_parked"));
    }

    @Test
    void movesOutsideDoneAndEventsWithoutCategoriesRecordNothing() throws Exception {
        UUID task = UUID.randomUUID();
        committed(created(task, 1));
        committed(move(task, 2, "TODO", "IN_PROGRESS", BASE));
        committed(event(task, 3, "task.status_changed", "{\"taskId\":\"" + task + "\"}", BASE));

        assertEquals(0, count("ai_task_completions"));
        assertEquals(0, count("split_transport_quarantine"));
    }

    @Test
    void anEventThatNamesAnotherTaskIsQuarantined() throws Exception {
        UUID task = UUID.randomUUID();
        for (String payload : List.of("{}", "[]", "{\"taskId\":\"" + UUID.randomUUID() + "\"}",
                "{\"taskId\":\"" + task + "\",\"oldStatusCategory\":\"TODO\",\"newStatusCategory\":7}")) {
            for (String type : payload.contains("7") ? List.of("task.status_changed")
                    : List.of("task.created", "task.status_changed")) {
                assertEquals(ConsumerDeliveryOutcome.QUARANTINED,
                        consumer.consume(event(task, 1, type, payload, BASE), BASE), type + payload);
            }
        }
        assertEquals(List.of("INVALID_TASK_EVENT"),
                jdbc.queryForList("SELECT DISTINCT reason FROM split_transport_quarantine", String.class));
        assertEquals(0, count("ai_task_completions"));
    }

    @Test
    void theOperatorReplaysOldQuarantinedTaskEventsInOrderAndReleasesTheRest() throws Exception {
        UUID task = UUID.randomUUID();
        var store = new JdbcSplitTransportStore(data, null);
        var created = created(task, 1);
        var moved = event(task, 2, "task.status_changed", "{\"taskId\":\"" + task + "\"}", BASE);
        store.quarantine("ai", created, "AI_HANDLER_NOT_ENABLED", 1, BASE);
        store.quarantine("ai", moved, "AI_HANDLER_NOT_ENABLED", 1, BASE);
        assertEquals(ConsumerDeliveryOutcome.GAP_PARKED,
                consumer.consume(move(task, 3, "IN_REVIEW", "DONE", BASE.plusSeconds(5)), BASE));

        assertEquals(3, replay(moved), "the earlier event comes first");
        assertEquals(0, replay(created));
        assertEquals(0, replay(moved));

        assertEquals(List.of(BASE.plusSeconds(5)), completions(task));
        assertEquals(0, count("split_transport_parked"));
        assertEquals(List.of("REPLAY_SEQUENCE_GAP", "REPLAYED_COMMITTED_AND_ACKED", "REPLAYED_COMMITTED_AND_ACKED"),
                jdbc.queryForList("SELECT outcome FROM split_transport_replay_audit ORDER BY ctid", String.class));
    }

    private int replay(SplitEventEnvelope event) throws Exception {
        String token = Files.writeString(files.resolve("token"), "operator-token").toString();
        return AiOfflineReplayCommand.run(data, Path.of(token), new String[] {"replay", "--event-id",
                event.eventId().toString(), "--operator", "tester", "--reason", "handler enabled", "--token-file", token});
    }

    private void committed(SplitEventEnvelope event) throws Exception {
        assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED, consumer.consume(event, BASE));
    }

    private static List<Instant> completions(UUID task) {
        return jdbc.query("SELECT completed_at FROM ai_task_completions WHERE task_id = ?",
                (row, n) -> row.getTimestamp(1).toInstant(), task);
    }

    private static int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    private static SplitEventEnvelope created(UUID task, long sequence) {
        return event(task, sequence, "task.created", "{\"taskId\":\"" + task + "\"}", BASE.minusSeconds(3600));
    }

    private static SplitEventEnvelope move(UUID task, long sequence, String from, String to, Instant at) {
        return event(task, sequence, "task.status_changed", """
                {"taskId":"%s","oldStatusCategory":"%s","newStatusCategory":"%s"}
                """.formatted(task, from, to), at);
    }

    private static SplitEventEnvelope event(UUID task, long sequence, String type, String payload, Instant at) {
        return new SplitEventEnvelope(UUID.randomUUID(), type, 1, at, UUID.randomUUID(), UUID.randomUUID(), WORKSPACE,
                task, "board", "ai", sequence, payload);
    }
}
