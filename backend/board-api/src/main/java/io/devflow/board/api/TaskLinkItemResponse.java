package io.devflow.board.api;

import java.time.Instant;
import java.util.UUID;

/** Summary of a task linked as blocking or blocked by another task on the same board. */
public record TaskLinkItemResponse(
        UUID linkId,
        UUID taskId,
        String taskKey,
        String title,
        UUID columnId,
        ColumnStatusCategory statusCategory,
        TaskIssueType issueType,
        Integer storyPoints,
        boolean archived,
        Instant createdAt) {

    public TaskLinkItemResponse {
        issueType = issueType == null ? TaskIssueType.TASK : issueType;
    }
}
