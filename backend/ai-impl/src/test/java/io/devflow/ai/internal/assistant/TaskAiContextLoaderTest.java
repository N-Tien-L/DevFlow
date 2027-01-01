package io.devflow.ai.internal.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.devflow.ai.internal.analysis.CiAnalysisService;
import io.devflow.ai.internal.ci.TaskCiSummaryResolver;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.ProjectFacts;
import io.devflow.board.api.TaskChecklistItem;
import io.devflow.board.api.TaskCommentExcerpt;
import io.devflow.board.api.TaskCommentThread;
import io.devflow.board.api.TaskPriority;
import io.devflow.board.api.TaskSummary;
import io.devflow.common.event.DeletedUser;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskGitSummaryBatchResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TaskAiContextLoaderTest {

    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID BOARD = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();
    private static final UUID BLOCKER = UUID.randomUUID();
    private static final UUID MINH = UUID.randomUUID();
    private static final UUID LAN = UUID.randomUUID();
    private static final Instant DUE = Instant.parse("2027-01-02T23:00:00Z");
    private static final Instant NOW = Instant.parse("2027-01-01T03:00:00Z");
    private static final ZoneId HCM = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final ZoneId UTC = ZoneId.of("UTC");

    private final BoardApi board = mock(BoardApi.class);
    private final AuthApi auth = mock(AuthApi.class);
    private final GitCiApi git = mock(GitCiApi.class);
    private final TaskCiSummaryResolver resolver = mock(TaskCiSummaryResolver.class);
    private final CiAnalysisService analyses = mock(CiAnalysisService.class);
    private final TaskAiContextLoader loader = new TaskAiContextLoader(board, auth, git, resolver, analyses,
            new LogSanitizer(new AiProperties()), Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void setUp() {
        when(board.findTask(TASK)).thenReturn(Optional.of(
                new TaskSummary(TASK, WORKSPACE, "Empty task", "TODO", null, null)));
        when(board.findTaskCommentThread(WORKSPACE, TASK, 8)).thenReturn(Optional.of(
                new TaskCommentThread(TASK, WORKSPACE, BOARD, "Empty task", null, "TODO", true, 0, false, List.of())));
        when(board.findTaskChecklistItems(WORKSPACE, TASK)).thenReturn(List.of());
        when(board.findProjectFacts(WORKSPACE)).thenReturn(new ProjectFacts(1, List.of(), List.of(), List.of(), List.of()));
        when(resolver.findLatestAttempt(WORKSPACE, TASK)).thenReturn(Optional.empty());
        when(git.findTaskGitSummaries(WORKSPACE, List.of(TASK)))
                .thenReturn(new TaskGitSummaryBatchResponse(WORKSPACE, List.of()));
    }

    @Test
    void aFullTaskCarriesItsFactsAndLimits() {
        UUID sprint = UUID.randomUUID();
        var blockers = new ArrayList<ProjectFacts.Blocker>();
        var tasks = new ArrayList<ProjectFacts.Task>();
        blockers.add(new ProjectFacts.Blocker(BLOCKER, "T-013"));
        tasks.add(fact(TASK, "T-017", "Refund order", "IN_PROGRESS", List.of(MINH, LAN), DUE, "HIGH", 5, sprint,
                blockers));
        tasks.add(fact(BLOCKER, "T-013", "Payment gateway", "IN_REVIEW", List.of(), null, null, null, null,
                List.of()));
        for (int i = 0; i < 11; i++) {
            UUID id = UUID.randomUUID();
            String key = "T-" + (101 + i);
            blockers.add(new ProjectFacts.Blocker(id, key));
            tasks.add(fact(id, key, "Blocker " + i, "TODO", List.of(), null, null, null, null, List.of()));
        }
        when(board.findProjectFacts(WORKSPACE)).thenReturn(new ProjectFacts(tasks.size(),
                List.of(new ProjectFacts.Board(BOARD, "Shop")),
                List.of(new ProjectFacts.Sprint(sprint, BOARD, "Sprint 4", "ACTIVE", LocalDate.of(2026, 12, 25),
                        LocalDate.of(2027, 1, 8))),
                List.copyOf(tasks), List.of()));
        when(board.findTask(TASK)).thenReturn(Optional.of(new TaskSummary(TASK, WORKSPACE, "Refund order",
                "IN_PROGRESS", null, LocalDate.of(2027, 1, 3), List.of(MINH, LAN), TaskPriority.HIGH, true)));
        when(auth.findUser(MINH)).thenReturn(Optional.of(new UserSummary(MINH, "minh@example.com", "Minh Anh")));
        when(auth.findUser(LAN)).thenReturn(Optional.of(new UserSummary(LAN, "lan@example.com", "Lan")));
        var checklist = new ArrayList<TaskChecklistItem>();
        for (int i = 0; i < 35; i++) {
            checklist.add(new TaskChecklistItem("Step " + i, i % 2 == 0));
        }
        when(board.findTaskChecklistItems(WORKSPACE, TASK)).thenReturn(checklist);

        String data = loader.load(WORKSPACE, TASK, HCM).data();

        assertThat(data)
                .contains("Task: Refund^order")
                .contains("Task key: T-017")
                .contains("Status: IN_PROGRESS")
                .contains("Assignees: Minh^Anh, Lan")
                .contains("Priority: HIGH")
                .contains("Story points: 5")
                .contains("Sprint: Sprint 4 (ACTIVE, 2026-12-25 to 2027-01-08)")
                .contains("Due date: 2027-01-03 06:00 (Asia/Ho_Chi_Minh)")
                .contains("Current time: 2027-01-01 10:00 (Asia/Ho_Chi_Minh)")
                .contains("Marked as blocked")
                .contains("Checklist:\n- [x] Step 0\n- [ ] Step 1\n")
                .contains("- [x] Step 28")
                .doesNotContain("Step 30")
                .contains("5 more checklist items not shown")
                .contains("Blocking tasks:\n- T-013: Payment^gateway\n")
                .contains("- T-109: Blocker 8")
                .doesNotContain("T-110: Blocker 9")
                .contains("2 more blocking tasks not shown");
        int from = data.indexOf("Task key:");
        int to = data.indexOf("CI:", from);
        assertThat(to).isGreaterThan(from);
        assertThat(data.substring(from, to).strip().length()).isLessThanOrEqualTo(2500);
    }

    @Test
    void anEmptyTaskSaysNoneForEveryFactItDoesNotHave() {
        when(board.findTask(TASK)).thenReturn(Optional.of(
                new TaskSummary(TASK, WORKSPACE, "Empty task", "TODO", null, null)));
        when(board.findProjectFacts(WORKSPACE)).thenReturn(new ProjectFacts(1, List.of(), List.of(),
                List.of(fact(TASK, null, "Empty task", "TODO", List.of(), null, null, null, null, List.of())),
                List.of()));

        String data = loader.load(WORKSPACE, TASK, HCM).data();

        assertThat(data)
                .contains("Assignees: none")
                .contains("Priority: none")
                .contains("Story points: none")
                .contains("Sprint: none")
                .contains("Due date: none")
                .contains("Checklist: none")
                .contains("Blocking tasks: none")
                .contains("CI: no failed run is recorded")
                .contains("Linked commits: 0")
                .contains("Pull request: none")
                .contains("Latest CI status: none")
                .contains("Current time: 2027-01-01 10:00 (Asia/Ho_Chi_Minh)")
                .doesNotContain("could not be read", "unknown");
    }

    @Test
    void aCutWorkspaceSaysTheBlockersAreUnknownAndStillAnswers() {
        when(board.findTask(TASK)).thenReturn(Optional.of(new TaskSummary(TASK, WORKSPACE, "Refund order",
                "IN_PROGRESS", null, LocalDate.of(2027, 1, 3))));
        when(board.findProjectFacts(WORKSPACE)).thenReturn(new ProjectFacts(3000, List.of(), List.of(), List.of(),
                List.of()));

        String data = loader.load(WORKSPACE, TASK, HCM).data();

        assertThat(data)
                .contains("Task: Refund^order")
                .contains("Task key: unknown")
                .contains("Story points: unknown")
                .contains("Sprint: unknown")
                .contains("Blocking tasks: unknown");

        when(board.findProjectFacts(WORKSPACE)).thenReturn(new ProjectFacts(3000, List.of(), List.of(),
                List.of(fact(TASK, "T-017", "Refund order", "IN_PROGRESS", List.of(), DUE, null, null, null,
                        List.of(new ProjectFacts.Blocker(BLOCKER, "T-099")))),
                List.of()));

        assertThat(loader.load(WORKSPACE, TASK, HCM).data()).contains("Blocking tasks: unknown");
    }

    @Test
    void assigneeNamesNeverCarryEmailOrIdsAndFallBackToAFormerMember() {
        UUID missing = UUID.randomUUID();
        UUID emailOnly = UUID.randomUUID();
        UUID failing = UUID.randomUUID();
        when(board.findProjectFacts(WORKSPACE)).thenReturn(new ProjectFacts(1, List.of(), List.of(),
                List.of(fact(TASK, "T-017", "Refund order", "TODO",
                        List.of(emailOnly, LAN, missing, failing, DeletedUser.ID), null, null, null, null, List.of())),
                List.of()));
        when(auth.findUser(emailOnly)).thenReturn(Optional.of(new UserSummary(emailOnly, "x@y.z", "x@y.z")));
        when(auth.findUser(LAN)).thenReturn(Optional.of(new UserSummary(LAN, "lan@y.z", "Lan")));
        when(auth.findUser(missing)).thenReturn(Optional.empty());
        when(auth.findUser(failing)).thenThrow(new IllegalStateException("down"));

        String data = loader.load(WORKSPACE, TASK, HCM).data();

        assertThat(data).contains(
                "Assignees: a former member, Lan, a former member, a former member, a former member");
        assertThat(data).doesNotContain("x@y.z", emailOnly.toString(), LAN.toString(), missing.toString(),
                failing.toString());
    }

    @Test
    void whenProjectFactsCannotBeReadThePlanningFieldsSaySoAndTheTaskRemains() {
        when(board.findTask(TASK)).thenReturn(Optional.of(new TaskSummary(TASK, WORKSPACE, "Refund order",
                "IN_PROGRESS", null, null, List.of(), TaskPriority.HIGH, false)));
        when(board.findProjectFacts(WORKSPACE)).thenThrow(new IllegalStateException("down"));

        String data = loader.load(WORKSPACE, TASK, HCM).data();

        assertThat(data)
                .contains("Task: Refund^order")
                .contains("Status: IN_PROGRESS")
                .contains("Priority: HIGH")
                .contains("Task key: could not be read")
                .contains("Story points: could not be read")
                .contains("Sprint: could not be read")
                .contains("Due date: could not be read")
                .contains("Blocking tasks: could not be read");
    }

    @Test
    void unreadableCommentsAreNamed() {
        when(board.findTaskCommentThread(any(), any(), anyInt())).thenThrow(new IllegalStateException("down"));

        assertThat(loader.load(WORKSPACE, TASK, HCM).data()).contains("Comments: could not be read");
    }

    @Test
    void unreadableCiIsNamed() {
        when(resolver.findLatestAttempt(WORKSPACE, TASK)).thenThrow(new IllegalStateException("down"));

        TaskAiContextLoader.TaskAiContext context = loader.load(WORKSPACE, TASK, HCM);

        assertThat(context.data()).contains("CI: could not be read");
        assertThat(context.ciUnavailable()).isTrue();
        assertThat(context.hasFailure()).isFalse();
    }

    @Test
    void unreadablePullRequestsAndCiAreNamed() {
        when(git.findTaskGitSummaries(WORKSPACE, List.of(TASK))).thenThrow(new IllegalStateException("down"));

        String data = loader.load(WORKSPACE, TASK, HCM).data();

        assertThat(data)
                .contains("Task: Empty^task")
                .contains("Pull requests and CI: could not be read");
    }

    @Test
    void unreadableChecklistIsNamed() {
        when(board.findTaskChecklistItems(WORKSPACE, TASK)).thenThrow(new IllegalStateException("down"));

        assertThat(loader.load(WORKSPACE, TASK, HCM).data()).contains("Checklist: could not be read");
    }

    @Test
    void commentsAreCutFirstWhenThePromptBudgetIsTight() {
        when(board.findTaskCommentThread(WORKSPACE, TASK, 8)).thenReturn(Optional.of(
                new TaskCommentThread(TASK, WORKSPACE, BOARD, "Empty task", null, "TODO", true, 2, false,
                        List.of(new TaskCommentExcerpt(UUID.randomUUID(), "Member", "Newer comment", NOW),
                                new TaskCommentExcerpt(UUID.randomUUID(), "Member", "Older comment",
                                        NOW.minusSeconds(60))))));
        String full = loader.load(WORKSPACE, TASK, HCM).data();
        String newer = "Comment: Newer^comment";
        assertThat(full).contains("Comment: Older^comment\n" + newer);

        String cut = loader.load(WORKSPACE, TASK, HCM, full.indexOf("Comment: ") + newer.length() + 1).data();

        assertThat(cut).contains("Task key:", "Checklist: none", "Blocking tasks: unknown", newer)
                .doesNotContain("Comment: Older^comment");
    }

    @Test
    void theDueDateAndCurrentTimeFollowTheReaderZoneAndUtcWithoutOne() {
        when(board.findTask(TASK)).thenReturn(Optional.of(new TaskSummary(TASK, WORKSPACE, "Refund order",
                "IN_PROGRESS", null, LocalDate.of(2027, 1, 3))));
        when(board.findProjectFacts(WORKSPACE)).thenReturn(new ProjectFacts(1, List.of(), List.of(),
                List.of(fact(TASK, "T-017", "Refund order", "IN_PROGRESS", List.of(), DUE, null, null, null,
                        List.of())),
                List.of()));

        assertThat(loader.load(WORKSPACE, TASK, HCM).data())
                .contains("Due date: 2027-01-03 06:00 (Asia/Ho_Chi_Minh)")
                .contains("Current time: 2027-01-01 10:00 (Asia/Ho_Chi_Minh)");
        assertThat(loader.load(WORKSPACE, TASK, UTC).data())
                .contains("Due date: 2027-01-02 23:00 (UTC)")
                .contains("Current time: 2027-01-01 03:00 (UTC)");
    }

    private static ProjectFacts.Task fact(UUID id, String key, String title, String status, List<UUID> assignees,
            Instant dueAt, String priority, Integer points, UUID sprintId, List<ProjectFacts.Blocker> blockers) {
        return new ProjectFacts.Task(id, key, title, BOARD, status, assignees, dueAt, priority, points, sprintId,
                null, List.of(), blockers);
    }
}
