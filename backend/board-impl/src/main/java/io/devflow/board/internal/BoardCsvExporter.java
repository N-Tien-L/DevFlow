package io.devflow.board.internal;

import io.devflow.auth.api.UserSummary;
import io.devflow.board.api.BoardProgressColumnMetric;
import io.devflow.board.api.BoardProgressResponse;
import io.devflow.board.internal.BoardExportSnapshot.ExportCustomFieldDefinition;
import io.devflow.board.internal.BoardExportSnapshot.ExportTaskRow;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Renders a detached {@link BoardExportSnapshot} as UTF-8 (with BOM) formula-safe RFC 4180 CSV. */
@Component
class BoardCsvExporter {

    private static final DateTimeFormatter ISO_UTC = DateTimeFormatter.ISO_INSTANT.withZone(ZoneOffset.UTC);

    private static final List<String> BASE_TASK_HEADERS = List.of(
            "Task Key",
            "Title",
            "Column",
            "Status",
            "Priority",
            "Issue Type",
            "Story Points",
            "Assignee",
            "Due Date (UTC)",
            "Labels",
            "Archived",
            "Created At (UTC)",
            "Updated At (UTC)");

    byte[] render(BoardExportSnapshot snapshot, Map<UUID, UserSummary> assignees) {
        StringBuilder csv = new StringBuilder(4096);
        BoardProgressResponse progress = snapshot.progress();

        // Section 1: Board & Progress Summary
        csv.append(CsvExportSanitizer.encodeRow(List.of("Board Progress Summary")));
        csv.append(CsvExportSanitizer.encodeRow(List.of(
                "Board",
                snapshot.boardName(),
                "Exported At (UTC)",
                formatInstant(snapshot.exportedAt()),
                "Window (Days)",
                Integer.toString(snapshot.windowDays()),
                "Include Archived",
                Boolean.toString(snapshot.includeArchived()))));
        csv.append(CsvExportSanitizer.encodeRow(List.of(
                "Total Active Tasks",
                Long.toString(progress.totalTasks()),
                "Done",
                Long.toString(progress.doneTasks()),
                "Pending",
                Long.toString(progress.pendingTasks()),
                "To Do",
                Long.toString(progress.todoTasks()),
                "In Progress",
                Long.toString(progress.inProgressTasks()),
                "In Review",
                Long.toString(progress.inReviewTasks()),
                "Overdue",
                Long.toString(progress.overdueTasks()),
                "Unassigned",
                Long.toString(progress.unassignedTasks()),
                "Completion Rate (%)",
                Integer.toString(progress.completionRatePercent()))));

        if (!progress.columns().isEmpty()) {
            csv.append(CsvExportSanitizer.encodeRow(List.of("Column", "Status Category", "Active Tasks")));
            for (BoardProgressColumnMetric columnMetric : progress.columns()) {
                csv.append(CsvExportSanitizer.encodeRow(List.of(
                        columnMetric.name(),
                        columnMetric.statusCategory().name(),
                        Long.toString(columnMetric.taskCount()))));
            }
        }

        if (snapshot.truncated()) {
            csv.append(CsvExportSanitizer.encodeRow(List.of(
                    "Notice",
                    "Export capped at " + snapshot.maxTasksCap() + " tasks.")));
        }

        csv.append("\r\n");

        // Section 2: Tasks + Custom Field Columns
        List<String> headers = buildTaskHeaders(snapshot.customFields());
        csv.append(CsvExportSanitizer.encodeRow(headers));

        for (ExportTaskRow task : snapshot.tasks()) {
            List<String> row = new ArrayList<>(headers.size());
            row.add(task.taskKey() == null ? "" : task.taskKey());
            row.add(task.title());
            row.add(task.columnName());
            row.add(task.statusCategory().name());
            row.add(task.priority().name());
            row.add(task.issueType().name());
            row.add(task.storyPoints() == null ? "" : Integer.toString(task.storyPoints()));
            row.add(resolveAssigneeLabels(task.assigneeIds(), assignees));
            row.add(formatInstant(task.dueDate()));
            row.add(String.join("; ", task.labelNames()));
            row.add(task.archived() ? "Yes" : "No");
            row.add(formatInstant(task.createdAt()));
            row.add(formatInstant(task.updatedAt()));
            for (ExportCustomFieldDefinition field : snapshot.customFields()) {
                row.add(task.customFieldDisplayValues().getOrDefault(field.id(), ""));
            }
            csv.append(CsvExportSanitizer.encodeRow(row));
        }

        return CsvExportSanitizer.toUtf8WithBom(csv.toString());
    }

    static List<String> buildTaskHeaders(List<ExportCustomFieldDefinition> customFields) {
        List<String> headers = new ArrayList<>(BASE_TASK_HEADERS.size() + customFields.size());
        Set<String> usedLower = new HashSet<>();
        for (String base : BASE_TASK_HEADERS) {
            headers.add(base);
            usedLower.add(base.toLowerCase(Locale.ROOT));
        }
        for (ExportCustomFieldDefinition field : customFields) {
            String baseName = field.name();
            String candidate = baseName;
            int suffix = 1;
            while (usedLower.contains(candidate.toLowerCase(Locale.ROOT))) {
                candidate = suffix == 1
                        ? baseName + " (Custom)"
                        : baseName + " (Custom " + suffix + ")";
                suffix++;
            }
            headers.add(candidate);
            usedLower.add(candidate.toLowerCase(Locale.ROOT));
        }
        return headers;
    }

    static String resolveAssigneeLabels(List<UUID> assigneeIds, Map<UUID, UserSummary> assignees) {
        if (assigneeIds == null || assigneeIds.isEmpty()) {
            return "Unassigned";
        }
        List<String> labels = new ArrayList<>(assigneeIds.size());
        for (UUID assigneeId : assigneeIds) {
            labels.add(resolveAssigneeLabel(assigneeId, assignees));
        }
        return String.join(", ", labels);
    }

    static String resolveAssigneeLabel(UUID assigneeId, Map<UUID, UserSummary> assignees) {
        if (assigneeId == null) {
            return "Unassigned";
        }
        UserSummary summary = assignees == null ? null : assignees.get(assigneeId);
        if (summary != null && summary.displayName() != null && !summary.displayName().isBlank()) {
            return summary.displayName();
        }
        return "User " + assigneeId.toString().substring(0, 8);
    }

    private static String formatInstant(Instant instant) {
        return instant == null ? "" : ISO_UTC.format(instant);
    }
}
