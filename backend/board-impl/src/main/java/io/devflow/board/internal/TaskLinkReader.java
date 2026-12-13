package io.devflow.board.internal;

import io.devflow.board.internal.repository.TaskBlockedCountRow;
import io.devflow.board.internal.repository.TaskLinkRepository;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Batched task dependency projections so paged board reads never trigger N+1 link queries. */
@Component
public class TaskLinkReader {

    private final TaskLinkRepository linkRepository;

    public TaskLinkReader(TaskLinkRepository linkRepository) {
        this.linkRepository = linkRepository;
    }

    public Map<UUID, Integer> blockedByCountByTaskIds(Collection<UUID> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Integer> counts = new LinkedHashMap<>();
        for (TaskBlockedCountRow row : linkRepository.countActiveBlockersByBlockedTaskIds(taskIds)) {
            counts.put(row.taskId(), Math.toIntExact(row.blockedByCount()));
        }
        return counts;
    }

    public int blockedByCountForTask(UUID taskId) {
        if (taskId == null) {
            return 0;
        }
        return blockedByCountByTaskIds(List.of(taskId)).getOrDefault(taskId, 0);
    }

    public List<UUID> activeDependentColumnIds(UUID blockerTaskId) {
        if (blockerTaskId == null) {
            return List.of();
        }
        return linkRepository.findActiveDependentColumnIdsByBlockerTaskId(blockerTaskId);
    }
}
