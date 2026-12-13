package io.devflow.board.api;

import java.util.List;
import java.util.UUID;

/**
 * Typed filter criteria persisted for a board filter preset.
 *
 * <p>{@code assigneeId} is {@code null} (any), {@code "unassigned"}, or a canonical member UUID.
 */
public record BoardFilterCriteria(
        String text,
        String assigneeId,
        TaskPriority priority,
        List<UUID> labelIds,
        FilterDueOption due,
        TaskIssueType issueType,
        Boolean blockedOnly) {

    public BoardFilterCriteria {
        labelIds = labelIds == null ? List.of() : List.copyOf(labelIds);
    }
}
