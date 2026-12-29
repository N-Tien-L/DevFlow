package io.devflow.ai.internal.ci;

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
import static org.mockito.Mockito.when;

import io.devflow.ai.internal.AiWorkspaceWriteDeniedException;
import io.devflow.ai.internal.AiWorkspaceWriteFence;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.entity.CiSummaryEntity;
import io.devflow.ai.internal.entity.CiSummarySource;
import io.devflow.ai.internal.exception.AiPromptRejectedException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiCompletion;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.llm.AiMetrics;
import io.devflow.ai.internal.llm.AiProviderInfo;
import io.devflow.ai.internal.llm.AiResilience;
import io.devflow.ai.internal.repository.CiSummaryRepository;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.common.event.CiFailureDetectedEvent;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@DisplayName("CiFailureSummarizerService Unit Tests")
class CiFailureSummarizerServiceTest {

    private CiSummaryRepository repository;
    private CiSummaryWriter writer;
    private AiChatGateway chatGateway;
    private LogSanitizer sanitizer;
    private CiLogFetcher logFetcher;
    private CiSummaryValidator validator;
    private AiProperties properties;
    private AiMetrics metrics;
    private CiFailureSummarizerService service;

    @BeforeEach
    void setUp() {
        repository = mock(CiSummaryRepository.class);
        chatGateway = mock(AiChatGateway.class);
        properties = new AiProperties();
        sanitizer = new LogSanitizer(properties);
        logFetcher = mock(CiLogFetcher.class);
        validator = new CiSummaryValidator(100);
        metrics = mock(AiMetrics.class);

        writer = new CiSummaryWriter(repository, new AiWorkspaceWriteFence(event -> {
            if (event instanceof WorkspaceWriteAccessRequestedEvent request) {
                request.recordDecision(true);
            }
        }));
        service = new CiFailureSummarizerService(
                repository,
                writer,
                chatGateway,
                sanitizer,
                logFetcher,
                validator,
                properties,
                metrics
        );
    }

    @Test
    void happyPathSummarizesFailureAndSavesEntity() {
        String pipelineId = "pipe-100";
        String rawLog = "Line 1: error in build\nBUILD FAILED";
        String llmSummary = """
                - Build failed due to compilation errors in main module.
                - Error located in App.java line 10.
                - Fix the missing imports and rebuild.
                """.strip();

        when(repository.findByPipelineId(pipelineId)).thenReturn(Optional.empty());
        when(logFetcher.fetch("raw-log-ref")).thenReturn(rawLog);
        when(chatGateway.completeText(eq(AiFeature.CI_SUMMARY), anyString(), anyString(), anyInt(), any()))
                .thenReturn(new AiCompletion(llmSummary, "gpt-4o-mini", 120, 45));

        String result = service.summarize(pipelineId, "raw-log-ref", "devflow/backend", "sha123");

        assertThat(result).isEqualTo(llmSummary);
        ArgumentCaptor<CiSummaryEntity> captor = ArgumentCaptor.forClass(CiSummaryEntity.class);
        verify(repository).saveAndFlush(captor.capture());
        CiSummaryEntity saved = captor.getValue();
        assertThat(saved.getPipelineId()).isEqualTo(pipelineId);
        assertThat(saved.getRepo()).isEqualTo("devflow/backend");
        assertThat(saved.getCommitSha()).isEqualTo("sha123");
        assertThat(saved.getSource()).isEqualTo(CiSummarySource.LLM);
        assertThat(saved.getSummaryMarkdown()).isEqualTo(llmSummary);

        verify(metrics).ciSummary("success");
    }

    private static CiFailureDetectedEvent detection(String pipelineId) {
        return new CiFailureDetectedEvent(pipelineId, "ci-log:" + UUID.randomUUID(), "devflow/backend",
                "a".repeat(40), Instant.parse("2026-11-28T08:00:00Z"), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "8001", 1);
    }

    @Test
    void detectedFailureIsSummarizedFromTheStoredLogNotFromItsReference() {
        CiFailureDetectedEvent event = detection("pipe-150");
        String storedLog = "Error: AssertionError - expected status 200 but got 500 in OrderControllerTest";
        String llmSummary = """
                - The OrderControllerTest assertion failed.
                - The endpoint returned 500 instead of 200.
                - Fix the controller error and rerun the tests.
                """.strip();
        when(repository.findByPipelineId("pipe-150")).thenReturn(Optional.empty());
        when(logFetcher.fetch(event)).thenReturn(storedLog);
        when(chatGateway.completeText(eq(AiFeature.CI_SUMMARY), anyString(), anyString(), anyInt(), any()))
                .thenReturn(new AiCompletion(llmSummary, "gpt-4o-mini", 120, 45));

        var result = service.summarizeForEvent(event);

        assertThat(result.newlyCreated()).isTrue();
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(chatGateway).completeText(eq(AiFeature.CI_SUMMARY), anyString(), prompt.capture(), anyInt(), any());
        assertThat(prompt.getValue()).contains("OrderControllerTest").doesNotContain(event.rawLogReference());
        verify(logFetcher, never()).fetch(anyString());
    }

    @Test
    void replayedDetectionDoesNotReadTheStoredLogAgain() {
        CiFailureDetectedEvent event = detection("pipe-160");
        when(repository.findByPipelineId("pipe-160")).thenReturn(Optional.of(new CiSummaryEntity(
                "pipe-160", "repo", "sha", "- One", CiSummarySource.LLM)));

        assertThat(service.summarizeForEvent(event).newlyCreated()).isFalse();
        verify(logFetcher, never()).fetch(any(CiFailureDetectedEvent.class));
    }

    @Test
    void idempotentCallReturnsExistingSummaryWithoutInvokingLlm() {
        String pipelineId = "pipe-200";
        CiSummaryEntity existing = new CiSummaryEntity(
                pipelineId, "repo", "sha", "- Existing summary\n- Step 2\n- Step 3", CiSummarySource.LLM);
        when(repository.findByPipelineId(pipelineId)).thenReturn(Optional.of(existing));

        String result = service.summarize(pipelineId, "ref", "repo", "sha");

        assertThat(result).isEqualTo(existing.getSummaryMarkdown());
        verify(chatGateway, never()).completeText(any(), any(), any(), any(), any());
        verify(repository, never()).save(any());
        verify(repository, never()).saveAndFlush(any());
        verify(metrics).ciSummary("skipped_duplicate");
    }

    @Test
    void handlesConcurrentInsertGracefully() {
        String pipelineId = "pipe-300";
        String llmSummary = """
                - Build failed due to timeout.
                - Test execution took longer than 10 minutes.
                - Increase test timeout or optimize slow integration tests.
                """.strip();

        when(repository.findByPipelineId(pipelineId))
                .thenReturn(Optional.empty()) // First check: not found
                .thenReturn(Optional.of(new CiSummaryEntity(pipelineId, "repo", "sha", llmSummary, CiSummarySource.LLM))); // After constraint violation

        when(logFetcher.fetch(anyString())).thenReturn("some error log");
        when(chatGateway.completeText(any(), any(), any(), any(), any()))
                .thenReturn(new AiCompletion(llmSummary, "gpt-4o-mini", 50, 30));

        when(repository.saveAndFlush(any(CiSummaryEntity.class)))
                .thenThrow(new DataIntegrityViolationException("Unique constraint violation"));

        String result = service.summarize(pipelineId, "ref", "repo", "sha");

        assertThat(result).isEqualTo(llmSummary);
        verify(metrics).ciSummary("skipped_duplicate");
    }

    @Test
    void fallsBackToStandardSummaryWhenLlmThrows() {
        String pipelineId = "pipe-400";
        when(repository.findByPipelineId(pipelineId)).thenReturn(Optional.empty());
        when(logFetcher.fetch(anyString())).thenReturn("Fatal error occurred in runner");
        when(chatGateway.completeText(any(), any(), any(), any(), any()))
                .thenThrow(new AiProviderUnavailableException(30, new RuntimeException("OpenAI connection timeout")));

        String result = service.summarize(pipelineId, "ref", "repo", "sha");

        assertThat(result).isEqualTo(CiFailureSummarizerService.FALLBACK_SUMMARY);

        ArgumentCaptor<CiSummaryEntity> captor = ArgumentCaptor.forClass(CiSummaryEntity.class);
        verify(repository).saveAndFlush(captor.capture());
        CiSummaryEntity saved = captor.getValue();
        assertThat(saved.getSource()).isEqualTo(CiSummarySource.FALLBACK);
        assertThat(saved.getSummaryMarkdown()).isEqualTo(CiFailureSummarizerService.FALLBACK_SUMMARY);

        verify(metrics).ciSummary("fallback");
    }

    @Test
    void summaryForAnEventRecordsItsWorkspace() {
        String pipelineId = "pipe-ws";
        UUID workspaceId = UUID.randomUUID();
        when(repository.findByPipelineId(pipelineId)).thenReturn(Optional.empty());
        when(logFetcher.fetch("ref")).thenReturn("BUILD FAILED");
        when(chatGateway.completeText(any(), any(), any(), any(), any()))
                .thenReturn(new AiCompletion("- a\n- b\n- c", "gpt-4o-mini", 10, 5));

        service.summarizeForEvent(pipelineId, workspaceId, "123456789", 2, "ref", "repo", "sha");

        ArgumentCaptor<CiSummaryEntity> captor = ArgumentCaptor.forClass(CiSummaryEntity.class);
        verify(repository).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getWorkspaceId()).isEqualTo(workspaceId);
        assertThat(captor.getValue().getProviderRunId()).isEqualTo("123456789");
        assertThat(captor.getValue().getRunAttempt()).isEqualTo(2);
    }

    @Test
    void summaryForADetectedFailureRecordsItsWorkspaceAndRun() {
        CiFailureDetectedEvent event = detection("pipe-ws-event");
        when(repository.findByPipelineId("pipe-ws-event")).thenReturn(Optional.empty());
        when(logFetcher.fetch(event)).thenReturn("BUILD FAILED");
        when(chatGateway.completeText(any(), any(), any(), any(), any()))
                .thenReturn(new AiCompletion("- a\n- b\n- c", "gpt-4o-mini", 10, 5));

        service.summarizeForEvent(event);

        ArgumentCaptor<CiSummaryEntity> captor = ArgumentCaptor.forClass(CiSummaryEntity.class);
        verify(repository).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getWorkspaceId()).isEqualTo(event.workspaceId());
        assertThat(captor.getValue().getProviderRunId()).isEqualTo("8001");
        assertThat(captor.getValue().getRunAttempt()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {16, 64, 200})
    void largeLogsFrom16KbTo200KbNeverTriggerPromptTooLargeWithRealGateway(int sizeKb) {
        String pat = "github_pat_11CANARYTEST0123456789_secretpayload9876543210abcdef";
        StringBuilder rawLog = new StringBuilder(sizeKb * 1024 + 512);
        int line = 0;
        while (rawLog.length() < sizeKb * 1024) {
            rawLog.append("step ").append(line++).append(" unique-").append(Integer.toHexString(line * 31337))
                    .append(" ").append("x".repeat(80)).append("\n");
        }
        rawLog.append("ERROR: leaked ").append(pat).append("\n");
        rawLog.append("src/main/java/App.java:42: error: cannot find symbol\n");
        rawLog.append("BUILD FAILED\n");

        List<Prompt> seenPrompts = new ArrayList<>();
        AiChatGateway realGateway = realGateway(properties, prompt -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            seenPrompts.add(prompt);
            return DeterministicCiSummaryResponder.SUMMARY;
        });
        CiFailureSummarizerService realService = new CiFailureSummarizerService(
                repository, writer, realGateway, sanitizer, logFetcher, validator, properties, metrics);

        String pipelineId = "pipe-large-" + sizeKb;
        when(repository.findByPipelineId(pipelineId)).thenReturn(Optional.empty());
        when(logFetcher.fetch("ref")).thenAnswer(inv -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return rawLog.toString();
        });

        var result = realService.summarizeForEvent(pipelineId, null, null, null, "ref", "org/repo", "sha");

        assertThat(result.newlyCreated()).isTrue();
        assertThat(result.summaryMarkdown()).isEqualTo(DeterministicCiSummaryResponder.SUMMARY);
        assertThat(seenPrompts).hasSize(1);
        String system = seenPrompts.get(0).getSystemMessage().getText();
        String user = seenPrompts.get(0).getUserMessage().getText();
        assertThat(system.length() + user.length()).isLessThanOrEqualTo(properties.getChat().getMaxPromptChars());
        assertThat(user).doesNotContain(pat);
        assertThat(user).contains("BEGIN CI LOG ", "END CI LOG ");

        ArgumentCaptor<CiSummaryEntity> saved = ArgumentCaptor.forClass(CiSummaryEntity.class);
        verify(repository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getSource()).isEqualTo(CiSummarySource.LLM);
    }

    @Test
    void tightPromptCeilingAndLongMetadataShrinkLogBudgetWithoutRejecting() {
        properties.getChat().setMaxPromptChars(4000);
        String longRepo = "org/" + "r".repeat(600);
        String rawLog = "ERROR: initial failure\n" + "noise line 1234567890\n".repeat(400) + "BUILD FAILED";
        List<Prompt> seen = new ArrayList<>();
        AiChatGateway realGateway = realGateway(properties, prompt -> {
            seen.add(prompt);
            return DeterministicCiSummaryResponder.SUMMARY;
        });
        CiFailureSummarizerService realService = new CiFailureSummarizerService(
                repository, writer, realGateway, sanitizer, logFetcher, validator, properties, metrics);

        when(repository.findByPipelineId("pipe-tight")).thenReturn(Optional.empty());
        when(logFetcher.fetch("ref")).thenReturn(rawLog);

        String out = realService.summarize("pipe-tight", "ref", longRepo, "sha");

        assertThat(out).isEqualTo(DeterministicCiSummaryResponder.SUMMARY);
        assertThat(seen).hasSize(1);
        String system = seen.get(0).getSystemMessage().getText();
        String user = seen.get(0).getUserMessage().getText();
        assertThat(system.length() + user.length()).isLessThanOrEqualTo(4000);
    }

    @Test
    void unsatisfiablePromptCeilingFallsBackWithoutRetrying() {
        properties.getChat().setMaxPromptChars(500);
        AtomicInteger modelCalls = new AtomicInteger();
        AiChatGateway realGateway = realGateway(properties, prompt -> {
            modelCalls.incrementAndGet();
            return DeterministicCiSummaryResponder.SUMMARY;
        });
        CiFailureSummarizerService realService = new CiFailureSummarizerService(
                repository, writer, realGateway, sanitizer, logFetcher, validator, properties, metrics);

        when(repository.findByPipelineId("pipe-tiny")).thenReturn(Optional.empty());
        when(logFetcher.fetch("ref")).thenReturn("ERROR: boom");

        String out = realService.summarize("pipe-tiny", "ref", "org/repo", "sha");

        assertThat(out).isEqualTo(CiFailureSummarizerService.FALLBACK_SUMMARY);
        assertThat(modelCalls.get()).isZero();
        verify(metrics).ciSummary("fallback");

        // Tight ceiling in [SYSTEM + framing, SYSTEM + framing + 32] also skips LLM with 0 gateway calls
        int framing = CiSummaryPrompts.framingLength("pipe-edge", "org/repo", "sha", "");
        properties.getChat().setMaxPromptChars(CiSummaryPrompts.SYSTEM.length() + framing + 10);
        when(repository.findByPipelineId("pipe-edge")).thenReturn(Optional.empty());
        when(logFetcher.fetch("ref")).thenReturn("ERROR: boom");

        assertThat(service.summarize("pipe-edge", "ref", "org/repo", "sha"))
                .isEqualTo(CiFailureSummarizerService.FALLBACK_SUMMARY);
        verify(chatGateway, never()).completeText(any(), any(), any(), any(), any());
    }

    @Test
    void nullEmptyAndWhitespaceLogsSkipLlmAndPersistFallback() {
        for (String blank : new String[] {null, "", "   \n\t  ", "\u001B[31m   \u001B[0m\n"}) {
            String pipelineId = "pipe-blank-" + UUID.randomUUID();
            when(repository.findByPipelineId(pipelineId)).thenReturn(Optional.empty());
            when(logFetcher.fetch("ref")).thenReturn(blank);

            var result = service.summarizeForEvent(pipelineId, null, null, null, "ref", "org/repo", "sha");

            assertThat(result.summaryMarkdown()).isEqualTo(CiFailureSummarizerService.FALLBACK_SUMMARY);
            assertThat(result.newlyCreated()).isTrue();
        }
        verify(chatGateway, never()).completeText(any(), any(), any(), any(), any());
    }

    @Test
    void repairRetryPassesExactValidatorErrorAndSucceedsOnSecondAttempt() {
        String valid = """
                - Tests failed due to AssertionError in OrderServiceTest.
                - File: src/test/java/OrderServiceTest.java failed at line 42.
                - Update src/main/java/OrderService.java to handle null totals.
                """.strip();
        AtomicInteger calls = new AtomicInteger();
        List<String> capturedUsers = new ArrayList<>();
        String echoedPat = "github_pat_11REPLYLEAK01234567890_secretpayload9876543210abcdef";
        AiChatGateway realGateway = realGateway(properties, prompt -> {
            capturedUsers.add(prompt.getUserMessage().getText());
            if (calls.incrementAndGet() == 1) {
                return "- Only first bullet with " + echoedPat + ".\n- Only second bullet.";
            }
            return valid;
        });
        CiFailureSummarizerService realService = new CiFailureSummarizerService(
                repository, writer, realGateway, sanitizer, logFetcher, validator, properties, metrics);

        when(repository.findByPipelineId("pipe-repair")).thenReturn(Optional.empty());
        when(logFetcher.fetch("ref")).thenReturn("ERROR: AssertionError in OrderServiceTest");

        var result = realService.summarizeForEvent("pipe-repair", null, null, null, "ref", "org/repo", "sha");

        assertThat(result.summaryMarkdown()).isEqualTo(valid);
        assertThat(result.newlyCreated()).isTrue();
        assertThat(calls.get()).isEqualTo(2);
        assertThat(capturedUsers.get(1))
                .contains("bullet_count_mismatch")
                .contains("Only first bullet with [REDACTED].")
                .doesNotContain(echoedPat)
                .contains("BEGIN PREVIOUS REPLY ", "END PREVIOUS REPLY ")
                .contains("BEGIN CI LOG ", "END CI LOG ");
        verify(metrics).ciSummary("success");
    }

    @Test
    void repairRetryStopsAtMaxOutputAttemptsAndFallsBack() {
        AtomicInteger calls = new AtomicInteger();
        List<String> capturedUsers = new ArrayList<>();
        AiChatGateway realGateway = realGateway(properties, prompt -> {
            capturedUsers.add(prompt.getUserMessage().getText());
            calls.incrementAndGet();
            return calls.get() == 1 ? "   " : "- Still only one bullet";
        });
        CiFailureSummarizerService realService = new CiFailureSummarizerService(
                repository, writer, realGateway, sanitizer, logFetcher, validator, properties, metrics);

        when(repository.findByPipelineId("pipe-exhaust")).thenReturn(Optional.empty());
        when(logFetcher.fetch("ref")).thenReturn("ERROR: fail");

        var result = realService.summarizeForEvent("pipe-exhaust", null, null, null, "ref", "org/repo", "sha");

        assertThat(result.summaryMarkdown()).isEqualTo(CiFailureSummarizerService.FALLBACK_SUMMARY);
        assertThat(calls.get()).isEqualTo(2);
        assertThat(capturedUsers.get(1)).contains("empty_output").contains("(empty response)");
        verify(metrics).ciSummary("fallback");
    }

    @Test
    void doesNotRetryOnPromptRejectedOrProviderUnavailable() {
        when(repository.findByPipelineId("pipe-rej")).thenReturn(Optional.empty());
        when(logFetcher.fetch("ref")).thenReturn("ERROR: fail");
        doThrow(new AiPromptRejectedException("AI_PROMPT_TOO_LARGE", "too large"))
                .when(chatGateway).completeText(any(), any(), any(), any(), any());

        assertThat(service.summarize("pipe-rej", "ref", "org/repo", "sha"))
                .isEqualTo(CiFailureSummarizerService.FALLBACK_SUMMARY);
        verify(chatGateway, times(1)).completeText(any(), any(), any(), any(), any());

        when(repository.findByPipelineId("pipe-unavail")).thenReturn(Optional.empty());
        doThrow(new AiProviderUnavailableException(10, new RuntimeException("down")))
                .when(chatGateway).completeText(any(), any(), any(), any(), any());

        assertThat(service.summarize("pipe-unavail", "ref", "org/repo", "sha"))
                .isEqualTo(CiFailureSummarizerService.FALLBACK_SUMMARY);
        verify(chatGateway, times(2)).completeText(any(), any(), any(), any(), any());
    }

    @Test
    void existingFallbackRowIsRetriedAndUpgradedInPlaceToLlm() {
        String pipelineId = "pipe-upgrade";
        UUID staleWorkspace = UUID.randomUUID();
        UUID realWorkspace = UUID.randomUUID();
        CiSummaryEntity existing = new CiSummaryEntity(
                pipelineId, staleWorkspace, "stale-run", 99, "stale/repo", "stale-sha",
                CiFailureSummarizerService.FALLBACK_SUMMARY, CiSummarySource.FALLBACK);
        String upgraded = "- Cause A.\n- File B.\n- Fix C.";

        when(repository.findByPipelineId(pipelineId)).thenReturn(Optional.of(existing));
        when(logFetcher.fetch("ref")).thenReturn("ERROR: fixed transient outage");
        when(chatGateway.completeText(any(), any(), any(), any(), any()))
                .thenReturn(new AiCompletion(upgraded, "gpt-4o-mini", 40, 20));
        when(repository.findByPipelineIdForUpdate(pipelineId)).thenReturn(Optional.of(existing));

        var result = service.summarizeForEvent(pipelineId, realWorkspace, "777", 2, "ref", "org/repo", "real-sha");

        assertThat(result.newlyCreated()).isTrue();
        assertThat(result.summaryMarkdown()).isEqualTo(upgraded);
        assertThat(existing.getSource()).isEqualTo(CiSummarySource.LLM);
        assertThat(existing.getSummaryMarkdown()).isEqualTo(upgraded);
        assertThat(existing.getWorkspaceId()).isEqualTo(realWorkspace);
        assertThat(existing.getProviderRunId()).isEqualTo("777");
        assertThat(existing.getRunAttempt()).isEqualTo(2);
        assertThat(existing.getRepo()).isEqualTo("org/repo");
        assertThat(existing.getCommitSha()).isEqualTo("real-sha");
        verify(repository).save(existing);
        verify(metrics).ciSummary("success");
        assertThatThrownBy(() -> existing.upgradeToLlm(realWorkspace, "777", 2, "org/repo", "real-sha", "- x\n- y\n- z"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void existingFallbackRowOnEmptyOrFailingRetryDoesNotDuplicateAndRespectsConcurrentUpgrade() {
        String pipelineId = "pipe-fb-again";
        CiSummaryEntity existing = new CiSummaryEntity(
                pipelineId, "org/repo", "sha", CiFailureSummarizerService.FALLBACK_SUMMARY, CiSummarySource.FALLBACK);
        when(repository.findByPipelineId(pipelineId)).thenReturn(Optional.of(existing));
        when(logFetcher.fetch("ref")).thenReturn("");

        var result = service.summarizeForEvent(pipelineId, null, null, null, "ref", "org/repo", "sha");

        assertThat(result.newlyCreated()).isFalse();
        assertThat(result.summaryMarkdown()).isEqualTo(CiFailureSummarizerService.FALLBACK_SUMMARY);
        verify(repository, never()).save(any());
        verify(repository, never()).saveAndFlush(any());
        verify(chatGateway, never()).completeText(any(), any(), any(), any(), any());

        // Concurrent upgrade to LLM before our lock succeeds
        CiSummaryEntity raceFallback = new CiSummaryEntity(
                "pipe-race", "org/repo", "sha", CiFailureSummarizerService.FALLBACK_SUMMARY, CiSummarySource.FALLBACK);
        CiSummaryEntity alreadyLlm = new CiSummaryEntity(
                "pipe-race", "org/repo", "sha", "- Winner A.\n- B.\n- C.", CiSummarySource.LLM);
        when(repository.findByPipelineId("pipe-race")).thenReturn(Optional.of(raceFallback));
        when(logFetcher.fetch("ref-race")).thenReturn("ERROR: boom");
        when(chatGateway.completeText(any(), any(), any(), any(), any()))
                .thenReturn(new AiCompletion("- Loser A.\n- B.\n- C.", "gpt-4o-mini", 10, 10));
        when(repository.findByPipelineIdForUpdate("pipe-race")).thenReturn(Optional.of(alreadyLlm));

        var raced = service.summarizeForEvent("pipe-race", null, null, null, "ref-race", "org/repo", "sha");
        assertThat(raced.newlyCreated()).isFalse();
        assertThat(raced.summaryMarkdown()).isEqualTo("- Winner A.\n- B.\n- C.");
        verify(repository, never()).save(any());
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void concurrentInsertAgainstFallbackRowUpgradesInPlace() {
        String pipelineId = "pipe-race-fb";
        CiSummaryEntity fallbackRow = new CiSummaryEntity(
                pipelineId, "org/repo", "sha", CiFailureSummarizerService.FALLBACK_SUMMARY, CiSummarySource.FALLBACK);
        String llmSummary = "- Root cause.\n- Location.\n- Fix.";

        when(repository.findByPipelineId(pipelineId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(fallbackRow));
        when(logFetcher.fetch("ref")).thenReturn("ERROR: boom");
        when(chatGateway.completeText(any(), any(), any(), any(), any()))
                .thenReturn(new AiCompletion(llmSummary, "gpt-4o-mini", 10, 10));
        when(repository.saveAndFlush(any(CiSummaryEntity.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate"));
        when(repository.findByPipelineIdForUpdate(pipelineId)).thenReturn(Optional.of(fallbackRow));

        var result = service.summarizeForEvent(pipelineId, null, null, null, "ref", "org/repo", "sha");

        assertThat(result.newlyCreated()).isTrue();
        assertThat(result.summaryMarkdown()).isEqualTo(llmSummary);
        assertThat(fallbackRow.getSource()).isEqualTo(CiSummarySource.LLM);
    }

    @Test
    void deniedWorkspaceFencePreventsInsert() {
        UUID deniedWorkspace = UUID.randomUUID();
        CiFailureSummarizerService fencedService = serviceWithFence(Set.of(deniedWorkspace), new ArrayList<>());
        when(repository.findByPipelineId("pipe-denied-insert")).thenReturn(Optional.empty());
        when(logFetcher.fetch("ref")).thenReturn("ERROR: boom");
        when(chatGateway.completeText(any(), any(), any(), any(), any()))
                .thenReturn(new AiCompletion("- A.\n- B.\n- C.", "gpt-4o-mini", 10, 10));

        assertThatThrownBy(() -> fencedService.summarizeForEvent(
                "pipe-denied-insert", deniedWorkspace, "1", 1, "ref", "org/repo", "sha"))
                .isInstanceOf(AiWorkspaceWriteDeniedException.class);

        verify(repository, never()).saveAndFlush(any());
        verify(repository, never()).save(any());
        verify(metrics, never()).ciSummary(anyString());
    }

    @Test
    void deniedWorkspaceFenceOnOldOrNewWorkspacePreventsFallbackUpgrade() {
        UUID oldWorkspace = UUID.randomUUID();
        UUID newWorkspace = UUID.randomUUID();
        when(logFetcher.fetch("ref")).thenReturn("ERROR: boom");
        when(chatGateway.completeText(any(), any(), any(), any(), any()))
                .thenReturn(new AiCompletion("- A.\n- B.\n- C.", "gpt-4o-mini", 10, 10));

        for (UUID denied : List.of(oldWorkspace, newWorkspace)) {
            String pipelineId = "pipe-denied-upgrade-" + denied;
            CiSummaryEntity existing = new CiSummaryEntity(
                    pipelineId, oldWorkspace, "1", 1, "old/repo", "old-sha",
                    CiFailureSummarizerService.FALLBACK_SUMMARY, CiSummarySource.FALLBACK);
            when(repository.findByPipelineId(pipelineId)).thenReturn(Optional.of(existing));
            when(repository.findByPipelineIdForUpdate(pipelineId)).thenReturn(Optional.of(existing));

            CiFailureSummarizerService fencedService = serviceWithFence(Set.of(denied), new ArrayList<>());
            assertThatThrownBy(() -> fencedService.summarizeForEvent(
                    pipelineId, newWorkspace, "2", 2, "ref", "new/repo", "new-sha"))
                    .isInstanceOf(AiWorkspaceWriteDeniedException.class);

            assertThat(existing.getSource()).isEqualTo(CiSummarySource.FALLBACK);
            assertThat(existing.getWorkspaceId()).isEqualTo(oldWorkspace);
            assertThat(existing.getSummaryMarkdown()).isEqualTo(CiFailureSummarizerService.FALLBACK_SUMMARY);
        }

        // Row replaced under the same pipelineId with a third denied workspace between pre-check and FOR UPDATE
        UUID replacedWorkspace = UUID.randomUUID();
        CiSummaryEntity staleSnapshot = new CiSummaryEntity(
                "pipe-replaced", oldWorkspace, "1", 1, "old/repo", "old-sha",
                CiFailureSummarizerService.FALLBACK_SUMMARY, CiSummarySource.FALLBACK);
        CiSummaryEntity lockedRow = new CiSummaryEntity(
                "pipe-replaced", replacedWorkspace, "1", 1, "other/repo", "other-sha",
                CiFailureSummarizerService.FALLBACK_SUMMARY, CiSummarySource.FALLBACK);
        when(repository.findByPipelineId("pipe-replaced")).thenReturn(Optional.of(staleSnapshot));
        when(repository.findByPipelineIdForUpdate("pipe-replaced")).thenReturn(Optional.of(lockedRow));

        CiFailureSummarizerService replacedService = serviceWithFence(Set.of(replacedWorkspace), new ArrayList<>());
        assertThatThrownBy(() -> replacedService.summarizeForEvent(
                "pipe-replaced", newWorkspace, "2", 2, "ref", "new/repo", "new-sha"))
                .isInstanceOf(AiWorkspaceWriteDeniedException.class);
        assertThat(lockedRow.getSource()).isEqualTo(CiSummarySource.FALLBACK);
        assertThat(lockedRow.getWorkspaceId()).isEqualTo(replacedWorkspace);

        verify(repository, never()).save(any());
        verify(repository, never()).saveAndFlush(any());
        verify(metrics, never()).ciSummary(anyString());
    }

    @Test
    void fallbackUpgradeFencesOldAndNewWorkspacesInUnsignedUuidOrder() {
        UUID higher = UUID.fromString("f0000000-0000-0000-0000-000000000001");
        UUID lower = UUID.fromString("00000000-0000-0000-0000-000000000002");
        List<UUID> fenced = new ArrayList<>();
        CiFailureSummarizerService fencedService = serviceWithFence(Set.of(), fenced);
        CiSummaryEntity existing = new CiSummaryEntity(
                "pipe-order", higher, "1", 1, "old/repo", "old-sha",
                CiFailureSummarizerService.FALLBACK_SUMMARY, CiSummarySource.FALLBACK);
        when(repository.findByPipelineId("pipe-order")).thenReturn(Optional.of(existing));
        when(repository.findByPipelineIdForUpdate("pipe-order")).thenReturn(Optional.of(existing));
        when(logFetcher.fetch("ref")).thenReturn("ERROR: boom");
        when(chatGateway.completeText(any(), any(), any(), any(), any()))
                .thenReturn(new AiCompletion("- A.\n- B.\n- C.", "gpt-4o-mini", 10, 10));

        var result = fencedService.summarizeForEvent("pipe-order", lower, "2", 2, "ref", "new/repo", "new-sha");

        assertThat(result.newlyCreated()).isTrue();
        assertThat(fenced).containsExactly(lower, higher);
        verify(repository).save(existing);
    }

    private CiFailureSummarizerService serviceWithFence(Set<UUID> deniedWorkspaces, List<UUID> fencedOrder) {
        CiSummaryWriter customWriter = new CiSummaryWriter(repository, new AiWorkspaceWriteFence(event -> {
            if (event instanceof WorkspaceWriteAccessRequestedEvent request) {
                fencedOrder.add(request.workspaceId());
                request.recordDecision(!deniedWorkspaces.contains(request.workspaceId()));
            }
        }));
        return new CiFailureSummarizerService(
                repository, customWriter, chatGateway, sanitizer, logFetcher, validator, properties, metrics);
    }

    @SuppressWarnings("unchecked")
    private static AiChatGateway realGateway(AiProperties props, Function<Prompt, String> responder) {
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage(responder.apply(prompt)))));
            }
        };
        ChatClient client = ChatClient.builder(model).build();
        AiResilience resilience = new AiResilience(
                Retry.of("test", RetryConfig.custom().maxAttempts(1).build()),
                CircuitBreaker.ofDefaults("test"));
        ObjectProvider<io.micrometer.core.instrument.MeterRegistry> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable(any())).thenReturn(new SimpleMeterRegistry());
        return new AiChatGateway(client, resilience, new AiMetrics(provider), props,
                new AiProviderInfo("openai", "gpt-4o-mini", null));
    }
}
