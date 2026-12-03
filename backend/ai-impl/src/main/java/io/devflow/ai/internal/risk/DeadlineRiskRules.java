package io.devflow.ai.internal.risk;

import io.devflow.ai.internal.config.AiProperties;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Severity;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Deterministic deadline-risk rules (T-037, design D2, spec "Severity is the highest matching rule"). A pure
 * function of its arguments and the configured thresholds: no I/O, no clock, no LLM.
 *
 * <ul>
 *   <li>HIGH: overdue (at most {@code overdue-lookback}), or TODO and due within {@code high-within}.</li>
 *   <li>MEDIUM: IN_PROGRESS / IN_REVIEW and due within {@code high-within}, or TODO and due within
 *       {@code medium-within-todo}.</li>
 *   <li>LOW: TODO, due within {@code look-ahead}, the workspace completed at least one task in {@code pace-window},
 *       and its open tasks due in the look-ahead exceed the expected completions
 *       {@code completions x look-ahead / pace-window}.</li>
 * </ul>
 *
 * <p>Every "within" bound is inclusive; a task is overdue only once its due date is strictly in the past.
 */
@Component
public class DeadlineRiskRules {

    private final AiProperties.Risk properties;

    @Autowired
    public DeadlineRiskRules(AiProperties aiProperties) {
        this(aiProperties.getRisk());
    }

    DeadlineRiskRules(AiProperties.Risk properties) {
        this.properties = properties;
    }

    /**
     * @param candidate            the task; {@code null}, or a {@code null} due date or category, is never at risk
     * @param now                  evaluation instant
     * @param workspaceCompletions the workspace's completions in the trailing pace window
     * @param openDueInWindow      the workspace's open tasks due between {@code now} and {@code now + look-ahead}
     * @return the highest matching severity and its reason, or empty when no rule matches
     */
    public Optional<Assessment> evaluate(
            TaskDeadlineCandidate candidate, Instant now, long workspaceCompletions, long openDueInWindow) {
        if (candidate == null || candidate.dueDate() == null || candidate.statusCategory() == null || now == null) {
            return Optional.empty();
        }
        ColumnStatusCategory category = candidate.statusCategory();
        if (category == ColumnStatusCategory.DONE) {
            return Optional.empty();
        }
        Duration remaining = Duration.between(now, candidate.dueDate());
        if (remaining.isNegative()) {
            return remaining.abs().compareTo(properties.getOverdueLookback()) <= 0
                    ? assessment(Severity.HIGH, RiskReason.OVERDUE, remaining)
                    : Optional.empty();
        }
        if (remaining.compareTo(properties.getLookAhead()) > 0) {
            return Optional.empty();
        }
        boolean todo = category == ColumnStatusCategory.TODO;
        boolean dueSoon = remaining.compareTo(properties.getHighWithin()) <= 0;
        if (todo && dueSoon) {
            return assessment(Severity.HIGH, RiskReason.NOT_STARTED, remaining);
        }
        if (dueSoon) {
            return assessment(Severity.MEDIUM, RiskReason.NOT_FINISHED, remaining);
        }
        if (todo && remaining.compareTo(properties.getMediumWithinTodo()) <= 0) {
            return assessment(Severity.MEDIUM, RiskReason.NOT_STARTED, remaining);
        }
        if (todo && paceIsBehind(workspaceCompletions, openDueInWindow)) {
            return assessment(Severity.LOW, RiskReason.SLOW_PACE, remaining);
        }
        return Optional.empty();
    }

    /**
     * {@code open > completions x lookAhead / paceWindow}, compared exactly as
     * {@code open x paceWindow > completions x lookAhead}. No completions means not enough data: never behind.
     */
    private boolean paceIsBehind(long completions, long openDueInWindow) {
        if (completions <= 0 || openDueInWindow <= 0) {
            return false;
        }
        BigInteger open = BigInteger.valueOf(openDueInWindow).multiply(nanos(properties.getPaceWindow()));
        BigInteger expected = BigInteger.valueOf(completions).multiply(nanos(properties.getLookAhead()));
        return open.compareTo(expected) > 0;
    }

    /** Exact length in nanoseconds, so a sub-second window never truncates to 0. */
    private static BigInteger nanos(Duration duration) {
        return BigInteger.valueOf(duration.getSeconds()).multiply(BigInteger.valueOf(1_000_000_000L))
                .add(BigInteger.valueOf(duration.getNano()));
    }

    private static Optional<Assessment> assessment(Severity severity, RiskReason reason, Duration distance) {
        return Optional.of(new Assessment(severity, reason, reason.render(distance)));
    }

    /**
     * @param severity the highest matching severity
     * @param reason   the template that produced {@code text}; logged instead of the text
     * @param text     the rendered reason carried by the event
     */
    public record Assessment(Severity severity, RiskReason reason, String text) {
    }
}
