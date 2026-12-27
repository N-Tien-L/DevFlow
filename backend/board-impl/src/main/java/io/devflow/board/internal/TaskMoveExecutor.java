package io.devflow.board.internal;

import io.devflow.board.api.*;
import io.devflow.board.internal.entity.*;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.board.internal.repository.TaskStatusTransitionRepository;
import io.devflow.common.event.TaskStatusChangedEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Shared mutation primitive. Callers must hold the Board write lock in an active transaction. */
@Component
public class TaskMoveExecutor {
    private final TaskRepository taskRepository;
    private final TaskStatusTransitionRepository transitionRepository;
    private final BoardAuditService auditService;
    private final TaskEventPublisher taskEventPublisher;
    private final BoardRealtimePublisher realtimePublisher;
    private final TaskLinkReader linkReader;
    private final ObjectProvider<BoardAutomationEngine> automationEngineProvider;
    private final Clock clock;
    private final int maxTasksPerColumn;

    /** Summary of a single executed move, used by bulk callers that coalesce STOMP invalidations. */
    public record MoveResult(boolean changed, Set<UUID> affectedColumnIds) {
        public MoveResult {
            affectedColumnIds = affectedColumnIds == null ? Set.of() : Set.copyOf(affectedColumnIds);
        }
    }

    public TaskMoveExecutor(TaskRepository taskRepository,
            TaskStatusTransitionRepository transitionRepository,
            BoardAuditService auditService,
            TaskEventPublisher taskEventPublisher, BoardRealtimePublisher realtimePublisher,
            TaskLinkReader linkReader,
            ObjectProvider<BoardAutomationEngine> automationEngineProvider,
            ObjectProvider<Clock> clockProvider,
            @Value("${devflow.board.tasks.max-per-column:1000}") int maxTasksPerColumn) {
        if (maxTasksPerColumn < 1) throw new IllegalArgumentException("Maximum tasks per column must be positive");
        this.taskRepository = taskRepository;
        this.transitionRepository = transitionRepository;
        this.auditService = auditService;
        this.taskEventPublisher = taskEventPublisher;
        this.realtimePublisher = realtimePublisher;
        this.linkReader = linkReader;
        this.automationEngineProvider = automationEngineProvider;
        this.clock = clockProvider.getIfAvailable(Clock::systemUTC);
        this.maxTasksPerColumn = maxTasksPerColumn;
    }

    public void move(TaskEntity task, BoardEntity board, ColumnEntity destination, Integer position,
            TaskStatusChangedEvent.StatusChangeCause cause, UUID actorId, UUID sourceEventId) {
        executeMove(task, board, destination, position, cause, actorId, sourceEventId, true, true);
    }

    /**
     * Records audit trail and publishes domain/STOMP events for an automated column move AFTER
     * the database move has succeeded and its JDBC savepoint has been released.
     */
    void recordAndPublishAutomatedMove(
            TaskEntity task,
            BoardEntity board,
            ColumnEntity sourceColumn,
            ColumnEntity destination,
            int fromPosition,
            UUID actorId) {
        UUID taskId = task.getId();
        UUID sourceColumnId = sourceColumn.getId();
        UUID destinationColumnId = destination.getId();
        auditService.recordTaskMove(
                actorId, taskId, board.getWorkspaceId(), sourceColumnId, destinationColumnId, null);
        taskEventPublisher.publishStatusChanged(
                taskId,
                board.getId(),
                board.getWorkspaceId(),
                sourceColumnId,
                destinationColumnId,
                sourceColumn.getName(),
                destination.getName(),
                sourceColumn.getStatusCategory().name(),
                destination.getStatusCategory().name(),
                TaskStatusChangedEvent.StatusChangeCause.MANUAL,
                actorId);

        Set<UUID> affected = new LinkedHashSet<>();
        affected.add(sourceColumnId);
        affected.add(destinationColumnId);
        boolean crossedDoneBoundary =
                (sourceColumn.getStatusCategory() == StatusCategory.DONE)
                        != (destination.getStatusCategory() == StatusCategory.DONE);
        if (crossedDoneBoundary) {
            affected.addAll(linkReader.activeDependentColumnIds(taskId));
        }
        realtimePublisher.publish(board.getId(), BoardMutationType.CARD_MOVED,
                new BoardMutationData(taskId,
                        null,
                        sourceColumnId,
                        destinationColumnId,
                        fromPosition,
                        task.getPosition(),
                        List.copyOf(affected),
                        List.of("columnId", "position"),
                        List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL)), actorId);
    }

    /**
     * Executes a task move with audit trail and after-commit
     * {@link TaskStatusChangedEvent} emission, without broadcasting an individual STOMP frame so
     * bulk operations can coalesce affected columns into one {@code BOARD_BULK_MUTATED} frame.
     * The caller must close the gap that the task leaves in its old column.
     */
    public MoveResult moveWithoutRealtime(TaskEntity task, BoardEntity board, ColumnEntity destination,
            Integer position, TaskStatusChangedEvent.StatusChangeCause cause, UUID actorId, UUID sourceEventId) {
        return executeMove(task, board, destination, position, cause, actorId, sourceEventId, false, true);
    }

    private MoveResult executeMove(TaskEntity task, BoardEntity board, ColumnEntity destination, Integer position,
            TaskStatusChangedEvent.StatusChangeCause cause, UUID actorId, UUID sourceEventId,
            boolean publishRealtime, boolean evaluateAutomation) {
        UUID taskId = task.getId();
        if (!task.getColumn().getBoard().getId().equals(board.getId())
                || !destination.getBoard().getId().equals(board.getId())) {
            throw new IllegalArgumentException("A task move must remain on its locked board");
        }
        UUID sourceColumnId = task.getColumn().getId();
        int fromPosition = task.getPosition();
        ColumnEntity sourceColumn = task.getColumn();
        UUID destinationColumnId = destination.getId();
        List<TaskEntity> sourceTasks = taskRepository.findByColumn_IdAndArchivedFalseOrderByPositionAscIdAsc(sourceColumnId);
        List<TaskEntity> sourceRemaining = sourceTasks.stream()
                .filter(candidate -> !candidate.getId().equals(taskId))
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        List<TaskEntity> destinationTasks = sourceColumnId.equals(destinationColumnId)
                ? new ArrayList<>(sourceTasks)
                : taskRepository.findByColumn_IdAndArchivedFalseOrderByPositionAscIdAsc(destinationColumnId);
        List<TaskEntity> destinationWithoutTask = destinationTasks.stream()
                .filter(candidate -> !candidate.getId().equals(taskId))
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        requireCapacity(destinationWithoutTask.size());
        int targetPosition = position == null ? destinationWithoutTask.size() : position;
        if (targetPosition < 0 || targetPosition > destinationWithoutTask.size()) {
            throw BoardApiException.badRequest("INVALID_POSITION",
                    "position must be between 0 and " + destinationWithoutTask.size() + ".");
        }

        List<TaskEntity> reorderedDestination = new ArrayList<>(destinationWithoutTask);
        reorderedDestination.add(targetPosition, task);
        boolean sameColumn = sourceColumnId.equals(destinationColumnId);
        boolean changed = !sameColumn || !sameOrder(sourceTasks, reorderedDestination);

        if (!sameColumn) {
            Instant movedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
            task.moveTo(destination);
            if (cause == TaskStatusChangedEvent.StatusChangeCause.MANUAL) {
                task.setLastManualStatusChangedAt(movedAt);
            }
            if (sourceColumn.getStatusCategory() != destination.getStatusCategory()) {
                transitionRepository.save(new TaskStatusTransitionEntity(
                        board.getId(),
                        taskId,
                        sourceColumn.getStatusCategory(),
                        destination.getStatusCategory(),
                        movedAt));
            }
            // A bulk move closes the gaps once at its end: per card, 50 cards cost about 1200 updates.
            if (publishRealtime) normalizePositions(sourceRemaining);
        }
        normalizePositions(reorderedDestination);
        if (changed) {
            taskRepository.flush();
            if (sameColumn) {
                auditService.record(actorId, "REORDER", "TASK", taskId, board.getWorkspaceId(),
                        List.of("position"));
            } else {
                auditService.recordTaskMove(
                        actorId, taskId, board.getWorkspaceId(), sourceColumnId, destinationColumnId, sourceEventId);
            }
        }
        if (!sameColumn) {
            taskEventPublisher.publishStatusChanged(
                    taskId,
                    board.getId(),
                    board.getWorkspaceId(),
                    sourceColumnId,
                    destinationColumnId,
                    sourceColumn.getName(),
                    destination.getName(),
                    sourceColumn.getStatusCategory().name(),
                    destination.getStatusCategory().name(),
                    cause,
                    actorId);
        }
        if (!changed) {
            return new MoveResult(false, Set.of());
        }

        Set<UUID> affected = new LinkedHashSet<>();
        if (sameColumn) {
            affected.add(sourceColumnId);
        } else {
            affected.add(sourceColumnId);
            affected.add(destinationColumnId);
            boolean crossedDoneBoundary =
                    (sourceColumn.getStatusCategory() == StatusCategory.DONE)
                            != (destination.getStatusCategory() == StatusCategory.DONE);
            if (crossedDoneBoundary) {
                affected.addAll(linkReader.activeDependentColumnIds(taskId));
            }
        }
        if (publishRealtime) {
            BoardMutationType type = sameColumn ? BoardMutationType.CARD_REORDERED : BoardMutationType.CARD_MOVED;
            List<String> changedFields = sameColumn
                    ? List.of("position")
                    : List.of("columnId", "position");
            realtimePublisher.publish(board.getId(), type,
                    new BoardMutationData(taskId,
                            sameColumn ? sourceColumnId : null,
                            sourceColumnId,
                            destinationColumnId,
                            fromPosition,
                            task.getPosition(),
                            List.copyOf(affected),
                            changedFields,
                            List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL)), actorId);
        }
        if (evaluateAutomation && !sameColumn) {
            BoardAutomationEngine engine = automationEngineProvider.getIfAvailable();
            if (engine != null) {
                engine.onTaskMoved(board, task, sourceColumn, destination, actorId);
            }
        }
        return new MoveResult(true, affected);
    }

    private void requireCapacity(int existingCount) {
        if (existingCount >= maxTasksPerColumn) {
            throw BoardApiException.conflict("TASK_LIMIT_REACHED", "The destination column is full.");
        }
    }

    private static void normalizePositions(List<TaskEntity> tasks) {
        for (int index = 0; index < tasks.size(); index++) {
            tasks.get(index).setPosition(index);
        }
    }

    private static boolean sameOrder(List<TaskEntity> existing, List<TaskEntity> requested) {
        if (existing.size() != requested.size()) {
            return false;
        }
        for (int index = 0; index < existing.size(); index++) {
            if (!existing.get(index).getId().equals(requested.get(index).getId())
                    || existing.get(index).getPosition() != index) {
                return false;
            }
        }
        return true;
    }
}
