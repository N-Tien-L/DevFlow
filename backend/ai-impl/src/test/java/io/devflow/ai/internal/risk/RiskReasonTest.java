package io.devflow.ai.internal.risk;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.common.event.RiskDeadlineFlaggedEvent.ReasonCode;
import io.devflow.gitci.api.TaskGitCiSummary;
import io.devflow.gitci.api.TaskGitSummary;
import io.devflow.gitci.api.TaskGitSummaryBatchResponse;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RiskReasonTest {

    @Test
    void theEventNamesExactlyTheReasonsOfTheRules() {
        assertThat(Arrays.stream(RiskReason.values()).map(RiskReason::code)).containsExactly(ReasonCode.values());
    }

    @Test
    void onlyAFailedRunOfTheLatestCommitCountsAsFailing() {
        UUID failed = UUID.randomUUID();
        var summaries = List.of(summary(failed, "FAILED", false), summary(UUID.randomUUID(), "FAILED", true),
                summary(UUID.randomUUID(), "SUCCESS", false),
                new TaskGitSummary(UUID.randomUUID(), 1, null, 0, 0, null, null));

        assertThat(RiskData.failingOf(new TaskGitSummaryBatchResponse(UUID.randomUUID(), summaries)))
                .containsExactly(failed);
    }

    private static TaskGitSummary summary(UUID task, String status, boolean stale) {
        return new TaskGitSummary(task, 1, null, 0, 0, null,
                new TaskGitCiSummary(status, null, 0, "1", 1, "abc", "a/b", null, null, stale));
    }
}
