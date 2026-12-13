package io.devflow.board.internal;

import io.devflow.board.internal.repository.TaskChecklistItemRepository;
import io.devflow.board.internal.repository.TaskChecklistProgressRow;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Batched checklist progress loader so board column pages never trigger N+1 queries (T-065). */
@Component
public class TaskChecklistReader {

    public record Progress(int completed, int total) {
        public static final Progress ZERO = new Progress(0, 0);
    }

    private final TaskChecklistItemRepository checklistRepository;

    public TaskChecklistReader(TaskChecklistItemRepository checklistRepository) {
        this.checklistRepository = checklistRepository;
    }

    public Map<UUID, Progress> progressByTaskIds(Collection<UUID> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Progress> grouped = new LinkedHashMap<>();
        for (TaskChecklistProgressRow row : checklistRepository.findProgressByTaskIds(taskIds)) {
            grouped.put(row.taskId(), new Progress(row.completed(), row.total()));
        }
        return grouped;
    }

    public Progress progressForTask(UUID taskId) {
        if (taskId == null) {
            return Progress.ZERO;
        }
        return progressByTaskIds(List.of(taskId)).getOrDefault(taskId, Progress.ZERO);
    }
}
