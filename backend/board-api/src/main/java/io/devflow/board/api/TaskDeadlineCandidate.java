package io.devflow.board.api;

import java.time.Instant;
import java.util.UUID;

/**
 * An open, assigned task with a due date, read by the AI module's deadline-risk scan (T-037, design D1). It carries
 * no title or other user text: the risk rules only need ids, the due date and the status category.
 *
 * @param taskId         the task
 * @param workspaceId    workspace of the task's board
 * @param assigneeId     current assignee, never {@code null}
 * @param dueDate        due date (UTC instant), never {@code null}
 * @param statusCategory status category of the task's column, never {@link ColumnStatusCategory#DONE}
 */
public record TaskDeadlineCandidate(
        UUID taskId, UUID workspaceId, UUID assigneeId, Instant dueDate, ColumnStatusCategory statusCategory) {
}
