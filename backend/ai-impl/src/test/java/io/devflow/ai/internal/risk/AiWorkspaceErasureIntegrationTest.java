package io.devflow.ai.internal.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import io.devflow.ai.internal.TestAiApplication;
import io.devflow.ai.internal.entity.CiSummaryEntity;
import io.devflow.ai.internal.entity.CiSummarySource;
import io.devflow.ai.internal.repository.CiSummaryRepository;
import io.devflow.common.event.WorkspaceErasureRequestedEvent;
import io.devflow.common.event.WorkspaceErasureRequestedEvent.Participant;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * T-064 task 5.1: explicit workspace erasure deletes every workspace-scoped AI row for the target workspace
 * only, acknowledges {@code AI} exactly once after all deletes succeed, and rolls back without an ack on failure.
 */
@SpringBootTest(classes = TestAiApplication.class)
class AiWorkspaceErasureIntegrationTest {

    @Autowired private ApplicationEventPublisher events;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private CiSummaryRepository ciSummaries;
    @MockitoSpyBean private RiskDataEraser eraser;

    private final UUID workspace = UUID.randomUUID();
    private final UUID otherWorkspace = UUID.randomUUID();

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM ai_deadline_risk_flags");
        jdbc.update("DELETE FROM ai_task_completions");
        jdbc.update("DELETE FROM ai_answer_outcomes");
        jdbc.update("DELETE FROM ai_task_summaries");
        ciSummaries.deleteAll();
        seedWorkspace(workspace, "pipe-erase");
        seedWorkspace(otherWorkspace, "pipe-keep");
    }

    @AfterEach
    void resetEraser() {
        reset(eraser);
    }

    @Test
    void deletesAllAiTablesForTheTargetWorkspaceOnlyInsideTheAuthTransaction() {
        WorkspaceErasureRequestedEvent event = new WorkspaceErasureRequestedEvent(workspace, Instant.now());

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            events.publishEvent(event);
            assertThat(rowsFor(workspace)).as("deleted in the publishing transaction").isZero();
        });

        assertThat(rowsFor(workspace)).isZero();
        assertThat(rowsFor(otherWorkspace)).as("foreign workspace rows are untouched").isEqualTo(5);
        assertThat(ciSummaries.findByPipelineId("pipe-keep")).isPresent();
    }

    @Test
    void acknowledgesAiExactlyOnceAfterAllDeletesSucceed() {
        WorkspaceErasureRequestedEvent event = new WorkspaceErasureRequestedEvent(workspace, Instant.now());

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> events.publishEvent(event));

        assertThat(event.acknowledgedParticipants()).containsExactly(Participant.AI);
        assertThat(event.duplicatedParticipants()).isEmpty();
        assertThat(event.missingParticipants()).doesNotContain(Participant.AI);
    }

    @Test
    void aFailurePropagatesWithoutAcknowledgingAiAndRollsBackEveryDelete() {
        // Stubbing must run inside a transaction so the spy's mandatory propagation advice can join it.
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                doThrow(new IllegalStateException("synthetic erasure failure")).when(eraser).eraseWorkspace(any()));
        WorkspaceErasureRequestedEvent event = new WorkspaceErasureRequestedEvent(workspace, Instant.now());

        assertThatThrownBy(() -> new TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> events.publishEvent(event)))
                .hasStackTraceContaining("synthetic erasure failure");

        assertThat(event.acknowledgedParticipants()).doesNotContain(Participant.AI);
        assertThat(event.missingParticipants()).contains(Participant.AI);
        assertThat(rowsFor(workspace)).isEqualTo(5);
        assertThat(rowsFor(otherWorkspace)).isEqualTo(5);
    }

    @Test
    void erasureOutsideATransactionIsRefusedWithoutAckOrDeletes() {
        WorkspaceErasureRequestedEvent event = new WorkspaceErasureRequestedEvent(workspace, Instant.now());

        assertThatThrownBy(() -> events.publishEvent(event))
                .isInstanceOf(IllegalTransactionStateException.class);

        assertThat(event.acknowledgedParticipants()).doesNotContain(Participant.AI);
        assertThat(rowsFor(workspace)).isEqualTo(5);
        assertThat(rowsFor(otherWorkspace)).isEqualTo(5);
    }

    @Test
    void aRolledBackWorkspaceErasureKeepsEveryRow() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            events.publishEvent(new WorkspaceErasureRequestedEvent(workspace, Instant.now()));
            status.setRollbackOnly();
        });

        assertThat(rowsFor(workspace)).isEqualTo(5);
        assertThat(rowsFor(otherWorkspace)).isEqualTo(5);
    }

    private void seedWorkspace(UUID workspaceId, String pipelineId) {
        UUID task = UUID.randomUUID();
        Instant now = Instant.now();
        jdbc.update("INSERT INTO ai_deadline_risk_flags (task_id, due_date, assignee_id, workspace_id, severity, "
                        + "severity_rank, flagged_at) VALUES (?, ?, ?, ?, 'HIGH', 3, ?)",
                task, Timestamp.from(now.plusSeconds(3600)), UUID.randomUUID(), workspaceId, Timestamp.from(now));
        jdbc.update("INSERT INTO ai_task_completions (task_id, workspace_id, completed_at) VALUES (?, ?, ?)",
                UUID.randomUUID(), workspaceId, Timestamp.from(now));
        jdbc.update("INSERT INTO ai_answer_outcomes (id, workspace_id, feature, model, outcome, shown_at) "
                        + "VALUES (?, ?, 'ai_checklist', 'model', 'SHOWN', ?)",
                UUID.randomUUID(), workspaceId, Timestamp.from(now));
        jdbc.update("INSERT INTO ai_task_summaries (task_id, language, workspace_id) VALUES (?, 'vi', ?)", task,
                workspaceId);
        ciSummaries.save(new CiSummaryEntity(pipelineId, workspaceId, "org/repo", "sha",
                "- Cause\n- Fix\n- Verify", CiSummarySource.LLM));
    }

    private int rowsFor(UUID workspaceId) {
        return count("ai_deadline_risk_flags", workspaceId)
                + count("ai_task_completions", workspaceId)
                + count("ai_answer_outcomes", workspaceId)
                + count("ai_task_summaries", workspaceId)
                + count("ai_ci_summaries", workspaceId);
    }

    private int count(String table, UUID workspaceId) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE workspace_id = ?", Integer.class,
                workspaceId);
    }
}
