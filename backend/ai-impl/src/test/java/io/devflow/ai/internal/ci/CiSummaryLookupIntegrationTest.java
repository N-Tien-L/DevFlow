package io.devflow.ai.internal.ci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.api.CiFailureSummary;
import io.devflow.ai.internal.TestAiApplication;
import io.devflow.ai.internal.entity.CiSummaryEntity;
import io.devflow.ai.internal.entity.CiSummarySource;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.repository.CiSummaryRepository;
import io.devflow.ai.internal.support.TestMembershipDirectory;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * T-035 D3: {@link AiServiceApi#lookupCiFailureSummary} serves only summaries recorded for the caller's workspace,
 * after a membership check, and never summarizes on demand.
 */
@SpringBootTest(classes = TestAiApplication.class)
@DisplayName("Workspace-scoped CI failure summary lookup")
class CiSummaryLookupIntegrationTest {

    @Autowired
    private AiServiceApi aiService;

    @Autowired
    private CiSummaryRepository repository;

    @Autowired
    private TestMembershipDirectory memberships;

    @Autowired
    private MeterRegistry meterRegistry;

    private final UUID member = UUID.randomUUID();
    private final UUID workspace = UUID.randomUUID();
    private final UUID otherWorkspace = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        memberships.addMember(member, workspace);
        memberships.addMember(member, otherWorkspace);
    }

    @Test
    void memberGetsTheSummaryRecordedForTheWorkspace() {
        repository.save(new CiSummaryEntity("run-1", workspace, "org/api", "abc123", "- a\n- b\n- c",
                CiSummarySource.LLM));

        CiFailureSummary summary = aiService.lookupCiFailureSummary(member, workspace, "run-1");

        assertThat(summary.pipelineId()).isEqualTo("run-1");
        assertThat(summary.workspaceId()).isEqualTo(workspace);
        assertThat(summary.repo()).isEqualTo("org/api");
        assertThat(summary.commitSha()).isEqualTo("abc123");
        assertThat(summary.summaryMarkdown()).isEqualTo("- a\n- b\n- c");
        assertThat(summary.recordedAt()).isNotNull();
    }

    @Test
    void providerRunIdFindsTheLatestFailedAttemptOfThatWorkspace() {
        String attempt1 = UUID.randomUUID().toString();
        String attempt2 = UUID.randomUUID().toString();
        repository.save(new CiSummaryEntity(attempt1, workspace, "987654321", 1, "org/api", "abc", "- first",
                CiSummarySource.LLM));
        repository.save(new CiSummaryEntity(attempt2, workspace, "987654321", 2, "org/api", "abc", "- second",
                CiSummarySource.LLM));
        repository.save(new CiSummaryEntity(UUID.randomUUID().toString(), otherWorkspace, "555", 1, "org/web", "def",
                "- other", CiSummarySource.LLM));

        CiFailureSummary byRunId = aiService.lookupCiFailureSummary(member, workspace, "987654321");
        CiFailureSummary byInternalId = aiService.lookupCiFailureSummary(member, workspace, attempt1);

        assertThat(byRunId.summaryMarkdown()).isEqualTo("- second");
        assertThat(byRunId.providerRunId()).isEqualTo("987654321");
        assertThat(byRunId.runAttempt()).isEqualTo(2);
        assertThat(byInternalId.summaryMarkdown()).isEqualTo("- first");
        assertThatThrownBy(() -> aiService.lookupCiFailureSummary(member, workspace, "555"))
                .isInstanceOfSatisfying(AiApiException.class,
                        failure -> assertThat(failure.code()).isEqualTo("CI_SUMMARY_NOT_FOUND"));
    }

    @Test
    void summaryFromAnotherWorkspaceOrWithoutOneIsNotFound() {
        repository.save(new CiSummaryEntity("run-other", otherWorkspace, "org/api", "abc", "- x", CiSummarySource.LLM));
        repository.save(new CiSummaryEntity("run-legacy", "org/api", "abc", "- y", CiSummarySource.LLM));

        for (String pipelineId : new String[] {"run-other", "run-legacy", "run-missing"}) {
            assertThatThrownBy(() -> aiService.lookupCiFailureSummary(member, workspace, pipelineId))
                    .isInstanceOfSatisfying(AiApiException.class, failure -> {
                        assertThat(failure.code()).isEqualTo("CI_SUMMARY_NOT_FOUND");
                        assertThat(failure.getMessage()).doesNotContain(pipelineId);
                    });
        }
    }

    @Test
    void nonMemberIsForbiddenBeforeAnyRead() {
        repository.save(new CiSummaryEntity("run-2", workspace, "org/api", "abc", "- z", CiSummarySource.LLM));

        assertThatThrownBy(() -> aiService.lookupCiFailureSummary(UUID.randomUUID(), workspace, "run-2"))
                .isInstanceOfSatisfying(AiApiException.class,
                        failure -> assertThat(failure.code()).isEqualTo("WORKSPACE_ACCESS_DENIED"));
    }

    @Test
    void invalidPipelineIdIsRejected() {
        for (String pipelineId : new String[] {null, " ", "x".repeat(256)}) {
            assertThatThrownBy(() -> aiService.lookupCiFailureSummary(member, workspace, pipelineId))
                    .isInstanceOfSatisfying(AiApiException.class,
                            failure -> assertThat(failure.status().value()).isEqualTo(400));
        }
    }

    @Test
    void aMissNeitherCallsTheModelNorCreatesASummary() {
        double modelCalls = modelCalls();

        assertThatThrownBy(() -> aiService.lookupCiFailureSummary(member, workspace, "run-not-yet"))
                .isInstanceOf(AiApiException.class);

        assertThat(modelCalls()).isEqualTo(modelCalls);
        assertThat(repository.count()).isZero();
    }

    private double modelCalls() {
        return meterRegistry.find("devflow.ai.requests").counters().stream().mapToDouble(c -> c.count()).sum();
    }
}
