package io.devflow.board.api;

import java.util.List;
import java.util.UUID;

/** Both directed dependency views and derived blocked status for one task. */
public record TaskLinksResponse(
        UUID taskId,
        int blockedByCount,
        boolean blocked,
        List<TaskLinkItemResponse> blocks,
        List<TaskLinkItemResponse> blockedBy) {

    public TaskLinksResponse {
        if (blockedByCount < 0) {
            throw new IllegalArgumentException("blockedByCount must not be negative");
        }
        blocks = blocks == null ? List.of() : List.copyOf(blocks);
        blockedBy = blockedBy == null ? List.of() : List.copyOf(blockedBy);
    }
}
