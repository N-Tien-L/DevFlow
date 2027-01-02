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
 * @param priority       {@code null} when the sender does not know it
 * @param storyPoints    {@code null} when unset or when the sender does not know them
 * @param blocked        whether an unfinished task that is not archived blocks it; {@code false} when unknown
 */
public record TaskDeadlineCandidate(
        UUID taskId, UUID workspaceId, UUID assigneeId, Instant dueDate, ColumnStatusCategory statusCategory,
        TaskPriority priority, Integer storyPoints, boolean blocked) {

    public TaskDeadlineCandidate(
            UUID taskId, UUID workspaceId, UUID assigneeId, Instant dueDate, ColumnStatusCategory statusCategory) {
        this(taskId, workspaceId, assigneeId, dueDate, statusCategory, null, null, false);
    }
}
