package io.devflow.board.internal;

import io.devflow.board.api.TaskPlanning;
import io.devflow.board.api.TaskSprint;
import io.devflow.board.internal.entity.SprintEntity;
import io.devflow.board.internal.entity.StatusCategory;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.SprintRepository;
import io.devflow.board.internal.repository.TaskCompletionRow;
import io.devflow.board.internal.repository.TaskStatusTransitionRepository;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** Planning facts of many tasks in two queries, however many tasks there are. */
@Component
public class TaskPlanningReader {

    private final SprintRepository sprints;
    private final TaskStatusTransitionRepository transitions;

    public TaskPlanningReader(SprintRepository sprints, TaskStatusTransitionRepository transitions) {
        this.sprints = sprints;
        this.transitions = transitions;
    }

    /** @param tasks loaded together with their columns */
    Map<UUID, TaskPlanning> planningByTaskId(Collection<TaskEntity> tasks) {
        List<UUID> sprintIds = tasks.stream().map(TaskEntity::getSprintId).filter(Objects::nonNull).distinct().toList();
        Map<UUID, TaskSprint> sprintById = sprintIds.isEmpty() ? Map.of() : sprints.findAllById(sprintIds).stream()
                .collect(Collectors.toMap(SprintEntity::getId, sprint -> new TaskSprint(sprint.getId(),
                        sprint.getName(), sprint.getStatus().name(), sprint.getStartDate(), sprint.getEndDate())));
        List<UUID> doneIds = tasks.stream().filter(TaskPlanningReader::done).map(TaskEntity::getId).toList();
        Map<UUID, Instant> completedAt = doneIds.isEmpty() ? Map.of() : transitions.findLastCompletions(doneIds)
                .stream().collect(Collectors.toMap(TaskCompletionRow::taskId, TaskCompletionRow::completedAt));
        return tasks.stream().collect(Collectors.toMap(TaskEntity::getId, task -> new TaskPlanning(task.getTaskKey(),
                task.getStoryPoints(), task.getDueDate(), completedAt.get(task.getId()),
                task.getSprintId() == null ? null : sprintById.get(task.getSprintId()))));
    }

    private static boolean done(TaskEntity task) {
        return task.getColumn().getStatusCategory() == StatusCategory.DONE;
    }
}
