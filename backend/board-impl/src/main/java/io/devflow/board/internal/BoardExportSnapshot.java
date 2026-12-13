package io.devflow.board.internal;

import io.devflow.board.api.BoardProgressResponse;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.CustomFieldType;
import io.devflow.board.api.TaskIssueType;
import io.devflow.board.api.TaskPriority;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Immutable, transaction-detached snapshot of a board's progress metrics, custom field definitions,
 * and tasks used to render CSV and PDF exports outside any database transaction (T-076).
 */
record BoardExportSnapshot(
        UUID boardId,
        UUID workspaceId,
        String boardName,
        boolean boardArchived,
        Instant exportedAt,
        int windowDays,
        boolean includeArchived,
        boolean truncated,
        int maxTasksCap,
        BoardProgressResponse progress,
        List<ExportCustomFieldDefinition> customFields,
        List<ExportTaskRow> tasks) {

    record ExportCustomFieldDefinition(
            UUID id,
            String name,
            CustomFieldType fieldType,
            int position) {
    }

    record ExportTaskRow(
            UUID taskId,
            String taskKey,
            String title,
            String columnName,
            ColumnStatusCategory statusCategory,
            TaskPriority priority,
            TaskIssueType issueType,
            Integer storyPoints,
            UUID assigneeId,
            Instant dueDate,
            boolean archived,
            Instant createdAt,
            Instant updatedAt,
            List<String> labelNames,
            Map<UUID, String> customFieldDisplayValues) {
    }
}
