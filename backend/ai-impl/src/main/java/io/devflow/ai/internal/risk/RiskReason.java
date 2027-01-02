package io.devflow.ai.internal.risk;

import io.devflow.common.event.RiskDeadlineFlaggedEvent.ReasonCode;
import java.time.Duration;

/**
 * Fixed reason templates of {@code risk.deadline_flagged} (T-037, design D2). The only variable part is a duration
 * the rules computed, so a reason never carries a task title, description or other user data. Logs carry the
 * enum name, never the rendered text.
 */
public enum RiskReason {

    /** Past its due date and not in a DONE column. */
    OVERDUE("Overdue by %s"),
    /** Still in a TODO column close to its due date. */
    NOT_STARTED("Due in %s and not started"),
    /** In progress or in review close to its due date. */
    NOT_FINISHED("Due in %s and not finished"),
    /** Not started, and the workspace's recent pace is below its open work for the period. */
    SLOW_PACE("Due in %s and the workspace's recent pace is behind"),
    /** In progress or in review, due soon and worth enough points to be large. */
    LARGE("Due in %s and large"),
    /** In progress or in review, due soon and urgent. */
    URGENT("Due in %s and urgent"),
    /** An unfinished task blocks it. */
    BLOCKED("Due in %s and blocked by an unfinished task"),
    /** The latest CI run of the task failed. */
    CI_FAILED("Due in %s and CI is failing");

    private final String template;

    RiskReason(String template) {
        this.template = template;
    }

    /** The same reason as the event names it. */
    public ReasonCode code() {
        return ReasonCode.valueOf(name());
    }

    /** Renders the template; {@code distance} is the time left (or overdue), rounded down to whole hours. */
    public String render(Duration distance) {
        long hours = distance.abs().toHours();
        String amount = hours < 1 ? "less than 1 hour" : hours == 1 ? "1 hour" : hours + " hours";
        return String.format(java.util.Locale.ROOT, template, amount);
    }
}
