package io.devflow.ai.internal.risk;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.ai.internal.config.AiProperties;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Severity;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The label rules: size, priority, early calendar days, blockers and CI, and the reason codes. */
class DeadlineRiskLabelRulesTest {

    private static final ZoneId HCMC = ZoneId.of("Asia/Ho_Chi_Minh");
    /** 00:00 on 31 December 2026 in Asia/Ho_Chi_Minh. */
    private static final Instant START_OF_31_DEC = Instant.parse("2026-12-30T17:00:00Z");
    /** 10:00 UTC, 17:00 in Asia/Ho_Chi_Minh. */
    private static final Instant DUE_3_JAN = Instant.parse("2027-01-03T10:00:00Z");
    private static final Instant DUE_3_JAN_LATE = Instant.parse("2027-01-03T16:59:00Z");

    private final AiProperties properties = new AiProperties();
    private final DeadlineRiskRules rules = new DeadlineRiskRules(properties.getRisk());

    @Test
    void t017IsLabelledFromTheFirstMinuteOf31December() {
        RiskInput t017 = new RiskInput(DUE_3_JAN_LATE, ColumnStatusCategory.IN_PROGRESS, "URGENT", 8, false, false);

        DeadlineRiskRules.Label label = rules.evaluate(t017, START_OF_31_DEC, HCMC, 0, 1).orElseThrow();

        assertThat(label.severity()).isEqualTo(Severity.MEDIUM);
        assertThat(codes(label)).containsExactly(RiskReason.NOT_FINISHED, RiskReason.LARGE, RiskReason.URGENT);
        assertThat(label.reasons().getFirst().hours()).isEqualTo(95);
    }

    @Test
    void theEarlyBoundaryCountsCalendarDaysInTheReadersZone() {
        RiskInput big = new RiskInput(DUE_3_JAN_LATE, ColumnStatusCategory.IN_PROGRESS, "HIGH", 8, false, false);

        // 23:59 on 31 December is still the same calendar day.
        assertThat(rules.evaluate(big, Instant.parse("2026-12-31T16:59:00Z"), HCMC, 0, 1)).isPresent();
        // 1 January is two calendar days before 3 January.
        assertThat(rules.evaluate(big, Instant.parse("2026-12-31T17:00:00Z"), HCMC, 0, 1)).isPresent();
        // 30 December is four calendar days before 3 January.
        assertThat(rules.evaluate(big, Instant.parse("2026-12-30T16:59:00Z"), HCMC, 0, 1)).isEmpty();

        RiskInput dueLaterToday = new RiskInput(DUE_3_JAN, ColumnStatusCategory.IN_PROGRESS, "HIGH", 8, false, false);
        Instant eveningInUtc = Instant.parse("2026-12-30T17:30:00Z");
        assertThat(rules.evaluate(dueLaterToday, eveningInUtc, HCMC, 0, 1)).isPresent();
        assertThat(rules.evaluate(dueLaterToday, eveningInUtc, ZoneId.of("UTC"), 0, 1))
                .as("in UTC 30 December is four calendar days before 3 January").isEmpty();
    }

    @Test
    void theEarlyRuleNeedsInProgressOrInReview() {
        RiskInput todo = new RiskInput(DUE_3_JAN_LATE, ColumnStatusCategory.TODO, "URGENT", 8, false, false);

        assertThat(rules.evaluate(todo, START_OF_31_DEC, HCMC, 0, 1)).isEmpty();
    }

    @Test
    void sizeAndPriorityReasonsOnlyNameWhatApplies() {
        RiskInput largeOnly = new RiskInput(DUE_3_JAN, ColumnStatusCategory.IN_REVIEW, "HIGH", 5, false, false);
        RiskInput urgentOnly = new RiskInput(DUE_3_JAN, ColumnStatusCategory.IN_PROGRESS, "URGENT", 2, false, false);
        RiskInput neither = new RiskInput(DUE_3_JAN, ColumnStatusCategory.IN_PROGRESS, "HIGH", 4, false, false);

        assertThat(codes(rules.evaluate(largeOnly, START_OF_31_DEC, HCMC, 0, 1).orElseThrow()))
                .containsExactly(RiskReason.NOT_FINISHED, RiskReason.LARGE);
        assertThat(codes(rules.evaluate(urgentOnly, START_OF_31_DEC, HCMC, 0, 1).orElseThrow()))
                .containsExactly(RiskReason.NOT_FINISHED, RiskReason.URGENT);
        assertThat(rules.evaluate(neither, START_OF_31_DEC, HCMC, 0, 1)).isEmpty();
    }

    @Test
    void aBlockerRaisesAnExistingRiskByOneLevel() {
        RiskInput mediumBlocked = new RiskInput(START_OF_31_DEC.plus(Duration.ofHours(20)),
                ColumnStatusCategory.IN_REVIEW, "HIGH", 8, true, false);

        DeadlineRiskRules.Label label = rules.evaluate(mediumBlocked, START_OF_31_DEC, HCMC, 0, 1).orElseThrow();

        assertThat(label.severity()).isEqualTo(Severity.HIGH);
        assertThat(codes(label)).containsExactly(RiskReason.NOT_FINISHED, RiskReason.LARGE, RiskReason.BLOCKED);
    }

    @Test
    void twoCausesStillRaiseOnlyOnce() {
        Instant dueInFiveDays = START_OF_31_DEC.plus(Duration.ofDays(5));
        RiskInput lowAndBoth = new RiskInput(dueInFiveDays, ColumnStatusCategory.TODO, "LOW", null, true, true);

        DeadlineRiskRules.Label label = rules.evaluate(lowAndBoth, START_OF_31_DEC, HCMC, 4, 12).orElseThrow();

        assertThat(label.severity()).isEqualTo(Severity.MEDIUM);
        assertThat(codes(label)).containsExactly(RiskReason.SLOW_PACE, RiskReason.BLOCKED, RiskReason.CI_FAILED);
    }

    @Test
    void aFailedCiRaisesAnExistingRiskByOneLevel() {
        RiskInput mediumFailing = new RiskInput(START_OF_31_DEC.plus(Duration.ofHours(20)),
                ColumnStatusCategory.IN_REVIEW, "HIGH", 8, false, true);

        DeadlineRiskRules.Label label = rules.evaluate(mediumFailing, START_OF_31_DEC, HCMC, 0, 1).orElseThrow();

        assertThat(label.severity()).isEqualTo(Severity.HIGH);
        assertThat(codes(label)).containsExactly(RiskReason.NOT_FINISHED, RiskReason.LARGE, RiskReason.CI_FAILED);
    }

    @Test
    void aBlockedTaskThatIsOnTimeHasNoRisk() {
        RiskInput onTime = new RiskInput(START_OF_31_DEC.plus(Duration.ofDays(20)), ColumnStatusCategory.IN_PROGRESS,
                "HIGH", 8, true, true);

        assertThat(rules.evaluate(onTime, START_OF_31_DEC, HCMC, 0, 1)).isEmpty();
    }

    @Test
    void anOverdueTaskHasNoLimitOnTheLabel() {
        RiskInput overdue = new RiskInput(START_OF_31_DEC.minus(Duration.ofDays(10)),
                ColumnStatusCategory.IN_PROGRESS, "URGENT", 8, false, false);

        DeadlineRiskRules.Label label = rules.evaluate(overdue, START_OF_31_DEC, HCMC, 0, 1).orElseThrow();

        assertThat(label.severity()).isEqualTo(Severity.HIGH);
        assertThat(codes(label)).as("the early rule is for upcoming due dates").containsExactly(RiskReason.OVERDUE);
        assertThat(label.reasons().getFirst().hours()).isEqualTo(240);
    }

    @Test
    void everyHoursBoundaryIsInclusive() {
        Instant dueIn24h = START_OF_31_DEC.plus(Duration.ofHours(24));
        RiskInput todoIn24h = new RiskInput(dueIn24h, ColumnStatusCategory.TODO, "LOW", null, false, false);
        RiskInput todoIn24hOneSecond = new RiskInput(dueIn24h.plusSeconds(1), ColumnStatusCategory.TODO, "LOW", null,
                false, false);
        Instant dueIn72h = START_OF_31_DEC.plus(Duration.ofHours(72));
        RiskInput todoIn72h = new RiskInput(dueIn72h, ColumnStatusCategory.TODO, "LOW", null, false, false);
        RiskInput todoIn72hOneSecond = new RiskInput(dueIn72h.plusSeconds(1), ColumnStatusCategory.TODO, "LOW", null,
                false, false);
        RiskInput reviewIn24h = new RiskInput(dueIn24h, ColumnStatusCategory.IN_REVIEW, "LOW", null, false, false);
        RiskInput reviewIn24hOneSecond = new RiskInput(dueIn24h.plusSeconds(1), ColumnStatusCategory.IN_REVIEW, "LOW",
                null, false, false);

        assertThat(rules.evaluate(todoIn24h, START_OF_31_DEC, HCMC, 0, 1).orElseThrow().severity())
                .isEqualTo(Severity.HIGH);
        assertThat(rules.evaluate(todoIn24hOneSecond, START_OF_31_DEC, HCMC, 0, 1).orElseThrow().severity())
                .isEqualTo(Severity.MEDIUM);
        assertThat(rules.evaluate(todoIn72h, START_OF_31_DEC, HCMC, 0, 1).orElseThrow().severity())
                .isEqualTo(Severity.MEDIUM);
        assertThat(rules.evaluate(todoIn72hOneSecond, START_OF_31_DEC, HCMC, 0, 1)).isEmpty();
        assertThat(rules.evaluate(reviewIn24h, START_OF_31_DEC, HCMC, 0, 1).orElseThrow().severity())
                .isEqualTo(Severity.MEDIUM);
        assertThat(rules.evaluate(reviewIn24hOneSecond, START_OF_31_DEC, HCMC, 0, 1)).isEmpty();
    }

    @Test
    void theEarlyDaysBoundaryIsInclusive() {
        RiskInput onThirdDay = new RiskInput(START_OF_31_DEC.plus(Duration.ofDays(3)), ColumnStatusCategory.IN_PROGRESS,
                "HIGH", 5, false, false);
        RiskInput onFourthDay = new RiskInput(START_OF_31_DEC.plus(Duration.ofDays(4)), ColumnStatusCategory.IN_PROGRESS,
                "HIGH", 5, false, false);

        assertThat(rules.evaluate(onThirdDay, START_OF_31_DEC, HCMC, 0, 1)).isPresent();
        assertThat(rules.evaluate(onFourthDay, START_OF_31_DEC, HCMC, 0, 1)).isEmpty();
    }

    @Test
    void thresholdValuesComeFromConfiguration() {
        AiProperties.Risk tight = new AiProperties().getRisk();
        tight.setLargePoints(8);
        tight.setEarlyDays(1);
        DeadlineRiskRules custom = new DeadlineRiskRules(tight);
        RiskInput eightPointsDueInTwoDays = new RiskInput(START_OF_31_DEC.plus(Duration.ofDays(2)),
                ColumnStatusCategory.IN_PROGRESS, "HIGH", 8, false, false);

        assertThat(custom.evaluate(eightPointsDueInTwoDays, START_OF_31_DEC, HCMC, 0, 1)).isEmpty();
        assertThat(rules.evaluate(eightPointsDueInTwoDays, START_OF_31_DEC, HCMC, 0, 1)).isPresent();
    }

    @Test
    void theFirstReasonIsTheTimeReason() {
        RiskInput overdueBlocked = new RiskInput(START_OF_31_DEC.minus(Duration.ofHours(2)),
                ColumnStatusCategory.TODO, "URGENT", 8, true, true);

        DeadlineRiskRules.Label label = rules.evaluate(overdueBlocked, START_OF_31_DEC, HCMC, 0, 1).orElseThrow();

        assertThat(codes(label)).containsExactly(RiskReason.OVERDUE, RiskReason.BLOCKED, RiskReason.CI_FAILED);
    }

    @Test
    void nullOrDoneInputsAreNeverAtRisk() {
        Instant due = START_OF_31_DEC.plus(Duration.ofHours(2));
        assertThat(rules.evaluate(new RiskInput(null, ColumnStatusCategory.TODO, null, null, false, false),
                START_OF_31_DEC, HCMC, 0, 1)).isEmpty();
        assertThat(rules.evaluate(new RiskInput(due, null, null, null, false, false),
                START_OF_31_DEC, HCMC, 0, 1)).isEmpty();
        assertThat(rules.evaluate(new RiskInput(due, ColumnStatusCategory.DONE, "URGENT", 8, true, true),
                START_OF_31_DEC, HCMC, 0, 1)).isEmpty();
        assertThat(rules.evaluate(null, START_OF_31_DEC, HCMC, 0, 1)).isEmpty();
    }

    private static List<RiskReason> codes(DeadlineRiskRules.Label label) {
        return label.reasons().stream().map(DeadlineRiskRules.ReasonAmount::reason).toList();
    }
}
