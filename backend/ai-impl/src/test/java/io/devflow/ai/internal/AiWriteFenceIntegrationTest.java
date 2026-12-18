package io.devflow.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.ai.internal.ci.CiFailureSummarizerService;
import io.devflow.ai.internal.repository.CiSummaryRepository;
import io.devflow.ai.internal.repository.TaskCompletionRepository;
import io.devflow.ai.internal.risk.DeadlineRiskFlagger;
import io.devflow.ai.internal.risk.DeadlineRiskRules;
import io.devflow.ai.internal.risk.RiskReason;
import io.devflow.ai.internal.risk.TaskCompletionTracker;
import io.devflow.ai.internal.support.TestBoardDirectory;
import io.devflow.ai.internal.support.TestWorkspaceWriteAccessListener;
import io.devflow.ai.internal.support.TestWorkspaceWriteAccessListener.Mode;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.board.api.TaskSummary;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Severity;
import io.devflow.common.event.TaskStatusChangedEvent;
import io.devflow.common.event.TaskStatusChangedEvent.StatusChangeCause;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * T-064 task 5.1/5.2: every AI workspace persistence path asks the Pattern C fence first and writes nothing when
 * the workspace write-access decision is {@code DENIED}, {@code PENDING} or {@code AMBIGUOUS}.
 */
@SpringBootTest(classes = TestAiApplication.class)
class AiWriteFenceIntegrationTest {

    @Autowired private DeadlineRiskFlagger flagger;
    @Autowired private TaskCompletionTracker tracker;
    @Autowired private CiFailureSummarizerService summarizer;
    @Autowired private CiSummaryRepository ciSummaries;
    @Autowired private TaskCompletionRepository completions;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TestBoardDirectory board;
    @Autowired private TestWorkspaceWriteAccessListener writeAccess;

    @BeforeEach
    void clean() {
        writeAccess.reset();
        jdbc.update("DELETE FROM ai_deadline_risk_flags");
        jdbc.update("DELETE FROM ai_task_completions");
        ciSummaries.deleteAll();
    }

    @AfterEach
    void resetFence() {
        writeAccess.reset();
    }

    @Test
    void grantedDecisionAllowsCompletionAndSummaryWriters() {
        UUID workspace = UUID.randomUUID();
        UUID task = UUID.randomUUID();
        boardShowsDone(workspace, task);

        tracker.onStatusChanged(move(task, workspace, "IN_REVIEW", "DONE"));
        summarizer.summarizeForEvent("pipe-granted", workspace, "run-1", 1, "BUILD FAILED", "org/repo", "sha");

        assertThat(completions.findById(task)).isPresent();
        assertThat(ciSummaries.findByPipelineId("pipe-granted")).isPresent();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Mode.class, names = {"DENY", "PENDING", "AMBIGUOUS"})
    void deadlineRiskFlaggerRejectsWritesWithoutGrantedDecision(Mode mode) {
        UUID workspace = UUID.randomUUID();
        apply(workspace, mode);

        assertThatThrownBy(() -> flagger.flag(candidate(workspace), assessment()))
                .isInstanceOf(AiWorkspaceWriteDeniedException.class);

        assertThat(flagCount(workspace)).isZero();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Mode.class, names = {"DENY", "PENDING", "AMBIGUOUS"})
    void taskCompletionTrackerRejectsWritesWithoutGrantedDecision(Mode mode) {
        UUID workspace = UUID.randomUUID();
        UUID task = UUID.randomUUID();
        boardShowsDone(workspace, task);
        apply(workspace, mode);

        assertThatThrownBy(() -> tracker.onStatusChanged(move(task, workspace, "IN_REVIEW", "DONE")))
                .isInstanceOf(AiWorkspaceWriteDeniedException.class);

        assertThat(completions.count()).isZero();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Mode.class, names = {"DENY", "PENDING", "AMBIGUOUS"})
    void ciFailureSummarizerServiceRejectsWritesWithoutGrantedDecision(Mode mode) {
        UUID workspace = UUID.randomUUID();
        apply(workspace, mode);
        String pipelineId = "pipe-" + UUID.randomUUID();

        assertThatThrownBy(() -> summarizer.summarizeForEvent(
                pipelineId, workspace, "run-1", 1, "BUILD FAILED", "org/repo", "sha"))
                .isInstanceOf(AiWorkspaceWriteDeniedException.class);

        assertThat(ciSummaries.findByPipelineId(pipelineId)).isEmpty();
        assertThat(ciSummaries.findByWorkspaceIdAndPipelineId(workspace, pipelineId)).isEmpty();
    }

    @Test
    void deniedCiSummaryIsNotReturnedOrPersisted() {
        UUID workspace = UUID.randomUUID();
        writeAccess.deny(workspace);
        String pipelineId = "pipe-denied-" + UUID.randomUUID();

        assertThatThrownBy(() -> summarizer.summarizeForEvent(
                pipelineId, workspace, "run-2", 2, "BUILD FAILED", "org/repo", "sha"))
                .isInstanceOf(AiWorkspaceWriteDeniedException.class)
                .hasMessage("Workspace write access is unavailable.");

        assertThat(ciSummaries.findByPipelineId(pipelineId)).isEmpty();
        assertThat(ciSummaries.count()).isZero();
    }

    private void apply(UUID workspace, Mode mode) {
        switch (mode) {
            case DENY -> writeAccess.deny(workspace);
            case PENDING -> writeAccess.pending(workspace);
            case AMBIGUOUS -> writeAccess.ambiguous(workspace);
            case GRANT -> writeAccess.grant(workspace);
        }
    }

    private static TaskDeadlineCandidate candidate(UUID workspace) {
        return new TaskDeadlineCandidate(UUID.randomUUID(), workspace, UUID.randomUUID(),
                Instant.now().plusSeconds(3600), ColumnStatusCategory.TODO);
    }

    private static DeadlineRiskRules.Assessment assessment() {
        return new DeadlineRiskRules.Assessment(Severity.HIGH, RiskReason.OVERDUE, "Overdue by 1 hour");
    }

    private int flagCount(UUID workspace) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM ai_deadline_risk_flags WHERE workspace_id = ?", Integer.class, workspace);
    }

    private void boardShowsDone(UUID workspace, UUID task) {
        board.setTasks(workspace, List.of(new TaskSummary(task, workspace, "fixture", "DONE", null, null)));
    }

    private static TaskStatusChangedEvent move(UUID task, UUID workspace, String from, String to) {
        return new TaskStatusChangedEvent(task, "Source", "Destination", StatusChangeCause.MANUAL, UUID.randomUUID(),
                workspace, UUID.randomUUID(), UUID.randomUUID(), from, to, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), Instant.now());
    }
}
