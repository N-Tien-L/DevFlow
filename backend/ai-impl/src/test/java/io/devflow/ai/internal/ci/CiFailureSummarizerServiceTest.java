package io.devflow.ai.internal.ci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.ai.internal.AiWorkspaceWriteFence;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.entity.CiSummaryEntity;
import io.devflow.ai.internal.entity.CiSummarySource;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiCompletion;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMetrics;
import io.devflow.ai.internal.repository.CiSummaryRepository;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.common.event.CiFailureDetectedEvent;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;

@DisplayName("CiFailureSummarizerService Unit Tests")
class CiFailureSummarizerServiceTest {

    private CiSummaryRepository repository;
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

        CiSummaryWriter writer = new CiSummaryWriter(repository, new AiWorkspaceWriteFence(event -> {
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
        verify(repository).save(captor.capture());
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

        when(repository.save(any(CiSummaryEntity.class)))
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
        verify(repository).save(captor.capture());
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
        verify(repository).save(captor.capture());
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
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getWorkspaceId()).isEqualTo(event.workspaceId());
        assertThat(captor.getValue().getProviderRunId()).isEqualTo("8001");
        assertThat(captor.getValue().getRunAttempt()).isEqualTo(1);
    }
}
