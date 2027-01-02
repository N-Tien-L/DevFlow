package io.devflow.ai.internal.taskhelp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.ai.api.SavedTaskSummary;
import io.devflow.ai.api.SavedTaskSummary.State;
import io.devflow.ai.api.TaskSummaryGitContext;
import io.devflow.ai.api.TaskSummaryProposal;
import io.devflow.ai.api.TaskSummarySelectionStrategy;
import io.devflow.ai.internal.security.AiTextSanitizer;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.ai.internal.summary.TaskSummaryService;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskChecklistItem;
import io.devflow.board.api.TaskCommentExcerpt;
import io.devflow.board.api.TaskCommentThread;
import io.devflow.board.api.TaskContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** The database is played by a small stand-in; its SQL is tested on PostgreSQL in service-ai. */
class SavedTaskSummaryServiceTest {
    private static final Instant MADE = Instant.parse("2027-01-01T03:00:00Z");
    private static final UUID ME = UUID.randomUUID();
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID BOARD = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();
    private static final UUID CLAIM = UUID.randomUUID();

    private final BoardApi board = mock(BoardApi.class);
    private final WorkspaceMembershipChecker membership = mock(WorkspaceMembershipChecker.class);
    private final TaskSummaryService summaries = mock(TaskSummaryService.class);
    private final TaskSummaryStore store = mock(TaskSummaryStore.class);
    private final AiRateLimiter limit = mock(AiRateLimiter.class);
    private final AiProperties properties = new AiProperties();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private SavedTaskSummaryService service;
    private TaskSummaryStore.Row row;

    @BeforeEach
    void setUp() {
        properties.getTaskHelp().setEnabled(true);
        when(board.findTaskContext(TASK)).thenReturn(Optional.of(new TaskContext(WORKSPACE, BOARD, null, true)));
        givenInput("Giỏ hàng trống", git("FAILED"), true);
        when(summaries.generate(eq(WORKSPACE), eq(TASK), any(), eq("vi"))).thenReturn(new TaskSummaryProposal(WORKSPACE,
                TASK, "Đang sửa giỏ hàng", List.of("Giữ API"), List.of(), List.of("Viết test"), 1, 1, false,
                TaskSummarySelectionStrategy.ALL, false, null));
        when(store.find(WORKSPACE, TASK, "vi")).thenAnswer(call -> Optional.ofNullable(row));
        when(store.claim(eq(WORKSPACE), eq(TASK), eq("vi"), anyString())).thenAnswer(call ->
                row != null && (row.claimed() || call.getArgument(3).equals(row.inputHash()))
                        ? Optional.empty() : Optional.of(CLAIM));
        when(store.save(eq(WORKSPACE), eq(TASK), eq("vi"), eq(CLAIM), anyString(), anyString())).thenAnswer(call -> {
            row = new TaskSummaryStore.Row(call.getArgument(4), call.getArgument(5), MADE, false);
            return true;
        });
        service = new SavedTaskSummaryService(new TaskHelpCalls(board, membership, properties, meters), summaries,
                store, limit, new LogSanitizer(properties));
    }

    @Test
    void readingNeverAsksTheModel() {
        assertThat(service.read(ME, TASK, "vi"))
                .isEqualTo(new SavedTaskSummary(State.NONE, false, null, List.of(), List.of(), List.of(), null));

        service.make(ME, TASK, "vi");
        SavedTaskSummary read = service.read(UUID.randomUUID(), TASK, "vi");

        assertThat(read).isEqualTo(new SavedTaskSummary(State.READY, false, "Đang sửa giỏ hàng", List.of("Giữ API"),
                List.of(), List.of("Viết test"), MADE));
        verify(summaries).generate(any(), any(), any(), any());
        verify(limit).check(ME, "task_summary");
        assertThat(count("summary_read", "none")).isEqualTo(1);
        assertThat(count("summary_read", "ready")).isEqualTo(1);
        assertThat(count("summary_make", "made")).isEqualTo(1);
    }

    @Test
    void noSecretReachesTheModel() {
        String sentence = "chúng ta bàn về cách gửi lại yêu cầu ".repeat(10) + "và quyết định cuối cùng là dùng khóa duy nhất";
        givenInput("password=hunter2-secret ở máy chủ thử\n" + sentence, git("FAILED"), true);
        service.make(ME, TASK, "vi");

        var sent = ArgumentCaptor.forClass(TaskSummaryService.Input.class);
        verify(summaries).generate(any(), any(), sent.capture(), any());
        assertThat(sent.getValue().thread().toString()).doesNotContain("hunter2").contains("thử");
        // The budgeter cuts a run without spaces, so a sentence must keep them.
        assertThat(AiTextSanitizer.sanitize(sent.getValue().thread().description()))
                .contains("dùng khóa duy nhất");
        assertThat(service.read(ME, TASK, "vi").stale()).isFalse();
    }

    @Test
    void anUnchangedTaskIsNotSummarizedAgain() {
        SavedTaskSummary first = service.make(ME, TASK, "vi");

        assertThat(service.make(UUID.randomUUID(), TASK, "vi")).isEqualTo(first);
        verify(summaries).generate(any(), any(), any(), any());
        verify(limit).check(any(), any());
        assertThat(count("summary_make", "reused")).isEqualTo(1);
    }

    @Test
    void aChangedTaskShowsItsTextAsOldUntilSomebodyAsks() {
        service.make(ME, TASK, "vi");
        givenInput("Giỏ hàng trống khi đăng xuất", git("FAILED"), true);

        assertThat(service.read(ME, TASK, "vi").stale()).isTrue();
        assertThat(service.make(ME, TASK, "vi").stale()).isFalse();

        givenInput("Giỏ hàng trống khi đăng xuất", git("PASSED"), true);
        assertThat(service.read(ME, TASK, "vi").stale()).as("CI is part of the text").isTrue();
        assertThat(count("summary_read", "stale")).isEqualTo(2);
    }

    @Test
    void withoutGitOnlyAChangeOfTheTaskMakesATextOld() {
        service.make(ME, TASK, "vi");
        givenInput("Giỏ hàng trống", null, false);

        assertThat(service.read(ME, TASK, "vi").stale()).isFalse();
        assertThat(service.make(ME, TASK, "vi").state()).isEqualTo(State.READY);

        givenInput("Việc khác", null, false);
        assertThat(service.read(ME, TASK, "vi").stale()).isTrue();
        assertMakeFails("GITCI_DATA_UNAVAILABLE");
        verify(summaries).generate(any(), any(), any(), any());
    }

    @Test
    void whoComesSecondWaitsWithTheOlderText() {
        service.make(ME, TASK, "vi");
        row = new TaskSummaryStore.Row(row.inputHash(), row.content(), MADE, true);
        givenInput("Việc khác", git("FAILED"), true);

        SavedTaskSummary waiting = service.make(ME, TASK, "vi");

        assertThat(waiting.state()).isEqualTo(State.GENERATING);
        assertThat(waiting.stale()).isTrue();
        assertThat(waiting.overview()).isEqualTo("Đang sửa giỏ hàng");
        verify(summaries).generate(any(), any(), any(), any());

        row = new TaskSummaryStore.Row(null, null, null, true);
        assertThat(service.read(ME, TASK, "vi")).isEqualTo(
                new SavedTaskSummary(State.GENERATING, false, null, List.of(), List.of(), List.of(), null));
    }

    @Test
    void everyFailureReleasesTheClaim() {
        doThrow(AiApiException.rateLimited(5)).when(limit).check(ME, "task_summary");
        assertMakeFails("AI_RATE_LIMITED");
        verify(summaries, never()).generate(any(), any(), any(), any());
        verify(store).release(TASK, "vi", CLAIM);

        when(summaries.generate(any(), any(), any(), any())).thenThrow(mock(AiProviderUnavailableException.class));
        assertThatThrownBy(() -> service.make(UUID.randomUUID(), TASK, "vi"))
                .isInstanceOf(AiProviderUnavailableException.class);
        verify(store, org.mockito.Mockito.times(2)).release(TASK, "vi", CLAIM);
        verify(store, never()).save(any(), any(), any(), any(), any(), any());
        assertThat(count("summary_make", "rate_limited")).isEqualTo(1);
        assertThat(count("summary_make", "provider_unavailable")).isEqualTo(1);
    }

    @Test
    void aTextOfATaskThatIsGoneIsNotShown() {
        when(store.save(any(), any(), any(), any(), any(), any())).thenReturn(false);

        assertThat(service.make(ME, TASK, "vi").state()).isEqualTo(State.NONE);
        assertThat(count("summary_make", "lost")).isEqualTo(1);
    }

    @Test
    void anEmptyTaskTakesNoClaim() {
        doThrow(AiApiException.badRequest("AI_SUMMARY_NO_INPUT", "nothing")).when(summaries).requireInput(any());

        assertMakeFails("AI_SUMMARY_NO_INPUT");
        verify(store, never()).claim(any(), any(), any(), any());
        assertThat(count("summary_make", "no_input")).isEqualTo(1);
    }

    @Test
    void nobodyElseLearnsAboutAStoredText() {
        service.make(ME, TASK, "vi");
        UUID outsider = UUID.randomUUID();
        doThrow(AiApiException.forbidden()).when(membership).requireMember(outsider, WORKSPACE);
        org.mockito.Mockito.clearInvocations(store, summaries);

        assertThatThrownBy(() -> service.read(outsider, TASK, "vi")).isInstanceOf(AiApiException.class);
        assertThatThrownBy(() -> service.make(outsider, TASK, "vi")).isInstanceOf(AiApiException.class);
        verifyNoInteractions(store, summaries);
    }

    @Test
    void aTickOrANewDateMakesTheTextOldWithoutAnAiTurn() {
        givenFacts(facts(false));
        service.make(ME, TASK, "vi");
        assertThat(service.read(ME, TASK, "vi").stale()).isFalse();

        givenFacts(facts(true));
        assertThat(service.read(ME, TASK, "vi").stale()).isTrue();
        verify(limit).check(any(), any());

        givenFacts(new TaskSummaryService.Facts(facts(false).checklist(), MADE, List.of()));
        assertThat(service.read(ME, TASK, "vi").stale()).isTrue();
        givenFacts(new TaskSummaryService.Facts(facts(false).checklist(), null,
                List.of(new TaskSummaryService.Blocking("T-7", "Payment gateway"))));
        assertThat(service.read(ME, TASK, "vi").stale()).isTrue();
    }

    @Test
    void anUnreadableChecklistStopsANewTextButNotTheOldOne() {
        givenFacts(facts(false));
        service.make(ME, TASK, "vi");
        givenFacts(null);

        assertThat(service.read(ME, TASK, "vi").state()).isEqualTo(State.READY);
        assertThat(service.read(ME, TASK, "vi").stale()).isFalse();
        assertMakeFails("PROJECT_DATA_UNAVAILABLE");
        verify(limit).check(any(), any());
        verify(summaries).generate(any(), any(), any(), any());
    }

    private static TaskSummaryService.Facts facts(boolean ticked) {
        return new TaskSummaryService.Facts(List.of(new TaskChecklistItem("Viết test", ticked)), null, List.of());
    }

    private void givenFacts(TaskSummaryService.Facts facts) {
        TaskSummaryService.Input input = summaries.load(WORKSPACE, TASK);
        when(summaries.load(WORKSPACE, TASK)).thenReturn(
                new TaskSummaryService.Input(input.thread(), input.git(), input.gitKnown(), facts));
    }

    private void assertMakeFails(String code) {
        assertThatThrownBy(() -> service.make(ME, TASK, "vi")).isInstanceOfSatisfying(AiApiException.class,
                refused -> assertThat(refused.code()).isEqualTo(code));
    }

    private double count(String kind, String result) {
        return meters.counter("devflow.ai.task_help", "kind", kind, "result", result).count();
    }

    private void givenInput(String description, TaskSummaryGitContext git, boolean gitKnown) {
        when(summaries.load(WORKSPACE, TASK)).thenReturn(new TaskSummaryService.Input(new TaskCommentThread(TASK,
                WORKSPACE, BOARD, "Sửa giỏ hàng", description, "IN_PROGRESS", true, 1, false,
                List.of(new TaskCommentExcerpt(UUID.randomUUID(), "Lan", "Lỗi từ hôm qua", MADE))), git, gitKnown));
    }

    private static TaskSummaryGitContext git(String ci) {
        return new TaskSummaryGitContext(1, "abc", "fix", MADE, 0, 0, null, null, null, ci, null, false);
    }
}
