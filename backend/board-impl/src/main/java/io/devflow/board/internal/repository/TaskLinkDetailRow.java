package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.StatusCategory;
import io.devflow.board.internal.entity.TaskIssueType;
import java.time.Instant;
import java.util.UUID;

/** Joined link-target projection so GET /tasks/{id}/links avoids lazy-loading tasks or columns. */
public record TaskLinkDetailRow(
        UUID linkId,
        UUID relatedTaskId,
        Integer taskNumber,
        String title,
        UUID columnId,
        StatusCategory statusCategory,
        TaskIssueType issueType,
        Integer storyPoints,
        boolean archived,
        Instant createdAt) {
}
