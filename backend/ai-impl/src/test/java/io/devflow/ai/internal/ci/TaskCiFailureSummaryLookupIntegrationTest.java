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
import io.devflow.ai.internal.support.TestGitCiDirectory;
import io.devflow.ai.internal.support.TestMembershipDirectory;
import io.devflow.gitci.api.TaskFailedCiAttempt;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;

/**
 * T-060 O2/O3: the {@link AiServiceApi#lookupTaskCiFailureSummary} wiring behind the MCP tool, end to end over the
 * real repository and the synchronous membership contract, in a module slice.
 */
@SpringBootTest(classes = TestAiApplication.class)
@DisplayName("Task failure summary lookup wiring behind lookupTaskFailure")
class TaskCiFailureSummaryLookupIntegrationTest {

    @Autowired
    private AiServiceApi aiService;

    @Autowired
    private CiSummaryRepository repository;

    @Autowired
    private TestGitCiDirectory gitCiDirectory;

    @Autowired
    private TestMembershipDirectory memberships;

    private final UUID member = UUID.randomUUID();
    private final UUID workspace = UUID.randomUUID();
    private final UUID otherWorkspace = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        gitCiDirectory.clear();
        memberships.addMember(member, workspace);
    }

    @Test
    @DisplayName("the newest attempt's stored summary is served with its provider run id and attempt number")
    void servesTheNewestAttemptSummary() {
        UUID attemptId = UUID.randomUUID();
        gitCiDirectory.setLatestFailedAttempt(workspace, task(), attempt(attemptId, "987654321", 2, "READY"));
        repository.save(new CiSummaryEntity(attemptId.toString(), workspace, "987654321", 2, "org/api",
                "a".repeat(40), "- Cause\n- Fix", CiSummarySource.LLM));

        CiFailureSummary summary = aiService.lookupTaskCiFailureSummary(member, workspace, task());

        assertThat(summary.pipelineId()).isEqualTo(attemptId.toString());
        assertThat(summary.providerRunId()).isEqualTo("987654321");
        assertThat(summary.runAttempt()).isEqualTo(2);
        assertThat(summary.summaryMarkdown()).isEqualTo("- Cause\n- Fix");
    }

    @Test
    @DisplayName("a stored summary remains readable after the raw log expired")
    void servesStoredSummaryAfterLogExpiry() {
        UUID attemptId = UUID.randomUUID();
        gitCiDirectory.setLatestFailedAttempt(workspace, task(), attempt(attemptId, "42", 1, "EXPIRED"));
        repository.save(new CiSummaryEntity(attemptId.toString(), workspace, "42", 1, "org/api", "b".repeat(40),
                "- Expired but summarized", CiSummarySource.LLM));

        assertThat(aiService.lookupTaskCiFailureSummary(member, workspace, task()).summaryMarkdown())
                .isEqualTo("- Expired but summarized");
    }

    @Test
    @DisplayName("another workspace's summary is never served, even for the same attempt id")
    void neverServesAnotherWorkspacesSummary() {
        UUID attemptId = UUID.randomUUID();
        gitCiDirectory.setLatestFailedAttempt(workspace, task(), attempt(attemptId, "42", 1, "READY"));
        repository.save(new CiSummaryEntity(attemptId.toString(), otherWorkspace, "42", 1, "org/api",
                "b".repeat(40), "- Foreign", CiSummarySource.LLM));

        assertThatThrownBy(() -> aiService.lookupTaskCiFailureSummary(member, workspace, task()))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(api.code()).isEqualTo("CI_SUMMARY_NOT_FOUND");
                });
    }

    @Test
    @DisplayName("a non-member is refused before GitCI is read")
    void nonMemberIsRefusedBeforeAnyRead() {
        assertThatThrownBy(() -> aiService.lookupTaskCiFailureSummary(UUID.randomUUID(), workspace, task()))
                .isInstanceOfSatisfying(AiApiException.class,
                        api -> assertThat(api.status()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThat(gitCiDirectory.reads()).isZero();
    }

    @Test
    @DisplayName("an unreadable GitCI store fails closed with 503")
    void gitCiFailureFailsClosed() {
        gitCiDirectory.failReads(new IllegalStateException("boom"));

        assertThatThrownBy(() -> aiService.lookupTaskCiFailureSummary(member, workspace, task()))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(api.code()).isEqualTo("CI_DATA_UNAVAILABLE");
                });
    }

    private static UUID task() {
        return TASK;
    }

    private static final UUID TASK = UUID.randomUUID();

    private static TaskFailedCiAttempt attempt(UUID pipelineId, String providerRunId, int runAttempt,
            String logStatus) {
        return new TaskFailedCiAttempt(pipelineId, providerRunId, runAttempt, UUID.randomUUID(), logStatus, null,
                "a".repeat(40), "org/api", Instant.parse("2026-12-01T09:00:00Z"));
    }
}
