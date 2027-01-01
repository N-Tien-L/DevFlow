package io.devflow.ai.internal.ask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.ai.api.DeadlineRisks;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.risk.DeadlineRiskRules;
import io.devflow.ai.internal.risk.RiskData;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.ProjectFacts;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.ProjectGitFacts;
import io.devflow.gitci.api.TaskGitCiSummary;
import io.devflow.gitci.api.TaskGitPrSummary;
import io.devflow.gitci.api.TaskGitSummary;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** The deadline-risk label route: access, the off switch, the lookup limit, Git and pace failures. */
class DeadlineRiskServiceTest {

    private static final Instant NOW = Instant.parse("2027-01-01T03:00:00Z");
    private static final UUID ME = UUID.randomUUID();
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID BOARD = UUID.randomUUID();
    private static final UUID TASK_A = UUID.randomUUID();
    private static final UUID TASK_B = UUID.randomUUID();

    private final BoardApi board = mock(BoardApi.class);
    private final GitCiApi git = mock(GitCiApi.class);
    private final WorkspaceMembershipChecker membership = mock(WorkspaceMembershipChecker.class);
    private final RiskData.Pace pace = mock(RiskData.Pace.class);
    private final AiProperties properties = new AiProperties();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private DeadlineRiskService service;

    @BeforeEach
    void setUp() {
        properties.getRiskLabels().setEnabled(true);
        when(board.findProjectFacts(WORKSPACE)).thenReturn(facts(taskA(), taskB()));
        when(git.findProjectGitFacts(WORKSPACE)).thenReturn(new ProjectGitFacts(true, List.of()));
        service = service(properties, pace, meters);
    }

    @Test
    void returnsOnlyTasksAtRiskMostSevereFirstWithMetrics() {
        DeadlineRisks risks = service.risks(ME, WORKSPACE, BOARD, "Asia/Ho_Chi_Minh");

        assertThat(risks.gitKnown()).isTrue();
        assertThat(risks.items()).extracting(DeadlineRisks.Item::taskId).containsExactly(TASK_B, TASK_A);
        assertThat(risks.items().get(0).severity()).isEqualTo("HIGH");
        assertThat(risks.items().get(0).reasons()).extracting(DeadlineRisks.Reason::code).containsExactly("OVERDUE");
        assertThat(risks.items().get(1).severity()).isEqualTo("MEDIUM");
        assertThat(risks.items().get(1).reasons()).extracting(DeadlineRisks.Reason::code)
                .containsExactly("NOT_FINISHED", "LARGE");
        assertThat(meters.find("devflow.ai.risk_labels").tag("severity", "high").counter().count()).isEqualTo(1);
        assertThat(meters.find("devflow.ai.risk_labels").tag("severity", "medium").counter().count()).isEqualTo(1);
        verify(membership).requireMember(ME, WORKSPACE);
    }

    @Test
    void offItIsNotFoundAndReadsNothing() {
        properties.getRiskLabels().setEnabled(false);

        assertCode("AI_FEATURE_DISABLED", HttpStatus.NOT_FOUND,
                () -> service.risks(ME, WORKSPACE, null, null));
        verifyNoInteractions(membership, board, git);
    }

    @Test
    void anOutsiderGets403AndNoProjectDataIsRead() {
        doThrow(AiApiException.forbidden()).when(membership).requireMember(ME, WORKSPACE);

        assertCode("WORKSPACE_ACCESS_DENIED", HttpStatus.FORBIDDEN,
                () -> service.risks(ME, WORKSPACE, null, null));
        verifyNoInteractions(board, git);
    }

    @Test
    void aBoardOfAnotherWorkspaceIsNotFound() {
        assertCode("BOARD_NOT_FOUND", HttpStatus.NOT_FOUND,
                () -> service.risks(ME, WORKSPACE, UUID.randomUUID(), null));
        verifyNoInteractions(git);
    }

    @Test
    void theLookupLimitIsItsOwnBucketOf60PerMinute() {
        for (int i = 0; i < 60; i++) {
            service.risks(ME, WORKSPACE, null, null);
        }

        AiApiException limited = catchThrowableOfType(
                () -> service.risks(ME, WORKSPACE, null, null), AiApiException.class);

        assertThat(limited.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(limited.code()).isEqualTo("AI_RATE_LIMITED");
        assertThat(limited.retryAfterSeconds()).isNotNull().isPositive();
        assertThat(panelQuestionsStillWork()).isEqualTo(2);
    }

    @Test
    void unreadableGitKeepsTheLabelsWithoutCi() {
        UUID reviewTask = UUID.randomUUID();
        when(board.findProjectFacts(WORKSPACE)).thenReturn(facts(task(reviewTask, "T-9", BOARD, "IN_REVIEW",
                "HIGH", NOW.plus(Duration.ofHours(7)), 3, List.of())));
        when(git.findProjectGitFacts(WORKSPACE))
                .thenReturn(new ProjectGitFacts(true, List.of(gitFailed(reviewTask))));

        DeadlineRisks known = service.risks(ME, WORKSPACE, null, null);
        assertThat(known.gitKnown()).isTrue();
        assertThat(known.items().getFirst().severity()).isEqualTo("HIGH");
        assertThat(known.items().getFirst().reasons()).extracting(DeadlineRisks.Reason::code)
                .contains("CI_FAILED");

        doThrow(new IllegalStateException("down")).when(git).findProjectGitFacts(WORKSPACE);
        DeadlineRisks unknown = service.risks(ME, WORKSPACE, null, null);
        assertThat(unknown.gitKnown()).isFalse();
        assertThat(unknown.items().getFirst().severity()).isEqualTo("MEDIUM");
        assertThat(unknown.items().getFirst().reasons()).extracting(DeadlineRisks.Reason::code)
                .doesNotContain("CI_FAILED");

        doReturn(new ProjectGitFacts(false, List.of(gitFailed(reviewTask)))).when(git)
                .findProjectGitFacts(WORKSPACE);
        assertThat(service.risks(ME, WORKSPACE, null, null).gitKnown()).isFalse();
    }
    @Test
    void unreadablePaceLeavesOutOnlySlowPace() {
        UUID slowTask = UUID.randomUUID();
        when(board.findProjectFacts(WORKSPACE)).thenReturn(facts(
                task(slowTask, "T-2", BOARD, "TODO", "LOW", NOW.plus(Duration.ofDays(5)), 2, List.of()),
                taskB()));
        when(pace.completionsSince(any(), any())).thenReturn(1L);

        DeadlineRisks withPace = service.risks(ME, WORKSPACE, null, null);
        assertThat(withPace.items()).extracting(DeadlineRisks.Item::taskId).contains(slowTask, TASK_B);

        when(pace.completionsSince(any(), any())).thenThrow(new IllegalStateException("pace down"));
        DeadlineRisks withoutPace = service.risks(ME, WORKSPACE, null, null);
        assertThat(withoutPace.items()).extracting(DeadlineRisks.Item::taskId).doesNotContain(slowTask)
                .contains(TASK_B);
    }

    @Test
    void aWorkspaceTooLargeToSearchIs409() {
        ProjectFacts whole = facts(taskA(), taskB());
        when(board.findProjectFacts(WORKSPACE)).thenReturn(
                new ProjectFacts(9, whole.boards(), whole.sprints(), whole.tasks(), whole.changes()));

        assertCode("AI_PROJECT_TOO_LARGE", HttpStatus.CONFLICT,
                () -> service.risks(ME, WORKSPACE, null, null));
        verifyNoInteractions(git);
    }

    @Test
    void anUnreadableBoardIs503() {
        when(board.findProjectFacts(WORKSPACE)).thenThrow(new IllegalStateException("down"));

        assertCode("PROJECT_DATA_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE,
                () -> service.risks(ME, WORKSPACE, null, null));
        verifyNoInteractions(git);
    }

    private long panelQuestionsStillWork() {
        properties.getProjectAsk().setEnabled(true);
        AuthApi auth = mock(AuthApi.class);
        AskModel model = new AskModel(mock(AiChatGateway.class), properties);
        ProjectAskService ask = new ProjectAskService(board, git, auth, membership, model,
                new RiskLabels(new DeadlineRiskRules(properties), pace, properties), mock(AiRateLimiter.class),
                properties, meters, Clock.fixed(NOW, ZoneOffset.UTC));
        return ask.home(ME, WORKSPACE, null, null).atRisk();
    }

    private DeadlineRiskService service(AiProperties properties, RiskData.Pace pace, SimpleMeterRegistry meters) {
        return new DeadlineRiskService(board, git, membership,
                new RiskLabels(new DeadlineRiskRules(properties), pace, properties), properties, meters,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static void assertCode(String code, HttpStatus status,
            org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        AiApiException failure = catchThrowableOfType(call, AiApiException.class);
        assertThat(failure.code()).isEqualTo(code);
        assertThat(failure.status()).isEqualTo(status);
    }

    private static ProjectFacts facts(ProjectFacts.Task... tasks) {
        return new ProjectFacts(tasks.length, List.of(new ProjectFacts.Board(BOARD, "Shop")), List.of(),
                List.of(tasks), List.of());
    }

    private static ProjectFacts.Task taskA() {
        return task(TASK_A, "T-1", BOARD, "IN_PROGRESS", "HIGH", Instant.parse("2027-01-03T10:00:00Z"), 8,
                List.of());
    }

    private static ProjectFacts.Task taskB() {
        return task(TASK_B, "T-2", BOARD, "TODO", "LOW", Instant.parse("2026-12-31T10:00:00Z"), 2, List.of());
    }

    private static ProjectFacts.Task task(UUID id, String key, UUID board, String status, String priority,
            Instant dueAt, Integer points, List<UUID> assignees) {
        return new ProjectFacts.Task(id, key, "Title " + key, board, status, assignees, dueAt, priority, points, null,
                null, List.of(), List.of());
    }

    private static TaskGitSummary gitFailed(UUID taskId) {
        return new TaskGitSummary(taskId, 1, null, 1, 1,
                new TaskGitPrSummary(9, "PR", "OPEN", null, "branch", null, "repo"),
                new TaskGitCiSummary("FAILED", null, 0, "1", 1, "sha", "repo", null,
                        Instant.parse("2026-12-31T09:00:00Z"), false));
    }
}
