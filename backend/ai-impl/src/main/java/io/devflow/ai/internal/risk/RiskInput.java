package io.devflow.ai.internal.risk;

import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskDeadlineCandidate;
import java.time.Instant;

/**
 * Everything the deadline-risk rules read about one task. The scan fills only the first two and leaves the
 * label-only fields empty, so its results stay the same; labels read the current task facts.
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

    /** The scan's view: only the due date and status category are known. */
    public static RiskInput of(TaskDeadlineCandidate candidate) {
        return new RiskInput(candidate.dueDate(), candidate.statusCategory(), null, null, false, false);
    }
}
