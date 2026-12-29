package io.devflow.ai.internal.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import io.devflow.ai.internal.config.AiProperties;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Severity;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** T-037 (design D2): every spec scenario of the deadline-risk rules, with the default thresholds. */
class DeadlineRiskRulesTest {

    private static final Instant NOW = Instant.parse("2026-12-02T12:00:00Z");
    private static final UUID WORKSPACE = UUID.randomUUID();

    private final DeadlineRiskRules rules = new DeadlineRiskRules(new AiProperties().getRisk());

    static Stream<Arguments> scenarios() {
        // name, category, due in (negative = overdue), completions in 14 days, open due in 7 days, expected
        return Stream.of(
                arguments("overdue 2h, in progress -> HIGH", ColumnStatusCategory.IN_PROGRESS, hours(-2), 0, 1,
                        Severity.HIGH, RiskReason.OVERDUE),
                arguments("overdue 2h, todo -> HIGH", ColumnStatusCategory.TODO, hours(-2), 0, 1,
                        Severity.HIGH, RiskReason.OVERDUE),
                arguments("todo due in 20h -> HIGH", ColumnStatusCategory.TODO, hours(20), 0, 1,
                        Severity.HIGH, RiskReason.NOT_STARTED),
                arguments("in review due in 20h -> MEDIUM", ColumnStatusCategory.IN_REVIEW, hours(20), 0, 1,
                        Severity.MEDIUM, RiskReason.NOT_FINISHED),
                arguments("in progress due in 20h -> MEDIUM", ColumnStatusCategory.IN_PROGRESS, hours(20), 0, 1,
                        Severity.MEDIUM, RiskReason.NOT_FINISHED),
                arguments("todo due in 60h -> MEDIUM", ColumnStatusCategory.TODO, hours(60), 0, 1,
                        Severity.MEDIUM, RiskReason.NOT_STARTED),
                arguments("todo due in 60h with slow pace -> MEDIUM only", ColumnStatusCategory.TODO, hours(60),
                        4, 12, Severity.MEDIUM, RiskReason.NOT_STARTED),
                arguments("slow pace: 12 open, 4 done in 14d -> LOW", ColumnStatusCategory.TODO, days(5), 4, 12,
                        Severity.LOW, RiskReason.SLOW_PACE),
                arguments("healthy pace: 12 open, 30 done in 14d -> none", ColumnStatusCategory.TODO, days(5), 30,
                        12, null, null),
                arguments("no pace history -> LOW skipped", ColumnStatusCategory.TODO, days(5), 0, 12, null, null),
                arguments("in progress due in 5 days -> none", ColumnStatusCategory.IN_PROGRESS, days(5), 4, 12,
                        null, null),
                arguments("in progress due in 30h -> none", ColumnStatusCategory.IN_PROGRESS, hours(30), 0, 1,
                        null, null),
                // Boundaries: every "within" threshold is inclusive; "overdue" means strictly past the due date.
                arguments("todo due exactly now -> HIGH (not overdue)", ColumnStatusCategory.TODO, hours(0), 0, 1,
                        Severity.HIGH, RiskReason.NOT_STARTED),
                arguments("todo due in exactly 24h -> HIGH", ColumnStatusCategory.TODO, hours(24), 0, 1,
                        Severity.HIGH, RiskReason.NOT_STARTED),
                arguments("todo due in 24h + 1s -> MEDIUM", ColumnStatusCategory.TODO, hours(24).plusSeconds(1), 0,
                        1, Severity.MEDIUM, RiskReason.NOT_STARTED),
                arguments("in review due in exactly 24h -> MEDIUM", ColumnStatusCategory.IN_REVIEW, hours(24), 0,
                        1, Severity.MEDIUM, RiskReason.NOT_FINISHED),
                arguments("in review due in 24h + 1s -> none", ColumnStatusCategory.IN_REVIEW,
                        hours(24).plusSeconds(1), 0, 1, null, null),
                arguments("todo due in exactly 72h -> MEDIUM", ColumnStatusCategory.TODO, hours(72), 0, 1,
                        Severity.MEDIUM, RiskReason.NOT_STARTED),
                arguments("todo due in 72h + 1s, no pace -> none", ColumnStatusCategory.TODO,
                        hours(72).plusSeconds(1), 0, 1, null, null),
                arguments("todo due in exactly 7d with slow pace -> LOW", ColumnStatusCategory.TODO, days(7), 4, 12,
                        Severity.LOW, RiskReason.SLOW_PACE),
                arguments("todo due in 7d + 1s with slow pace -> none", ColumnStatusCategory.TODO,
                        days(7).plusSeconds(1), 4, 12, null, null),
                arguments("open equals expected (2 vs 4 done) -> none", ColumnStatusCategory.TODO, days(5), 4, 2,
                        null, null),
                arguments("open one above expected (3 vs 4 done) -> LOW", ColumnStatusCategory.TODO, days(5), 4, 3,
                        Severity.LOW, RiskReason.SLOW_PACE),
                arguments("overdue exactly 3 days -> HIGH", ColumnStatusCategory.TODO, days(-3), 0, 1,
                        Severity.HIGH, RiskReason.OVERDUE),
                arguments("overdue 3 days + 1s -> none", ColumnStatusCategory.TODO, days(-3).minusSeconds(1), 0, 1,
                        null, null),
                arguments("overdue 10 days -> none", ColumnStatusCategory.IN_PROGRESS, days(-10), 0, 1, null, null),
                arguments("due in 30 days -> none", ColumnStatusCategory.TODO, days(30), 4, 12, null, null),
                arguments("done column -> none", ColumnStatusCategory.DONE, hours(-2), 0, 1, null, null));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("scenarios")
    void evaluatesTheHighestMatchingRule(String name, ColumnStatusCategory category, Duration dueIn,
            long completions, long openDueInWindow, Severity expected, RiskReason expectedReason) {
        Optional<DeadlineRiskRules.Assessment> result =
                rules.evaluate(candidate(category, NOW.plus(dueIn)), NOW, completions, openDueInWindow);

        if (expected == null) {
            assertThat(result).isEmpty();
        } else {
            assertThat(result).hasValueSatisfying(assessment -> {
                assertThat(assessment.severity()).isEqualTo(expected);
                assertThat(assessment.reason()).isEqualTo(expectedReason);
            });
        }
    }

    @Test
    void nullDueDateOrCategoryIsNeverFlagged() {
        assertThat(rules.evaluate(candidate(ColumnStatusCategory.TODO, null), NOW, 4, 12)).isEmpty();
        assertThat(rules.evaluate(candidate(null, NOW.plus(hours(2))), NOW, 4, 12)).isEmpty();
        assertThat(rules.evaluate(null, NOW, 4, 12)).isEmpty();
    }

    @Test
    void reasonIsAFixedTemplateWithoutUserData() {
        DeadlineRiskRules.Assessment high = rules.evaluate(
                candidate(ColumnStatusCategory.TODO, NOW.plus(hours(20))), NOW, 0, 1).orElseThrow();
        DeadlineRiskRules.Assessment overdue = rules.evaluate(
                candidate(ColumnStatusCategory.IN_PROGRESS, NOW.minus(hours(2))), NOW, 0, 1).orElseThrow();
        DeadlineRiskRules.Assessment soon = rules.evaluate(
                candidate(ColumnStatusCategory.TODO, NOW.plus(Duration.ofMinutes(20))), NOW, 0, 1).orElseThrow();

        assertThat(high.text()).isEqualTo("Due in 20 hours and not started");
        assertThat(overdue.text()).isEqualTo("Overdue by 2 hours");
        assertThat(soon.text()).isEqualTo("Due in less than 1 hour and not started");
    }

    @Test
    void thresholdsComeFromConfiguration() {
        AiProperties.Risk tight = new AiProperties().getRisk();
        tight.setHighWithin(Duration.ofHours(4));
        DeadlineRiskRules custom = new DeadlineRiskRules(tight);

        assertThat(custom.evaluate(candidate(ColumnStatusCategory.TODO, NOW.plus(hours(20))), NOW, 0, 1))
                .hasValueSatisfying(assessment -> assertThat(assessment.severity()).isEqualTo(Severity.MEDIUM));
    }

    @Test
    void subSecondPaceWindowsAreComparedExactly() {
        AiProperties.Risk tiny = new AiProperties().getRisk();
        tiny.setHighWithin(Duration.ofMillis(100));
        tiny.setMediumWithinTodo(Duration.ofMillis(200));
        tiny.setLookAhead(Duration.ofSeconds(1));
        tiny.setPaceWindow(Duration.ofMillis(500));
        TaskDeadlineCandidate task = candidate(ColumnStatusCategory.TODO, NOW.plus(Duration.ofMillis(800)));

        // 1000 open x 0.5s > 1 completion x 1s: behind (a pace window truncated to 0s would say it is not).
        assertThat(new DeadlineRiskRules(tiny).evaluate(task, NOW, 1, 1000))
                .hasValueSatisfying(assessment -> assertThat(assessment.severity()).isEqualTo(Severity.LOW));

        tiny.setLookAhead(Duration.ofMillis(900));
        tiny.setPaceWindow(Duration.ofSeconds(1));
        // 1 open x 1s < 10000 completions x 0.9s: not behind (a look-ahead truncated to 0s would say it is).
        assertThat(new DeadlineRiskRules(tiny).evaluate(task, NOW, 10_000, 1)).isEmpty();
    }

    private static TaskDeadlineCandidate candidate(ColumnStatusCategory category, Instant dueDate) {
        return new TaskDeadlineCandidate(UUID.randomUUID(), WORKSPACE, UUID.randomUUID(), dueDate, category);
    }

    private static Duration hours(long hours) {
        return Duration.ofHours(hours);
    }

    private static Duration days(long days) {
        return Duration.ofDays(days);
    }
}
