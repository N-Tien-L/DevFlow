package io.devflow.board.internal;

import io.devflow.board.api.TaskLabelResponse;
import io.devflow.board.internal.repository.TaskLabelMappingRepository;
import io.devflow.board.internal.repository.TaskLabelRow;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Batched label projections so task pages never lazy-load labels per card (T-053 design D1). */
@Component
public class TaskLabelReader {

    private final TaskLabelMappingRepository mappingRepository;

    public TaskLabelReader(TaskLabelMappingRepository mappingRepository) {
        this.mappingRepository = mappingRepository;
    }

    public Map<UUID, List<TaskLabelResponse>> labelsByTaskIds(Collection<UUID> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<TaskLabelResponse>> grouped = new LinkedHashMap<>();
        for (TaskLabelRow row : mappingRepository.findLabelsByTaskIds(taskIds)) {
            grouped.computeIfAbsent(row.taskId(), ignored -> new java.util.ArrayList<>())
                    .add(new TaskLabelResponse(row.labelId(), row.name(), row.color()));
        }
        return grouped;
    }

    public List<TaskLabelResponse> labelsForTask(UUID taskId) {
        return labelsByTaskIds(List.of(taskId)).getOrDefault(taskId, List.of());
    }
}