package io.devflow.ai.internal.risk;

import io.devflow.ai.internal.config.AiProperties;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Reason;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Severity;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Deterministic deadline-risk rules (T-037, design D2, spec "Severity is the highest matching rule"). A pure
 * function of its arguments and the configured thresholds: no I/O, no clock, no LLM.
 *
 * <ul>
 *   <li>HIGH: overdue (at most {@code overdue-lookback} for the scan), or TODO and due within {@code high-within}.</li>
 *   <li>MEDIUM: IN_PROGRESS / IN_REVIEW and due within {@code high-within}, or TODO and due within
 *       {@code medium-within-todo}.</li>
 *   <li>LOW: TODO, due within {@code look-ahead}, the workspace completed at least one task in {@code pace-window},
 *       and its open tasks due in the look-ahead exceed the expected completions
 *       {@code completions x look-ahead / pace-window}.</li>
 *   <li>A task in progress or in review with at least {@code large-points} points or priority URGENT that
 *       is due within {@code early-days} calendar days in the reader's zone is at least MEDIUM. The scan has no
 *       reader and counts in the zone of the installation.</li>
 *   <li>An unfinished blocker or a failed CI run raises an existing severity by one level, once, up to
 *       HIGH; neither creates a risk for a task that is otherwise on time.</li>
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
     * What the scan and its alert record: the highest matching severity, the reason template and its English text.
     *
     * @param severity the highest matching severity
     * @param reason   the template that produced {@code text}; logged instead of the text
     * @param text     the rendered reason carried by the event
     * @param reasons  every reason in reading order, as the event carries them
     */
    public record Assessment(Severity severity, RiskReason reason, String text, List<Reason> reasons) {

        public Assessment(Severity severity, RiskReason reason, String text) {
            this(severity, reason, text, List.of());
        }
    }

    /** One reason of a label: its code and the whole hours until (or past) the due date. */
    public record ReasonAmount(RiskReason reason, long hours) {
    }

    /**
     * What a label shows: the highest matching severity and the reasons in reading order, the time reason first.
     */
    public record Label(Severity severity, List<ReasonAmount> reasons) {
    }

    /**
     * The label rules of one task from its current facts. Overdue has no limit here; the scan's own three-day stop
     * lives in its Board read. The zone decides the calendar days of the early rule.
     *
     * @param input                the task
     * @param now                  evaluation instant
     * @param zone                 zone of the reader whose calendar the early rule counts
     * @param workspaceCompletions the workspace's completions in the trailing pace window
     * @param openDueInWindow      the workspace's open tasks due between {@code now} and {@code now + look-ahead}
     * @return the highest matching severity and its reasons, or empty when no rule matches
     */
    public Optional<Label> evaluate(
            RiskInput input, Instant now, ZoneId zone, long workspaceCompletions, long openDueInWindow) {
        if (input == null || input.due() == null || input.status() == null || now == null) {
            return Optional.empty();
        }
        ColumnStatusCategory category = input.status();
        if (category == ColumnStatusCategory.DONE) {
            return Optional.empty();
        }
        ZoneId reader = zone == null ? ZoneOffset.UTC : zone;
        Duration remaining = Duration.between(now, input.due());
        long hours = remaining.abs().toHours();

        Severity severity = null;
        RiskReason timeReason = null;
        if (remaining.isNegative()) {
            severity = Severity.HIGH;
            timeReason = RiskReason.OVERDUE;
        } else if (remaining.compareTo(properties.getLookAhead()) <= 0) {
            boolean todo = category == ColumnStatusCategory.TODO;
            boolean dueSoon = remaining.compareTo(properties.getHighWithin()) <= 0;
            if (todo && dueSoon) {
                severity = Severity.HIGH;
                timeReason = RiskReason.NOT_STARTED;
            } else if (dueSoon) {
                severity = Severity.MEDIUM;
                timeReason = RiskReason.NOT_FINISHED;
            } else if (todo && remaining.compareTo(properties.getMediumWithinTodo()) <= 0) {
                severity = Severity.MEDIUM;
                timeReason = RiskReason.NOT_STARTED;
            } else if (todo && paceIsBehind(workspaceCompletions, openDueInWindow)) {
                severity = Severity.LOW;
                timeReason = RiskReason.SLOW_PACE;
            }
        }

        boolean inMotion = category == ColumnStatusCategory.IN_PROGRESS || category == ColumnStatusCategory.IN_REVIEW;
        boolean large = input.points() != null && input.points() >= properties.getLargePoints();
        boolean urgent = "URGENT".equals(input.priority());
        boolean early = inMotion && (large || urgent) && withinEarlyDays(now, input.due(), reader);
        if (early && (severity == null || severity.compareTo(Severity.MEDIUM) < 0)) {
            severity = Severity.MEDIUM;
            timeReason = timeReason == null ? RiskReason.NOT_FINISHED : timeReason;
        }
        if (severity == null) {
            return Optional.empty();
        }

        List<ReasonAmount> reasons = new ArrayList<>();
        reasons.add(new ReasonAmount(timeReason, hours));
        if (early && large) {
            reasons.add(new ReasonAmount(RiskReason.LARGE, hours));
        }
        if (early && urgent) {
            reasons.add(new ReasonAmount(RiskReason.URGENT, hours));
        }
        if (input.blocked() || input.ciFailed()) {
            severity = raised(severity);
            if (input.blocked()) {
                reasons.add(new ReasonAmount(RiskReason.BLOCKED, hours));
            }
            if (input.ciFailed()) {
                reasons.add(new ReasonAmount(RiskReason.CI_FAILED, hours));
            }
        }
        return Optional.of(new Label(severity, List.copyOf(reasons)));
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
        if (candidate.statusCategory() == ColumnStatusCategory.DONE) {
            return Optional.empty();
        }
        Duration remaining = Duration.between(now, candidate.dueDate());
        if (remaining.isNegative() && remaining.abs().compareTo(properties.getOverdueLookback()) > 0) {
            return Optional.empty();
        }
        return assess(RiskInput.of(candidate), now, ZoneOffset.UTC, workspaceCompletions, openDueInWindow);
    }

    /**
     * The scan's view of the rules: the label of the task and the reasons as the event carries them.
     *
     * @param zone zone whose calendar the early rule counts; the scan has no reader
     */
    public Optional<Assessment> assess(RiskInput input, Instant now, ZoneId zone, long workspaceCompletions,
            long openDueInWindow) {
        return evaluate(input, now, zone, workspaceCompletions, openDueInWindow)
                .map(label -> assessment(label, Duration.between(now, input.due())));
    }

    /** How far ahead tasks are evaluated; also the window of open work behind the pace rule. */
    public Duration lookAhead() {
        return properties.getLookAhead();
    }

    private static Assessment assessment(Label label, Duration distance) {
        ReasonAmount first = label.reasons().getFirst();
        return new Assessment(label.severity(), first.reason(), first.reason().render(distance),
                label.reasons().stream().map(item -> new Reason(item.reason().code(),
                        Math.min(item.hours(), Reason.MAX_HOURS))).toList());
    }

    private boolean withinEarlyDays(Instant now, Instant due, ZoneId zone) {
        LocalDate today = LocalDate.ofInstant(now, zone);
        LocalDate dueDate = LocalDate.ofInstant(due, zone);
        long days = ChronoUnit.DAYS.between(today, dueDate);
        return days >= 0 && days <= properties.getEarlyDays();
    }

    private static Severity raised(Severity severity) {
        return switch (severity) {
            case LOW -> Severity.MEDIUM;
            case MEDIUM -> Severity.HIGH;
            case HIGH -> Severity.HIGH;
        };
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
}
