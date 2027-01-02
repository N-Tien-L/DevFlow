package io.devflow.ai.internal.summary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.api.TaskSummaryProposal;
import io.devflow.ai.api.TaskSummaryRequest;
import io.devflow.ai.api.TaskSummarySelectionStrategy;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiStructuredCompletion;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.ProjectFacts;
import io.devflow.board.api.TaskChecklistItem;
import io.devflow.board.api.TaskCommentExcerpt;
import io.devflow.board.api.TaskCommentThread;
import io.devflow.board.api.TaskContext;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskGitCiSummary;
import io.devflow.gitci.api.TaskGitCommitSummary;
import io.devflow.gitci.api.TaskGitPrSummary;
import io.devflow.gitci.api.TaskGitSummary;
import io.devflow.gitci.api.TaskGitSummaryBatchResponse;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;

@DisplayName("TaskSummaryService: anti-oracle auth, archived 409, no-input 400, optional Git, retries and read-only guarantee")
class TaskSummaryServiceTest {

    private static final UUID USER = UUID.randomUUID();
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID OTHER_WORKSPACE = UUID.randomUUID();
    private static final UUID BOARD = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();

    private AiChatGateway gateway;
    private AiRateLimiter rateLimiter;
    private WorkspaceMembershipChecker membership;
    private BoardApi boardApi;
    private GitCiApi gitCiApi;
    private MeterRegistry meterRegistry;
    private AiProperties properties;
    private TaskSummaryService service;

    @BeforeEach
    void setUp() {
        gateway = mock(AiChatGateway.class);
        rateLimiter = mock(AiRateLimiter.class);
        membership = mock(WorkspaceMembershipChecker.class);
        boardApi = mock(BoardApi.class);
        gitCiApi = mock(GitCiApi.class);
        meterRegistry = new SimpleMeterRegistry();
        properties = new AiProperties();
        service = new TaskSummaryService(gateway, rateLimiter, membership, boardApi, gitCiApi, properties,
                meterRegistry);

        when(boardApi.findTaskContext(TASK)).thenReturn(Optional.of(new TaskContext(WORKSPACE, BOARD, USER, true)));
        when(boardApi.findProjectFacts(WORKSPACE))
                .thenReturn(new ProjectFacts(0, List.of(), List.of(), List.of(), List.of()));
        when(boardApi.findTaskCommentThread(WORKSPACE, TASK, TaskCommentThread.MAX_COMMENTS))
                .thenReturn(Optional.of(threadWithComments(2)));
        when(gitCiApi.findTaskGitSummaries(WORKSPACE, List.of(TASK)))
                .thenReturn(new TaskGitSummaryBatchResponse(WORKSPACE, List.of()));
        givenModelAnswer(new TaskSummaryLlmDraft(
                "Summary of payment retry discussion.",
                List.of("Use exponential backoff"),
                List.of("Should timeout be configurable?"),
                List.of("Add integration test")));
    }

    @Test
    @DisplayName("returns structured summary with server-populated counts and gitContextIncluded=false when no Git activity")
    void summarizesCommentsWithoutGitContext() {
        TaskSummaryProposal proposal = service.summarize(USER, TASK, null);

        assertThat(proposal.workspaceId()).isEqualTo(WORKSPACE);
        assertThat(proposal.taskId()).isEqualTo(TASK);
        assertThat(proposal.overview()).isEqualTo("Summary of payment retry discussion.");
        assertThat(proposal.decisions()).containsExactly("Use exponential backoff");
        assertThat(proposal.openQuestions()).containsExactly("Should timeout be configurable?");
        assertThat(proposal.nextActions()).containsExactly("Add integration test");
        assertThat(proposal.includedCommentCount()).isEqualTo(2);
        assertThat(proposal.totalCommentCount()).isEqualTo(2);
        assertThat(proposal.truncated()).isFalse();
        assertThat(proposal.selectionStrategy()).isEqualTo(TaskSummarySelectionStrategy.ALL);
        assertThat(proposal.gitContextIncluded()).isFalse();
        assertThat(proposal.gitContext()).isNull();
        assertThat(result("success")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("projects optional Git/CI context when present and allows summarizing Git-only card with zero comments")
    void summarizesGitOnlyCardAndProjectsGitContext() {
        when(boardApi.findTaskCommentThread(WORKSPACE, TASK, TaskCommentThread.MAX_COMMENTS))
                .thenReturn(Optional.of(threadWithComments(0)));
        Instant commitTime = Instant.parse("2026-12-10T10:15:00Z");
        TaskGitSummary gitSummary = new TaskGitSummary(
                TASK,
                3,
                new TaskGitCommitSummary("abcdef1234567890", "abcdef1", "fix: retry checkout", "https://ex/c",
                        commitTime, "org/devflow"),
                1,
                1,
                new TaskGitPrSummary(42, "Fix checkout retry", "OPEN", "https://ex/pr/42", "fix/checkout",
                        commitTime, "org/devflow"),
                new TaskGitCiSummary("PASSED", "success", 0, "901", 1, "abcdef1234567890", "org/devflow",
                        "https://ex/run/901", commitTime, false));
        when(gitCiApi.findTaskGitSummaries(WORKSPACE, List.of(TASK)))
                .thenReturn(new TaskGitSummaryBatchResponse(WORKSPACE, List.of(gitSummary)));

        TaskSummaryProposal proposal = service.summarize(USER, TASK, new TaskSummaryRequest(WORKSPACE));

        assertThat(proposal.includedCommentCount()).isZero();
        assertThat(proposal.totalCommentCount()).isZero();
        assertThat(proposal.gitContextIncluded()).isTrue();
        assertThat(proposal.gitContext()).isNotNull();
        assertThat(proposal.gitContext().commitCount()).isEqualTo(3);
        assertThat(proposal.gitContext().latestCommitShortSha()).isEqualTo("abcdef1");
        assertThat(proposal.gitContext().primaryPrNumber()).isEqualTo(42);
        assertThat(proposal.gitContext().ciStatus()).isEqualTo("PASSED");
        assertThat(proposal.gitContext().ciConclusion()).isEqualTo("success");
    }

    @Test
    @DisplayName("reports gitContextIncluded=false and gitContext=null when tight prompt budget omits Git block")
    void reportsGitNotIncludedWhenTightBudgetOmitsGitBlock() {
        int formatOverhead = AiChatGateway.structuredFormatOverheadChars(TaskSummaryLlmDraft.class);
        AiProperties tightProperties = new AiProperties();
        tightProperties.getChat().setMaxPromptChars(
                TaskSummaryPrompts.SYSTEM.length() + formatOverhead + TaskSummaryPrompts.FRAMING_RESERVE + 25);
        TaskSummaryService tightService = new TaskSummaryService(
                gateway, rateLimiter, membership, boardApi, gitCiApi, tightProperties, meterRegistry);
        when(boardApi.findTaskCommentThread(WORKSPACE, TASK, TaskCommentThread.MAX_COMMENTS))
                .thenReturn(Optional.of(threadWithComments(1)));
        when(gitCiApi.findTaskGitSummaries(WORKSPACE, List.of(TASK)))
                .thenReturn(new TaskGitSummaryBatchResponse(WORKSPACE, List.of(
                        new TaskGitSummary(TASK, 2, null, 1, 1, null, null))));

        TaskSummaryProposal proposal = tightService.summarize(USER, TASK, new TaskSummaryRequest(WORKSPACE));

        assertThat(proposal.gitContextIncluded()).isFalse();
        assertThat(proposal.gitContext()).isNull();
        assertThat(proposal.truncated()).isTrue();
    }

    @Test
    @DisplayName("treats zero-activity Git record (commitCount=0, prCount=0, ci=null) as no Git context -> 400 AI_SUMMARY_NO_INPUT")
    void rejectsZeroCommentsAndEmptyGitActivity() {
        when(boardApi.findTaskCommentThread(WORKSPACE, TASK, TaskCommentThread.MAX_COMMENTS))
                .thenReturn(Optional.of(threadWithComments(0)));
        when(gitCiApi.findTaskGitSummaries(WORKSPACE, List.of(TASK)))
                .thenReturn(new TaskGitSummaryBatchResponse(WORKSPACE, List.of(
                        new TaskGitSummary(TASK, 0, null, 0, 0, null, null))));

        assertApiFailure(null, 400, "AI_SUMMARY_NO_INPUT");
        verify(rateLimiter).check(USER, AiFeature.TASK_SUMMARY.tag());
        verifyNoInteractions(gateway);
        assertThat(result("no_input")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("degrades gracefully when GitCI throws while comments exist; fails with 503 when 0 comments and GitCI throws")
    void handlesGitCiFailure() {
        when(gitCiApi.findTaskGitSummaries(WORKSPACE, List.of(TASK)))
                .thenThrow(new IllegalStateException("gitci timeout"));

        TaskSummaryProposal withComments = service.summarize(USER, TASK, null);
        assertThat(withComments.gitContextIncluded()).isFalse();
        assertThat(withComments.gitContext()).isNull();

        when(boardApi.findTaskCommentThread(WORKSPACE, TASK, TaskCommentThread.MAX_COMMENTS))
                .thenReturn(Optional.of(threadWithComments(0)));
        assertApiFailure(null, 503, "GITCI_DATA_UNAVAILABLE");
    }

    @Test
    @DisplayName("anti-oracle: missing task, non-member, and mismatched workspaceId all return identical 403 without reading comments/Git/LLM")
    void antiOracleUniformForbidden() {
        // 1. Missing task
        when(boardApi.findTaskContext(TASK)).thenReturn(Optional.empty());
        AiApiException missing = captureFailure(null);

        // 2. Caller not member of task's real workspace
        when(boardApi.findTaskContext(TASK)).thenReturn(Optional.of(new TaskContext(WORKSPACE, BOARD, USER, true)));
        doThrow(AiApiException.forbidden()).when(membership).requireMember(USER, WORKSPACE);
        AiApiException nonMember = captureFailure(null);

        // 3. Mismatched optional workspaceId (caller IS member of OTHER_WORKSPACE, task belongs to WORKSPACE)
        org.mockito.Mockito.reset(membership);
        AiApiException mismatch = captureFailure(new TaskSummaryRequest(OTHER_WORKSPACE));

        // 4. Caller not member of supplied optional workspaceId -> rejected BEFORE even looking up taskContext
        org.mockito.Mockito.reset(boardApi);
        doThrow(AiApiException.forbidden()).when(membership).requireMember(USER, OTHER_WORKSPACE);
        AiApiException forbiddenHint = captureFailure(new TaskSummaryRequest(OTHER_WORKSPACE));

        for (AiApiException ex : List.of(missing, nonMember, mismatch, forbiddenHint)) {
            assertThat(ex.status().value()).isEqualTo(403);
            assertThat(ex.code()).isEqualTo("WORKSPACE_ACCESS_DENIED");
            assertThat(ex.getMessage()).isEqualTo(AiApiException.forbidden().getMessage());
        }
        verify(boardApi, never()).findTaskContext(TASK);
        verify(boardApi, never()).findTaskCommentThread(any(), any(), anyInt());
        verifyNoInteractions(gitCiApi, rateLimiter, gateway);
    }

    @Test
    @DisplayName("archived task returns 409 TASK_ARCHIVED to member, but uniform 403 to non-member (no archived state leak)")
    void archivedTaskRejectedAfterMembership() {
        when(boardApi.findTaskContext(TASK)).thenReturn(Optional.of(new TaskContext(WORKSPACE, BOARD, USER, false)));

        assertApiFailure(null, 409, "TASK_ARCHIVED");
        verify(boardApi, never()).findTaskCommentThread(any(), any(), anyInt());
        verifyNoInteractions(gitCiApi, rateLimiter, gateway);
        assertThat(result("task_archived")).isEqualTo(1.0);

        // Non-member targeting the same archived task still receives uniform 403.
        doThrow(AiApiException.forbidden()).when(membership).requireMember(USER, WORKSPACE);
        assertApiFailure(null, 403, "WORKSPACE_ACCESS_DENIED");
    }

    @Test
    @DisplayName("rate limit 429 happens before LLM call and preserves Retry-After")
    void rateLimitedReturns429WithoutModelCall() {
        doThrow(AiApiException.rateLimited(42)).when(rateLimiter).check(USER, AiFeature.TASK_SUMMARY.tag());

        assertThatThrownBy(() -> service.summarize(USER, TASK, null))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(429);
                    assertThat(api.code()).isEqualTo("AI_RATE_LIMITED");
                    assertThat(api.retryAfterSeconds()).isEqualTo(42L);
                });
        verify(boardApi, never()).findTaskCommentThread(any(), any(), anyInt());
        verifyNoInteractions(gitCiApi, gateway);
        assertThat(result("rate_limited")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("invalid model output retries up to maxOutputAttempts then throws 502 AI_INVALID_RESPONSE")
    void retriesThenThrows502InvalidResponse() {
        givenModelAnswer(new TaskSummaryLlmDraft("   ", List.of(), List.of(), List.of()));

        assertApiFailure(null, 502, "AI_INVALID_RESPONSE");
        verify(gateway, times(2)).completeEntityWithSystemSchema(eq(AiFeature.TASK_SUMMARY), anyString(), anyString(),
                eq(TaskSummaryLlmDraft.class), eq(1024), any());
        assertThat(result("invalid_output")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("provider outage surfaces as AiProviderUnavailableException (503) and records provider_unavailable metric")
    void providerOutageRecordsMetric() {
        doThrow(new AiProviderUnavailableException(30, new IllegalStateException("timeout")))
                .when(gateway).completeEntityWithSystemSchema(any(), anyString(), anyString(), any(), anyInt(), any());

        assertThatThrownBy(() -> service.summarize(USER, TASK, null))
                .isInstanceOf(AiProviderUnavailableException.class);
        assertThat(result("provider_unavailable")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("deterministic responder matches task summary role line, ignores other features, and passes validator")
    void deterministicResponderProducesValidJson() throws Exception {
        DeterministicTaskSummaryResponder responder = new DeterministicTaskSummaryResponder();

        Optional<String> answer = responder.respond(new Prompt(List.of(
                new SystemMessage(TaskSummaryPrompts.SYSTEM), new UserMessage("summarize"))));
        assertThat(answer).isPresent();
        TaskSummaryLlmDraft parsed = new ObjectMapper().readValue(answer.get(), TaskSummaryLlmDraft.class);
        TaskSummaryLlmDraft validated = TaskSummaryValidator.normalize(parsed);
        assertThat(validated.overview()).isNotBlank();
        assertThat(validated.decisions()).isNotEmpty();

        assertThat(responder.respond(new Prompt(List.of(
                new SystemMessage("You are DevFlow's task breakdown assistant for software teams."),
                new UserMessage("other"))))).isEmpty();
    }

    @Test
    @DisplayName("read-only guarantee: service holds zero write collaborators, repositories, or event publishers")
    void hasNoWriteCollaborators() {
        assertThat(TaskSummaryService.class.getDeclaredFields())
                .noneMatch(f -> f.getType().getName().contains("Repository"))
                .noneMatch(f -> f.getType().getName().contains("JdbcTemplate"))
                .noneMatch(f -> f.getType().getName().contains("ApplicationEventPublisher"));
    }

    @Test
    @DisplayName("a description alone is enough only with task help on")
    void aDescriptionAloneNeedsTaskHelp() {
        when(boardApi.findTaskCommentThread(WORKSPACE, TASK, TaskCommentThread.MAX_COMMENTS))
                .thenReturn(Optional.of(threadWithComments(0)));
        assertApiFailure(null, 400, "AI_SUMMARY_NO_INPUT");

        properties.getTaskHelp().setEnabled(true);
        assertThat(service.summarize(USER, TASK, null).totalCommentCount()).isZero();

        when(boardApi.findTaskCommentThread(WORKSPACE, TASK, TaskCommentThread.MAX_COMMENTS)).thenReturn(Optional.of(
                new TaskCommentThread(TASK, WORKSPACE, BOARD, "Retry", " ", "TODO", true, 0, false, List.of())));
        assertApiFailure(null, 400, "AI_SUMMARY_NO_INPUT");
    }

    @Test
    @DisplayName("the shared summary names its language, and the description stays data")
    void theSharedSummaryHasAFixedLanguage() {
        service.generate(WORKSPACE, TASK, service.load(WORKSPACE, TASK), "vi");

        var system = org.mockito.ArgumentCaptor.forClass(String.class);
        var user = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(gateway).completeEntityWithSystemSchema(any(), system.capture(), user.capture(), any(), anyInt(), any());
        assertThat(system.getValue()).startsWith(TaskSummaryPrompts.ROLE_LINE).contains("write in Vietnamese.")
                .doesNotContain("Retry failed charges", "primary language");
        assertThat(user.getValue()).contains("Description: Retry failed charges");
        assertThat(TaskSummaryPrompts.SYSTEM).contains("write in the primary language of the discussion.\n");
        verifyNoInteractions(rateLimiter);
    }

    @Test
    @DisplayName("the checklist, the due date and the blockers reach the model, and a ticked item is no next action")
    void aTickedItemIsNotANextAction() {
        Instant due = Instant.parse("2027-01-09T09:00:00Z");
        UUID blocker = UUID.randomUUID();
        when(boardApi.findTaskChecklistItems(WORKSPACE, TASK)).thenReturn(List.of(
                new TaskChecklistItem("Viết test", true), new TaskChecklistItem("Deploy staging", false)));
        when(boardApi.findProjectFacts(WORKSPACE)).thenReturn(new ProjectFacts(2, List.of(), List.of(), List.of(
                fact(TASK, "T-1", "Payment retry", due, List.of(new ProjectFacts.Blocker(blocker, "T-2"))),
                fact(blocker, "T-2", "Payment gateway", null, List.of())), List.of()));
        givenModelAnswer(new TaskSummaryLlmDraft("Overview.", List.of(), List.of(),
                List.of("VIET TEST", "viết  test.", "Deploy staging", "Viết test cho giỏ hàng")));

        TaskSummaryProposal proposal = service.summarize(USER, TASK, null);

        assertThat(proposal.nextActions()).containsExactly("Deploy staging", "Viết test cho giỏ hàng");
        var user = org.mockito.ArgumentCaptor.forClass(String.class);
        var system = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(gateway).completeEntityWithSystemSchema(any(), system.capture(), user.capture(), any(), anyInt(), any());
        assertThat(user.getValue()).contains("- [x] Viết test", "- [ ] Deploy staging", due.toString(),
                "- T-2: Payment gateway");
        assertThat(system.getValue()).contains("never list a ticked item");
    }

    @Test
    @DisplayName("the shared input holds at most 10 blockers, and an unreadable checklist makes the facts unknown")
    void factsAreBoundedOrUnknown() {
        List<ProjectFacts.Blocker> blockers = java.util.stream.IntStream.range(0, 12)
                .mapToObj(i -> new ProjectFacts.Blocker(UUID.randomUUID(), "T-" + (100 + i))).toList();
        when(boardApi.findProjectFacts(WORKSPACE)).thenReturn(new ProjectFacts(20, List.of(), List.of(),
                List.of(fact(TASK, "T-1", "Payment retry", null, blockers)), List.of()));
        assertThat(service.load(WORKSPACE, TASK).facts().blockers()).hasSize(10);

        when(boardApi.findTaskChecklistItems(WORKSPACE, TASK)).thenThrow(new IllegalStateException("down"));
        assertThat(service.load(WORKSPACE, TASK).facts()).isNull();
        assertThat(service.summarize(USER, TASK, null).overview()).isNotBlank();
    }

    private static ProjectFacts.Task fact(UUID id, String key, String title, Instant due,
            List<ProjectFacts.Blocker> blockers) {
        return new ProjectFacts.Task(id, key, title, BOARD, "TODO", List.of(), due, null, null, null, null,
                List.of(), blockers);
    }

    private void givenModelAnswer(TaskSummaryLlmDraft draft) {
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            UnaryOperator<TaskSummaryLlmDraft> validator = invocation.getArgument(5);
            return new AiStructuredCompletion<>(validator.apply(draft), "gpt-test", 20, 30);
        }).when(gateway).completeEntityWithSystemSchema(any(), anyString(), anyString(), any(), anyInt(), any());
    }

    private static TaskCommentThread threadWithComments(int count) {
        List<TaskCommentExcerpt> comments = new java.util.ArrayList<>();
        Instant base = Instant.parse("2026-12-01T10:00:00Z");
        for (int i = count; i >= 1; i--) {
            comments.add(new TaskCommentExcerpt(UUID.randomUUID(), "Alice", "Comment #" + i,
                    base.plusSeconds(i * 60L)));
        }
        return new TaskCommentThread(TASK, WORKSPACE, BOARD, "Payment retry", "Retry failed charges",
                "IN_PROGRESS", true, count, false, comments);
    }

    private AiApiException captureFailure(TaskSummaryRequest request) {
        final AiApiException[] captured = new AiApiException[1];
        assertThatThrownBy(() -> service.summarize(USER, TASK, request))
                .isInstanceOfSatisfying(AiApiException.class, ex -> captured[0] = ex);
        return captured[0];
    }

    private void assertApiFailure(TaskSummaryRequest request, int status, String code) {
        AiApiException api = captureFailure(request);
        assertThat(api.status().value()).isEqualTo(status);
        assertThat(api.code()).isEqualTo(code);
    }

    private double result(String result) {
        return meterRegistry.counter("devflow.ai.task_summary", "result", result).count();
    }
}
