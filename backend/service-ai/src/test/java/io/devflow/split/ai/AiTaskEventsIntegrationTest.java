package io.devflow.split.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.ai.internal.risk.DeadlineRiskRules;
import io.devflow.ai.internal.risk.RiskReason;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.common.event.RiskDeadlineFlaggedEvent;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.devflow.split.transport.RemovedTasks;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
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
        jdbc.execute("TRUNCATE ai_task_completions, ai_deadline_risk_flags, ai_task_summaries, split_removed_tasks,"
                + " split_erased_workspaces,"
                + " split_transport_outbox, split_transport_sequences, split_transport_quarantine, split_transport_receipts,"
                + " split_transport_cursors, split_transport_parked, split_transport_replay_audit CASCADE");
        consumer = consumer();
    }

    private static AiCiSummaryJobs consumer() {
        return new AiCiSummaryJobs(data, new JdbcSplitTransportStore(data, null), signal -> Optional.empty(), null,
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

    @Test
    void theRemovalAppliesAfterThePendingMoveOfTheCardAndTouchesNoOtherTask() throws Exception {
        UUID task = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        committed(move(other, 1, "TODO", "DONE", BASE));
        flagRow(task);
        flagRow(other);
        var removal = removed(task, 3, task);
        assertEquals(ConsumerDeliveryOutcome.GAP_PARKED, consumer.consume(removal, BASE));
        assertEquals(ConsumerDeliveryOutcome.GAP_PARKED,
                consumer.consume(move(task, 2, "IN_REVIEW", "DONE", BASE), BASE));
        assertEquals(2, count("ai_deadline_risk_flags"), "a parked removal changes nothing");

        committed(created(task, 1));

        assertEquals(List.of(), completions(task));
        assertEquals(List.of(other), jdbc.queryForList("SELECT task_id FROM ai_deadline_risk_flags", UUID.class));
        assertEquals(List.of(BASE), completions(other));
        assertEquals(List.of(task), jdbc.queryForList("SELECT task_id FROM split_removed_tasks", UUID.class));
        assertEquals(0, count("split_transport_parked"));
        assertEquals(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED, consumer.consume(removal, BASE));
        assertEquals(1, count("split_removed_tasks"));
        assertEquals(1, count("ai_task_completions"));
        assertEquals(0, count("split_transport_quarantine"));
    }

    @Test
    void aCrashBeforeTheCommitLeavesEverythingForTheRestartedConsumer() throws Exception {
        UUID task = UUID.randomUUID();
        committed(move(task, 1, "TODO", "DONE", BASE));
        flagRow(task);
        var removal = removed(task, 2, task);
        jdbc.execute("CREATE FUNCTION crash() RETURNS trigger LANGUAGE plpgsql AS"
                + " $$ BEGIN RAISE EXCEPTION 'crash'; END $$");
        jdbc.execute("CREATE TRIGGER crash BEFORE DELETE ON ai_task_completions EXECUTE FUNCTION crash()");
        try {
            assertThrows(Exception.class, () -> consumer.consume(removal, BASE));
        } finally {
            jdbc.execute("DROP TRIGGER crash ON ai_task_completions");
            jdbc.execute("DROP FUNCTION crash()");
        }
        assertEquals(1, count("ai_deadline_risk_flags"));
        assertEquals(List.of(BASE), completions(task));
        assertEquals(0, count("split_removed_tasks"));

        consumer = consumer();
        committed(removal);
        assertEquals(0, count("ai_deadline_risk_flags"));
        assertEquals(List.of(), completions(task));
        assertEquals(1, count("split_removed_tasks"));
    }

    @Test
    void aLateOrReplayedMoveOfACardOfADeletedBoardStoresNothing() throws Exception {
        UUID board = UUID.randomUUID();
        UUID late = UUID.randomUUID();
        UUID replayed = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        var old = move(replayed, 1, "IN_REVIEW", "DONE", BASE);
        new JdbcSplitTransportStore(data, null).quarantine("ai", old, "INVALID_TASK_EVENT", 1, BASE);
        committed(move(other, 1, "IN_REVIEW", "DONE", BASE));

        committed(removed(board, 1, late, replayed));
        committed(move(late, 1, "IN_REVIEW", "DONE", BASE.plusSeconds(5)));
        assertEquals(0, replay(old));

        assertEquals(List.of(), completions(late));
        assertEquals(List.of(), completions(replayed));
        assertEquals(List.of(BASE), completions(other));
        assertEquals(4, count("split_transport_receipts"), "every event is settled");
    }

    @Test
    void aRemovedCardLosesItsSummariesAlsoOneThatIsBeingMade() throws Exception {
        UUID board = UUID.randomUUID();
        UUID task = UUID.randomUUID();
        var store = AiTaskSummaries.store(() -> data);
        assertTrue(store.save(WORKSPACE, task, "vi", store.claim(WORKSPACE, task, "vi", "a").orElseThrow(), "a", "{}"));
        UUID running = store.claim(WORKSPACE, task, "en", "a").orElseThrow();

        committed(removed(board, 1, task));

        assertFalse(store.save(WORKSPACE, task, "en", running, "a", "{}"));
        assertEquals(0, count("ai_task_summaries"));
    }

    @Test
    void aScanThatReadTheCardBeforeItsRemovalStoresNoFlagAndSendsNoAlert() throws Exception {
        UUID board = UUID.randomUUID();
        UUID task = UUID.randomUUID();
        UUID racing = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        committed(removed(board, 1, task));
        assertFalse(scan(task));

        try (var cleanup = data.getConnection(); var scanner = Executors.newSingleThreadExecutor()) {
            cleanup.setAutoCommit(false);
            RemovedTasks.lockForRemoval(cleanup, WORKSPACE);
            var flagged = scanner.submit(() -> scan(racing));
            while (count("pg_stat_activity WHERE wait_event_type='Lock' AND wait_event='advisory'") == 0) {
                assertFalse(flagged.isDone(), "the scan did not wait for the cleanup");
                Thread.sleep(20);
            }
            RemovedTasks.remember(cleanup, removed(board, 2, racing), List.of(racing));
            cleanup.commit();
            assertFalse(flagged.get(10, TimeUnit.SECONDS));
        }
        assertEquals(0, count("ai_deadline_risk_flags"));
        assertEquals(0, count("split_transport_outbox"));

        assertTrue(scan(other));
        assertEquals(1, count("split_transport_outbox"));
    }

    /** The completion and the removal behind it are one transaction, so it must not ask for a stronger lock midway. */
    @Test
    void aScanDuringACompletionWithAParkedRemovalOnlyWaits() throws Exception {
        UUID task = UUID.randomUUID();
        assertEquals(ConsumerDeliveryOutcome.GAP_PARKED, consumer.consume(removed(task, 2, task), BASE));

        try (var gate = data.getConnection(); var statement = gate.createStatement();
                var threads = Executors.newFixedThreadPool(2)) {
            gate.setAutoCommit(false);
            statement.execute("LOCK TABLE ai_task_completions IN SHARE MODE");
            var completion = threads.submit(() -> consumer.consume(move(task, 1, "IN_REVIEW", "DONE", BASE), BASE));
            awaitWaiting("relation");
            var flagged = threads.submit(() -> scan(task));
            awaitWaiting("advisory");
            gate.commit();
            assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED, completion.get(10, TimeUnit.SECONDS));
            assertFalse(flagged.get(10, TimeUnit.SECONDS));
        }
        assertEquals(List.of(), completions(task));
        assertEquals(0, count("ai_deadline_risk_flags"));
        assertEquals(1, count("split_removed_tasks"));
    }

    /** The scan read the task from Board before the workspace was deleted. */
    @Test
    void aScanThatOverlapsAnErasureLeavesNoFlag() throws Exception {
        for (boolean scanFirst : new boolean[] {true, false}) {
            clean();
            UUID task = UUID.randomUUID();
            committed(move(task, 1, "IN_REVIEW", "DONE", BASE));
            try (var gate = data.getConnection(); var statement = gate.createStatement();
                    var threads = Executors.newFixedThreadPool(2)) {
                gate.setAutoCommit(false);
                statement.execute("LOCK TABLE ai_deadline_risk_flags IN SHARE MODE");
                var first = threads.submit(() -> scanFirst ? scan(task) : erase());
                awaitWaiting("relation");
                var second = threads.submit(() -> scanFirst ? erase() : scan(task));
                awaitWaiting("advisory");
                gate.commit();
                assertEquals(scanFirst, first.get(10, TimeUnit.SECONDS));
                assertFalse(second.get(10, TimeUnit.SECONDS));
            }
            for (String table : List.of("ai_deadline_risk_flags", "ai_task_completions", "split_transport_outbox",
                    "split_transport_deliveries", "split_transport_receipts", "split_transport_cursors")) {
                assertEquals(0, count(table), table + ", scan first: " + scanFirst);
            }
            assertEquals(ConsumerDeliveryOutcome.STALE_SUPPRESSED,
                    consumer.consume(move(task, 2, "IN_REVIEW", "DONE", BASE), BASE));
        }
    }

    private static boolean erase() throws Exception {
        AiWorkspaceErasure.erase(data, WORKSPACE);
        return false;
    }

    private static void awaitWaiting(String lock) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (count("pg_stat_activity WHERE wait_event_type='Lock' AND wait_event='" + lock + "'") == 0) {
            assertTrue(System.nanoTime() < end, "nothing waits for the " + lock + " lock");
            Thread.sleep(20);
        }
    }

    @Test
    void aRemovalThatCannotBeReadIsQuarantinedAndRemovesNothing() throws Exception {
        UUID task = UUID.randomUUID();
        committed(move(task, 1, "TODO", "DONE", BASE));
        String tooMany = IntStream.range(0, 101).mapToObj(n -> "\"" + UUID.randomUUID() + "\"")
                .collect(Collectors.joining(","));
        for (String payload : List.of("{}", "[]", "{\"taskIds\":[]}", "{\"taskIds\":\"" + task + "\"}",
                "{\"taskIds\":[\"" + task + "\",\"" + task + "\"]}", "{\"taskIds\":[\"" + task + "\",7]}",
                "{\"taskIds\":[\"" + task + "\"],\"title\":\"x\"}", "{\"taskIds\":[" + tooMany + "]}")) {
            assertEquals(ConsumerDeliveryOutcome.QUARANTINED,
                    consumer.consume(event(task, 2, RemovedTasks.EVENT, payload, BASE), BASE), payload);
        }
        assertEquals(List.of(BASE), completions(task));
        assertEquals(0, count("split_removed_tasks"));
    }

    private static boolean scan(UUID task) {
        return new AiRiskStore(data, new JdbcSplitTransportStore(data, null), workspace -> true, Clock.systemUTC())
                .flag(new TaskDeadlineCandidate(task, WORKSPACE, UUID.randomUUID(), BASE, ColumnStatusCategory.TODO),
                        new DeadlineRiskRules.Assessment(RiskDeadlineFlaggedEvent.Severity.HIGH, RiskReason.OVERDUE, "At risk"));
    }

    private static void flagRow(UUID task) {
        jdbc.update("INSERT INTO ai_deadline_risk_flags (task_id, due_date, assignee_id, workspace_id, severity,"
                + " severity_rank, flagged_at) VALUES (?, now(), ?, ?, 'LOW', 1, now())", task, UUID.randomUUID(), WORKSPACE);
    }

    private static SplitEventEnvelope removed(UUID aggregate, long sequence, UUID... tasks) {
        return event(aggregate, sequence, RemovedTasks.EVENT, RemovedTasks.toJson(List.of(tasks)), BASE);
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
