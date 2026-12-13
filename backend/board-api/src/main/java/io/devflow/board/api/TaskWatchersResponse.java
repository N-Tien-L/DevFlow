package io.devflow.board.api;

import java.util.List;
import java.util.UUID;

/** Stable REST representation of task watcher status and active watcher IDs (T-065). */
public record TaskWatchersResponse(
        UUID taskId,
        int watcherCount,
        boolean watching,
        List<UUID> watcherIds) {

    public TaskWatchersResponse {
        watcherIds = watcherIds == null ? List.of() : List.copyOf(watcherIds);
    }
}
