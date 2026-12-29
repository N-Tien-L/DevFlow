package io.devflow.ai.internal.ci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.devflow.ai.internal.TestAiApplication;
import io.devflow.ai.internal.entity.CiSummaryEntity;
import io.devflow.ai.internal.repository.CiSummaryRepository;
import io.devflow.common.event.CiFailureDetectedEvent;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;

/**
 * T-035: a persisted gitci {@link CiFailureDetectedEvent} (as {@code CiFailureEventOutbox} emits it) is summarized
 * with its workspace and provider run, so the MCP lookup can find it by the GitHub run id. Own context (distinct
 * property) so its AI executor threads never carry another test class's recorded events.
 */
@SpringBootTest(classes = TestAiApplication.class, properties = "devflow.ai.ci-summary.max-output-tokens=500")
@DisplayName("CI failure event provenance is stored with the summary")
class CiFailureEventProvenanceIntegrationTest {

    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @Autowired
    private CiSummaryRepository repository;

    @Test
    void storesTheWorkspaceAndProviderRunOfAPersistedGitCiEvent() {
        String pipelineId = UUID.randomUUID().toString();
        UUID workspaceId = UUID.randomUUID();

        eventPublisher.publishEvent(new CiFailureDetectedEvent(pipelineId, "[ERROR] test failed\nBUILD FAILED",
                "org/repo", "commit-sha-t035", Instant.now(), UUID.randomUUID(), UUID.randomUUID(), workspaceId,
                "4242424242", 2));

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            Optional<CiSummaryEntity> entity = repository.findByPipelineId(pipelineId);
            assertThat(entity).isPresent();
            assertThat(entity.get().getWorkspaceId()).isEqualTo(workspaceId);
            assertThat(entity.get().getProviderRunId()).isEqualTo("4242424242");
            assertThat(entity.get().getRunAttempt()).isEqualTo(2);
        });
    }
}
