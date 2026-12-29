package io.devflow.ai.internal.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import io.devflow.ai.internal.TestAiApplication;
import io.devflow.ai.internal.entity.TaskCompletionEntity;
import io.devflow.ai.internal.repository.TaskCompletionRepository;
import io.devflow.ai.internal.support.TestBoardDirectory;
import io.devflow.board.api.TaskSummary;
import io.devflow.common.event.TaskStatusChangedEvent;
import io.devflow.common.event.TaskStatusChangedEvent.StatusChangeCause;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * T-037 (design D3): the AI module records a workspace's completions from committed {@code task.status_changed}
 * events, in its own transaction, and purges old rows.
 */
@SpringBootTest(classes = TestAiApplication.class)
class TaskCompletionTrackingIntegrationTest {

    private static final UUID WORKSPACE = UUID.randomUUID();

    @Autowired private ApplicationEventPublisher events;
    @Autowired private TaskCompletionRepository completions;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private MeterRegistry meterRegistry;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired private RiskDataPurgeJob purgeJob;
    @Autowired private TestBoardDirectory board;
    @MockitoSpyBean private TaskCompletionTracker tracker;
    private final List<TaskSummary> boardTasks = new ArrayList<>();

    @BeforeEach
    @AfterEach
    void clean() {
        reset(tracker);
        boardTasks.clear();
        board.setTasks(WORKSPACE, boardTasks);
        completions.deleteAll();
        jdbc.update("DELETE FROM ai_deadline_risk_flags");
    }

    @Test
    void aMoveIntoDoneRecordsACompletionAndAMoveOutRemovesIt() {
        UUID task = UUID.randomUUID();
        Instant movedAt = Instant.parse("2026-12-01T09:00:00Z");

        events.publishEvent(move(task, "IN_REVIEW", "DONE", movedAt));

        assertThat(completions.findById(task)).hasValueSatisfying(row -> {
            assertThat(row.getWorkspaceId()).isEqualTo(WORKSPACE);
            assertThat(row.getCompletedAt()).isEqualTo(movedAt);
        });
        assertThat(completions.countByWorkspaceIdAndCompletedAtAfter(WORKSPACE, movedAt.minusSeconds(1))).isOne();

        events.publishEvent(move(task, "DONE", "IN_PROGRESS", movedAt.plusSeconds(60)));

        assertThat(completions.findById(task)).isEmpty();
    }

    @Test
    void aSecondMoveIntoDoneKeepsOneRowWithTheLatestCompletion() {
        UUID task = UUID.randomUUID();
        Instant first = Instant.parse("2026-11-20T09:00:00Z");
        Instant second = Instant.parse("2026-11-28T09:00:00Z");

        events.publishEvent(move(task, "TODO", "DONE", first));
        events.publishEvent(move(task, "DONE", "TODO", first.plusSeconds(10)));
        events.publishEvent(move(task, "IN_PROGRESS", "DONE", second));
        events.publishEvent(move(task, "DONE", "DONE", second.plusSeconds(10)));

        assertThat(completions.count()).isOne();
        assertThat(completions.findById(task).map(TaskCompletionEntity::getCompletedAt)).contains(second);
    }

    @Test
    void aNewerCompletionWithoutAReopenMovesTheTimestampForward() {
        UUID task = UUID.randomUUID();
        Instant older = Instant.parse("2026-11-20T09:00:00Z");
        Instant newer = Instant.parse("2026-11-28T09:00:00Z");
        boardShows(task, "DONE");

        events.publishEvent(rawMove(task, "TODO", "DONE", older));
        events.publishEvent(rawMove(task, "IN_REVIEW", "DONE", newer)); // the reopen in between was never seen

        assertThat(completions.findById(task).map(TaskCompletionEntity::getCompletedAt)).contains(newer);
    }

    @Test
    void aLateOlderCompletionNeverMovesTheTimestampBack() {
        UUID task = UUID.randomUUID();
        Instant older = Instant.parse("2026-11-20T09:00:00Z");
        Instant newer = Instant.parse("2026-11-28T09:00:00Z");
        boardShows(task, "DONE");

        events.publishEvent(rawMove(task, "IN_REVIEW", "DONE", newer));
        events.publishEvent(rawMove(task, "TODO", "DONE", older)); // handler of the earlier move, finishing late

        assertThat(completions.count()).isOne();
        assertThat(completions.findById(task).map(TaskCompletionEntity::getCompletedAt)).contains(newer);
    }

    @Test
    void aLateReopenAfterTheReCompletionKeepsTheRow() {
        UUID task = UUID.randomUUID();
        Instant reopenedAt = Instant.parse("2026-12-01T09:00:00Z");

        events.publishEvent(move(task, "IN_PROGRESS", "DONE", reopenedAt.plusSeconds(1))); // Board shows DONE
        events.publishEvent(rawMove(task, "DONE", "IN_PROGRESS", reopenedAt)); // handler of the reopen, finishing late

        assertThat(completions.findById(task)).isPresent();
    }

    @Test
    void aLateMoveIntoDoneAfterTheReopenRecordsNothing() {
        UUID task = UUID.randomUUID();
        Instant movedAt = Instant.parse("2026-12-01T09:00:00Z");
        boardShows(task, "IN_PROGRESS"); // the reopen already committed and its handler deleted nothing

        events.publishEvent(rawMove(task, "DONE", "IN_PROGRESS", movedAt.plusSeconds(1)));
        events.publishEvent(rawMove(task, "IN_REVIEW", "DONE", movedAt)); // handler of the earlier move, finishing late

        assertThat(completions.findById(task)).isEmpty();
    }

    @Test
    void aMoveIntoDoneOfADeletedTaskRecordsNothing() {
        events.publishEvent(rawMove(UUID.randomUUID(), "IN_REVIEW", "DONE", Instant.now()));

        assertThat(completions.count()).isZero();
    }

    @Test
    void movesThatDoNotTouchDoneAndLegacyEventsRecordNothing() {
        events.publishEvent(move(UUID.randomUUID(), "TODO", "IN_PROGRESS", Instant.now()));
        events.publishEvent(new TaskStatusChangedEvent(UUID.randomUUID(), "To Do", "Done", StatusChangeCause.MANUAL));

        assertThat(completions.count()).isZero();
    }

    @Test
    void aRolledBackBoardTransactionRecordsNothing() {
        UUID task = UUID.randomUUID();

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            events.publishEvent(move(task, "IN_PROGRESS", "DONE", Instant.now()));
            status.setRollbackOnly();
        });

        assertThat(completions.findById(task)).isEmpty();
    }

    @Test
    void aCommittedBoardTransactionRecordsAfterCommit() {
        UUID task = UUID.randomUUID();

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            events.publishEvent(move(task, "IN_PROGRESS", "DONE", Instant.now()));
            assertThat(completions.findById(task)).as("nothing is written before the commit").isEmpty();
        });

        assertThat(completions.findById(task)).isPresent();
    }

    @Test
    void aFailingWriteIsCountedAndNeverReachesTheBoardMove() {
        doThrow(new IllegalStateException("synthetic")).when(tracker).onStatusChanged(any());
        double before = failureCount();

        assertThatCode(() -> new TransactionTemplate(transactionManager).executeWithoutResult(
                status -> events.publishEvent(move(UUID.randomUUID(), "TODO", "DONE", Instant.now()))))
                .doesNotThrowAnyException();

        assertThat(failureCount()).isEqualTo(before + 1);
        assertThat(completions.count()).isZero();
    }

    @Test
    void thePurgeDeletesRowsOlderThanTheRetention() {
        Instant now = Instant.now();
        UUID old = UUID.randomUUID();
        UUID recent = UUID.randomUUID();
        completions.save(new TaskCompletionEntity(old, WORKSPACE, now.minus(Duration.ofDays(31))));
        completions.save(new TaskCompletionEntity(recent, WORKSPACE, now.minus(Duration.ofDays(29))));

        assertThat(purgeJob.purge()).isOne();

        assertThat(completions.findById(old)).isEmpty();
        assertThat(completions.findById(recent)).isPresent();
    }

    private double failureCount() {
        Counter counter = meterRegistry.find("devflow.task.events.consume")
                .tags("eventType", "task.status_changed", "consumer", "ai", "outcome", "failure").counter();
        return counter == null ? 0 : counter.count();
    }

    private void boardShows(UUID task, String category) {
        boardTasks.removeIf(summary -> summary.taskId().equals(task));
        boardTasks.add(new TaskSummary(task, WORKSPACE, "fixture", category, null, null));
        board.setTasks(WORKSPACE, boardTasks);
    }

    /** Board state follows the move, as it would after the move's transaction committed. */
    private TaskStatusChangedEvent move(UUID task, String from, String to, Instant at) {
        boardShows(task, to);
        return rawMove(task, from, to, at);
    }

    private static TaskStatusChangedEvent rawMove(UUID task, String from, String to, Instant at) {
        return new TaskStatusChangedEvent(task, "Source", "Destination", StatusChangeCause.MANUAL, UUID.randomUUID(),
                WORKSPACE, UUID.randomUUID(), UUID.randomUUID(), from, to, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), at);
    }
}
