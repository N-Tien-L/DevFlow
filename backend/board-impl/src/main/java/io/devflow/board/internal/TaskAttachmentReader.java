package io.devflow.board.internal;

import io.devflow.board.internal.repository.TaskAttachmentCountRow;
import io.devflow.board.internal.repository.TaskAttachmentRepository;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Batched READY attachment counts so task list pages never query per card (zero N+1, T-067). */
@Component
public class TaskAttachmentReader {

    private final TaskAttachmentRepository attachmentRepository;

    public TaskAttachmentReader(TaskAttachmentRepository attachmentRepository) {
        this.attachmentRepository = attachmentRepository;
    }

    public Map<UUID, Integer> countsByTaskIds(Collection<UUID> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Integer> counts = new LinkedHashMap<>();
        for (TaskAttachmentCountRow row : attachmentRepository.countReadyByTaskIds(taskIds)) {
            counts.put(row.taskId(), Math.toIntExact(row.count()));
        }
        return counts;
    }

    public int countForTask(UUID taskId) {
        if (taskId == null) {
            return 0;
        }
        return countsByTaskIds(List.of(taskId)).getOrDefault(taskId, 0);
    }
}
