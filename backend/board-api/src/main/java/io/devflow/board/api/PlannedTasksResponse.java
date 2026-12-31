package io.devflow.board.api;

import java.util.List;
import java.util.UUID;

/** The created tasks in the order of the request. {@code replayed}: they existed already. */
public record PlannedTasksResponse(boolean replayed, List<Task> tasks) {

    public record Task(UUID id, String key, String title) {
    }
}
