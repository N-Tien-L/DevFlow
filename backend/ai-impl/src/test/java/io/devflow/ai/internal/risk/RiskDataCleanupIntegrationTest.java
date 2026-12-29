package io.devflow.ai.internal.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.ai.internal.TestAiApplication;
import io.devflow.common.event.TaskReferencesRemovedEvent;
import io.devflow.common.event.WorkspaceDeletedEvent;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** T-037 (design D6): deadline-risk data follows task and workspace deletion. */
@SpringBootTest(classes = TestAiApplication.class)
class RiskDataCleanupIntegrationTest {

    @Autowired private ApplicationEventPublisher events;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private RiskDataPurgeJob purgeJob;

    private final UUID workspace = UUID.randomUUID();
    private final UUID otherWorkspace = UUID.randomUUID();
    private final UUID removed = UUID.randomUUID();
    private final UUID kept = UUID.randomUUID();

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM ai_deadline_risk_flags");
        jdbc.update("DELETE FROM ai_task_completions");
        for (UUID task : new UUID[] {removed, kept}) {
            flag(task, workspace);
            completion(task, workspace);
        }
        UUID foreign = UUID.randomUUID();
        flag(foreign, otherWorkspace);
        completion(foreign, otherWorkspace);
    }

    @Test
    void removedTasksLoseTheirRowsInsideTheBoardTransaction() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            events.publishEvent(new TaskReferencesRemovedEvent(Set.of(removed)));
            assertThat(rowsForTask(removed)).as("deleted in the publishing transaction").isZero();
        });

        assertThat(rowsForTask(removed)).isZero();
        assertThat(rowsForTask(kept)).isEqualTo(2);
    }

    @Test
    void aBoardRollbackKeepsTheRows() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            events.publishEvent(new TaskReferencesRemovedEvent(Set.of(removed)));
            status.setRollbackOnly();
        });

        assertThat(rowsForTask(removed)).isEqualTo(2);
    }

    @Test
    void taskRemovalOutsideATransactionIsRefused() {
        assertThatThrownBy(() -> events.publishEvent(new TaskReferencesRemovedEvent(Set.of(removed))))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(rowsForTask(removed)).isEqualTo(2);
    }

    @Test
    void aDeletedWorkspaceLosesAllItsRowsInsideTheAuthTransaction() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            events.publishEvent(new WorkspaceDeletedEvent(workspace, UUID.randomUUID()));
            assertThat(rowsForWorkspace(workspace)).as("deleted in the publishing transaction").isZero();
        });

        assertThat(rowsForWorkspace(workspace)).isZero();
        assertThat(rowsForWorkspace(otherWorkspace)).isEqualTo(2);
    }

    @Test
    void workspaceRemovalOutsideATransactionIsRefused() {
        assertThatThrownBy(() -> events.publishEvent(new WorkspaceDeletedEvent(workspace, UUID.randomUUID())))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(rowsForWorkspace(workspace)).isEqualTo(4);
    }

    @Test
    void aRolledBackWorkspaceDeletionKeepsTheRows() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            events.publishEvent(new WorkspaceDeletedEvent(workspace, UUID.randomUUID()));
            status.setRollbackOnly();
        });

        assertThat(rowsForWorkspace(workspace)).isEqualTo(4);
    }

    @Test
    void thePurgeDeletesFlagsWhoseDueDateLeftTheScanWindowByMoreThanTheMargin() {
        UUID expired = UUID.randomUUID();
        UUID withinMargin = UUID.randomUUID();
        UUID current = UUID.randomUUID();
        Instant now = Instant.now();
        flag(expired, workspace, now.minus(java.time.Duration.ofDays(4)).minusSeconds(60));
        // Just out of the 3-day scan window: a scan still running may evaluate it, so its flag must stay.
        flag(withinMargin, workspace, now.minus(java.time.Duration.ofDays(3)).minusSeconds(60));
        flag(current, workspace, now.minus(java.time.Duration.ofDays(2)));

        purgeJob.purge();

        assertThat(count("ai_deadline_risk_flags", "task_id", expired)).isZero();
        assertThat(count("ai_deadline_risk_flags", "task_id", withinMargin)).isOne();
        assertThat(count("ai_deadline_risk_flags", "task_id", current)).isOne();
        assertThat(rowsForTask(kept)).as("future due dates are kept").isEqualTo(2);
    }

    private void flag(UUID task, UUID workspaceId) {
        flag(task, workspaceId, Instant.now().plus(java.time.Duration.ofDays(1)));
    }

    private void flag(UUID task, UUID workspaceId, Instant due) {
        jdbc.update("INSERT INTO ai_deadline_risk_flags (task_id, due_date, assignee_id, workspace_id, severity, "
                + "severity_rank, flagged_at) VALUES (?, ?, ?, ?, 'HIGH', 3, ?)", task, Timestamp.from(due),
                UUID.randomUUID(), workspaceId, Timestamp.from(Instant.now()));
    }

    private void completion(UUID task, UUID workspaceId) {
        jdbc.update("INSERT INTO ai_task_completions (task_id, workspace_id, completed_at) VALUES (?, ?, ?)",
                task, workspaceId, Timestamp.from(Instant.now()));
    }

    private int rowsForTask(UUID task) {
        return count("ai_deadline_risk_flags", "task_id", task) + count("ai_task_completions", "task_id", task);
    }

    private int rowsForWorkspace(UUID workspaceId) {
        return count("ai_deadline_risk_flags", "workspace_id", workspaceId)
                + count("ai_task_completions", "workspace_id", workspaceId);
    }

    private int count(String table, String column, UUID value) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE " + column + " = ?", Integer.class, value);
    }
}
