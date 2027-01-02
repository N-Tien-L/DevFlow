package io.devflow.ai.internal.risk;

import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskDeadlineCandidate;
import java.time.Instant;

/**
 * Everything the deadline-risk rules read about one task. The scan and the labels fill the same fields, so an alert
 * and a label give the same reasons.
 *
 * @param due     due date; a {@code null} due date is never at risk
 * @param status  status category of the task's column; {@code null} or {@code DONE} is never at risk
 * @param priority {@code LOW}, {@code MEDIUM}, {@code HIGH} or {@code URGENT}, {@code null} when unknown
 * @param points  story points, {@code null} when unset
 * @param blocked whether an unfinished task blocks it
 * @param ciFailed whether the latest CI run of the task failed
 */
public record RiskInput(Instant due, ColumnStatusCategory status, String priority, Integer points, boolean blocked,
        boolean ciFailed) {

    /** The scan's view before CI is known. */
    public static RiskInput of(TaskDeadlineCandidate candidate) {
        return new RiskInput(candidate.dueDate(), candidate.statusCategory(),
                candidate.priority() == null ? null : candidate.priority().name(), candidate.storyPoints(),
                candidate.blocked(), false);
    }

    RiskInput withCiFailed(boolean failed) {
        return new RiskInput(due, status, priority, points, blocked, failed);
    }
}
