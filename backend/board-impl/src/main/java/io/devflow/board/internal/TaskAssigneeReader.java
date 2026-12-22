package io.devflow.board.internal;

import io.devflow.board.internal.entity.TaskAssigneeEntity;
import io.devflow.board.internal.entity.TaskAssigneeId;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.TaskAssigneeRepository;
import io.devflow.board.internal.repository.TaskAssigneeRow;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Batched reader and write coordinator for ordered multi-assignees per task. */
@Component
public class TaskAssigneeReader {

    public static final int MAX_TASK_ASSIGNEES = 10;

    private final TaskAssigneeRepository assigneeRepository;

    public TaskAssigneeReader(TaskAssigneeRepository assigneeRepository) {
        this.assigneeRepository = assigneeRepository;
    }

    public Map<UUID, List<UUID>> assigneeIdsByTaskIds(Collection<UUID> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<UUID>> grouped = new LinkedHashMap<>();
        for (TaskAssigneeRow row : assigneeRepository.findAssigneeRowsByTaskIds(taskIds)) {
            grouped.computeIfAbsent(row.taskId(), ignored -> new ArrayList<>()).add(row.userId());
        }
        Map<UUID, List<UUID>> immutable = new LinkedHashMap<>(grouped.size());
        for (Map.Entry<UUID, List<UUID>> entry : grouped.entrySet()) {
            immutable.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return immutable;
    }

    public List<UUID> assigneeIdsForTask(UUID taskId, UUID fallbackPrimaryAssigneeId) {
        List<UUID> rows = assigneeRepository.findUserIdsByTaskId(taskId);
        if (!rows.isEmpty()) {
            return List.copyOf(rows);
        }
        return fallbackPrimaryAssigneeId == null ? List.of() : List.of(fallbackPrimaryAssigneeId);
    }

    public static List<UUID> resolveWithFallback(
            UUID taskId, UUID fallbackPrimaryAssigneeId, Map<UUID, List<UUID>> loadedByTaskId) {
        List<UUID> loaded = loadedByTaskId == null ? null : loadedByTaskId.get(taskId);
        if (loaded != null && !loaded.isEmpty()) {
            return loaded;
        }
        return fallbackPrimaryAssigneeId == null ? List.of() : List.of(fallbackPrimaryAssigneeId);
    }

    /**
     * Resolves request assignee precedence: non-null {@code assigneeIds} wins over legacy {@code assigneeId}.
     * Deduplicates while preserving selection order and enforces {@value #MAX_TASK_ASSIGNEES}.
     */
    public static List<UUID> normalizeRequestedAssignees(List<UUID> rawAssigneeIds, UUID legacyAssigneeId) {
        List<UUID> source;
        if (rawAssigneeIds != null) {
            source = rawAssigneeIds;
        } else if (legacyAssigneeId != null) {
            source = List.of(legacyAssigneeId);
        } else {
            return List.of();
        }
        Set<UUID> deduped = new LinkedHashSet<>();
        for (UUID candidate : source) {
            if (candidate == null) {
                throw BoardApiException.invalidAssignee();
            }
            deduped.add(candidate);
        }
        if (deduped.size() > MAX_TASK_ASSIGNEES) {
            throw BoardApiException.assigneeLimitExceeded();
        }
        return List.copyOf(deduped);
    }

    public void validateWorkspaceMembers(
            List<UUID> assigneeIds,
            UUID workspaceId,
            WorkspaceMembershipPermissionService permissionService) {
        for (UUID userId : assigneeIds) {
            if (!permissionService.isMember(userId, workspaceId)) {
                throw BoardApiException.invalidAssignee();
            }
        }
    }

    public void writeInitialAssignees(UUID taskId, List<UUID> normalizedAssigneeIds, Instant assignedAt) {
        if (normalizedAssigneeIds == null || normalizedAssigneeIds.isEmpty()) {
            return;
        }
        List<TaskAssigneeEntity> entities = new ArrayList<>(normalizedAssigneeIds.size());
        for (int index = 0; index < normalizedAssigneeIds.size(); index++) {
            entities.add(new TaskAssigneeEntity(
                    new TaskAssigneeId(taskId, normalizedAssigneeIds.get(index)), index, assignedAt));
        }
        assigneeRepository.saveAllAndFlush(entities);
    }

    public SyncResult syncAssignees(TaskEntity task, List<UUID> normalizedAssigneeIds, Instant assignedAt) {
        List<UUID> previous = assigneeIdsForTask(task.getId(), task.getAssigneeId());
        if (previous.equals(normalizedAssigneeIds)) {
            UUID expectedPrimary = normalizedAssigneeIds.isEmpty() ? null : normalizedAssigneeIds.get(0);
            if (!java.util.Objects.equals(task.getAssigneeId(), expectedPrimary)) {
                task.setAssigneeId(expectedPrimary);
            }
            return new SyncResult(previous, normalizedAssigneeIds, List.of(), false);
        }

        Set<UUID> previousSet = Set.copyOf(previous);
        List<UUID> newlyAdded = normalizedAssigneeIds.stream()
                .filter(userId -> !previousSet.contains(userId))
                .toList();

        assigneeRepository.deleteByTaskId(task.getId());
        if (!normalizedAssigneeIds.isEmpty()) {
            writeInitialAssignees(task.getId(), normalizedAssigneeIds, assignedAt);
        }
        task.setAssigneeId(normalizedAssigneeIds.isEmpty() ? null : normalizedAssigneeIds.get(0));
        return new SyncResult(previous, normalizedAssigneeIds, newlyAdded, true);
    }

    public record SyncResult(
            List<UUID> previousAssigneeIds,
            List<UUID> currentAssigneeIds,
            List<UUID> newlyAddedAssigneeIds,
            boolean changed) {
    }
}
