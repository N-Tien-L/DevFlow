package io.devflow.board.api;

import java.time.Instant;

/**
 * Planning facts of a task for a project answer. Every value is {@code null} when the board has none.
 *
 * @param taskKey     the key people use, such as {@code T-017}
 * @param dueAt       the exact due time; {@link TaskSummary#dueDate()} is only its UTC day
 * @param completedAt the latest move to a done column, present only while the task is done
 */
public record TaskPlanning(String taskKey, Integer storyPoints, Instant dueAt, Instant completedAt,
        TaskSprint sprint) {
}
