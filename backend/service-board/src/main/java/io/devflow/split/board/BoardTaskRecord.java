package io.devflow.split.board;

import java.util.List;
import java.util.UUID;

/**
 * Immutable projection of a Board task stored in {@code service-board}.
 */
public record BoardTaskRecord(
        UUID id,
        UUID workspaceId,
        UUID boardId,
        UUID columnId,
        String title,
        List<UUID> assigneeIds,
        long version,
        int position,
        int taskNumber
) {
    public BoardTaskRecord {
        assigneeIds = assigneeIds == null ? List.of() : List.copyOf(assigneeIds);
    }
}
