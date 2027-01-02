package io.devflow.ai.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.ai.internal.risk.DeadlineRiskFlagger;
import io.devflow.ai.internal.risk.DeadlineRiskRules;
import io.devflow.ai.internal.risk.DeadlineRiskScanJob;
import io.devflow.ai.internal.risk.RiskReason;
import io.devflow.ai.internal.risk.TaskCompletionTracker;
import io.devflow.common.event.TaskStatusChangedEvent;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.common.event.RiskDeadlineFlaggedEvent;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Reason;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.ReasonCode;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Severity;
import io.devflow.testsupport.SharedPostgresDatabase;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * T-037 (design D4, D5): flag de-duplication against PostgreSQL (the conditional upsert is PostgreSQL-specific) and
 * the scan end to end, from the real Board query through the real Notification consumer. The context runs Flyway
 * with {@code ddl-auto: validate}, so it also proves the AI entities match the migration. It also runs the pace
 * tracker's SQL (insert-if-absent, then move forward) against PostgreSQL.
 */
@SpringBootTest
class DeadlineRiskPostgresIntegrationTest extends SharedPostgresDatabase {

    static final Database DB = newPostgresDatabase();

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DB::getJdbcUrl);
        registry.add("spring.datasource.username", DB::getUsername);
        registry.add("spring.datasource.password", DB::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> "true");
    }

    @TestConfiguration
    static class Config {
        @Bean
        DeliveredRiskEvents deliveredRiskEvents() {
            return new DeliveredRiskEvents();
        }
    }

    /** Sees what Notification sees (same listener settings): only events whose flag committed. */
    static class DeliveredRiskEvents {
        final List<RiskDeadlineFlaggedEvent> received = new CopyOnWriteArrayList<>();
        /** Whether a transaction (and so a pooled connection) was still bound when each event arrived. */
        final List<Boolean> receivedInsideTransaction = new CopyOnWriteArrayList<>();

        @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
        public void on(RiskDeadlineFlaggedEvent event) {
            received.add(event);
            receivedInsideTransaction.add(TransactionSynchronizationManager.isActualTransactionActive());
        }
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private DeadlineRiskFlagger flagger;
    @Autowired private DeadlineRiskScanJob scanJob;
    @Autowired private DeliveredRiskEvents delivered;
    @Autowired private TaskCompletionTracker tracker;

    private final UUID workspaceId = UUID.randomUUID();
    private final UUID assigneeId = UUID.randomUUID();
    private final Instant due = Instant.now().plus(Duration.ofHours(20)).truncatedTo(ChronoUnit.MICROS);

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM ai_deadline_risk_flags");
        jdbc.update("DELETE FROM ai_task_completions");
        jdbc.update("DELETE FROM notifications");
        jdbc.update("DELETE FROM boards");
        jdbc.update("DELETE FROM workspaces WHERE slug LIKE 't037-%'");
        jdbc.update("DELETE FROM users WHERE email LIKE 't037-%'");
        UUID ownerId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, email_verified_at)
                VALUES (?, ?, 'hash', 'T037 Owner', 'ACTIVE', CURRENT_TIMESTAMP)
                """, ownerId, "t037-" + ownerId + "@devflow.test");
        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id)
                VALUES (?, 'T037 Workspace', ?, ?)
                """, workspaceId, "t037-" + workspaceId, ownerId);
        delivered.received.clear();
        delivered.receivedInsideTransaction.clear();
    }

    @Test
    void theFirstHighPublishesOnceAndRepeatsPublishNothing() {
        TaskDeadlineCandidate task = candidate(UUID.randomUUID(), due);

        assertThat(flagger.flag(task, assessment(Severity.HIGH))).isTrue();
        for (int run = 0; run < 10; run++) {
            assertThat(flagger.flag(task, assessment(Severity.HIGH))).isFalse();
        }

        assertThat(delivered.received).singleElement().satisfies(event -> {
            assertThat(event.taskId()).isEqualTo(task.taskId());
            assertThat(event.sprintId()).isNull();
            assertThat(event.severity()).isEqualTo(Severity.HIGH);
            assertThat(event.reason()).isEqualTo("Due in 20 hours and not started");
        });
        assertThat(delivered.receivedInsideTransaction)
                .as("published after the flag's transaction released its connection").containsExactly(false);
        assertThat(storedSeverity(task)).isEqualTo("HIGH");
    }

    @Test
    void lowThenHighEscalatesAndPublishesTwice() {
        TaskDeadlineCandidate task = candidate(UUID.randomUUID(), due);

        assertThat(flagger.flag(task, assessment(Severity.LOW))).isTrue();
        assertThat(flagger.flag(task, assessment(Severity.HIGH))).isTrue();

        assertThat(delivered.received).extracting(RiskDeadlineFlaggedEvent::severity)
                .containsExactly(Severity.LOW, Severity.HIGH);
        assertThat(storedSeverity(task)).isEqualTo("HIGH");
    }

    @Test
    void highThenMediumPublishesNothingMore() {
        TaskDeadlineCandidate task = candidate(UUID.randomUUID(), due);

        assertThat(flagger.flag(task, assessment(Severity.HIGH))).isTrue();
        assertThat(flagger.flag(task, assessment(Severity.MEDIUM))).isFalse();

        assertThat(delivered.received).extracting(RiskDeadlineFlaggedEvent::severity).containsExactly(Severity.HIGH);
        assertThat(storedSeverity(task)).isEqualTo("HIGH");
    }

    @Test
    void aNewDueDatePublishesAfresh() {
        UUID taskId = UUID.randomUUID();

        assertThat(flagger.flag(candidate(taskId, due), assessment(Severity.HIGH))).isTrue();
        assertThat(flagger.flag(candidate(taskId, due.plus(Duration.ofDays(2))), assessment(Severity.MEDIUM)))
                .isTrue();

        assertThat(delivered.received).extracting(RiskDeadlineFlaggedEvent::severity)
                .containsExactly(Severity.HIGH, Severity.MEDIUM);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_deadline_risk_flags WHERE task_id = ?",
                Integer.class, taskId)).isEqualTo(2);
    }

    @Test
    void aReassignedTaskAlertsTheNewAssigneeOnce() {
        UUID taskId = UUID.randomUUID();
        UUID newAssignee = UUID.randomUUID();

        assertThat(flagger.flag(candidate(taskId, due), assessment(Severity.HIGH))).isTrue();
        assertThat(flagger.flag(candidate(taskId, due, newAssignee), assessment(Severity.HIGH))).isTrue();
        assertThat(flagger.flag(candidate(taskId, due, newAssignee), assessment(Severity.HIGH))).isFalse();
        assertThat(flagger.flag(candidate(taskId, due), assessment(Severity.HIGH)))
                .as("reassigned back: the first assignee was already alerted").isFalse();

        assertThat(delivered.received).hasSize(2);
    }

    @Test
    void twoConcurrentFlagAttemptsPublishExactlyOnce() throws Exception {
        TaskDeadlineCandidate task = candidate(UUID.randomUUID(), due);
        CyclicBarrier start = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Boolean>> attempts = pool.invokeAll(List.of(
                    () -> {
                        start.await(10, TimeUnit.SECONDS);
                        return flagger.flag(task, assessment(Severity.HIGH));
                    },
                    () -> {
                        start.await(10, TimeUnit.SECONDS);
                        return flagger.flag(task, assessment(Severity.HIGH));
                    }), 30, TimeUnit.SECONDS);

            assertThat(List.of(attempts.get(0).get(), attempts.get(1).get())).containsExactlyInAnyOrder(true, false);
        } finally {
            pool.shutdownNow();
        }
        assertThat(delivered.received).hasSize(1);
    }

    @Test
    void aFailedInsertPublishesNothing() {
        TaskDeadlineCandidate withoutAssignee = new TaskDeadlineCandidate(
                UUID.randomUUID(), workspaceId, null, due, ColumnStatusCategory.TODO);

        assertThatThrownBy(() -> flagger.flag(withoutAssignee, assessment(Severity.HIGH)))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(delivered.received).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_deadline_risk_flags", Integer.class)).isZero();
    }

    @Test
    void theScanNotifiesTheAssigneeOnceAfterCommit() {
        UUID assignee = user();
        UUID teammate = user();
        UUID workspace = jdbc.queryForObject("INSERT INTO workspaces(name, slug, owner_id) VALUES ('t037', ?, ?) "
                + "RETURNING id", UUID.class, "t037-" + UUID.randomUUID(), teammate);
        for (UUID member : List.of(assignee, teammate)) {
            jdbc.update("INSERT INTO workspace_members(workspace_id, user_id, role) VALUES (?, ?, 'MEMBER')",
                    workspace, member);
        }
        UUID board = jdbc.queryForObject("INSERT INTO boards(workspace_id, name) VALUES (?, 'fixture') RETURNING id",
                UUID.class, workspace);
        UUID todo = jdbc.queryForObject("INSERT INTO columns(board_id, name, position, status_category) "
                + "VALUES (?, 'To Do', 0, 'TODO') RETURNING id", UUID.class, board);
        UUID task = jdbc.queryForObject("INSERT INTO tasks(column_id, title, position, assignee_id, due_date) "
                + "VALUES (?, 'fixture', 0, ?, ?) RETURNING id", UUID.class, todo, assignee, Timestamp.from(due));

        assertThat(scanJob.scan()).isEqualTo(DeadlineRiskScanJob.Outcome.SUCCESS);
        assertThat(scanJob.scan()).isEqualTo(DeadlineRiskScanJob.Outcome.SUCCESS);

        List<Map<String, Object>> notifications = jdbc.queryForList("SELECT recipient_id, reference_id, title, "
                + "workspace_id FROM notifications WHERE type = 'risk.deadline_flagged'");
        assertThat(notifications).singleElement().satisfies(row -> {
            assertThat(row).containsEntry("recipient_id", assignee).containsEntry("reference_id", task)
                    .containsEntry("title", "Deadline at risk").containsEntry("workspace_id", workspace);
        });
        assertThat(delivered.received).singleElement()
                .satisfies(event -> {
                    assertThat(event.severity()).isEqualTo(Severity.HIGH);
                    assertThat(event.reasons()).containsExactly(new Reason(ReasonCode.NOT_STARTED, 19));
                });
        assertThat(delivered.receivedInsideTransaction).containsExactly(false);

        jdbc.update("UPDATE tasks SET assignee_id = ? WHERE id = ?", teammate, task);
        assertThat(scanJob.scan()).isEqualTo(DeadlineRiskScanJob.Outcome.SUCCESS);
        assertThat(scanJob.scan()).isEqualTo(DeadlineRiskScanJob.Outcome.SUCCESS);

        assertThat(jdbc.queryForList("SELECT recipient_id FROM notifications WHERE type = 'risk.deadline_flagged'",
                UUID.class)).as("the new assignee is alerted once")
                .containsExactlyInAnyOrder(assignee, teammate);
    }

    @Test
    void paceRowsFollowTheBoardWhenHandlersFinishOutOfOrder() {
        UUID owner = user();
        UUID workspace = jdbc.queryForObject("INSERT INTO workspaces(name, slug, owner_id) VALUES ('t037', ?, ?) "
                + "RETURNING id", UUID.class, "t037-" + UUID.randomUUID(), owner);
        UUID board = jdbc.queryForObject("INSERT INTO boards(workspace_id, name) VALUES (?, 'fixture') RETURNING id",
                UUID.class, workspace);
        UUID todo = jdbc.queryForObject("INSERT INTO columns(board_id, name, position, status_category) "
                + "VALUES (?, 'To Do', 0, 'TODO') RETURNING id", UUID.class, board);
        UUID done = jdbc.queryForObject("INSERT INTO columns(board_id, name, position, status_category) "
                + "VALUES (?, 'Done', 1, 'DONE') RETURNING id", UUID.class, board);
        UUID task = jdbc.queryForObject("INSERT INTO tasks(column_id, title, position) VALUES (?, 'fixture', 0) "
                + "RETURNING id", UUID.class, done);
        Instant older = Instant.parse("2026-11-20T09:00:00Z");
        Instant newer = Instant.parse("2026-11-28T09:00:00Z");

        tracker.onStatusChanged(move(task, workspace, "IN_REVIEW", "DONE", newer));
        tracker.onStatusChanged(move(task, workspace, "TODO", "DONE", older)); // late handler of an older completion
        assertThat(completedAt(task)).as("never moved back").isEqualTo(newer);

        tracker.onStatusChanged(move(task, workspace, "DONE", "IN_PROGRESS", older)); // late reopen, Board shows DONE
        assertThat(completedAt(task)).as("kept while Board shows DONE").isEqualTo(newer);

        jdbc.update("UPDATE tasks SET column_id = ? WHERE id = ?", todo, task);
        tracker.onStatusChanged(move(task, workspace, "DONE", "TODO", newer.plusSeconds(60)));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_task_completions WHERE task_id = ?", Integer.class,
                task)).isZero();
    }

    private Instant completedAt(UUID task) {
        return jdbc.queryForObject("SELECT completed_at FROM ai_task_completions WHERE task_id = ?", Timestamp.class,
                task).toInstant();
    }

    private static TaskStatusChangedEvent move(UUID task, UUID workspace, String from, String to, Instant at) {
        return new TaskStatusChangedEvent(task, "Source", "Destination",
                TaskStatusChangedEvent.StatusChangeCause.MANUAL, UUID.randomUUID(), workspace, UUID.randomUUID(),
                UUID.randomUUID(), from, to, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), at);
    }

    private UUID user() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name) VALUES (?, ?, 'x', 't037')",
                id, "t037-" + id + "@example.test");
        return id;
    }

    private String storedSeverity(TaskDeadlineCandidate task) {
        return jdbc.queryForObject("SELECT severity FROM ai_deadline_risk_flags WHERE task_id = ? AND due_date = ? "
                + "AND assignee_id = ?", String.class, task.taskId(), Timestamp.from(task.dueDate()), task.assigneeId());
    }

    private TaskDeadlineCandidate candidate(UUID taskId, Instant dueDate) {
        return candidate(taskId, dueDate, assigneeId);
    }

    private TaskDeadlineCandidate candidate(UUID taskId, Instant dueDate, UUID assignee) {
        return new TaskDeadlineCandidate(taskId, workspaceId, assignee, dueDate, ColumnStatusCategory.TODO);
    }

    private static DeadlineRiskRules.Assessment assessment(Severity severity) {
        return new DeadlineRiskRules.Assessment(severity, RiskReason.NOT_STARTED,
                RiskReason.NOT_STARTED.render(Duration.ofHours(20)));
    }
}
