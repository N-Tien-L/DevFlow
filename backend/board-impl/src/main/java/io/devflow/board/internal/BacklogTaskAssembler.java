package io.devflow.board.internal;

import io.devflow.board.api.BacklogTaskItem;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskIssueType;
import io.devflow.board.api.TaskLabelResponse;
import io.devflow.board.api.TaskPriority;
import io.devflow.board.internal.entity.ColumnEntity;
import io.devflow.board.internal.entity.TaskEntity;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Batches ancillary card metadata lookups when assembling backlog and sprint task views. */
@Component
class BacklogTaskAssembler {

    private final TaskLabelReader labelReader;
    private final TaskAssigneeReader assigneeReader;
    private final TaskLinkReader linkReader;
    private final TaskChecklistReader checklistReader;
    private final TaskAttachmentReader attachmentReader;

    BacklogTaskAssembler(
            TaskLabelReader labelReader,
            TaskAssigneeReader assigneeReader,
            TaskLinkReader linkReader,
            TaskChecklistReader checklistReader,
            TaskAttachmentReader attachmentReader) {
        this.labelReader = labelReader;
        this.assigneeReader = assigneeReader;
        this.linkReader = linkReader;
        this.checklistReader = checklistReader;
        this.attachmentReader = attachmentReader;
    }

    List<BacklogTaskItem> toItems(List<TaskEntity> tasks) {
        if (tasks == null || tasks.isEmpty()) {
            return List.of();
        }
        List<UUID> taskIds = tasks.stream().map(TaskEntity::getId).toList();
        Map<UUID, List<TaskLabelResponse>> labelsByTask = labelReader.labelsByTaskIds(taskIds);
        Map<UUID, List<UUID>> assigneesByTask = assigneeReader.assigneeIdsByTaskIds(taskIds);
        Map<UUID, Integer> blockedByCount = linkReader.blockedByCountByTaskIds(taskIds);
        Map<UUID, TaskChecklistReader.Progress> checklistByTask = checklistReader.progressByTaskIds(taskIds);
        Map<UUID, Integer> attachmentCounts = attachmentReader.countsByTaskIds(taskIds);

        return tasks.stream()
                .map(task -> toItem(
                        task,
                        labelsByTask.getOrDefault(task.getId(), List.of()),
                        blockedByCount.getOrDefault(task.getId(), 0),
                        checklistByTask.getOrDefault(task.getId(), TaskChecklistReader.Progress.ZERO),
                        attachmentCounts.getOrDefault(task.getId(), 0),
                        TaskAssigneeReader.resolveWithFallback(task.getId(), task.getAssigneeId(), assigneesByTask)))
                .toList();
    }

    private static BacklogTaskItem toItem(
            TaskEntity task,
            List<TaskLabelResponse> labels,
            int blockedCount,
            TaskChecklistReader.Progress checklist,
            int attachmentCount,
            List<UUID> assigneeIds) {
        ColumnEntity column = task.getColumn();
        TaskIssueType issueType = task.getIssueType() == null
                ? TaskIssueType.TASK
                : TaskIssueType.valueOf(task.getIssueType().name());
        UUID primaryAssigneeId = assigneeIds.isEmpty() ? null : assigneeIds.get(0);
        return new BacklogTaskItem(
                task.getId(),
                task.getTaskKey(),
                column.getId(),
                column.getName(),
                ColumnStatusCategory.valueOf(column.getStatusCategory().name()),
                task.getTitle(),
                TaskPriority.valueOf(task.getPriority().name()),
                issueType,
                task.getStoryPoints(),
                primaryAssigneeId,
                task.getDueDate(),
                task.getSprintId(),
                task.getBacklogRank(),
                labels,
                blockedCount,
                blockedCount > 0,
                checklist.completed(),
                checklist.total(),
                attachmentCount,
                task.getCreatedAt(),
                task.getUpdatedAt(),
                assigneeIds);
    }
}
