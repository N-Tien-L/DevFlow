package io.devflow.ai.internal.ci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.devflow.ai.internal.TestAiApplication;
import io.devflow.ai.internal.entity.CiSummaryEntity;
import io.devflow.ai.internal.entity.CiSummarySource;
import io.devflow.ai.internal.repository.CiSummaryRepository;
import io.devflow.common.event.CiFailureDetectedEvent;
import io.devflow.common.event.CiFailureSummarizedEvent;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@SpringBootTest(classes = {TestAiApplication.class, CiFailureSummarizerIntegrationTest.EventCapture.class})
@DisplayName("CI Failure Summarizer Event & Persistence Integration Test")
class CiFailureSummarizerIntegrationTest {

    /**
     * Thread-safe event capture across pooled {@link AiCiExecutor} worker threads (Spring's
     * {@code @RecordApplicationEvents} uses an {@code InheritableThreadLocal} bound only at worker creation).
     */
    @Component
    static class EventCapture {
        private final List<CiFailureSummarizedEvent> events = new CopyOnWriteArrayList<>();

        @EventListener
        void on(CiFailureSummarizedEvent event) {
            events.add(event);
        }

        void clear() {
            events.clear();
        }

        long countFor(String pipelineId) {
            return events.stream().filter(e -> pipelineId.equals(e.pipelineId())).count();
        }
    }

    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @Autowired
    private CiSummaryRepository repository;

    @Autowired
    private EventCapture eventCapture;

    @Autowired
    private MeterRegistry meterRegistry;

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        eventCapture.clear();
    }

    @Test
    void consumesCiFailureDetectedAndPublishesSummarizedEvent() {
        String pipelineId = "pipe-int-001";
        String rawLog = """
                [INFO] Building my-service 1.0.0
                [DEBUG] Database connecting to postgresql://devflow:superSecretPassword@localhost:5432/db
                [ERROR] Failed to execute goal compileJava: package io.devflow.missing does not exist
                [ERROR] Line 42 in /app/src/main/java/Main.java
                [INFO] BUILD FAILED
                """;

        eventPublisher.publishEvent(new CiFailureDetectedEvent(
                pipelineId, rawLog, "org/repo", "commit-sha-12345"));

        // Await asynchronous processing by AiCiExecutor
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            Optional<CiSummaryEntity> entity = repository.findByPipelineId(pipelineId);
            assertThat(entity).isPresent();
            assertThat(entity.get().getPipelineId()).isEqualTo(pipelineId);
            assertThat(entity.get().getRepo()).isEqualTo("org/repo");
            assertThat(entity.get().getCommitSha()).isEqualTo("commit-sha-12345");
            assertThat(entity.get().getSource()).isEqualTo(CiSummarySource.LLM);

            // Summary must have exactly 3 bullets
            String summary = entity.get().getSummaryMarkdown();
            assertThat(summary.lines().count()).isEqualTo(3);
            assertThat(summary).doesNotContain("superSecretPassword");

            // Verify CiFailureSummarizedEvent published
            assertThat(eventCapture.countFor(pipelineId)).isEqualTo(1);
        });
    }

    @Test
    void duplicateEventIsIdempotentAndDoesNotCreateDuplicateRow() {
        String pipelineId = "pipe-int-002";
        String rawLog = "[ERROR] Build failed due to test failure";

        // Publish first time
        eventPublisher.publishEvent(new CiFailureDetectedEvent(
                pipelineId, rawLog, "org/repo", "commit-sha-2"));

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(repository.findByPipelineId(pipelineId)).isPresent()
        );

        String initialSummary = repository.findByPipelineId(pipelineId).get().getSummaryMarkdown();

        // Publish second time with different log (should be ignored due to idempotency)
        eventPublisher.publishEvent(new CiFailureDetectedEvent(
                pipelineId, "different log content", "org/repo", "commit-sha-2"));

        // Wait a short duration to ensure duplicate event processing completes
        try {
            Thread.sleep(500);
        } catch (InterruptedException ignored) {}

        assertThat(repository.count()).isEqualTo(1);
        assertThat(repository.findByPipelineId(pipelineId).get().getSummaryMarkdown()).isEqualTo(initialSummary);

        assertThat(eventCapture.countFor(pipelineId)).isEqualTo(1);
    }

    @Test
    void oversized200KbLogSummarizesToLlmWithoutPromptTooLarge() {
        String pipelineId = "pipe-int-200k";
        StringBuilder rawLog = new StringBuilder(210_000);
        for (int i = 0; i < 2400; i++) {
            rawLog.append("2026-12-17T00:00:00Z [INFO] build line ").append(i).append(" ")
                    .append("a".repeat(50)).append("\n");
        }
        rawLog.append("github_pat_11INT200K01234567890_secretvalueabcdefghijklmnopqrstuvwxyz\n");
        rawLog.append("src/main/java/App.java:10: error: cannot find symbol\n");
        rawLog.append("BUILD FAILED\n");

        eventPublisher.publishEvent(new CiFailureDetectedEvent(
                pipelineId, rawLog.toString(), "org/repo", "commit-sha-200k"));

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            Optional<CiSummaryEntity> entity = repository.findByPipelineId(pipelineId);
            assertThat(entity).isPresent();
            assertThat(entity.get().getSource()).isEqualTo(CiSummarySource.LLM);
            assertThat(entity.get().getSummaryMarkdown()).doesNotContain("secretvalueabcdefghijklmnopqrstuvwxyz");
        });
    }

    @Test
    void fallbackRowIsUpgradedInPlaceToLlmAndEmitsEvent() {
        String pipelineId = "pipe-int-upgrade";
        CiSummaryEntity seeded = repository.save(new CiSummaryEntity(
                pipelineId, "org/repo", "commit-sha-up",
                CiFailureSummarizerService.FALLBACK_SUMMARY, CiSummarySource.FALLBACK));
        UUID originalId = seeded.getId();

        eventPublisher.publishEvent(new CiFailureDetectedEvent(
                pipelineId, "ERROR: AssertionError in DemoTest\nBUILD FAILED", "org/repo", "commit-sha-up"));

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            Optional<CiSummaryEntity> entity = repository.findByPipelineId(pipelineId);
            assertThat(entity).isPresent();
            assertThat(entity.get().getId()).isEqualTo(originalId);
            assertThat(entity.get().getSource()).isEqualTo(CiSummarySource.LLM);
            assertThat(entity.get().getSummaryMarkdown()).isEqualTo(DeterministicCiSummaryResponder.SUMMARY);
            assertThat(repository.count()).isEqualTo(1);
            assertThat(eventCapture.countFor(pipelineId)).isEqualTo(1);
        });
    }

    @Test
    void blankLogPersistsFallbackWithoutCallingLlm() {
        String pipelineId = "pipe-int-blank";
        double requestsBefore = totalCiSummaryRequests();

        eventPublisher.publishEvent(new CiFailureDetectedEvent(
                pipelineId, "   \n  ", "org/repo", "commit-sha-blank"));

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            Optional<CiSummaryEntity> entity = repository.findByPipelineId(pipelineId);
            assertThat(entity).isPresent();
            assertThat(entity.get().getSource()).isEqualTo(CiSummarySource.FALLBACK);
            assertThat(entity.get().getSummaryMarkdown()).isEqualTo(CiFailureSummarizerService.FALLBACK_SUMMARY);
        });
        assertThat(totalCiSummaryRequests()).isEqualTo(requestsBefore);
    }

    private double totalCiSummaryRequests() {
        return meterRegistry.find("devflow.ai.requests").tag("feature", "ci_summary").counters().stream()
                .mapToDouble(c -> c.count())
                .sum();
    }
}
