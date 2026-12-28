package io.devflow.split.board;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.board.api.BoardMutationMessage;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.api.BoardRefreshTarget;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/** Live-view hints of the Git consumer: after the commit, once per accepted event, and never for a foreign one. */
class BoardGitEventHintsTest {
    private static final Instant BASE = Instant.parse("2026-12-26T12:00:00Z");
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withUsername("postgres").withDatabaseName("devflow_board");
    private static JdbcTemplate jdbc;

    private final List<BoardMutationMessage> hints = new ArrayList<>();
    private BoardGitEventConsumer consumer;
    private UUID workspace;
    private UUID board;
    private UUID todo;
    private UUID inProgress;
    private UUID done;
    private UUID task;

    @BeforeAll
    static void migrate() {
        POSTGRES.start();
        var data = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        jdbc.execute("CREATE EXTENSION pg_trgm");
        Flyway.configure().dataSource(data)
                .locations("filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath())
                .schemas("history").defaultSchema("public").load().migrate();
        jdbc.execute("""
                CREATE FUNCTION refuse_doomed_task() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.title = 'doomed' THEN RAISE EXCEPTION 'refused at commit'; END IF;
                    RETURN NULL;
                END $$;
                CREATE CONSTRAINT TRIGGER refuse_doomed_task AFTER UPDATE OF column_id ON tasks
                DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION refuse_doomed_task()
                """);
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @BeforeEach
    void seed() {
        workspace = UUID.randomUUID();
        board = id("INSERT INTO boards (name, workspace_id) VALUES ('Live', ?) RETURNING id", workspace);
        todo = column("TODO", 0);
        inProgress = column("IN_PROGRESS", 1);
        done = column("DONE", 2);
        task = task("Moved by Git", 3);
        consumer = new BoardGitEventConsumer(jdbc.getDataSource(),
                new JdbcSplitTransportStore(jdbc.getDataSource(), "ops-token"), hints::add);
    }

    @Test
    void aGitMoveSendsOneCardMovedHintAndADuplicateNone() throws Exception {
        var commit = event("git.commit_linked", task, workspace, 1);
        assertThat(consume(commit)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(hints).hasSize(1);
        var hint = hints.getFirst();
        assertThat(hint.type()).isEqualTo(BoardMutationType.CARD_MOVED);
        assertThat(hint.boardId()).isEqualTo(board);
        assertThat(hint.correlationId()).isEqualTo(commit.correlationId());
        assertThat(hint.actorId()).isNull();
        var data = hint.data();
        assertThat(data.taskId()).isEqualTo(task);
        assertThat(data.columnId()).isNull();
        assertThat(data.sourceColumnId()).isEqualTo(todo);
        assertThat(data.destinationColumnId()).isEqualTo(inProgress);
        assertThat(data.fromPosition()).isEqualTo(3);
        assertThat(data.toPosition()).isZero();
        assertThat(data.affectedColumnIds()).containsExactly(todo, inProgress);
        assertThat(data.changedFields()).containsExactly("columnId", "position");
        assertThat(data.refresh()).containsExactly(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL);

        assertThat(consume(commit)).isEqualTo(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED);
        assertThat(hints).hasSize(1);
    }

    @Test
    void aGitMoveGoesToTheEndOfItsColumnAndReachesTheReports() throws Exception {
        UUID before = task("Before", 1);
        UUID after = task("After", 5);
        UUID working = id("INSERT INTO tasks (column_id, title, \"position\") VALUES (?, 'Working', 0) RETURNING id",
                inProgress);
        jdbc.update("""
                INSERT INTO tasks (column_id, title, "position", is_archived, archived_at)
                VALUES (?, 'Archived', 9, true, now())
                """, inProgress);

        consume(event("git.commit_linked", task, workspace, 1));

        assertThat(place(task)).isEqualTo("1 v1");
        assertThat(place(working)).isEqualTo("0 v0");
        assertThat(place(before)).isEqualTo("0 v1");
        assertThat(place(after)).isEqualTo("1 v1");
        assertThat(hints.getFirst().data().toPosition()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT updated_at FROM tasks WHERE id = ?", java.sql.Timestamp.class, before)
                .toInstant()).isEqualTo(BASE.plusSeconds(1));
        consume(event("git.pr_merged", task, workspace, 2));
        consume(event("git.pr_merged", task, workspace, 3));
        assertThat(jdbc.queryForList("""
                SELECT from_category || '>' || to_category FROM task_status_transitions
                WHERE board_id = ? AND task_id = ?
                """, String.class, board, task)).containsExactlyInAnyOrder("TODO>IN_PROGRESS", "IN_PROGRESS>DONE");
    }

    /** Archived cards do not count, as in every other write that fills a column. */
    @Test
    void aGitMoveTakesTheLastPlaceOfAColumnButNoMore() throws Exception {
        jdbc.update("""
                INSERT INTO tasks (column_id, title, "position", is_archived, archived_at)
                SELECT ?, 'card ' || i, i, i > 999, CASE WHEN i > 999 THEN now() END FROM generate_series(1, 1003) i
                """, inProgress);
        UUID late = task("Late", 4);
        var second = event("git.commit_linked", late, workspace, 1);

        assertThat(consume(event("git.commit_linked", task, workspace, 1)))
                .isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(consume(second)).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);

        assertThat(columnOf(task)).isEqualTo(inProgress);
        assertThat(columnOf(late)).isEqualTo(todo);
        assertThat(activeIn(inProgress)).isEqualTo(1000);
        assertThat(hints).extracting(BoardMutationMessage::type)
                .containsExactly(BoardMutationType.CARD_MOVED, BoardMutationType.CARD_UPDATED);
        assertThat(outcome(second)).isEqualTo("SKIPPED_TARGET_FULL");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM task_status_transitions WHERE task_id = ?",
                Integer.class, late)).isZero();

        // A repeat changes nothing, and the next event of the card is not held up.
        assertThat(consume(second)).isEqualTo(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED);
        consume(event("git.pr_merged", late, workspace, 2));
        assertThat(columnOf(late)).isEqualTo(done);
    }

    @Test
    void twoGitMovesAtOnceShareTheLastPlace() throws Exception {
        jdbc.update("""
                INSERT INTO tasks (column_id, title, "position")
                SELECT ?, 'card ' || i, i FROM generate_series(1, 999) i
                """, inProgress);
        UUID other = task("Other", 4);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var quiet = new BoardGitEventConsumer(jdbc.getDataSource(),
                    new JdbcSplitTransportStore(jdbc.getDataSource(), "ops-token"));
            var moves = threads.invokeAll(List.of(task, other).stream().<Callable<ConsumerDeliveryOutcome>>map(card ->
                    () -> quiet.consume(event("git.commit_linked", card, workspace, 1), BASE.plusSeconds(1))).toList());
            for (var move : moves) assertThat(move.get()).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        }
        assertThat(activeIn(inProgress)).isEqualTo(1000);
        assertThat(List.of(columnOf(task), columnOf(other))).containsExactlyInAnyOrder(inProgress, todo);
    }

    private static UUID columnOf(UUID card) {
        return jdbc.queryForObject("SELECT column_id FROM tasks WHERE id = ?", UUID.class, card);
    }

    private static int activeIn(UUID column) {
        return jdbc.queryForObject("SELECT count(*) FROM tasks WHERE column_id = ? AND NOT is_archived",
                Integer.class, column);
    }

    private static String outcome(SplitEventEnvelope event) {
        return jdbc.queryForObject("SELECT outcome FROM board_git_event_receipts WHERE event_id = ?", String.class,
                event.eventId());
    }

    private String place(UUID id) {
        return jdbc.queryForObject("SELECT \"position\" || ' v' || version FROM tasks WHERE id = ?", String.class, id);
    }

    @Test
    void reachingDoneAlsoNamesTheColumnsOfTasksItUnblocks() throws Exception {
        UUID blocked = column("BLOCKED", 3);
        UUID dependent = id("INSERT INTO tasks (column_id, title, \"position\") VALUES (?, 'Waiting', 0) RETURNING id",
                blocked);
        jdbc.update("INSERT INTO task_links (board_id, blocker_task_id, blocked_task_id) VALUES (?, ?, ?)",
                board, task, dependent);
        consume(event("git.pr_merged", task, workspace, 1));
        assertThat(hints).hasSize(1);
        assertThat(hints.getFirst().data().affectedColumnIds()).containsExactly(todo, done, blocked);
    }

    @Test
    void anAcceptedEventThatMovesNothingStillRefreshesTheGitBadge() throws Exception {
        consume(event("git.commit_linked", task, workspace, 1));
        consume(event("git.commit_linked", task, workspace, 2));
        jdbc.update("UPDATE tasks SET is_archived = true, archived_at = now() WHERE id = ?", task);
        consume(event("git.pr_merged", task, workspace, 3));
        assertThat(hints).hasSize(3);
        for (var hint : hints.subList(1, 3)) {
            assertThat(hint.type()).isEqualTo(BoardMutationType.CARD_UPDATED);
            assertThat(hint.data().taskId()).isEqualTo(task);
            assertThat(hint.data().columnId()).isEqualTo(inProgress);
            assertThat(hint.data().affectedColumnIds()).containsExactly(inProgress);
            assertThat(hint.data().changedFields()).containsExactly("gitActivity");
        }
    }

    @Test
    void foreignMissingOrMalformedEventsSendNothing() throws Exception {
        consume(event("git.commit_linked", task, UUID.randomUUID(), 1));
        consume(event("git.commit_linked", UUID.randomUUID(), workspace, 1));
        var valid = event("git.commit_linked", task, workspace, 1);
        var malformed = new SplitEventEnvelope(UUID.randomUUID(), valid.eventType(), 1, BASE, UUID.randomUUID(),
                UUID.randomUUID(), workspace, task, "gitci", "board", 1L, "{}");
        assertThat(consume(malformed)).isEqualTo(ConsumerDeliveryOutcome.QUARANTINED);
        assertThat(hints).isEmpty();
    }

    @Test
    void aParkedEventIsHintedWhenTheGapIsFilled() throws Exception {
        assertThat(consume(event("git.pr_merged", task, workspace, 2))).isEqualTo(ConsumerDeliveryOutcome.GAP_PARKED);
        assertThat(hints).isEmpty();
        consume(event("git.commit_linked", task, workspace, 1));
        assertThat(hints).extracting(hint -> hint.data().destinationColumnId()).containsExactly(inProgress, done);
    }

    @Test
    void aFailedCommitSendsNoHint() {
        UUID doomed = task("doomed", 0);
        assertThatThrownBy(() -> consume(event("git.commit_linked", doomed, workspace, 1)))
                .isInstanceOf(SQLException.class);
        assertThat(hints).isEmpty();
        assertThat(jdbc.queryForObject("SELECT column_id FROM tasks WHERE id = ?", UUID.class, doomed)).isEqualTo(todo);
    }

    @Test
    void aFailingHintDoesNotCauseARedelivery() throws Exception {
        var failing = new BoardGitEventConsumer(jdbc.getDataSource(),
                new JdbcSplitTransportStore(jdbc.getDataSource(), "ops-token"), hint -> {
                    hints.add(hint);
                    throw new IllegalStateException("relay closed");
                });
        assertThat(failing.consume(event("git.commit_linked", task, workspace, 1), BASE.plusSeconds(1)))
                .isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(hints).hasSize(1);
    }

    private ConsumerDeliveryOutcome consume(SplitEventEnvelope envelope) throws SQLException {
        return consumer.consume(envelope, BASE.plusSeconds(1));
    }

    private static SplitEventEnvelope event(String type, UUID task, UUID workspace, long sequence) {
        return new SplitEventEnvelope(UUID.randomUUID(), type, 1, BASE.plusSeconds(sequence), UUID.randomUUID(),
                UUID.randomUUID(), workspace, task, "gitci", "board", sequence,
                "{\"taskId\":\"" + task + "\",\"repositoryId\":\"" + UUID.randomUUID() + "\"}");
    }

    private UUID column(String category, int position) {
        // The status category has a fixed set of values, so a "blocked" column is one more TODO column.
        return id("INSERT INTO columns (board_id, name, \"position\", status_category) VALUES (?, ?, ?, ?) RETURNING id",
                board, category, position, "BLOCKED".equals(category) ? "TODO" : category);
    }

    private UUID task(String title, int position) {
        return id("INSERT INTO tasks (column_id, title, \"position\") VALUES (?, ?, ?) RETURNING id",
                todo, title, position);
    }

    private static UUID id(String sql, Object... arguments) {
        return jdbc.queryForObject(sql, UUID.class, arguments);
    }
}
