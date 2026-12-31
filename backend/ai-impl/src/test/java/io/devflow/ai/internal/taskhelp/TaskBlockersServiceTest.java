package io.devflow.ai.internal.taskhelp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.ai.api.TaskBlockers;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.ProjectFacts;
import io.devflow.board.api.TaskContext;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskGitCiSummary;
import io.devflow.gitci.api.TaskGitPrSummary;
import io.devflow.gitci.api.TaskGitSummary;
import io.devflow.gitci.api.TaskGitSummaryBatchResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TaskBlockersServiceTest {
    private static final Instant NOW = Instant.parse("2027-01-01T03:00:00Z");
    private static final Instant PAST = NOW.minusSeconds(60);
    private static final UUID ME = UUID.randomUUID();
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID BOARD = UUID.randomUUID();
    private static final UUID OTHER_BOARD = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();
    private static final UUID BLOCKER = UUID.randomUUID();

    private final BoardApi board = mock(BoardApi.class);
    private final GitCiApi git = mock(GitCiApi.class);
    private final WorkspaceMembershipChecker membership = mock(WorkspaceMembershipChecker.class);
    private final AiProperties properties = new AiProperties();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private TaskBlockersService service;

    @BeforeEach
    void setUp() {
        properties.getTaskHelp().setEnabled(true);
        when(board.findTaskContext(TASK)).thenReturn(Optional.of(new TaskContext(WORKSPACE, BOARD, null, true)));
        givenTask("IN_PROGRESS", PAST, List.of(), 2);
        givenGit("FAILED", false, "OPEN");
        service = new TaskBlockersService(new TaskHelpCalls(board, membership, properties, meters), board, git,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void everyCauseIsNamed() {
        TaskBlockers answer = service.blockers(ME, TASK);

        assertThat(answer).isEqualTo(new TaskBlockers(TASK, false, true,
                List.of(new TaskBlockers.Task(BLOCKER, "T-2", "Cổng thanh toán", OTHER_BOARD, "IN_REVIEW")), true, PAST,
                true, true, new TaskBlockers.PullRequest(7, "Fix the cart", "https://git.test/7")));
        assertThat(count("success")).isEqualTo(1);
    }

    @Test
    void nothingAppliesToATaskOnItsWay() {
        when(board.findProjectFacts(WORKSPACE)).thenReturn(new ProjectFacts(1, List.of(), List.of(),
                List.of(task(TASK, "T-1", "TODO", NOW.plusSeconds(60), List.of(ME), List.of())), List.of()));
        when(git.findTaskGitSummaries(WORKSPACE, List.of(TASK)))
                .thenReturn(new TaskGitSummaryBatchResponse(WORKSPACE, List.of()));

        assertThat(service.blockers(ME, TASK))
                .isEqualTo(new TaskBlockers(TASK, false, true, List.of(), false, null, false, false, null));
    }

    @Test
    void anOldCiResultAndAClosedPullRequestDoNotCount() {
        givenGit("FAILED", true, "MERGED");

        TaskBlockers answer = service.blockers(ME, TASK);

        assertThat(answer.ciFailed()).isFalse();
        assertThat(answer.openPr()).isNull();
    }

    @Test
    void nothingStopsAFinishedTask() {
        givenTask("DONE", PAST, List.of(), 2);

        assertThat(service.blockers(ME, TASK))
                .isEqualTo(new TaskBlockers(TASK, true, true, List.of(), false, null, false, false, null));
        verifyNoInteractions(git);
    }

    @Test
    void withoutGitTheOtherCausesRemain() {
        when(git.findTaskGitSummaries(WORKSPACE, List.of(TASK))).thenThrow(new IllegalStateException("down"));

        TaskBlockers answer = service.blockers(ME, TASK);

        assertThat(answer.gitKnown()).isFalse();
        assertThat(answer.ciFailed()).isFalse();
        assertThat(answer.openPr()).isNull();
        assertThat(answer.blockedBy()).hasSize(1);
        assertThat(answer.overdue()).isTrue();
    }

    @Test
    void aCutTaskListIsNotAnsweredFromWhenSomethingIsMissing() {
        when(board.findProjectFacts(WORKSPACE)).thenReturn(new ProjectFacts(3_000, List.of(), List.of(),
                List.of(task(TASK, "T-1", "TODO", null, List.of(ME),
                        List.of(new ProjectFacts.Blocker(BLOCKER, "T-2")))), List.of()));

        assertCode("AI_PROJECT_TOO_LARGE");
    }

    @Test
    void unreadableBoardIsNoAnswer() {
        when(board.findProjectFacts(WORKSPACE)).thenThrow(new IllegalStateException("down"));

        assertCode("PROJECT_DATA_UNAVAILABLE");
        assertThat(count("error")).isEqualTo(1);
    }

    @Test
    void anOutsiderAndAnUnknownTaskLookTheSameAndNothingIsRead() {
        UUID unknown = UUID.randomUUID();
        when(board.findTaskContext(unknown)).thenReturn(Optional.empty());
        doThrow(AiApiException.forbidden()).when(membership).requireMember(ME, WORKSPACE);

        for (UUID task : List.of(TASK, unknown)) {
            assertThatThrownBy(() -> service.blockers(ME, task)).isInstanceOfSatisfying(AiApiException.class,
                    refused -> assertThat(refused.code()).isEqualTo("WORKSPACE_ACCESS_DENIED"));
        }
        verify(board, org.mockito.Mockito.never()).findProjectFacts(WORKSPACE);
        verifyNoInteractions(git);
        assertThat(count("refused")).isEqualTo(2);
    }

    @Test
    void anArchivedTaskIsRefused() {
        when(board.findTaskContext(TASK)).thenReturn(Optional.of(new TaskContext(WORKSPACE, BOARD, null, false)));

        assertCode("TASK_ARCHIVED");
    }

    @Test
    void switchedOffItReadsNothing() {
        properties.getTaskHelp().setEnabled(false);

        assertCode("AI_FEATURE_DISABLED");
        verifyNoInteractions(board, git, membership);
    }

    @Test
    void lookupsHaveTheirOwnLimit() {
        for (int i = 0; i < 60; i++) service.blockers(ME, TASK);

        assertCode("AI_RATE_LIMITED");
        assertThat(count("rate_limited")).isEqualTo(1);
    }

    private void assertCode(String code) {
        assertThatThrownBy(() -> service.blockers(ME, TASK)).isInstanceOfSatisfying(AiApiException.class,
                refused -> assertThat(refused.code()).isEqualTo(code));
    }

    private double count(String result) {
        return meters.counter("devflow.ai.task_help", "kind", "blockers", "result", result).count();
    }

    private void givenTask(String status, Instant due, List<UUID> assignees, int total) {
        when(board.findProjectFacts(WORKSPACE)).thenReturn(new ProjectFacts(total, List.of(), List.of(), List.of(
                task(TASK, "T-1", status, due, assignees, List.of(new ProjectFacts.Blocker(BLOCKER, "T-2"))),
                new ProjectFacts.Task(BLOCKER, "T-2", "Cổng thanh toán", OTHER_BOARD, "IN_REVIEW", List.of(), null,
                        null, null, null, null, List.of(), List.of())), List.of()));
    }

    private static ProjectFacts.Task task(UUID id, String key, String status, Instant due, List<UUID> assignees,
            List<ProjectFacts.Blocker> blockers) {
        return new ProjectFacts.Task(id, key, "Giỏ hàng", BOARD, status, assignees, due, null, null, null, null,
                List.of(), blockers);
    }

    private void givenGit(String ci, boolean stale, String pullRequest) {
        when(git.findTaskGitSummaries(WORKSPACE, List.of(TASK))).thenReturn(new TaskGitSummaryBatchResponse(WORKSPACE,
                List.of(new TaskGitSummary(TASK, 1, null, 1, 1,
                        new TaskGitPrSummary(7, "Fix the cart", pullRequest, "https://git.test/7", "fix", PAST, "shop"),
                        new TaskGitCiSummary(ci, null, 1, "9", 1, "a", "shop", null, PAST, stale)))));
    }
}
