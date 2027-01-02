package io.devflow.ai.internal.fix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.ai.api.AiChecklistProposal;
import io.devflow.ai.api.AiChecklistRequest;
import io.devflow.ai.internal.ci.TaskCiSummaryResolver;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.entity.CiSummaryEntity;
import io.devflow.ai.internal.entity.CiSummarySource;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiStructuredCompletion;
import io.devflow.ai.internal.repository.CiSummaryRepository;
import io.devflow.ai.internal.outcome.AnswerOutcomes;
import io.devflow.ai.internal.taskhelp.TaskHelpCalls;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskCommentExcerpt;
import io.devflow.board.api.TaskCommentThread;
import io.devflow.board.api.TaskContext;
import io.devflow.board.api.TaskSummary;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskFailedCiAttempt;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-060 D2/D4: the checklist proposal service. It only proposes items: there is no Board write collaborator at all,
 * so no code path in this class can create a checklist row. Archived tasks are refused with 409 before the model.
 */
@DisplayName("AiChecklistService: D4 check order, archived refusal and read-only board access")
class AiChecklistServiceTest {

    private static final UUID USER = UUID.randomUUID();
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();

    private AiChatGateway gateway;
    private AiRateLimiter rateLimiter;
    private TaskHelpCalls lookups;
    private WorkspaceMembershipChecker membership;
    private BoardApi boardApi;
    private GitCiApi gitCiApi;
    private CiSummaryRepository summaries;
    private AnswerOutcomes outcomes;
    private MeterRegistry meterRegistry;
    private AiProperties properties;
    private AiChecklistService service;

    @BeforeEach
    void setUp() {
        gateway = mock(AiChatGateway.class);
        rateLimiter = mock(AiRateLimiter.class);
        lookups = mock(TaskHelpCalls.class);
        membership = mock(WorkspaceMembershipChecker.class);
        boardApi = mock(BoardApi.class);
        gitCiApi = mock(GitCiApi.class);
        summaries = mock(CiSummaryRepository.class);
        outcomes = mock(AnswerOutcomes.class);
        meterRegistry = new SimpleMeterRegistry();
        properties = new AiProperties();
        properties.getAiChecklist().setMaxOutputAttempts(2);
        service = new AiChecklistService(gateway, rateLimiter, membership, boardApi,
                new TaskCiSummaryResolver(gitCiApi, summaries, membership), properties, outcomes,
                new LogSanitizer(properties), lookups, meterRegistry);

        when(boardApi.findTaskContext(TASK)).thenReturn(Optional.of(new TaskContext(WORKSPACE, UUID.randomUUID(),
                USER, true)));
        when(boardApi.findTask(TASK)).thenReturn(Optional.of(new TaskSummary(TASK, WORKSPACE, "Checkout fails",
                "IN_PROGRESS", USER, null)));
        givenModelAnswer(new AiChecklistDraft(List.of("Reproduce the failing checkout", "Re-run the suite")));
    }

    // ------------------------------------------------------------------ proposal content

    @Test
    @DisplayName("1-10 items are returned with the workspace and task echoed")
    void returnsAProposal() {
        AiChecklistProposal proposal = service.propose(USER, TASK, null);

        assertThat(proposal.workspaceId()).isEqualTo(WORKSPACE);
        assertThat(proposal.taskId()).isEqualTo(TASK);
        assertThat(proposal.items()).containsExactly("Reproduce the failing checkout", "Re-run the suite");
        assertThat(proposal.answerId()).isNull();
        assertThat(result("success")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("a proposal is grounded on the newest stored CI summary")
    void groundsOnTheNewestStoredSummary() {
        UUID attemptId = UUID.randomUUID();
        when(gitCiApi.findLatestFailedAttemptForTask(WORKSPACE, TASK))
                .thenReturn(Optional.of(attempt(attemptId)));
        when(summaries.findByWorkspaceIdAndPipelineId(WORKSPACE, attemptId.toString()))
                .thenReturn(Optional.of(new CiSummaryEntity(attemptId.toString(), WORKSPACE, "912345", 1,
                        "org/api", "a".repeat(40), "- Checkout timed out in PaymentTest", CiSummarySource.LLM)));

        service.propose(USER, TASK, new AiChecklistRequest(null));

        org.mockito.ArgumentCaptor<String> user = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(gateway).completeEntity(eq(AiFeature.AI_CHECKLIST), anyString(), user.capture(),
                eq(AiChecklistDraft.class), eq(1024), any());
        assertThat(user.getValue()).contains("Checkout fails").contains("Checkout timed out in PaymentTest");
    }

    @Test
    @DisplayName("a task with no linked failure still gets a proposal, grounded on the task alone")
    void noLinkedFailureStillProposes() {
        when(gitCiApi.findLatestFailedAttemptForTask(WORKSPACE, TASK)).thenReturn(Optional.empty());

        assertThat(service.propose(USER, TASK, null).items()).isNotEmpty();
    }

    @Test
    @DisplayName("an unreadable GitCI store fails closed instead of degrading the proposal")
    void unreadableCiStoreFailsClosed() {
        when(gitCiApi.findLatestFailedAttemptForTask(WORKSPACE, TASK))
                .thenThrow(new IllegalStateException("ci down"));

        assertApiFailure(503, "CI_DATA_UNAVAILABLE");
        verifyNoInteractions(gateway);
    }

    // ------------------------------------------------------------------ validators and rejection

    @Test
    @DisplayName("0 items is rejected, retried, then 502 with no partial proposal")
    void zeroItemsIsRejectedAfterRetries() {
        givenModelAnswer(new AiChecklistDraft(List.of()));

        assertApiFailure(502, "AI_OUTPUT_INVALID");
        verifyNoInteractions(outcomes);
        verify(gateway, times(2)).completeEntity(any(), anyString(), anyString(), any(), anyInt(), any());
        assertThat(result("invalid_output")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("11 items is rejected rather than truncated")
    void elevenItemsIsRejected() {
        givenModelAnswer(new AiChecklistDraft(List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11")));

        assertApiFailure(502, "AI_OUTPUT_INVALID");
    }

    @Test
    @DisplayName("a provider outage surfaces as AI_PROVIDER_UNAVAILABLE, which the handler maps to 503 + Retry-After")
    void providerOutageIsServiceUnavailable() {
        org.mockito.Mockito.doThrow(new AiProviderUnavailableException(30, new IllegalStateException("timeout")))
                .when(gateway).completeEntity(any(), anyString(), anyString(), any(), anyInt(), any());

        assertThatThrownBy(() -> service.propose(USER, TASK, null))
                .isInstanceOf(AiProviderUnavailableException.class)
                .hasMessageContaining("temporarily unavailable");
        assertThat(result("provider_unavailable")).isEqualTo(1.0);
    }

    // ------------------------------------------------------------------ D4 order: archived after membership

    @Test
    @DisplayName("an archived task is a 409 TASK_ARCHIVED with zero model calls")
    void archivedTaskIsConflict() {
        when(boardApi.findTaskContext(TASK)).thenReturn(Optional.of(new TaskContext(WORKSPACE, UUID.randomUUID(),
                USER, false)));

        assertApiFailure(409, "TASK_ARCHIVED");
        verifyNoInteractions(gateway);
        assertThat(result("task_archived")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("O4: an unknown task is a 404 TASK_NOT_FOUND before membership or the model")
    void unknownTaskIsNotFound() {
        when(boardApi.findTaskContext(TASK)).thenReturn(Optional.empty());

        assertApiFailure(404, "TASK_NOT_FOUND");
        verifyNoInteractions(membership, gitCiApi, gateway);
    }

    @Test
    @DisplayName("O4: a task in a foreign workspace is a 403 with zero model calls")
    void foreignWorkspaceIsForbidden() {
        doThrow(AiApiException.forbidden()).when(membership).requireMember(USER, WORKSPACE);

        assertApiFailure(403, "WORKSPACE_ACCESS_DENIED");
        verifyNoInteractions(gateway);
    }

    @Test
    @DisplayName("an exhausted budget is a 429 AI_RATE_LIMITED after the task checks and before any model work")
    void rateLimitedAfterTheTaskChecks() {
        doThrow(AiApiException.rateLimited(17)).when(rateLimiter).check(USER, AiFeature.AI_CHECKLIST.tag());

        assertThatThrownBy(() -> service.propose(USER, TASK, null))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(429);
                    assertThat(api.code()).isEqualTo("AI_RATE_LIMITED");
                    assertThat(api.retryAfterSeconds()).isEqualTo(17L);
                });
        verifyNoInteractions(gitCiApi, gateway);
    }

    @Test
    @DisplayName("the lookup limit comes before the task is read")
    void theLookupLimitComesFirst() {
        doThrow(AiApiException.rateLimited(9)).when(lookups).lookup(USER);

        assertApiFailure(429, "AI_RATE_LIMITED");
        verifyNoInteractions(boardApi, membership, rateLimiter, gateway);
    }

    @Test
    @DisplayName("a refused request leaves the AI allowance unchanged")
    void refusedRequestsCostNothing() {
        when(boardApi.findTaskContext(TASK)).thenReturn(Optional.empty());
        assertApiFailure(404, "TASK_NOT_FOUND");

        when(boardApi.findTaskContext(TASK)).thenReturn(Optional.of(new TaskContext(WORKSPACE, UUID.randomUUID(),
                USER, false)));
        assertApiFailure(409, "TASK_ARCHIVED");

        doThrow(AiApiException.forbidden()).when(membership).requireMember(USER, WORKSPACE);
        assertApiFailure(403, "WORKSPACE_ACCESS_DENIED");

        verifyNoInteractions(rateLimiter, gateway);
    }

    // ------------------------------------------------------------------ a task with nothing but a title

    @Test
    @DisplayName("a title-only task is asked about without an AI turn, and goes on when the member says so")
    void titleOnlyAsksForDetail() {
        givenThread("  ", 0);
        when(boardApi.findTaskChecklist(WORKSPACE, TASK)).thenReturn(List.of());

        assertThatThrownBy(() -> service.propose(USER, TASK, null, "", true))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(409);
                    assertThat(api.code()).isEqualTo("AI_CHECKLIST_NEEDS_DETAIL");
                });
        verifyNoInteractions(rateLimiter, gateway);
        assertThat(result("needs_detail")).isEqualTo(1.0);

        assertThat(service.propose(USER, TASK, null, "", false).items()).isNotEmpty();
        verify(rateLimiter).check(USER, AiFeature.AI_CHECKLIST.tag());
    }

    @Test
    @DisplayName("a description, a comment, a checklist item or a failed run is enough")
    void anyContentIsEnough() {
        givenThread("Steps to reproduce", 0);
        assertThat(service.propose(USER, TASK, null, "", true).items()).isNotEmpty();

        givenThread("", 1);
        assertThat(service.propose(USER, TASK, null, "", true).items()).isNotEmpty();

        givenThread("", 0);
        when(boardApi.findTaskChecklist(WORKSPACE, TASK)).thenReturn(List.of("Open the cart"));
        assertThat(service.propose(USER, TASK, null, "", true).items()).isNotEmpty();

        when(boardApi.findTaskChecklist(WORKSPACE, TASK)).thenReturn(List.of());
        when(gitCiApi.findLatestFailedAttemptForTask(WORKSPACE, TASK))
                .thenReturn(Optional.of(attempt(UUID.randomUUID())));
        assertThat(service.propose(USER, TASK, null, "", true).items()).isNotEmpty();
    }

    @Test
    @DisplayName("comments or a checklist that cannot be read do not make the task empty")
    void unreadableContentIsNotEmpty() {
        when(boardApi.findTaskCommentThread(eq(WORKSPACE), eq(TASK), anyInt()))
                .thenThrow(new IllegalStateException("board down"));
        assertThat(service.propose(USER, TASK, null, "", true).items()).isNotEmpty();

        org.mockito.Mockito.reset(boardApi);
        when(boardApi.findTaskContext(TASK)).thenReturn(Optional.of(new TaskContext(WORKSPACE, UUID.randomUUID(),
                USER, true)));
        givenThread("", 0);
        when(boardApi.findTaskChecklist(WORKSPACE, TASK)).thenThrow(new IllegalStateException("board down"));
        assertThat(service.propose(USER, TASK, null, "", true).items()).isNotEmpty();
    }

    private void givenThread(String description, int comments) {
        org.mockito.Mockito.doReturn(Optional.of(new TaskCommentThread(TASK, WORKSPACE, UUID.randomUUID(),
                "Checkout fails", description, "TODO", true, comments, false, List.of())))
                .when(boardApi).findTaskCommentThread(eq(WORKSPACE), eq(TASK), anyInt());
    }

    @Test
    @DisplayName("an unavailable membership decision fails closed with 503")
    void unavailableMembershipIsServiceUnavailable() {
        doThrow(AiApiException.membershipCheckUnavailable()).when(membership).requireMember(USER, WORKSPACE);

        assertApiFailure(503, "MEMBERSHIP_CHECK_UNAVAILABLE");
    }

    @Test
    @DisplayName("a missing caller is 401 and a missing task id is 400, both before any read")
    void missingInputsAreRejectedFirst() {
        assertThatThrownBy(() -> service.propose(null, TASK, null))
                .isInstanceOfSatisfying(AiApiException.class,
                        api -> assertThat(api.status().value()).isEqualTo(401));
        assertThatThrownBy(() -> service.propose(USER, null, null))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(400);
                    assertThat(api.code()).isEqualTo("TASK_REQUIRED");
                });
        verifyNoInteractions(lookups, rateLimiter, boardApi, gateway);
    }

    // ------------------------------------------------------------------ read-only guarantee

    @Test
    @DisplayName("the service holds no Board write collaborator: every constructor takes only read-only types")
    void hasNoBoardWriteCollaborator() {
        assertThat(AiChecklistService.class.getDeclaredFields())
                .noneMatch(field -> field.getType().getName().contains("TaskChecklistService"))
                .noneMatch(field -> field.getType().getName().contains("ApplicationEventPublisher"))
                .noneMatch(field -> field.getType().getName().contains("JdbcTemplate"))
                .noneMatch(field -> field.getType().getName().contains("Repository"));
        assertThat(AiChecklistService.class.getDeclaredConstructors()).isNotEmpty();
        for (var constructor : AiChecklistService.class.getDeclaredConstructors()) {
            assertThat(constructor.getParameterTypes())
                    .allMatch(type -> type.equals(AiChatGateway.class) || type.equals(AiRateLimiter.class)
                            || type.equals(WorkspaceMembershipChecker.class) || type.equals(BoardApi.class)
                            || type.equals(TaskCiSummaryResolver.class) || type.equals(AiProperties.class)
                            || type.equals(LogSanitizer.class)
                            // The lookup limit in front of the task read; it writes nothing.
                            || type.equals(TaskHelpCalls.class)
                            // Writes only the record of AI answers, a table of this module.
                            || type.equals(AnswerOutcomes.class)
                            || type.equals(MeterRegistry.class)
                            || type.getName().equals("org.springframework.beans.factory.ObjectProvider"));
        }
    }

    @Test
    @DisplayName("the answer language of the request reaches the system prompt")
    void languageReachesTheSystemPrompt() {
        service.propose(USER, TASK, new AiChecklistRequest(null, "vi"));

        verify(gateway).completeEntity(eq(AiFeature.AI_CHECKLIST), eq(AiChecklistPrompts.system("vi")), any(),
                eq(AiChecklistDraft.class), anyInt(), any());
    }

    // ------------------------------------------------------------------ task help

    @Test
    @DisplayName("with the flag off neither the prompt nor the board reads change")
    void switchedOffNothingChanges() {
        service.propose(USER, TASK, new AiChecklistRequest(null, "vi"));

        String user = prompt();
        String id = user.substring(user.length() - 24);
        assertThat(user).isEqualTo("Propose a checklist for this task.\nBEGIN TASK CONTEXT " + id
                + "\nTitle: Checkout fails\nStatus: IN_PROGRESS\nCI failure summary: (none)\nEND TASK CONTEXT " + id);
        verify(boardApi, never()).findTaskChecklist(any(), any());
        verify(boardApi, never()).findTaskCommentThread(any(), any(), anyInt());
    }

    @Test
    @DisplayName("the prompt holds description, comments and existing items, no secrets, and stays in its limit")
    void theModelSeesWhatTheTaskSays() {
        givenDetails(java.util.Collections.nCopies(100, "Kiểm tra cổng thanh toán ".repeat(8)));
        properties.getChat().setMaxPromptChars(16_000);

        service.propose(USER, TASK, null);

        assertThat(prompt()).contains("- Kiểm", "Description:", "password=[REDACTED]", "Comment: ")
                .doesNotContain("hunter2");
        assertThat(prompt().length()).isLessThan(8_000);

        properties.getChat().setMaxPromptChars(4_000);
        org.mockito.Mockito.clearInvocations(gateway);
        service.propose(USER, TASK, null);
        assertThat(prompt().length() + AiChecklistPrompts.systemWithDetails(null).length()).isLessThan(4_000);
    }

    @Test
    @DisplayName("items that repeat an existing one or each other are dropped, whatever the case and accents")
    void repeatsAreDropped() {
        givenDetails(List.of("Viết kiểm thử cho giỏ hàng."));
        givenModelAnswer(new AiChecklistDraft(List.of("viet kiem thu cho gio hang", "Sửa lỗi", "SỬA LỖI!", "修复")));

        assertThat(service.propose(USER, TASK, null).items()).containsExactly("Sửa lỗi", "修复");
    }

    @Test
    @DisplayName("an answer with nothing new says that the checklist is complete")
    void onlyRepeatsMeansComplete() {
        givenDetails(List.of("Re-run the suite", "Reproduce the failing checkout"));

        assertApiFailure(409, "AI_CHECKLIST_COMPLETE");
        verify(gateway).completeEntity(any(), anyString(), anyString(), any(), anyInt(), any());
        verifyNoInteractions(outcomes);
    }

    @Test
    @DisplayName("without the existing items there is no proposal, without comments there is")
    void unreadableItemsFailClosed() {
        givenDetails(List.of());
        when(boardApi.findTaskCommentThread(WORKSPACE, TASK, 8)).thenThrow(new IllegalStateException("down"));
        assertThat(service.propose(USER, TASK, null).items()).hasSize(2);

        when(boardApi.findTaskChecklist(WORKSPACE, TASK)).thenThrow(new IllegalStateException("down"));
        assertApiFailure(503, "PROJECT_DATA_UNAVAILABLE");
        verify(gateway).completeEntity(any(), anyString(), anyString(), any(), anyInt(), any());
    }

    // ------------------------------------------------------------------ helpers

    private void givenDetails(List<String> items) {
        properties.getTaskHelp().setEnabled(true);
        when(boardApi.findTaskChecklist(WORKSPACE, TASK)).thenReturn(items);
        when(boardApi.findTaskCommentThread(WORKSPACE, TASK, 8)).thenReturn(Optional.of(new TaskCommentThread(TASK,
                WORKSPACE, UUID.randomUUID(), "Checkout fails", "The cart is empty", "IN_PROGRESS", true, 1, false,
                List.of(new TaskCommentExcerpt(UUID.randomUUID(), "Lan", "password=hunter2", Instant.EPOCH)))));
    }

    private String prompt() {
        org.mockito.ArgumentCaptor<String> user = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(gateway).completeEntity(any(), anyString(), user.capture(), any(), anyInt(), any());
        return user.getValue();
    }

    private void givenModelAnswer(AiChecklistDraft draft) {
        org.mockito.Mockito.doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            java.util.function.UnaryOperator<AiChecklistDraft> validator = invocation.getArgument(5);
            return new AiStructuredCompletion<>(validator.apply(draft), "gpt-test", 10, 10);
        }).when(gateway).completeEntity(any(), anyString(), anyString(), any(), anyInt(), any());
    }

    private static TaskFailedCiAttempt attempt(UUID attemptId) {
        return new TaskFailedCiAttempt(attemptId, "912345", 1, UUID.randomUUID(), "READY", null,
                "a".repeat(40), "org/api", Instant.parse("2026-12-01T09:00:00Z"));
    }

    private void assertApiFailure(int status, String code) {
        assertThatThrownBy(() -> service.propose(USER, TASK, null))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(status);
                    assertThat(api.code()).isEqualTo(code);
                });
    }

    private double result(String result) {
        return meterRegistry.counter("devflow.ai.checklist_proposal", "result", result).count();
    }
}
