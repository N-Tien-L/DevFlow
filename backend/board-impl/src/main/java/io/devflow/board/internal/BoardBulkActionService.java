package io.devflow.board.internal;

import io.devflow.board.api.BoardBulkActionRequest;
import io.devflow.board.api.BoardBulkActionResponse;
import io.devflow.board.api.BoardBulkActionType;
import io.devflow.board.api.BoardMutationData;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.api.BoardRefreshTarget;
import io.devflow.board.api.BulkTaskItemResult;
import io.devflow.board.api.BulkTaskOutcomeStatus;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.ColumnEntity;
import io.devflow.board.internal.entity.SprintEntity;
import io.devflow.board.internal.entity.SprintStatus;
import io.devflow.board.internal.entity.StatusCategory;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.entity.TaskPriority;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import io.devflow.board.internal.repository.SprintRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.common.event.TaskStatusChangedEvent;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Bounded bulk task mutations under a single Board pessimistic write lock (T-068).
 *
 * <p>Validates batch size (1..50) and target invariants up front, reports per-task partial outcomes,
 * emits after-commit {@link TaskStatusChangedEvent}s for column moves, writes privacy-safe audit rows,
 * and broadcasts a single coalesced {@link BoardMutationType#BOARD_BULK_MUTATED} STOMP frame.
 */
@Service
public class BoardBulkActionService {

    private static final Logger log = LoggerFactory.getLogger(BoardBulkActionService.class);
    static final int MAX_BULK_TASKS = 50;

    private final BoardRepository boardRepository;
    private final ColumnRepository columnRepository;
    private final TaskRepository taskRepository;
    private final SprintRepository sprintRepository;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final TaskMoveExecutor moveExecutor;
    private final TaskLinkReader linkReader;
    private final TaskAssigneeReader assigneeReader;
    private final BoardAuditService auditService;
    private final BoardRealtimePublisher realtimePublisher;
    private final BoardListAndBulkMetrics metrics;
    private final BoardAutomationEngine automationEngine;
    private final EntityManager entityManager;
    private final TaskEventPublisher taskEventPublisher;
    private final Clock clock;
    private final int maxTasksPerColumn;

    public BoardBulkActionService(
            BoardRepository boardRepository,
            ColumnRepository columnRepository,
            TaskRepository taskRepository,
            SprintRepository sprintRepository,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            TaskMoveExecutor moveExecutor,
            TaskLinkReader linkReader,
            TaskAssigneeReader assigneeReader,
            BoardAuditService auditService,
            BoardRealtimePublisher realtimePublisher,
            BoardListAndBulkMetrics metrics,
            BoardAutomationEngine automationEngine,
            TaskEventPublisher taskEventPublisher,
            EntityManager entityManager,
            ObjectProvider<Clock> clockProvider,
            @Value("${devflow.board.tasks.max-per-column:1000}") int maxTasksPerColumn) {
        if (maxTasksPerColumn < 1) {
            throw new IllegalArgumentException("Maximum tasks per column must be positive");
        }
        this.boardRepository = boardRepository;
        this.columnRepository = columnRepository;
        this.taskRepository = taskRepository;
        this.sprintRepository = sprintRepository;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.moveExecutor = moveExecutor;
        this.linkReader = linkReader;
        this.assigneeReader = assigneeReader;
        this.auditService = auditService;
        this.realtimePublisher = realtimePublisher;
        this.metrics = metrics;
        this.automationEngine = automationEngine;
        this.taskEventPublisher = taskEventPublisher;
        this.entityManager = entityManager;
        this.clock = clockProvider.getIfAvailable(Clock::systemUTC);
        this.maxTasksPerColumn = maxTasksPerColumn;
    }

    @Transactional(timeout = 6)
    public BoardBulkActionResponse execute(UUID boardId, BoardBulkActionRequest request) {
        UUID actorId = actorProvider.requireUserId();
        String actionTag = request == null || request.action() == null
                ? "unknown"
                : request.action().name().toLowerCase(Locale.ROOT);
        try {
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            requireActive(board);
            if (request == null || request.action() == null) {
                throw BoardApiException.badRequest("INVALID_BULK_ACTION",
                        "action must be MOVE, ASSIGN, PRIORITY, or ARCHIVE.");
            }
            List<UUID> distinctTaskIds = validateTaskIds(request.taskIds());

            ColumnEntity destinationColumn = null;
            List<UUID> targetAssigneeIds = List.of();
            TaskPriority targetPriority = null;
            boolean targetArchived = true;
            switch (request.action()) {
                case MOVE -> {
                    if (request.destinationColumnId() == null) {
                        throw BoardApiException.badRequest("DESTINATION_COLUMN_REQUIRED",
                                "destinationColumnId is required for MOVE actions.");
                    }
                    destinationColumn = columnRepository.findByIdAndBoard_Id(request.destinationColumnId(), boardId)
                            .orElseThrow(BoardApiException::notFound);
                }
                case ASSIGN -> {
                    targetAssigneeIds = TaskAssigneeReader.normalizeRequestedAssignees(
                            request.assigneeIds(), request.assigneeId());
                    assigneeReader.validateWorkspaceMembers(
                            targetAssigneeIds, board.getWorkspaceId(), permissionService);
                }
                case PRIORITY -> {
                    if (request.priority() == null) {
                        throw BoardApiException.badRequest("PRIORITY_REQUIRED",
                                "priority is required for PRIORITY actions.");
                    }
                    targetPriority = TaskPriority.valueOf(request.priority().name());
                }
                case ARCHIVE -> targetArchived = request.archived() == null || request.archived();
            }

            Map<UUID, TaskEntity> tasksById = new LinkedHashMap<>();
            for (TaskEntity task : taskRepository.findByIdInAndColumn_Board_Id(distinctTaskIds, boardId)) {
                tasksById.put(task.getId(), task);
            }

            // Pre-load any referenced sprints once when bulk-restoring so unfinished tasks are never trapped in COMPLETED sprints.
            Set<UUID> completedSprintIds = Set.of();
            if (request.action() == BoardBulkActionType.ARCHIVE && !targetArchived) {
                Set<UUID> referencedSprintIds = new LinkedHashSet<>();
                for (TaskEntity task : tasksById.values()) {
                    if (task.isArchived()
                            && task.getSprintId() != null
                            && task.getColumn().getStatusCategory() != StatusCategory.DONE) {
                        referencedSprintIds.add(task.getSprintId());
                    }
                }
                if (!referencedSprintIds.isEmpty()) {
                    Set<UUID> completed = new LinkedHashSet<>();
                    for (SprintEntity sprint : sprintRepository.findAllById(referencedSprintIds)) {
                        if (boardId.equals(sprint.getBoardId()) && sprint.getStatus() == SprintStatus.COMPLETED) {
                            completed.add(sprint.getId());
                        }
                    }
                    completedSprintIds = completed;
                }
            }

            List<BulkTaskItemResult> results = new ArrayList<>(distinctTaskIds.size());
            Set<UUID> affectedColumnIds = new LinkedHashSet<>();
            Set<UUID> columnsWithGaps = new LinkedHashSet<>();
            Set<String> changedFields = new LinkedHashSet<>();
            int succeededCount = 0;
            int failedCount = 0;
            boolean anyChanged = false;
            boolean anyUnlinkedFromCompletedSprint = false;

            for (UUID taskId : distinctTaskIds) {
                TaskEntity task = tasksById.get(taskId);
                if (task == null) {
                    results.add(BulkTaskItemResult.failed(
                            taskId, "TASK_NOT_FOUND", "Task was not found on this board."));
                    failedCount++;
                    continue;
                }
                switch (request.action()) {
                    case MOVE -> {
                        if (task.isArchived()) {
                            results.add(BulkTaskItemResult.failed(
                                    taskId, "TASK_ARCHIVED", "Restore the card before moving it."));
                            failedCount++;
                            continue;
                        }
                        if (task.getColumn().getId().equals(destinationColumn.getId())) {
                            results.add(BulkTaskItemResult.succeeded(taskId));
                            succeededCount++;
                            continue;
                        }
                        UUID sourceColumnId = task.getColumn().getId();
                        try {
                            TaskMoveExecutor.MoveResult moveResult = moveExecutor.moveWithoutRealtime(
                                    task, board, destinationColumn, null,
                                    TaskStatusChangedEvent.StatusChangeCause.MANUAL, actorId, null);
                            if (moveResult.changed()) {
                                columnsWithGaps.add(sourceColumnId);
                                affectedColumnIds.addAll(moveResult.affectedColumnIds());
                                changedFields.add("columnId");
                                changedFields.add("position");
                                anyChanged = true;
                            }
                            results.add(BulkTaskItemResult.succeeded(taskId));
                            succeededCount++;
                        } catch (BoardApiException itemFailure) {
                            if ("TASK_LIMIT_REACHED".equals(itemFailure.code())) {
                                results.add(BulkTaskItemResult.failed(
                                        taskId, itemFailure.code(), itemFailure.getMessage()));
                                failedCount++;
                            } else {
                                throw itemFailure;
                            }
                        }
                    }
                    case ASSIGN -> {
                        if (task.isArchived()) {
                            results.add(BulkTaskItemResult.failed(
                                    taskId, "TASK_ARCHIVED", "Restore the card before changing it."));
                            failedCount++;
                            continue;
                        }
                        TaskAssigneeReader.SyncResult sync = assigneeReader.syncAssignees(
                                task, targetAssigneeIds, clock.instant().truncatedTo(ChronoUnit.MICROS));
                        if (sync.changed()) {
                            task.markModified(clock.instant().truncatedTo(ChronoUnit.MICROS));
                            taskRepository.flush();
                            auditService.record(actorId, "UPDATE", "TASK", taskId, board.getWorkspaceId(),
                                    List.of("assigneeId", "assigneeIds"));
                            affectedColumnIds.add(task.getColumn().getId());
                            changedFields.add("assigneeId");
                            changedFields.add("assigneeIds");
                            anyChanged = true;
                            for (UUID addedAssigneeId : sync.newlyAddedAssigneeIds()) {
                                automationEngine.onTaskAssigned(board, task, addedAssigneeId, actorId);
                                taskEventPublisher.publishAssigned(taskId, boardId, board.getWorkspaceId(),
                                        addedAssigneeId, actorId);
                            }
                        }
                        results.add(BulkTaskItemResult.succeeded(taskId));
                        succeededCount++;
                    }
                    case PRIORITY -> {
                        if (task.isArchived()) {
                            results.add(BulkTaskItemResult.failed(
                                    taskId, "TASK_ARCHIVED", "Restore the card before changing it."));
                            failedCount++;
                            continue;
                        }
                        if (task.getPriority() != targetPriority) {
                            UUID originalAssignee = task.getAssigneeId();
                            task.setPriority(targetPriority);
                            taskRepository.flush();
                            auditService.record(actorId, "UPDATE", "TASK", taskId, board.getWorkspaceId(),
                                    List.of("priority"));
                            affectedColumnIds.add(task.getColumn().getId());
                            changedFields.add("priority");
                            anyChanged = true;
                            automationEngine.onTaskPriorityChanged(board, task, task.getPriority(), actorId);
                            if (!Objects.equals(originalAssignee, task.getAssigneeId())) {
                                taskEventPublisher.publishAssigned(taskId, boardId, board.getWorkspaceId(),
                                        task.getAssigneeId(), actorId);
                            }
                        }
                        results.add(BulkTaskItemResult.succeeded(taskId));
                        succeededCount++;
                    }
                    case ARCHIVE -> {
                        if (task.isArchived() == targetArchived) {
                            results.add(BulkTaskItemResult.succeeded(taskId));
                            succeededCount++;
                            continue;
                        }
                        UUID columnId = task.getColumn().getId();
                        List<TaskEntity> active =
                                taskRepository.findByColumn_IdAndArchivedFalseOrderByPositionAscIdAsc(columnId);
                        boolean unlinkedFromCompletedSprint = false;
                        if (targetArchived) {
                            task.archive(clock.instant().truncatedTo(ChronoUnit.MICROS), actorId);
                            active.remove(task);
                        } else {
                            if (active.size() >= maxTasksPerColumn) {
                                results.add(BulkTaskItemResult.failed(
                                        taskId, "TASK_LIMIT_REACHED", "The destination column is full."));
                                failedCount++;
                                continue;
                            }
                            boolean unlinkCompletedSprint = task.getSprintId() != null
                                    && task.getColumn().getStatusCategory() != StatusCategory.DONE
                                    && completedSprintIds.contains(task.getSprintId());
                            boolean needsBacklogRank = unlinkCompletedSprint
                                    || (task.getSprintId() == null && LexoRankUtil.needsRebalance(task.getBacklogRank()));
                            String restoredBacklogRank = needsBacklogRank ? nextTailBacklogRank(boardId) : null;
                            task.restore();
                            if (unlinkCompletedSprint) {
                                task.setSprintId(null);
                                task.setBacklogRank(restoredBacklogRank);
                                unlinkedFromCompletedSprint = true;
                                anyUnlinkedFromCompletedSprint = true;
                            } else if (restoredBacklogRank != null) {
                                task.setBacklogRank(restoredBacklogRank);
                            }
                            active.add(task);
                        }
                        normalizePositions(active);
                        taskRepository.flush();
                        affectedColumnIds.add(columnId);
                        affectedColumnIds.addAll(linkReader.activeDependentColumnIds(taskId));
                        changedFields.add("archived");
                        changedFields.add("position");
                        if (unlinkedFromCompletedSprint) {
                            changedFields.add("sprintId");
                            changedFields.add("backlogRank");
                        }
                        List<String> auditFields = unlinkedFromCompletedSprint
                                ? List.of("archived", "position", "sprintId", "backlogRank")
                                : List.of("archived", "position");
                        auditService.record(actorId, targetArchived ? "ARCHIVE" : "RESTORE", "TASK", taskId,
                                board.getWorkspaceId(), auditFields);
                        anyChanged = true;
                        results.add(BulkTaskItemResult.succeeded(taskId));
                        succeededCount++;
                    }
                }
            }

            for (UUID columnId : columnsWithGaps) {
                normalizePositions(taskRepository.findByColumn_IdAndArchivedFalseOrderByPositionAscIdAsc(columnId));
            }

            if (anyChanged) {
                List<BoardRefreshTarget> refreshTargets = anyUnlinkedFromCompletedSprint
                        ? List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL,
                                BoardRefreshTarget.ARCHIVE_DRAWER, BoardRefreshTarget.SPRINTS,
                                BoardRefreshTarget.BACKLOG)
                        : List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL,
                                BoardRefreshTarget.ARCHIVE_DRAWER);
                realtimePublisher.publish(boardId, BoardMutationType.BOARD_BULK_MUTATED,
                        new BoardMutationData(
                                null,
                                null,
                                null,
                                request.action() == BoardBulkActionType.MOVE ? destinationColumn.getId() : null,
                                null,
                                null,
                                List.copyOf(affectedColumnIds),
                                List.copyOf(changedFields),
                                refreshTargets),
                        actorId);
            }

            String outcome = failedCount == 0 ? "success" : (succeededCount > 0 ? "partial" : "failed");
            metrics.recordBulkActionAfterCommit(actionTag, outcome, succeededCount, failedCount);
            log.info("Board bulk action finished correlationId={} boardId={} action={} total={} succeeded={} failed={}",
                    BoardRequestContext.correlationId(), boardId, actionTag,
                    results.size(), succeededCount, failedCount);
            return new BoardBulkActionResponse(
                    boardId, request.action(), results.size(), succeededCount, failedCount, results);
        } catch (BoardApiException exception) {
            metrics.recordBulkAction(actionTag, "rejected");
            throw exception;
        }
    }

    private BoardEntity lockAccessibleBoard(UUID boardId, UUID actorId) {
        UUID workspaceId = boardRepository.findWorkspaceIdByBoardId(boardId)
                .orElseThrow(BoardApiException::notFound);
        if (!permissionService.isMember(actorId, workspaceId)) {
            throw BoardApiException.notFound();
        }
        BoardEntity board = boardRepository.findByIdForUpdate(boardId).orElseThrow(BoardApiException::notFound);
        entityManager.refresh(board);
        if (!permissionService.isMember(actorId, board.getWorkspaceId())) {
            throw BoardApiException.notFound();
        }
        return board;
    }

    private static void requireActive(BoardEntity board) {
        if (board.isArchived()) {
            throw BoardApiException.boardArchived();
        }
    }

    private static List<UUID> validateTaskIds(List<UUID> rawTaskIds) {
        if (rawTaskIds == null || rawTaskIds.isEmpty()) {
            throw BoardApiException.badRequest("INVALID_TASK_IDS",
                    "taskIds must contain between 1 and 50 task IDs.");
        }
        if (rawTaskIds.size() > MAX_BULK_TASKS) {
            throw BoardApiException.badRequest("BULK_LIMIT_EXCEEDED",
                    "A bulk action may target at most 50 tasks per request.");
        }
        LinkedHashSet<UUID> deduplicated = new LinkedHashSet<>(rawTaskIds.size());
        for (UUID id : rawTaskIds) {
            if (id == null) {
                throw BoardApiException.badRequest("INVALID_TASK_IDS",
                        "taskIds must not contain null entries.");
            }
            deduplicated.add(id);
        }
        return new ArrayList<>(deduplicated);
    }

    private String nextTailBacklogRank(UUID boardId) {
        String maxRank = taskRepository.findMaxActiveBacklogRankByBoardId(boardId).orElse(null);
        var candidate = LexoRankUtil.tryBetween(maxRank, null);
        if (candidate.isPresent()) {
            return candidate.get();
        }
        List<TaskEntity> backlog = taskRepository.findActiveBacklogByBoardId(boardId);
        List<String> fresh = LexoRankUtil.generateInitialRanks(backlog.size() + 1);
        for (int i = 0; i < backlog.size(); i++) {
            backlog.get(i).setBacklogRank(fresh.get(i));
        }
        return fresh.get(backlog.size());
    }

    private static void normalizePositions(List<TaskEntity> tasks) {
        for (int index = 0; index < tasks.size(); index++) {
            tasks.get(index).setPosition(index);
        }
    }
}
