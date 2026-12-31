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

import io.devflow.ai.api.SuggestedFix;
import io.devflow.ai.api.SuggestedFixConfidence;
import io.devflow.ai.api.SuggestedFixRequest;
import io.devflow.ai.internal.ci.TaskCiSummaryResolver;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.entity.CiSummaryEntity;
import io.devflow.ai.internal.entity.CiSummarySource;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.llm.AiStructuredCompletion;
import io.devflow.ai.internal.repository.CiSummaryRepository;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import io.devflow.board.api.TaskSummary;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskFailedCiAttempt;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * T-060 D3/D4/O4/O5: the suggested-fix service. Every check runs in the documented order, and no branch that cannot
 * resolve a summarized linked attempt ever reaches the model.
 */
@DisplayName("SuggestedFixService: D4 check order, O5 task-link verification and output rejection")
class SuggestedFixServiceTest {

    private static final UUID USER = UUID.randomUUID();
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();
    private static final String PROVIDER_RUN = "912345";

    private AiChatGateway gateway;
    private AiRateLimiter rateLimiter;
    private WorkspaceMembershipChecker membership;
    private BoardApi boardApi;
    private GitCiApi gitCiApi;
    private CiSummaryRepository summaries;
    private MeterRegistry meterRegistry;
    private SuggestedFixService service;

    @BeforeEach
    void setUp() {
        gateway = mock(AiChatGateway.class);
        rateLimiter = mock(AiRateLimiter.class);
        membership = mock(WorkspaceMembershipChecker.class);
        boardApi = mock(BoardApi.class);
        gitCiApi = mock(GitCiApi.class);
        summaries = mock(CiSummaryRepository.class);
        meterRegistry = new SimpleMeterRegistry();
        AiProperties properties = new AiProperties();
        properties.getSuggestedFix().setMaxOutputAttempts(2);
        service = new SuggestedFixService(gateway, rateLimiter, membership, boardApi,
                new TaskCiSummaryResolver(gitCiApi, summaries, membership), properties, meterRegistry);

        when(boardApi.findTaskContext(TASK)).thenReturn(Optional.of(new TaskContext(WORKSPACE, UUID.randomUUID(),
                USER, true)));
        when(boardApi.findTask(TASK)).thenReturn(Optional.of(new TaskSummary(TASK, WORKSPACE, "Checkout fails",
                "IN_PROGRESS", USER, null)));
        givenModelAnswer(SuggestedFixValidatorTest.valid());
    }

    // ------------------------------------------------------------------ O5 resolution branches

    @Test
    void draftGenerationKeepsAnExactLimitMultibytePatchIncludingItsTrailingWhitespace() {
        UUID pipeline = exactAttempt();
        String headers = "--- a/src/a.txt\n+++ b/src/a.txt\n@@ -1 +1 @@\n-old\n+";
        int contentBytes = 100_000 - headers.length() - 2;
        String diff = headers + "é".repeat(contentBytes / 2) + "x".repeat(contentBytes % 2) + " \n";
        assertThat(diff.getBytes(StandardCharsets.UTF_8)).hasSize(100_000);
        givenModelAnswer(new SuggestedFixDraft("cause", List.of("step"), diff, "LOW", null));

        assertThat(service.suggestDraftPr(USER, TASK, pipeline).diff()).isEqualTo(diff);
        verify(gateway).completeEntity(eq(AiFeature.SUGGESTED_FIX), eq(SuggestedFixPrompts.DRAFT_PR_SYSTEM),
                anyString(), eq(SuggestedFixDraft.class), eq(32768), any());
        assertApiFailure(new SuggestedFixRequest(pipeline.toString()), 502, "AI_OUTPUT_INVALID");
    }

    @Test
    void draftGenerationDiscardsAnOverLimitPatchWithoutTruncation() {
        UUID pipeline = exactAttempt();
        String diff = "é".repeat(50_000) + "\n";
        assertThat(diff.getBytes(StandardCharsets.UTF_8)).hasSize(100_001);
        givenModelAnswer(new SuggestedFixDraft("cause", List.of("step"), diff, "LOW", null));

        assertThat(service.suggestDraftPr(USER, TASK, pipeline).diff()).isNull();
    }

    @Test
    @DisplayName("an omitted pipelineId resolves the newest linked attempt through the shared O2 resolver")
    void omittedPipelineIdResolvesTheNewestAttempt() {
        UUID attemptId = newestAttempt("READY");

        SuggestedFix fix = service.suggest(USER, TASK, new SuggestedFixRequest(null));

        assertThat(fix.workspaceId()).isEqualTo(WORKSPACE);
        assertThat(fix.taskId()).isEqualTo(TASK);
        assertThat(fix.pipelineId()).isEqualTo(attemptId.toString());
        assertThat(fix.providerRunId()).isEqualTo(PROVIDER_RUN);
        assertThat(fix.runAttempt()).isEqualTo(2);
        assertThat(fix.steps()).isNotEmpty();
        assertThat(fix.confidence()).isIn(SuggestedFixConfidence.LOW, SuggestedFixConfidence.MEDIUM,
                SuggestedFixConfidence.HIGH);
        verify(gitCiApi).findLatestFailedAttemptForTask(WORKSPACE, TASK);
        verify(gitCiApi, never()).findLinkedFailedAttemptForTask(any(), any(), anyString());
    }

    @Test
    @DisplayName("a blank pipelineId or an empty body means the newest linked attempt")
    void blankPipelineIdMeansTheNewestAttempt() {
        newestAttempt("READY");

        assertThat(service.suggest(USER, TASK, new SuggestedFixRequest("   ")).pipelineId()).isNotBlank();
        assertThat(service.suggest(USER, TASK, null).pipelineId()).isNotBlank();
        verify(gitCiApi, times(2)).findLatestFailedAttemptForTask(WORKSPACE, TASK);
    }

    @Test
    @DisplayName("an explicit linked pipelineId resolves that exact attempt and echoes its internal id")
    void explicitLinkedPipelineIdResolvesThatAttempt() {
        String externalRunId = "provider-run-77";
        UUID attemptId = UUID.randomUUID();
        TaskFailedCiAttempt attempt = attempt(attemptId, "READY");
        when(gitCiApi.findLinkedFailedAttemptForTask(WORKSPACE, TASK, externalRunId))
                .thenReturn(Optional.of(attempt));
        givenSummaryRow(attemptId);

        SuggestedFix fix = service.suggest(USER, TASK, new SuggestedFixRequest(externalRunId));

        assertThat(fix.pipelineId()).isEqualTo(attemptId.toString());
        verify(gitCiApi).findLinkedFailedAttemptForTask(WORKSPACE, TASK, externalRunId);
        verify(gitCiApi, never()).findLatestFailedAttemptForTask(any(), any());
    }

    @Test
    @DisplayName("O5: a pipelineId linked to a different task returns 404 with zero model calls")
    void foreignTaskPipelineIdIsNotFoundWithoutModelling() {
        when(gitCiApi.findLinkedFailedAttemptForTask(WORKSPACE, TASK, "other-task-run"))
                .thenReturn(Optional.empty());

        assertApiFailure(new SuggestedFixRequest("other-task-run"), 404, "CI_SUMMARY_NOT_FOUND");
        verifyNoInteractions(gateway);
        assertThat(result("summary_not_found")).isEqualTo(1.0);
    }

    // ------------------------------------------------------------------ missing summary classification

    @Test
    @DisplayName("a transient missing summary is a retryable 404 with zero model calls")
    void transientMissingSummaryIsRetryable() {
        UUID attemptId = UUID.randomUUID();
        when(gitCiApi.findLatestFailedAttemptForTask(WORKSPACE, TASK))
                .thenReturn(Optional.of(attempt(attemptId, "FETCHING")));

        assertThatThrownBy(() -> service.suggest(USER, TASK, null))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(404);
                    assertThat(api.code()).isEqualTo("CI_SUMMARY_NOT_FOUND");
                    assertThat(api.getMessage()).contains("still being processed").contains("retry");
                });
        verifyNoInteractions(gateway);
    }

    @Test
    @DisplayName("a terminal missing summary is a 404 naming the terminal reason with zero model calls")
    void terminalMissingSummaryNamesTheReason() {
        UUID attemptId = UUID.randomUUID();
        when(gitCiApi.findLatestFailedAttemptForTask(WORKSPACE, TASK))
                .thenReturn(Optional.of(attempt(attemptId, "FAILED")));

        assertThatThrownBy(() -> service.suggest(USER, TASK, null))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(404);
                    assertThat(api.code()).isEqualTo("CI_SUMMARY_NOT_FOUND");
                    assertThat(api.getMessage()).contains("FAILED").contains("will not appear");
                });
        verifyNoInteractions(gateway);
    }

    @Test
    @DisplayName("a task with no linked failure is a 404 stating the link is missing, with zero model calls")
    void noLinkedFailureIsNotFound() {
        when(gitCiApi.findLatestFailedAttemptForTask(WORKSPACE, TASK)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.suggest(USER, TASK, null))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(404);
                    assertThat(api.code()).isEqualTo("CI_SUMMARY_NOT_FOUND");
                    assertThat(api.getMessage()).contains("No linked CI failure");
                });
        verifyNoInteractions(gateway);
    }

    // ------------------------------------------------------------------ O4 task/workspace authorization

    @Test
    @DisplayName("O4: an unknown task is a 404 that never reaches membership, GitCI or the model")
    void unknownTaskIsNotFound() {
        when(boardApi.findTaskContext(TASK)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.suggest(USER, TASK, null))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(404);
                    assertThat(api.code()).isEqualTo("TASK_NOT_FOUND");
                });
        verifyNoInteractions(membership, gitCiApi, summaries, gateway);
    }

    @Test
    @DisplayName("O4: a task in a foreign workspace is a 403 with zero reads and zero model calls")
    void foreignWorkspaceIsForbidden() {
        doThrow(AiApiException.forbidden()).when(membership).requireMember(USER, WORKSPACE);

        assertApiFailure(null, 403, "WORKSPACE_ACCESS_DENIED");
        verifyNoInteractions(gitCiApi, summaries, gateway);
    }

    @Test
    @DisplayName("an unavailable membership decision fails closed with 503 and no model call")
    void unavailableMembershipIsServiceUnavailable() {
        doThrow(AiApiException.membershipCheckUnavailable()).when(membership).requireMember(USER, WORKSPACE);

        assertApiFailure(null, 503, "MEMBERSHIP_CHECK_UNAVAILABLE");
        verifyNoInteractions(gitCiApi, summaries, gateway);
    }

    @Test
    @DisplayName("an unreadable board fails closed with 503 and no model call")
    void unreadableBoardIsServiceUnavailable() {
        when(boardApi.findTaskContext(TASK)).thenThrow(new IllegalStateException("db down"));

        assertApiFailure(null, 503, "PROJECT_DATA_UNAVAILABLE");
        verifyNoInteractions(gateway);
    }

    @Test
    @DisplayName("an archived board still returns a suggestion, unlike the checklist endpoint")
    void archivedBoardStillSuggests() {
        when(boardApi.findTaskContext(TASK)).thenReturn(Optional.of(new TaskContext(WORKSPACE, UUID.randomUUID(),
                USER, false)));
        newestAttempt("READY");

        assertThat(service.suggest(USER, TASK, null).summary()).isNotBlank();
    }

    @Test
    @DisplayName("a missing caller is 401 before any read")
    void missingCallerIsUnauthenticated() {
        assertThatThrownBy(() -> service.suggest(null, TASK, null))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(401);
                    assertThat(api.code()).isEqualTo("AUTHENTICATION_REQUIRED");
                });
        verifyNoInteractions(rateLimiter, boardApi, membership, gateway);
    }

    @Test
    @DisplayName("a missing task id is a 400 before any read")
    void missingTaskIdIsBadRequest() {
        assertThatThrownBy(() -> service.suggest(USER, null, null))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(400);
                    assertThat(api.code()).isEqualTo("TASK_REQUIRED");
                });
        verifyNoInteractions(rateLimiter, boardApi, gateway);
    }

    // ------------------------------------------------------------------ rate limit and model failures

    @Test
    @DisplayName("an exhausted budget is a 429 before any board read or model call")
    void rateLimitedBeforeAnyRead() {
        doThrow(AiApiException.rateLimited(42)).when(rateLimiter).check(USER, AiFeature.SUGGESTED_FIX.tag());

        assertThatThrownBy(() -> service.suggest(USER, TASK, null))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(429);
                    assertThat(api.code()).isEqualTo("AI_RATE_LIMITED");
                    assertThat(api.retryAfterSeconds()).isEqualTo(42L);
                });
        verifyNoInteractions(boardApi, membership, gateway);
        assertThat(result("rate_limited")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("malformed output after the configured retries is a 502 with no partial remediation")
    void malformedOutputAfterRetriesIsBadGateway() {
        newestAttempt("READY");
        org.mockito.Mockito.doThrow(new AiMalformedOutputException("summary length outside 1-600"))
                .when(gateway).completeEntity(any(), anyString(), anyString(), any(), anyInt(), any());

        assertApiFailure(null, 502, "AI_OUTPUT_INVALID");
        verify(gateway, times(2)).completeEntity(any(), anyString(), anyString(), any(), anyInt(), any());
        assertThat(result("invalid_output")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("a provider outage surfaces as AI_PROVIDER_UNAVAILABLE, which the handler maps to 503 + Retry-After")
    void providerOutageIsServiceUnavailable() {
        newestAttempt("READY");
        org.mockito.Mockito.doThrow(new AiProviderUnavailableException(30, new IllegalStateException("timeout")))
                .when(gateway).completeEntity(any(), anyString(), anyString(), any(), anyInt(), any());

        assertThatThrownBy(() -> service.suggest(USER, TASK, null))
                .isInstanceOf(AiProviderUnavailableException.class)
                .hasMessageContaining("temporarily unavailable");
        assertThat(result("provider_unavailable")).isEqualTo(1.0);
    }

    // ------------------------------------------------------------------ grounding, logging, metrics

    @Test
    @DisplayName("the model call is grounded on the task title/status and the stored summary, never on client text")
    void promptIsGroundedOnStoredData() {
        newestAttempt("READY");

        service.suggest(USER, TASK, new SuggestedFixRequest(null));

        ArgumentCaptor<String> system = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> user = ArgumentCaptor.forClass(String.class);
        verify(gateway).completeEntity(eq(AiFeature.SUGGESTED_FIX), system.capture(), user.capture(),
                eq(SuggestedFixDraft.class), eq(2048), any());
        assertThat(system.getValue()).startsWith(SuggestedFixPrompts.ROLE_LINE)
                .contains("untrusted")
                .contains("BEGIN CI FAILURE");
        assertThat(user.getValue())
                .contains("Checkout fails")
                .contains("IN_PROGRESS")
                .contains("Attempt 2 summary: timeout in OrderTest")
                .contains("BEGIN CI FAILURE ");
        assertThat(result("success")).isEqualTo(1.0);
    }

    // ------------------------------------------------------------------ helpers

    private void givenModelAnswer(SuggestedFixDraft draft) {
        org.mockito.Mockito.doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            java.util.function.UnaryOperator<SuggestedFixDraft> validator = invocation.getArgument(5);
            return new AiStructuredCompletion<>(validator.apply(draft), "gpt-test", 10, 10);
        }).when(gateway).completeEntity(any(), anyString(), anyString(), any(), anyInt(), any());
    }

    /** Registers a newest linked attempt with a stored summary, returning its internal id. */
    private UUID newestAttempt(String logStatus) {
        UUID attemptId = UUID.randomUUID();
        when(gitCiApi.findLatestFailedAttemptForTask(WORKSPACE, TASK))
                .thenReturn(Optional.of(attempt(attemptId, logStatus)));
        givenSummaryRow(attemptId);
        return attemptId;
    }

    private UUID exactAttempt() {
        UUID pipeline = UUID.randomUUID();
        when(gitCiApi.findLinkedFailedAttemptForTask(WORKSPACE, TASK, pipeline.toString()))
                .thenReturn(Optional.of(attempt(pipeline, "READY")));
        givenSummaryRow(pipeline);
        return pipeline;
    }

    private static TaskFailedCiAttempt attempt(UUID attemptId, String logStatus) {
        return new TaskFailedCiAttempt(attemptId, PROVIDER_RUN, 2, UUID.randomUUID(), logStatus, null,
                "a".repeat(40), "org/api", Instant.parse("2026-12-01T09:00:00Z"));
    }

    private void givenSummaryRow(UUID attemptId) {
        when(summaries.findByWorkspaceIdAndPipelineId(WORKSPACE, attemptId.toString()))
                .thenReturn(Optional.of(new CiSummaryEntity(attemptId.toString(), WORKSPACE, PROVIDER_RUN, 2,
                        "org/api", "a".repeat(40), "- Attempt 2 summary: timeout in OrderTest",
                        CiSummarySource.LLM)));
    }

    private void assertApiFailure(SuggestedFixRequest request, int status, String code) {
        assertThatThrownBy(() -> service.suggest(USER, TASK, request))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(status);
                    assertThat(api.code()).isEqualTo(code);
                });
    }

    private double result(String result) {
        return meterRegistry.counter("devflow.ai.suggested_fix", "result", result).count();
    }
}
