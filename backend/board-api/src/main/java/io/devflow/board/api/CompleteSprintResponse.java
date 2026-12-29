package io.devflow.board.api;

import java.util.UUID;

/** Outcome summary returned when completing an active sprint. */
public record CompleteSprintResponse(
        SprintResponse sprint,
        int completedTaskCount,
        int completedStoryPoints,
        int movedTaskCount,
        int movedStoryPoints,
        SprintUnfinishedAction unfinishedAction,
        UUID targetSprintId) {
}
