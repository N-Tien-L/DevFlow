package io.devflow.board.internal;

import io.devflow.board.api.ArchivedTaskPageResponse;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.BoardMutationData;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.api.BoardRefreshTarget;
import io.devflow.board.api.CreateTaskRequest;
import io.devflow.board.api.MoveTaskRequest;
import io.devflow.board.api.TaskIssueType;
import io.devflow.board.api.TaskListItem;
import io.devflow.board.api.TaskLabelResponse;
import io.devflow.board.api.TaskMoveResponse;
import io.devflow.board.api.TaskPageResponse;
import io.devflow.board.api.TaskResponse;
import io.devflow.board.api.UpdateTaskRequest;
import io.devflow.board.internal.dto.PatchTaskEstimationRequest;
import io.devflow.board.internal.dto.PatchTaskScheduleRequest;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.ColumnEntity;
import io.devflow.board.internal.entity.SprintStatus;
import io.devflow.board.internal.entity.StatusCategory;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.entity.TaskStatusTransitionEntity;
import io.devflow.board.internal.repository.BoardAutomationExecutionRepository;
import io.devflow.board.internal.repository.BoardRecurringTaskRunRepository;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import io.devflow.board.internal.repository.SprintRepository;
import io.devflow.board.internal.repository.TaskAssigneeRepository;
import io.devflow.board.internal.repository.TaskChecklistItemRepository;
import io.devflow.board.internal.repository.TaskCommentReactionRepository;
import io.devflow.board.internal.repository.TaskCustomFieldValueRepository;
import io.devflow.board.internal.repository.TaskLinkRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.board.internal.repository.TaskStatusTransitionRepository;
import io.devflow.board.internal.repository.TaskWatcherRepository;
import io.devflow.common.event.TaskStatusChangedEvent;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Task lifecycle and ordering rules; all writes use the Board lock protocol from T-012. */
@Service
public class TaskManagementService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_ARCHIVE_OFFSET = 10_000;
    private static final int MAX_TITLE_CODE_POINTS = 255;
    private static final int MAX_DESCRIPTION_CODE_POINTS = 10_000;
    private static final Set<Integer> ALLOWED_STORY_POINTS = Set.of(1, 2, 3, 5, 8, 13, 21);

    private final TaskRepository taskRepository;
    private final ColumnRepository columnRepository;
    private final BoardRepository boardRepository;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardAuditService auditService;
    private final TaskEventPublisher taskEventPublisher;
    private final BoardRealtimePublisher realtimePublisher;
    private final BoardTaskMutationMetrics mutationMetrics;
    private final TaskReferenceLifecycle taskReferences;
    private final TaskMoveExecutor moveExecutor;
    private final TaskLabelReader labelReader;
    private final TaskAssigneeReader assigneeReader;
    private final TaskAssigneeRepository assigneeRepository;
    private final TaskLinkReader linkReader;
    private final TaskLinkRepository linkRepository;
    private final TaskChecklistReader checklistReader;
    private final TaskChecklistItemRepository checklistItemRepository;
    private final TaskCommentReactionRepository commentReactionRepository;
    private final TaskCustomFieldValueRepository customFieldValueRepository;
    private final TaskWatcherRepository watcherRepository;
    private final TaskAttachmentReader attachmentReader;
    private final AttachmentDeletionWorker attachmentDeletionWorker;
    private final TaskStatusTransitionRepository transitionRepository;
    private final SprintRepository sprintRepository;
    private final BoardAutomationExecutionRepository automationExecutionRepository;
    private final BoardRecurringTaskRunRepository recurringTaskRunRepository;
    private final BoardAutomationEngine automationEngine;
    private final EntityManager entityManager;
    private final int maxTasksPerColumn;
    private final Clock clock;

    public TaskManagementService(
            TaskRepository taskRepository,
            ColumnRepository columnRepository,
            BoardRepository boardRepository,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardAuditService auditService,
            TaskEventPublisher taskEventPublisher,
            BoardRealtimePublisher realtimePublisher,
            BoardTaskMutationMetrics mutationMetrics,
            @Nullable TaskReferenceLifecycle taskReferences,
            TaskMoveExecutor moveExecutor,
            TaskLabelReader labelReader,
            TaskAssigneeReader assigneeReader,
            TaskAssigneeRepository assigneeRepository,
            TaskLinkReader linkReader,
            TaskLinkRepository linkRepository,
            TaskChecklistReader checklistReader,
            TaskChecklistItemRepository checklistItemRepository,
            TaskCommentReactionRepository commentReactionRepository,
            TaskCustomFieldValueRepository customFieldValueRepository,
            TaskWatcherRepository watcherRepository,
            TaskAttachmentReader attachmentReader,
            @Nullable AttachmentDeletionWorker attachmentDeletionWorker,
            TaskStatusTransitionRepository transitionRepository,
            SprintRepository sprintRepository,
            BoardAutomationExecutionRepository automationExecutionRepository,
            BoardRecurringTaskRunRepository recurringTaskRunRepository,
            @Nullable BoardAutomationEngine automationEngine,
            EntityManager entityManager,
            ObjectProvider<Clock> clockProvider,
            @Value("${devflow.board.tasks.max-per-column:1000}") int maxTasksPerColumn) {
        if (maxTasksPerColumn < 1) {
            throw new IllegalArgumentException("Maximum tasks per column must be positive");
        }
        this.taskReferences = taskReferences;
        this.moveExecutor = moveExecutor;
        this.labelReader = labelReader;
        this.assigneeReader = assigneeReader;
        this.assigneeRepository = assigneeRepository;
        this.linkReader = linkReader;
        this.linkRepository = linkRepository;
        this.checklistReader = checklistReader;
        this.checklistItemRepository = checklistItemRepository;
        this.commentReactionRepository = commentReactionRepository;
        this.customFieldValueRepository = customFieldValueRepository;
        this.watcherRepository = watcherRepository;
        this.attachmentReader = attachmentReader;
        this.attachmentDeletionWorker = attachmentDeletionWorker;
        this.transitionRepository = transitionRepository;
        this.sprintRepository = sprintRepository;
        this.automationExecutionRepository = automationExecutionRepository;
        this.recurringTaskRunRepository = recurringTaskRunRepository;
        this.automationEngine = automationEngine;
        this.entityManager = entityManager;
        this.taskRepository = taskRepository;
        this.columnRepository = columnRepository;
        this.boardRepository = boardRepository;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.taskEventPublisher = taskEventPublisher;
        this.realtimePublisher = realtimePublisher;
        this.mutationMetrics = mutationMetrics;
        this.maxTasksPerColumn = maxTasksPerColumn;
        this.clock = clockProvider.getIfAvailable(Clock::systemUTC);
    }

    @Transactional
    public TaskResponse createTask(UUID columnId, CreateTaskRequest request) {
        UUID actorId = actorProvider.requireUserId();
        UUID boardId = columnRepository.findBoardIdByColumnId(columnId)
                .orElseThrow(BoardApiException::notFound);
        BoardEntity board = lockAccessibleBoard(boardId, actorId);
        requireActive(board);
        ColumnEntity column = columnRepository.findByIdAndBoard_Id(columnId, boardId)
                .orElseThrow(BoardApiException::notFound);
        if (request == null) {
            throw BoardApiException.badRequest("INVALID_REQUEST", "Task data is required.");
        }

        String title = cleanRequired(request.getTitle(), MAX_TITLE_CODE_POINTS, "title");
        String description = cleanDescription(request.getDescription());
        if (request.isPriorityProvided() && request.getPriority() == null) {
            throw BoardApiException.badRequest("PRIORITY_REQUIRED", "priority cannot be null.");
        }
        if (request.isIssueTypeProvided() && request.getIssueType() == null) {
            throw BoardApiException.badRequest("ISSUE_TYPE_REQUIRED", "issueType cannot be null.");
        }
        io.devflow.board.internal.entity.TaskPriority priority = request.getPriority() == null
                ? io.devflow.board.internal.entity.TaskPriority.MEDIUM
                : toEntityPriority(request.getPriority());
        io.devflow.board.internal.entity.TaskIssueType issueType = request.getIssueType() == null
                ? io.devflow.board.internal.entity.TaskIssueType.TASK
                : toEntityIssueType(request.getIssueType());
        Integer storyPoints = validateStoryPoints(request.getStoryPoints());
        List<UUID> assigneeIds = TaskAssigneeReader.normalizeRequestedAssignees(
                request.getAssigneeIds(), request.getAssigneeId());
        assigneeReader.validateWorkspaceMembers(assigneeIds, board.getWorkspaceId(), permissionService);
        UUID primaryAssigneeId = assigneeIds.isEmpty() ? null : assigneeIds.get(0);
        Instant startDate = normalizeScheduleInstant(request.getStartDate(), "startDate");
        Instant dueDate = normalizeScheduleInstant(request.getDueDate(), "dueDate");
        validateScheduleRange(startDate, dueDate);

        List<TaskEntity> tasks = taskRepository.findByColumn_IdAndArchivedFalseOrderByPositionAscIdAsc(columnId);
        requireCapacity(tasks.size());
        normalizePositions(tasks);
        String nextBacklogRank = nextTailBacklogRank(boardId);

        TaskEntity task = new TaskEntity(column, title, tasks.size());
        task.setDescription(description);
        task.setPriority(priority);
        task.setIssueType(issueType);
        task.setStoryPoints(storyPoints);
        task.setAssigneeId(primaryAssigneeId);
        task.setStartDate(startDate);
        task.setDueDate(dueDate);
        task.setBacklogRank(nextBacklogRank);
        task = taskRepository.saveAndFlush(task);
        Instant initialOccurredAt = task.getCreatedAt() != null
                ? task.getCreatedAt()
                : clock.instant().truncatedTo(ChronoUnit.MICROS);
        assigneeReader.writeInitialAssignees(task.getId(), assigneeIds, initialOccurredAt);
        transitionRepository.save(new TaskStatusTransitionEntity(
                board.getId(), task.getId(), null, column.getStatusCategory(), initialOccurredAt));
        List<String> changedFields = new ArrayList<>(List.of("title", "priority", "position", "columnId"));
        if (description != null) {
            changedFields.add("description");
        }
        if (!assigneeIds.isEmpty()) {
            changedFields.add("assigneeId");
            changedFields.add("assigneeIds");
        }
        if (startDate != null) {
            changedFields.add("startDate");
        }
        if (dueDate != null) {
            changedFields.add("dueDate");
        }
        if (request.isIssueTypeProvided()) {
            changedFields.add("issueType");
        }
        if (storyPoints != null) {
            changedFields.add("storyPoints");
        }
        auditService.record(actorId, "CREATE", "TASK", task.getId(), board.getWorkspaceId(), changedFields);
        taskEventPublisher.publishCreated(
                task.getId(), board.getId(), board.getWorkspaceId(), column.getId(), task.getDescription(), actorId);
        taskEventPublisher.publishInitialAssignments(task.getId(), board.getId(), board.getWorkspaceId(), assigneeIds, actorId);
        realtimePublisher.publish(board.getId(), BoardMutationType.CARD_CREATED,
                new BoardMutationData(task.getId(), column.getId(), null, null, null, task.getPosition(),
                        List.of(column.getId()), changedFields, List.of(BoardRefreshTarget.TASK_LISTS)), actorId);
        if (automationEngine != null) {
            automationEngine.onTaskCreated(board, task, actorId);
        }
        return toResponse(task, board, labelReader.labelsForTask(task.getId()), 0,
                checklistReader.progressForTask(task.getId()), 0, assigneeIds);
    }

    @Transactional(readOnly = true)
    public TaskPageResponse listTasks(UUID columnId, int page, int size) {
        UUID actorId = actorProvider.requireUserId();
        validatePage(page, size);
        UUID boardId = columnRepository.findBoardIdByColumnId(columnId)
                .orElseThrow(BoardApiException::notFound);
        BoardEntity board = boardRepository.findById(boardId).orElseThrow(BoardApiException::notFound);
        requireMember(actorId, board.getWorkspaceId());
        columnRepository.findByIdAndBoard_Id(columnId, boardId).orElseThrow(BoardApiException::notFound);

        Page<TaskEntity> results = taskRepository.findAllByColumn_IdAndArchivedFalse(
                columnId,
                PageRequest.of(page, size, Sort.by(Sort.Order.asc("position"), Sort.Order.asc("id"))));
        List<TaskEntity> tasks = results.getContent();
        List<UUID> taskIds = tasks.stream().map(TaskEntity::getId).toList();
        Map<UUID, List<TaskLabelResponse>> labelsByTask = labelReader.labelsByTaskIds(taskIds);
        Map<UUID, List<UUID>> assigneesByTask = assigneeReader.assigneeIdsByTaskIds(taskIds);
        Map<UUID, Integer> blockedByCountByTask = linkReader.blockedByCountByTaskIds(taskIds);
        Map<UUID, TaskChecklistReader.Progress> checklistByTask = checklistReader.progressByTaskIds(taskIds);
        Map<UUID, Integer> attachmentCountsByTask = attachmentReader.countsByTaskIds(taskIds);
        return new TaskPageResponse(
                tasks.stream().map(task -> toListItem(task,
                        labelsByTask.getOrDefault(task.getId(), List.of()),
                        blockedByCountByTask.getOrDefault(task.getId(), 0),
                        checklistByTask.getOrDefault(task.getId(), TaskChecklistReader.Progress.ZERO),
                        attachmentCountsByTask.getOrDefault(task.getId(), 0),
                        TaskAssigneeReader.resolveWithFallback(task.getId(), task.getAssigneeId(), assigneesByTask))).toList(),
                results.getNumber(), results.getSize(), results.getTotalElements(), results.getTotalPages());
    }

    @Transactional(readOnly = true)
    public TaskResponse getTask(UUID taskId) {
        UUID actorId = actorProvider.requireUserId();
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        BoardEntity board = task.getColumn().getBoard();
        requireMember(actorId, board.getWorkspaceId());
        return toResponse(task, board, labelReader.labelsForTask(taskId),
                linkReader.blockedByCountForTask(taskId), checklistReader.progressForTask(taskId),
                attachmentReader.countForTask(taskId), assigneeReader.assigneeIdsForTask(taskId, task.getAssigneeId()));
    }

    @Transactional(readOnly = true, timeout = 4)
    public ArchivedTaskPageResponse listArchived(UUID boardId, int page, int size) {
        UUID actorId = actorProvider.requireUserId();
        BoardEntity board = boardRepository.findById(boardId).orElseThrow(BoardApiException::notFound);
        requireMember(actorId, board.getWorkspaceId());
        validatePage(page, size);
        if ((long) page * size > MAX_ARCHIVE_OFFSET) {
            throw BoardApiException.badRequest("INVALID_PAGE", "The requested archive page is outside the supported range.");
        }
        Page<TaskEntity> result = taskRepository.findArchivedByBoardId(boardId, PageRequest.of(page, size));
        var items = result.getContent().stream().map(task -> new ArchivedTaskPageResponse.Item(
                task.getId(), task.getTaskKey(), task.getColumn().getId(), task.getTitle(),
                task.getArchivedAt(), task.getVersion())).toList();
        return new ArchivedTaskPageResponse(items, page, size, result.getTotalElements(), result.getTotalPages(),
                !board.isArchived());
    }

    @Transactional(timeout = 6)
    public TaskResponse setArchived(UUID taskId, String ifMatch, boolean archived) {
        UUID actorId = actorProvider.requireUserId();
        UUID boardId = taskRepository.findBoardIdByTaskId(taskId).orElseThrow(BoardApiException::notFound);
        BoardEntity board = lockAccessibleBoard(boardId, actorId);
        TaskEntity task = taskRepository.findByIdAndColumn_Board_Id(taskId, boardId)
                .orElseThrow(BoardApiException::notFound);
        requireActive(board);
        long expectedVersion = BoardEntityTag.require(ifMatch, "task", taskId);
        var operation = archived ? BoardTaskMutationMetrics.Operation.ARCHIVE : BoardTaskMutationMetrics.Operation.RESTORE;
        if (task.isArchived() == archived) {
            mutationMetrics.afterCommit(operation, BoardTaskMutationMetrics.Outcome.NO_OP);
            return toResponse(task, board, labelReader.labelsForTask(taskId),
                    linkReader.blockedByCountForTask(taskId), checklistReader.progressForTask(taskId),
                    attachmentReader.countForTask(taskId), assigneeReader.assigneeIdsForTask(taskId, task.getAssigneeId()));
        }
        if (task.getVersion() != expectedVersion) {
            throw BoardApiException.preconditionFailed();
        }

        UUID columnId = task.getColumn().getId();
        List<TaskEntity> active = taskRepository.findByColumn_IdAndArchivedFalseOrderByPositionAscIdAsc(columnId);
        Integer previous = null;
        Integer next = null;
        boolean unlinkedFromCompletedSprint = false;
        if (archived) {
            previous = task.getPosition();
            task.archive(clock.instant().truncatedTo(ChronoUnit.MICROS), actorId);
            active.remove(task);
        } else {
            requireCapacity(active.size());
            boolean unlinkCompletedSprint = task.getSprintId() != null
                    && task.getColumn().getStatusCategory() != StatusCategory.DONE
                    && sprintRepository.findByIdAndBoardId(task.getSprintId(), boardId)
                            .map(sprint -> sprint.getStatus() == SprintStatus.COMPLETED)
                            .orElse(false);
            boolean needsBacklogRank = unlinkCompletedSprint
                    || (task.getSprintId() == null && LexoRankUtil.needsRebalance(task.getBacklogRank()));
            String restoredBacklogRank = needsBacklogRank ? nextTailBacklogRank(boardId) : null;
            task.restore();
            if (unlinkCompletedSprint) {
                task.setSprintId(null);
                task.setBacklogRank(restoredBacklogRank);
                unlinkedFromCompletedSprint = true;
            } else if (restoredBacklogRank != null) {
                task.setBacklogRank(restoredBacklogRank);
            }
            active.add(task);
            next = active.size() - 1;
        }
        normalizePositions(active);
        taskRepository.flush();
        Set<UUID> affectedColumns = new LinkedHashSet<>();
        affectedColumns.add(columnId);
        affectedColumns.addAll(linkReader.activeDependentColumnIds(taskId));
        List<String> changedFields = unlinkedFromCompletedSprint
                ? List.of("archived", "position", "sprintId", "backlogRank")
                : List.of("archived", "position");
        List<BoardRefreshTarget> refreshTargets = unlinkedFromCompletedSprint
                ? List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL,
                        BoardRefreshTarget.ARCHIVE_DRAWER, BoardRefreshTarget.SPRINTS, BoardRefreshTarget.BACKLOG)
                : List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL,
                        BoardRefreshTarget.ARCHIVE_DRAWER);
        auditService.record(actorId, archived ? "ARCHIVE" : "RESTORE", "TASK", taskId,
                board.getWorkspaceId(), changedFields);
        realtimePublisher.publish(boardId, archived ? BoardMutationType.CARD_ARCHIVED : BoardMutationType.CARD_RESTORED,
                new BoardMutationData(taskId, columnId, null, null, previous, next, List.copyOf(affectedColumns),
                        changedFields, refreshTargets), actorId);
        mutationMetrics.afterCommit(operation, BoardTaskMutationMetrics.Outcome.CHANGED);
        return toResponse(task, board, labelReader.labelsForTask(taskId),
                linkReader.blockedByCountForTask(taskId), checklistReader.progressForTask(taskId),
                attachmentReader.countForTask(taskId), assigneeReader.assigneeIdsForTask(taskId, task.getAssigneeId()));
    }

    @Transactional
    public TaskResponse replaceTask(UUID taskId, UpdateTaskRequest request, long expectedVersion) {
        UUID actorId = actorProvider.requireUserId();
        UUID boardId = taskRepository.findBoardIdByTaskId(taskId).orElseThrow(BoardApiException::notFound);
        BoardEntity board = lockAccessibleBoard(boardId, actorId);
        requireActive(board);
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        if (!task.getColumn().getBoard().getId().equals(boardId)) {
            throw BoardApiException.notFound();
        }
        requireActiveTask(task);
        if (task.getVersion() != expectedVersion) {
            throw BoardApiException.preconditionFailed();
        }
        if (request == null || request.title() == null || request.priority() == null) {
            throw BoardApiException.badRequest("REQUIRED_FIELDS_MISSING", "title and priority are required.");
        }

        String title = cleanRequired(request.title(), MAX_TITLE_CODE_POINTS, "title");
        String description = cleanDescription(request.description());
        io.devflow.board.internal.entity.TaskPriority priority = toEntityPriority(request.priority());
        List<UUID> requestedAssigneeIds = TaskAssigneeReader.normalizeRequestedAssignees(
                request.assigneeIds(), request.assigneeId());
        List<UUID> currentAssigneeIds = assigneeReader.assigneeIdsForTask(taskId, task.getAssigneeId());
        if (!currentAssigneeIds.equals(requestedAssigneeIds)) {
            assigneeReader.validateWorkspaceMembers(requestedAssigneeIds, board.getWorkspaceId(), permissionService);
        }
        Instant startDate = request.hasStartDate()
                ? normalizeScheduleInstant(request.startDate(), "startDate")
                : task.getStartDate();
        Instant dueDate = normalizeScheduleInstant(request.dueDate(), "dueDate");
        validateScheduleRange(startDate, dueDate);
        io.devflow.board.internal.entity.TaskIssueType issueType = task.getIssueType();
        if (request.hasIssueType()) {
            if (request.issueType() == null) {
                throw BoardApiException.badRequest("ISSUE_TYPE_REQUIRED", "issueType cannot be null.");
            }
            issueType = toEntityIssueType(request.issueType());
        }
        Integer storyPoints = task.getStoryPoints();
        if (request.hasStoryPoints()) {
            storyPoints = validateStoryPoints(request.storyPoints());
        }

        List<String> changedFields = new ArrayList<>();
        // Sync task_assignees before mutating TaskEntity so delete/insert flushes do not double-bump @Version.
        TaskAssigneeReader.SyncResult assigneeSync = assigneeReader.syncAssignees(
                task, requestedAssigneeIds, clock.instant().truncatedTo(ChronoUnit.MICROS));
        if (assigneeSync.changed()) {
            changedFields.add("assigneeId");
            changedFields.add("assigneeIds");
            // Ensure optimistic-lock version / ETag advances on flush even when primary assigneeId[0] is unchanged.
            task.markModified(clock.instant().truncatedTo(ChronoUnit.MICROS));
        }
        if (!Objects.equals(task.getTitle(), title)) {
            task.setTitle(title);
            changedFields.add("title");
        }
        if (!Objects.equals(task.getDescription(), description)) {
            task.setDescription(description);
            changedFields.add("description");
        }
        if (task.getPriority() != priority) {
            task.setPriority(priority);
            changedFields.add("priority");
        }
        if (!Objects.equals(task.getStartDate(), startDate)) {
            task.setStartDate(startDate);
            changedFields.add("startDate");
        }
        if (!Objects.equals(task.getDueDate(), dueDate)) {
            task.setDueDate(dueDate);
            changedFields.add("dueDate");
        }
        if (task.getIssueType() != issueType) {
            task.setIssueType(issueType);
            changedFields.add("issueType");
        }
        if (!Objects.equals(task.getStoryPoints(), storyPoints)) {
            task.setStoryPoints(storyPoints);
            changedFields.add("storyPoints");
        }
        if (!changedFields.isEmpty()) {
            taskRepository.flush();
            auditService.record(actorId, "UPDATE", "TASK", taskId, board.getWorkspaceId(), changedFields);
            UUID columnId = task.getColumn().getId();
            realtimePublisher.publish(board.getId(), BoardMutationType.CARD_UPDATED,
                    new BoardMutationData(taskId, columnId, null, null, null, task.getPosition(),
                            List.of(columnId), changedFields,
                            List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL)), actorId);
            runUpdateAutomation(board, task, actorId, changedFields, assigneeSync);
            for (UUID addedAssigneeId : assigneeSync.newlyAddedAssigneeIds()) {
                taskEventPublisher.publishAssigned(taskId, boardId, board.getWorkspaceId(), addedAssigneeId, actorId);
            }
            // If automation assigned an additional user not in the requested set, notify them too.
            UUID postAutomationPrimary = task.getAssigneeId();
            if (postAutomationPrimary != null
                    && !assigneeSync.previousAssigneeIds().contains(postAutomationPrimary)
                    && !assigneeSync.newlyAddedAssigneeIds().contains(postAutomationPrimary)) {
                taskEventPublisher.publishAssigned(
                        taskId, boardId, board.getWorkspaceId(), postAutomationPrimary, actorId);
            }
        }
        return toResponse(task, board, labelReader.labelsForTask(taskId),
                linkReader.blockedByCountForTask(taskId), checklistReader.progressForTask(taskId),
                attachmentReader.countForTask(taskId), assigneeReader.assigneeIdsForTask(taskId, task.getAssigneeId()));
    }

    private void runUpdateAutomation(BoardEntity board, TaskEntity task, UUID actorId, List<String> changedFields,
            TaskAssigneeReader.SyncResult assigneeSync) {
        if (automationEngine == null) return;
        UUID updatedPrimaryAssigneeId = task.getAssigneeId();
        BoardAutomationEngine.AutomationChainContext automationContext = automationEngine.newChainContext();
        if (changedFields.contains("priority")) {
            automationEngine.onTaskPriorityChanged(board, task, task.getPriority(), actorId, automationContext);
        }
        if (assigneeSync.changed()
                && updatedPrimaryAssigneeId != null
                && Objects.equals(task.getAssigneeId(), updatedPrimaryAssigneeId)) {
            for (UUID addedAssigneeId : assigneeSync.newlyAddedAssigneeIds()) {
                automationEngine.onTaskAssigned(board, task, addedAssigneeId, actorId, automationContext);
            }
        }
    }

    @Transactional(timeout = 6)
    public TaskResponse patchTaskEstimation(UUID taskId, PatchTaskEstimationRequest request, String ifMatch) {
        UUID actorId = actorProvider.requireUserId();
        UUID boardId = taskRepository.findBoardIdByTaskId(taskId).orElseThrow(BoardApiException::notFound);
        BoardEntity board = lockAccessibleBoard(boardId, actorId);
        requireActive(board);
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        if (!task.getColumn().getBoard().getId().equals(boardId)) {
            throw BoardApiException.notFound();
        }
        requireActiveTask(task);
        long expectedVersion = BoardEntityTag.require(ifMatch, "task", taskId);
        if (task.getVersion() != expectedVersion) {
            throw BoardApiException.preconditionFailed();
        }
        if (request == null) {
            throw BoardApiException.badRequest("INVALID_REQUEST", "Estimation data is required.");
        }
        if (!request.unknownFields().isEmpty()) {
            throw BoardApiException.badRequest("UNKNOWN_FIELDS", "The request contains unsupported fields.");
        }
        if (request.suppliedFields().isEmpty()) {
            throw BoardApiException.badRequest("EMPTY_PATCH", "At least one supported field is required.");
        }

        List<String> changedFields = new ArrayList<>();
        if (request.hasIssueType()) {
            if (request.issueType() == null) {
                throw BoardApiException.badRequest("ISSUE_TYPE_REQUIRED", "issueType cannot be null.");
            }
            io.devflow.board.internal.entity.TaskIssueType nextType = toEntityIssueType(request.issueType());
            if (task.getIssueType() != nextType) {
                task.setIssueType(nextType);
                changedFields.add("issueType");
            }
        }
        if (request.hasStoryPoints()) {
            if (request.isInvalidStoryPoints()) {
                throw BoardApiException.badRequest(
                        "INVALID_STORY_POINTS",
                        "storyPoints must be one of 1, 2, 3, 5, 8, 13, 21, or null.");
            }
            Integer nextPoints = validateStoryPoints(request.storyPoints());
            if (!Objects.equals(task.getStoryPoints(), nextPoints)) {
                task.setStoryPoints(nextPoints);
                changedFields.add("storyPoints");
            }
        }
        if (!changedFields.isEmpty()) {
            taskRepository.flush();
            auditService.record(actorId, "UPDATE", "TASK", taskId, board.getWorkspaceId(), changedFields);
            UUID columnId = task.getColumn().getId();
            realtimePublisher.publish(board.getId(), BoardMutationType.CARD_UPDATED,
                    new BoardMutationData(taskId, columnId, null, null, null, task.getPosition(),
                            List.of(columnId), changedFields,
                            List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL)), actorId);
        }
        return toResponse(task, board, labelReader.labelsForTask(taskId),
                linkReader.blockedByCountForTask(taskId), checklistReader.progressForTask(taskId),
                attachmentReader.countForTask(taskId), assigneeReader.assigneeIdsForTask(taskId, task.getAssigneeId()));
    }

    @Transactional(timeout = 6)
    public TaskResponse patchTaskSchedule(UUID taskId, PatchTaskScheduleRequest request, String ifMatch) {
        UUID actorId = actorProvider.requireUserId();
        UUID boardId = taskRepository.findBoardIdByTaskId(taskId).orElseThrow(BoardApiException::notFound);
        BoardEntity board = lockAccessibleBoard(boardId, actorId);
        requireActive(board);
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        if (!task.getColumn().getBoard().getId().equals(boardId)) {
            throw BoardApiException.notFound();
        }
        requireActiveTask(task);
        long expectedVersion = BoardEntityTag.require(ifMatch, "task", taskId);
        if (task.getVersion() != expectedVersion) {
            throw BoardApiException.preconditionFailed();
        }
        if (request == null) {
            throw BoardApiException.badRequest("INVALID_REQUEST", "Schedule data is required.");
        }
        if (!request.unknownFields().isEmpty()) {
            throw BoardApiException.badRequest("UNKNOWN_FIELDS", "The request contains unsupported fields.");
        }
        if (request.suppliedFields().isEmpty()) {
            throw BoardApiException.badRequest("EMPTY_PATCH", "At least one supported field is required.");
        }

        Instant nextStart = request.isStartDatePresent()
                ? normalizeScheduleInstant(request.startDate(), "startDate")
                : task.getStartDate();
        Instant nextDue = request.isDueDatePresent()
                ? normalizeScheduleInstant(request.dueDate(), "dueDate")
                : task.getDueDate();
        validateScheduleRange(nextStart, nextDue);

        List<String> changedFields = new ArrayList<>();
        if (!Objects.equals(task.getStartDate(), nextStart)) {
            task.setStartDate(nextStart);
            changedFields.add("startDate");
        }
        if (!Objects.equals(task.getDueDate(), nextDue)) {
            task.setDueDate(nextDue);
            changedFields.add("dueDate");
        }
        if (!changedFields.isEmpty()) {
            taskRepository.flush();
            auditService.record(actorId, "UPDATE", "TASK", taskId, board.getWorkspaceId(), changedFields);
            UUID columnId = task.getColumn().getId();
            realtimePublisher.publish(board.getId(), BoardMutationType.CARD_UPDATED,
                    new BoardMutationData(taskId, columnId, null, null, null, task.getPosition(),
                            List.of(columnId), changedFields,
                            List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL)), actorId);
        }
        return toResponse(task, board, labelReader.labelsForTask(taskId),
                linkReader.blockedByCountForTask(taskId), checklistReader.progressForTask(taskId),
                attachmentReader.countForTask(taskId), assigneeReader.assigneeIdsForTask(taskId, task.getAssigneeId()));
    }

    @Transactional
    public void deleteTask(UUID taskId) {
        if (attachmentDeletionWorker == null || taskReferences == null) throw BoardApiException.notFound();
        UUID actorId = actorProvider.requireUserId();
        UUID boardId = taskRepository.findBoardIdByTaskId(taskId).orElseThrow(BoardApiException::notFound);
        BoardEntity board = lockAccessibleBoard(boardId, actorId);
        requireActive(board);
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        if (!task.getColumn().getBoard().getId().equals(boardId)) {
            throw BoardApiException.notFound();
        }
        requireActiveTask(task);
        UUID columnId = task.getColumn().getId();
        int fromPosition = task.getPosition();
        Set<UUID> affectedColumns = new LinkedHashSet<>();
        affectedColumns.add(columnId);
        affectedColumns.addAll(linkReader.activeDependentColumnIds(taskId));
        List<TaskEntity> tasks = taskRepository.findByColumn_IdAndArchivedFalseOrderByPositionAscIdAsc(columnId);
        task.getColumn().removeTask(task);
        attachmentDeletionWorker.enqueueForTaskAndDeleteMetadata(taskId);
        taskReferences.removeTask(taskId, board.getWorkspaceId());
        linkRepository.deleteByTaskId(taskId);
        checklistItemRepository.deleteByTaskId(taskId);
        commentReactionRepository.deleteByTaskId(taskId);
        customFieldValueRepository.deleteByTaskId(taskId);
        watcherRepository.deleteByTaskId(taskId);
        assigneeRepository.deleteByTaskId(taskId);
        transitionRepository.deleteByTaskId(taskId);
        automationExecutionRepository.clearTaskReference(taskId);
        recurringTaskRunRepository.clearTaskReference(taskId);
        taskRepository.delete(task);
        tasks.removeIf(candidate -> candidate.getId().equals(taskId));
        normalizePositions(tasks);
        taskRepository.flush();
        auditService.record(actorId, "DELETE", "TASK", taskId, board.getWorkspaceId(),
                List.of("task", "comments", "attachments", "tagMappings", "links", "position"));
        realtimePublisher.publish(boardId, BoardMutationType.CARD_DELETED,
                new BoardMutationData(taskId, columnId, null, null, fromPosition, null, List.copyOf(affectedColumns),
                        List.of("deleted", "position"),
                        List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL)), actorId);
    }

    @Transactional
    public TaskMoveResponse moveTask(UUID taskId, MoveTaskRequest request) {
        UUID actorId = actorProvider.requireUserId();
        UUID boardId = taskRepository.findBoardIdByTaskId(taskId).orElseThrow(BoardApiException::notFound);
        BoardEntity board = lockAccessibleBoard(boardId, actorId);
        requireActive(board);
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        if (!task.getColumn().getBoard().getId().equals(boardId)) {
            throw BoardApiException.notFound();
        }
        requireActiveTask(task);
        if (request == null || request.columnId() == null || request.position() == null) {
            throw BoardApiException.badRequest("INVALID_MOVE", "columnId and position are required.");
        }
        ColumnEntity destination = columnRepository.findByIdAndBoard_Id(request.columnId(), boardId)
                .orElseThrow(BoardApiException::notFound);
        UUID sourceColumnId = task.getColumn().getId();
        moveExecutor.move(task, board, destination, request.position(),
                TaskStatusChangedEvent.StatusChangeCause.MANUAL, actorId, null);
        return new TaskMoveResponse(
                toResponse(task, board, labelReader.labelsForTask(taskId),
                        linkReader.blockedByCountForTask(taskId), checklistReader.progressForTask(taskId),
                        attachmentReader.countForTask(taskId),
                        assigneeReader.assigneeIdsForTask(taskId, task.getAssigneeId())),
                sourceColumnId,
                task.getColumn().getId());
    }

    private BoardEntity lockAccessibleBoard(UUID boardId, UUID actorId) {
        UUID workspaceId = boardRepository.findWorkspaceIdByBoardId(boardId)
                .orElseThrow(BoardApiException::notFound);
        requireMember(actorId, workspaceId);
        BoardEntity board = boardRepository.findByIdForUpdate(boardId).orElseThrow(BoardApiException::notFound);
        entityManager.refresh(board);
        requireMember(actorId, board.getWorkspaceId());
        return board;
    }

    private void requireMember(UUID actorId, UUID workspaceId) {
        if (!permissionService.isMember(actorId, workspaceId)) {
            throw BoardApiException.notFound();
        }
    }

    static void requireActiveTask(TaskEntity task) {
        if (task.isArchived()) {
            throw BoardApiException.conflict("TASK_ARCHIVED", "Restore the card before changing it.");
        }
    }

    private static void requireActive(BoardEntity board) {
        if (board.isArchived()) {
            throw BoardApiException.boardArchived();
        }
    }

    private void requireCapacity(int existingCount) {
        if (existingCount >= maxTasksPerColumn) {
            throw BoardApiException.conflict("TASK_LIMIT_REACHED", "The destination column is full.");
        }
    }

    private static void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw BoardApiException.badRequest("INVALID_PAGE", "page must be non-negative and size must be 1..100.");
        }
    }

    private static String cleanRequired(String value, int maxCodePoints, String field) {
        if (value == null) {
            throw BoardApiException.badRequest("FIELD_REQUIRED", field + " is required.");
        }
        String cleaned = PlainText.singleLine(value);
        if (!PlainText.hasVisibleText(cleaned)) {
            throw BoardApiException.badRequest("FIELD_REQUIRED", field + " must contain visible text.");
        }
        if (cleaned.codePointCount(0, cleaned.length()) > maxCodePoints) {
            throw BoardApiException.badRequest("FIELD_TOO_LONG", field + " exceeds the maximum length.");
        }
        return cleaned;
    }

    private static String cleanDescription(String value) {
        if (value == null) {
            return null;
        }
        if (value.codePointCount(0, value.length()) > MAX_DESCRIPTION_CODE_POINTS) {
            throw BoardApiException.badRequest("DESCRIPTION_TOO_LONG", "description exceeds 10000 characters.");
        }
        // Markdown is stored as source text. The frontend renderer disables raw HTML and
        // applies a safe URL policy, so stripping HTML-looking text here would corrupt code.
        return value;
    }

    private static Instant normalizeScheduleInstant(Instant value, String fieldName) {
        if (value == null) {
            return null;
        }
        try {
            int year = value.atOffset(java.time.ZoneOffset.UTC).getYear();
            if (year < 1 || year > 9999) {
                throw BoardApiException.badRequest(
                        "INVALID_DATE_RANGE", fieldName + " must be between years 0001 and 9999.");
            }
            return value.truncatedTo(ChronoUnit.MICROS);
        } catch (DateTimeException exception) {
            throw BoardApiException.badRequest(
                    "INVALID_DATE_RANGE", fieldName + " is outside the supported range.");
        }
    }

    private static void validateScheduleRange(Instant startDate, Instant dueDate) {
        if (startDate != null && dueDate != null && startDate.isAfter(dueDate)) {
            throw BoardApiException.badRequest(
                    "INVALID_DATE_RANGE", "startDate must be on or before dueDate.");
        }
    }

    private static Integer validateStoryPoints(Integer storyPoints) {
        if (storyPoints == null) {
            return null;
        }
        if (!ALLOWED_STORY_POINTS.contains(storyPoints)) {
            throw BoardApiException.badRequest(
                    "INVALID_STORY_POINTS",
                    "storyPoints must be one of 1, 2, 3, 5, 8, 13, 21, or null.");
        }
        return storyPoints;
    }

    private static io.devflow.board.internal.entity.TaskPriority toEntityPriority(
            io.devflow.board.api.TaskPriority priority) {
        return io.devflow.board.internal.entity.TaskPriority.valueOf(priority.name());
    }

    private static io.devflow.board.api.TaskPriority toApiPriority(
            io.devflow.board.internal.entity.TaskPriority priority) {
        return io.devflow.board.api.TaskPriority.valueOf(priority.name());
    }

    private static io.devflow.board.internal.entity.TaskIssueType toEntityIssueType(TaskIssueType issueType) {
        return io.devflow.board.internal.entity.TaskIssueType.valueOf(issueType.name());
    }

    private static TaskIssueType toApiIssueType(io.devflow.board.internal.entity.TaskIssueType issueType) {
        return issueType == null ? TaskIssueType.TASK : TaskIssueType.valueOf(issueType.name());
    }

    private static TaskResponse toResponse(
            TaskEntity task,
            BoardEntity board,
            List<TaskLabelResponse> labels,
            int blockedByCount,
            TaskChecklistReader.Progress checklistProgress,
            int attachmentCount,
            List<UUID> assigneeIds) {
        ColumnEntity column = task.getColumn();
        UUID primaryAssigneeId = assigneeIds.isEmpty() ? null : assigneeIds.get(0);
        return new TaskResponse(
                task.getId(), task.getTaskKey(), column.getId(), board.getId(), board.getWorkspaceId(), task.getTitle(),
                task.getDescription(), toApiPriority(task.getPriority()), primaryAssigneeId, task.getDueDate(),
                task.getPosition(), ColumnStatusCategory.valueOf(column.getStatusCategory().name()),
                task.getCreatedAt(), task.getUpdatedAt(), task.getVersion(), task.isArchived(),
                task.getArchivedAt(), task.getArchivedBy(), labels,
                toApiIssueType(task.getIssueType()), task.getStoryPoints(), blockedByCount, blockedByCount > 0,
                checklistProgress.completed(), checklistProgress.total(), attachmentCount,
                task.getSprintId(), task.getBacklogRank(), task.getStartDate(), assigneeIds);
    }

    private static TaskListItem toListItem(
            TaskEntity task,
            List<TaskLabelResponse> labels,
            int blockedByCount,
            TaskChecklistReader.Progress checklistProgress,
            int attachmentCount,
            List<UUID> assigneeIds) {
        ColumnEntity column = task.getColumn();
        UUID primaryAssigneeId = assigneeIds.isEmpty() ? null : assigneeIds.get(0);
        return new TaskListItem(
                task.getId(), task.getTaskKey(), column.getId(), task.getTitle(), toApiPriority(task.getPriority()),
                primaryAssigneeId, task.getDueDate(), task.getPosition(),
                ColumnStatusCategory.valueOf(column.getStatusCategory().name()), task.getUpdatedAt(), labels,
                toApiIssueType(task.getIssueType()), task.getStoryPoints(), blockedByCount, blockedByCount > 0,
                checklistProgress.completed(), checklistProgress.total(), attachmentCount,
                task.getSprintId(), task.getBacklogRank(), task.getStartDate(), assigneeIds);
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
