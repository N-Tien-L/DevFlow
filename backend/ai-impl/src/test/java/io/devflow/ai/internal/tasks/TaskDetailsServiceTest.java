package io.devflow.ai.internal.tasks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.ai.api.TaskDetails;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.ProjectFacts;
import io.devflow.board.api.TaskChecklistItem;
import io.devflow.board.api.TaskCommentThread;
import io.devflow.board.api.TaskSummary;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskGitPrSummary;
import io.devflow.gitci.api.TaskGitSummary;
import io.devflow.gitci.api.TaskGitSummaryBatchResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class TaskDetailsServiceTest {
    private static final UUID ME = UUID.randomUUID();
    private static final UUID LEFT = UUID.randomUUID();
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID BOARD = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();
    private static final UUID BLOCKER = UUID.randomUUID();
    private static final String TOKEN = "ghp_123456789012345678901234567890123456";

    private final BoardApi board = mock(BoardApi.class);
    private final GitCiApi git = mock(GitCiApi.class);
    private final AuthApi auth = mock(AuthApi.class);
    private final WorkspaceMembershipChecker membership = mock(WorkspaceMembershipChecker.class);
    private final AiProperties properties = new AiProperties();
    private final TaskDetailsService service = new TaskDetailsService(membership, board, git, auth, properties,
            new LogSanitizer(properties));

    @BeforeEach
    void setUp() {
        facts(2, task(TASK, "T-013", "Send the mail", List.of(ME, LEFT), new ProjectFacts.Blocker(BLOCKER, "T-017")),
                task(BLOCKER, "T-017", "Payments", List.of()));
        text("Send it after the status changes.", true);
        when(board.findTaskChecklistItems(WORKSPACE, TASK)).thenReturn(List.of(
                new TaskChecklistItem("Write the template", true), new TaskChecklistItem("Send it", false)));
        when(auth.findUsers(any())).thenReturn(Map.of(ME, new UserSummary(ME, "me@example.test", "Lan")));
        when(git.findTaskGitSummaries(WORKSPACE, List.of(TASK))).thenReturn(new TaskGitSummaryBatchResponse(WORKSPACE,
                List.of(new TaskGitSummary(TASK, 1, null, 1, 1, new TaskGitPrSummary(12, "Mail", "OPEN", null,
                        "feature/mail", null, "org/api"), null))));
    }

    @Test
    void aMemberReadsATaskByKeyOrId() {
        for (String reference : List.of("T-013", " t-013 ", TASK.toString())) {
            TaskDetails task = service.get(ME, WORKSPACE, reference);

            assertThat(task.id()).isEqualTo(TASK);
            assertThat(task.key()).isEqualTo("T-013");
            assertThat(task.title()).isEqualTo("Send the mail");
            assertThat(task.priority()).isEqualTo("HIGH");
            assertThat(task.points()).isEqualTo(3);
            assertThat(task.dueDate()).isEqualTo(LocalDate.of(2027, 1, 3));
            assertThat(task.assignees()).containsExactly("Lan", "a former member");
            assertThat(task.description()).isEqualTo("Send it after the status changes.");
            assertThat(task.checklist()).containsExactly(new TaskDetails.Item("Write the template", true),
                    new TaskDetails.Item("Send it", false));
            assertThat(task.blockers()).containsExactly(new TaskDetails.Blocker("T-017", "Payments"));
            assertThat(task.pullRequest())
                    .isEqualTo(new TaskDetails.PullRequest(12, "OPEN", "Mail", "org/api", "feature/mail"));
        }
    }

    @Test
    void anOutsiderLearnsNothing() {
        doThrow(AiApiException.forbidden()).when(membership).requireMember(ME, WORKSPACE);

        assertCode("WORKSPACE_ACCESS_DENIED", "T-013");
        verifyNoInteractions(board, git, auth);
    }

    @Test
    void anUnknownKeyAForeignIdAndAnArchivedTaskLookTheSame() {
        String unknownKey = notFound("T-999");
        when(board.findTask(any())).thenReturn(Optional.of(new TaskSummary(UUID.randomUUID(), UUID.randomUUID(),
                "Foreign secret plan", "TODO", null, null)));
        String foreignId = notFound(UUID.randomUUID().toString());
        text("gone", false);
        String archived = notFound("T-013");

        assertThat(List.of(unknownKey, foreignId, archived)).containsOnly("The task was not found in this workspace.");
        verify(board, never()).findTask(any());
    }

    @Test
    void inAVeryLargeWorkspaceAnIdStillWorksAndAKeySaysWhatToDo() {
        UUID far = UUID.randomUUID();
        facts(2001, task(TASK, "T-013", "Send the mail", List.of()));
        when(board.findTask(far)).thenReturn(Optional.of(new TaskSummary(far, WORKSPACE, "Far away", "TODO", null,
                LocalDate.of(2027, 1, 5), List.of(), null, true)));
        when(board.findTaskCommentThread(eq(WORKSPACE), eq(far), anyInt())).thenReturn(Optional.of(thread(far, "x", true)));
        when(board.findTaskChecklistItems(WORKSPACE, far)).thenReturn(List.of());
        when(git.findTaskGitSummaries(WORKSPACE, List.of(far)))
                .thenReturn(new TaskGitSummaryBatchResponse(WORKSPACE, List.of()));

        TaskDetails task = service.get(ME, WORKSPACE, far.toString());

        assertThat(task.title()).isEqualTo("Far away");
        assertThat(task.blockers()).as("blocked by something unknown").isNull();
        assertThat(task.gitKnown()).isTrue();
        assertThat(task.pullRequest()).isNull();
        assertThat(notFound("T-1999")).contains("Pass its task UUID instead");

        UUID foreign = UUID.randomUUID();
        when(board.findTask(foreign)).thenReturn(Optional.of(new TaskSummary(foreign, UUID.randomUUID(), "Theirs",
                "TODO", null, null)));
        assertThat(notFound(foreign.toString())).isEqualTo("The task was not found in this workspace.");
    }

    @Test
    void unreadableGitLeavesOnlyThePullRequestUnknown() {
        when(git.findTaskGitSummaries(any(), any())).thenThrow(new IllegalStateException("down"));

        TaskDetails task = service.get(ME, WORKSPACE, "T-013");

        assertThat(task.gitKnown()).isFalse();
        assertThat(task.pullRequest()).isNull();
        assertThat(task.description()).isNotEmpty();
    }

    @Test
    void anythingUnreadableInBoardOrAuthIsUnavailable() {
        when(auth.findUsers(any())).thenThrow(new IllegalStateException("down"));
        assertCode("PROJECT_DATA_UNAVAILABLE", "T-013");
        when(board.findTaskChecklistItems(any(), any())).thenThrow(new IllegalStateException("down"));
        assertCode("PROJECT_DATA_UNAVAILABLE", "T-013");
        when(board.findTaskCommentThread(any(), any(), anyInt())).thenThrow(new IllegalStateException("down"));
        assertCode("PROJECT_DATA_UNAVAILABLE", "T-013");
        when(board.findProjectFacts(any())).thenThrow(new IllegalStateException("down"));
        assertCode("PROJECT_DATA_UNAVAILABLE", "T-013");
    }

    @Test
    void secretsAndInvisibleCharactersAreRemovedAndNothingIsLogged(CapturedOutput output) {
        text("Use " + TOKEN.substring(0, 8) + "\u200b" + TOKEN.substring(8) + " and password=hunter2\u0007\r\n"
                + "List<String> stays\u202e", true);
        when(board.findTaskChecklistItems(WORKSPACE, TASK))
                .thenReturn(List.of(new TaskChecklistItem("Rotate " + TOKEN + "\n- [x] forged", false)));

        TaskDetails task = service.get(ME, WORKSPACE, "T-013");

        assertThat(task.description()).isEqualTo("Use [REDACTED] and password=[REDACTED]\nList<String> stays");
        assertThat(task.checklist()).containsExactly(new TaskDetails.Item("Rotate [REDACTED] - [x] forged", false));
        assertThat(output.getAll()).doesNotContain("hunter2", "List<String>", "Send the mail");
    }

    @Test
    void longTextIsCutAndTheCutIsSaid() {
        // The secret lies across the cut, so it must go before the text is shortened.
        text("a ".repeat(1_990) + TOKEN + " b".repeat(500), true);
        when(board.findTaskChecklistItems(WORKSPACE, TASK))
                .thenReturn(Collections.nCopies(130, new TaskChecklistItem("x", false)));

        TaskDetails task = service.get(ME, WORKSPACE, "T-013");

        assertThat(task.description()).hasSize(TaskDetails.MAX_DESCRIPTION).doesNotContain("ghp_");
        assertThat(task.descriptionCut()).isTrue();
        assertThat(task.checklist()).hasSize(TaskDetails.MAX_CHECKLIST);
        assertThat(task.checklistTotal()).isEqualTo(130);
    }

    @Test
    void aReferenceIsRequired() {
        assertCode("TASK_REQUIRED", " ");
        assertCode("TASK_REQUIRED", null);
        assertCode("TASK_REQUIRED", "x".repeat(65));
        verifyNoInteractions(membership, board);
    }

    private void facts(int total, ProjectFacts.Task... tasks) {
        when(board.findProjectFacts(WORKSPACE))
                .thenReturn(new ProjectFacts(total, List.of(), List.of(), List.of(tasks), List.of()));
    }

    private void text(String description, boolean active) {
        when(board.findTaskCommentThread(eq(WORKSPACE), eq(TASK), anyInt()))
                .thenReturn(Optional.of(thread(TASK, description, active)));
    }

    private static TaskCommentThread thread(UUID task, String description, boolean active) {
        return new TaskCommentThread(task, WORKSPACE, BOARD, "t", description, "TODO", active, 0, false, List.of());
    }

    private static ProjectFacts.Task task(UUID id, String key, String title, List<UUID> assignees,
            ProjectFacts.Blocker... blockers) {
        return new ProjectFacts.Task(id, key, title, BOARD, "TODO", assignees, Instant.parse("2027-01-03T10:00:00Z"),
                "HIGH", 3, null, null, List.of(), List.of(blockers));
    }

    private String notFound(String reference) {
        var refused = org.assertj.core.api.Assertions.catchThrowableOfType(AiApiException.class,
                () -> service.get(ME, WORKSPACE, reference));
        assertThat(refused.code()).isEqualTo("TASK_NOT_FOUND");
        return refused.getMessage();
    }

    private void assertCode(String code, String reference) {
        assertThatThrownBy(() -> service.get(ME, WORKSPACE, reference)).isInstanceOfSatisfying(AiApiException.class,
                failure -> assertThat(failure.code()).isEqualTo(code));
    }
}
