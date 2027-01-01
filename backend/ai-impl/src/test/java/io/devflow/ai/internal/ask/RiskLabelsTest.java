package io.devflow.ai.internal.ask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.risk.DeadlineRiskRules;
import io.devflow.ai.internal.risk.RiskData;
import io.devflow.ai.internal.risk.RiskReason;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Severity;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The labels of the panel and the board, computed from the loaded facts and the stored completion pace. */
class RiskLabelsTest {

    private final AiProperties properties = new AiProperties();
    private final DeadlineRiskRules rules = new DeadlineRiskRules(properties);

    private RiskLabels labels(RiskData.Pace pace) {
        return new RiskLabels(rules, pace, properties);
    }

    @Test
    void labelsTheTasksAtRiskFromCurrentFactsMostSevereFirst() {
        List<RiskLabels.Labelled> labelled = labels(pace(0)).labels(Sample.project().facts());

        assertThat(labelled).extracting(item -> item.task().key())
                .containsExactly("T-007", "T-013", "T-018", "T-017");
        RiskLabels.Labelled t007 = find(labelled, "T-007");
        assertThat(t007.label().severity()).isEqualTo(Severity.HIGH);
        assertThat(codes(t007)).containsExactly(RiskReason.OVERDUE, RiskReason.CI_FAILED);
        RiskLabels.Labelled t017 = find(labelled, "T-017");
        assertThat(t017.label().severity()).isEqualTo(Severity.MEDIUM);
        assertThat(codes(t017)).containsExactly(RiskReason.NOT_FINISHED, RiskReason.LARGE);
        RiskLabels.Labelled t018 = find(labelled, "T-018");
        assertThat(t018.label().severity()).isEqualTo(Severity.HIGH);
        assertThat(codes(t018)).containsExactly(RiskReason.NOT_STARTED, RiskReason.BLOCKED);
    }

    @Test
    void anUnassignedTaskGetsALabel() {
        Sample sample = Sample.project();
        sample.task("T-030", "Chưa giao cho ai", null, "TODO", "LOW", "2027-01-01", Sample.SPRINT_4, 2);

        List<RiskLabels.Labelled> labelled = labels(pace(0)).labels(sample.facts());

        RiskLabels.Labelled unassigned = find(labelled, "T-030");
        assertThat(unassigned.task().assigneeIds()).isEmpty();
        assertThat(unassigned.label().severity()).isEqualTo(Severity.HIGH);
        assertThat(codes(unassigned)).containsExactly(RiskReason.NOT_STARTED);
    }

    @Test
    void withoutGitTheLabelsStillApplyWithoutCi() {
        Sample sample = Sample.project();
        sample.task("T-031", "Chờ CI", Sample.MINH_ANH, "IN_REVIEW", "HIGH", "2027-01-01", Sample.SPRINT_4, 3);
        sample.git("T-031", 20, "FAILED", "2026-12-31T09:00:00Z", false);

        RiskLabels.Labelled known = find(labels(pace(0)).labels(sample.facts()), "T-031");
        assertThat(known.label().severity()).isEqualTo(Severity.HIGH);
        assertThat(codes(known)).containsExactly(RiskReason.NOT_FINISHED, RiskReason.CI_FAILED);

        sample.git = null;
        RiskLabels.Labelled unknown = find(labels(pace(0)).labels(sample.facts()), "T-031");
        assertThat(unknown.label().severity()).isEqualTo(Severity.MEDIUM);
        assertThat(codes(unknown)).containsExactly(RiskReason.NOT_FINISHED);
    }

    @Test
    void unreadablePaceLeavesOutOnlySlowPace() {
        Sample sample = Sample.project();
        sample.task("T-032", "Sắp tới hạn", Sample.QUOC_BAO, "TODO", "LOW", "2027-01-06", Sample.SPRINT_4, 2);

        RiskLabels.Labelled withPace = find(labels(pace(4)).labels(sample.facts()), "T-032");
        assertThat(withPace.label().severity()).isEqualTo(Severity.LOW);
        assertThat(codes(withPace)).containsExactly(RiskReason.SLOW_PACE);

        RiskData.Pace broken = mock(RiskData.Pace.class);
        when(broken.completionsSince(any(), any())).thenThrow(new IllegalStateException("pace down"));
        List<RiskLabels.Labelled> labelled = labels(broken).labels(sample.facts());
        assertThat(labelled).extracting(item -> item.task().key()).doesNotContain("T-032").contains("T-007");
    }

    private static RiskLabels.Labelled find(List<RiskLabels.Labelled> labelled, String key) {
        return labelled.stream().filter(item -> item.task().key().equals(key)).findFirst().orElseThrow();
    }

    private static List<RiskReason> codes(RiskLabels.Labelled labelled) {
        return labelled.label().reasons().stream().map(DeadlineRiskRules.ReasonAmount::reason).toList();
    }

    private static RiskData.Pace pace(long completions) {
        RiskData.Pace pace = mock(RiskData.Pace.class);
        when(pace.completionsSince(any(), any())).thenReturn(completions);
        return pace;
    }
}
