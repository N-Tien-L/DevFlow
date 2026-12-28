package io.devflow.board.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.api.AutomationActionConfig;
import io.devflow.board.api.AutomationTriggerConfig;
import io.devflow.board.api.BoardMutationData;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.api.BoardRefreshTarget;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.internal.entity.AutomationActionType;
import io.devflow.board.internal.entity.AutomationExecutionStatus;
import io.devflow.board.internal.entity.AutomationTriggerType;
import io.devflow.board.internal.entity.BoardAutomationExecutionEntity;
import io.devflow.board.internal.entity.BoardAutomationRuleEntity;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.ColumnEntity;
import io.devflow.board.internal.entity.StatusCategory;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.entity.TaskPriority;
import io.devflow.board.internal.repository.BoardAutomationExecutionRepository;
import io.devflow.board.internal.repository.BoardAutomationRuleRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import io.devflow.board.internal.repository.TaskLabelMappingRepository;
import io.devflow.board.internal.repository.TaskLabelRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.common.event.DeletedUser;
import jakarta.persistence.EntityManager;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.hibernate.Hibernate;
import org.hibernate.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Bounded Butler-lite automation execution engine (T-075).
 *
 * <p>Callers MUST hold the owning Board write lock inside an active transaction. Recursion depth
 * and visited {@code (ruleId, taskId)} cycles are tracked via an explicit call-stack
 * {@link AutomationChainContext} with zero {@code synchronized} blocks (virtual-thread safe).
 *
 * <p>Each rule action flushes prior outer changes first and executes its database mutation inside a
 * real JDBC {@link Savepoint} on the active transaction connection (never {@code REQUIRES_NEW},
 * which would deadlock on the held Board lock, and never JPA {@code flush()} inside the failing
 * branch, which would mark the JPA transaction rollback-only). On any SQL failure the savepoint is
 * rolled back immediately, clearing PostgreSQL {@code 25P02} aborted subtransaction state while
 * keeping Hibernate's persistence context clean so the originating user mutation commits and the
 * {@link AutomationExecutionStatus#FAILED} log row is persisted.
 */
@Component
public class BoardAutomationEngine {

    private static final Logger log = LoggerFactory.getLogger(BoardAutomationEngine.class);
    private static final int MIN_DEPTH = 1;
    private static final int MAX_DEPTH_CAP = 5;
    private static final int MAX_TOTAL_EXECUTIONS_PER_EVENT = 50;
    private static final int MAX_LABELS_PER_TASK = 10;
    private static final int MAX_COMMENT_CODE_POINTS = 1_000;

    private final BoardAutomationRuleRepository ruleRepository;
    private final BoardAutomationExecutionRepository executionRepository;
    private final ColumnRepository columnRepository;
    private final TaskRepository taskRepository;
    private final TaskLabelRepository labelRepository;
    private final TaskLabelMappingRepository labelMappingRepository;
    private final TaskMoveExecutor moveExecutor;
    private final TaskEventPublisher taskEventPublisher;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardAuditService auditService;
    private final BoardRealtimePublisher realtimePublisher;
    private final BoardAutomationMetrics metrics;
    private final EntityManager entityManager;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final int maxDepth;
    private final int maxTasksPerColumn;

    public BoardAutomationEngine(
            BoardAutomationRuleRepository ruleRepository,
            BoardAutomationExecutionRepository executionRepository,
            ColumnRepository columnRepository,
            TaskRepository taskRepository,
            TaskLabelRepository labelRepository,
            TaskLabelMappingRepository labelMappingRepository,
            TaskMoveExecutor moveExecutor,
            TaskEventPublisher taskEventPublisher,
            WorkspaceMembershipPermissionService permissionService,
            BoardAuditService auditService,
            BoardRealtimePublisher realtimePublisher,
            BoardAutomationMetrics metrics,
            EntityManager entityManager,
            ObjectMapper objectMapper,
            ObjectProvider<Clock> clockProvider,
            @Value("${devflow.board.automation.max-depth:3}") int configuredMaxDepth,
            @Value("${devflow.board.tasks.max-per-column:1000}") int maxTasksPerColumn) {
        this.ruleRepository = ruleRepository;
        this.executionRepository = executionRepository;
        this.columnRepository = columnRepository;
        this.taskRepository = taskRepository;
        this.labelRepository = labelRepository;
        this.labelMappingRepository = labelMappingRepository;
        this.moveExecutor = moveExecutor;
        this.taskEventPublisher = taskEventPublisher;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.realtimePublisher = realtimePublisher;
        this.metrics = metrics;
        this.entityManager = entityManager;
        this.objectMapper = objectMapper;
        this.clock = clockProvider.getIfAvailable(Clock::systemUTC);
        this.maxDepth = Math.min(MAX_DEPTH_CAP, Math.max(MIN_DEPTH, configuredMaxDepth));
        this.maxTasksPerColumn = maxTasksPerColumn;
    }

    int maxDepth() {
        return maxDepth;
    }

    AutomationChainContext newChainContext() {
        return AutomationChainContext.root();
    }

    public void onTaskCreated(BoardEntity board, TaskEntity task, UUID actorId) {
        evaluate(board, task, AutomationTriggerType.TASK_CREATED, null, null, null, null, actorId,
                AutomationChainContext.root());
    }

    public void onTaskMoved(
            BoardEntity board,
            TaskEntity task,
            ColumnEntity sourceColumn,
            ColumnEntity destinationColumn,
            UUID actorId) {
        evaluateMoveTriggers(board, task, sourceColumn.getStatusCategory(), destinationColumn, actorId,
                AutomationChainContext.root());
    }

    /**
     * A Git event moved the task by SQL in the current transaction, so anything loaded before is stale.
     * No user caused the move: each rule acts for the person who wrote it.
     */
    public void onTaskMovedByGit(UUID taskId, UUID sourceColumnId, UUID destinationColumnId) {
        entityManager.flush();
        entityManager.clear();
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElse(null);
        ColumnEntity source = columnRepository.findById(sourceColumnId).orElse(null);
        if (task == null || source == null || !task.getColumn().getId().equals(destinationColumnId)) {
            return;
        }
        onTaskMoved(task.getColumn().getBoard(), task, source, task.getColumn(), null);
        entityManager.flush();
        // The next event of this transaction may move the task by SQL again.
        entityManager.clear();
    }

    public void onTaskPriorityChanged(BoardEntity board, TaskEntity task, TaskPriority newPriority, UUID actorId) {
        onTaskPriorityChanged(board, task, newPriority, actorId, AutomationChainContext.root());
    }

    void onTaskPriorityChanged(
            BoardEntity board,
            TaskEntity task,
            TaskPriority newPriority,
            UUID actorId,
            AutomationChainContext context) {
        evaluate(board, task, AutomationTriggerType.TASK_PRIORITY_CHANGED, null, null, newPriority, null, actorId,
                context == null ? AutomationChainContext.root() : context);
    }

    public void onTaskAssigned(BoardEntity board, TaskEntity task, UUID newAssigneeId, UUID actorId) {
        onTaskAssigned(board, task, newAssigneeId, actorId, AutomationChainContext.root());
    }

    void onTaskAssigned(
            BoardEntity board,
            TaskEntity task,
            UUID newAssigneeId,
            UUID actorId,
            AutomationChainContext context) {
        if (newAssigneeId == null) {
            return;
        }
        evaluate(board, task, AutomationTriggerType.TASK_ASSIGNED, null, null, null, newAssigneeId, actorId,
                context == null ? AutomationChainContext.root() : context);
    }

    public void onChecklistCompleted(BoardEntity board, TaskEntity task, UUID actorId) {
        evaluate(board, task, AutomationTriggerType.CHECKLIST_COMPLETED, null, null, null, null, actorId,
                AutomationChainContext.root());
    }

    private void evaluateMoveTriggers(
            BoardEntity board,
            TaskEntity task,
            StatusCategory previousCategory,
            ColumnEntity destinationColumn,
            UUID actorId,
            AutomationChainContext context) {
        evaluate(board, task, AutomationTriggerType.TASK_MOVED_TO_COLUMN, destinationColumn.getId(), null, null, null,
                actorId, context);
        if (previousCategory != destinationColumn.getStatusCategory()) {
            evaluate(board, task, AutomationTriggerType.TASK_MOVED_TO_CATEGORY, null,
                    destinationColumn.getStatusCategory(), null, null, actorId, context);
        }
    }

    private void evaluate(
            BoardEntity board,
            TaskEntity task,
            AutomationTriggerType triggerType,
            UUID movedToColumnId,
            StatusCategory movedToCategory,
            TaskPriority newPriority,
            UUID newAssigneeId,
            UUID actorId,
            AutomationChainContext context) {
        if (board == null || board.isArchived() || task == null || task.isArchived()) {
            return;
        }
        for (BoardAutomationRuleEntity rule : enabledRules(board.getId(), triggerType)) {
            if (task.isArchived()) {
                return;
            }
            AutomationTriggerConfig triggerConfig = parseTriggerConfig(rule.getTriggerConfigJson());
            if (!matchesTrigger(triggerType, triggerConfig, movedToColumnId, movedToCategory, newPriority,
                    newAssigneeId)) {
                continue;
            }
            // Flush any pending outer changes before running a rule so it sees consistent database state and
            // any savepoint rollback leaves the originating user mutation intact.
            entityManager.flush();
            RuleTaskKey key = new RuleTaskKey(rule.getId(), task.getId());
            if (context.depth() >= maxDepth
                    || context.visited().contains(key)
                    || context.totalExecutions().get() >= MAX_TOTAL_EXECUTIONS_PER_EVENT) {
                String reason = context.visited().contains(key) ? "CYCLE_DETECTED" : "MAX_DEPTH_EXCEEDED";
                recordExecution(board.getId(), rule, task.getId(), context.depth(),
                        AutomationExecutionStatus.SKIPPED_DEPTH_LIMIT, reason, "depth_blocked");
                continue;
            }

            context.totalExecutions().incrementAndGet();
            AutomationChainContext nextContext = context.next(key, actorId == null);
            UUID effectiveActorId = actorId != null
                    ? actorId
                    : (rule.getCreatedBy() != null ? rule.getCreatedBy() : DeletedUser.ID);
            executeRuleAction(board, task, rule, effectiveActorId, context.depth(), nextContext);
        }
    }

    /**
     * Users change rules only under the Board lock, which this transaction holds, so one read per trigger serves all its
     * events: a bulk edit of 50 cards asked 200 times. The cleanup of a deleted account takes no Board lock. A rule that
     * assigns that account may still be tried here, and its action checks the membership itself.
     */
    @SuppressWarnings("unchecked")
    private List<BoardAutomationRuleEntity> enabledRules(UUID boardId, AutomationTriggerType triggerType) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return ruleRepository.findByBoardIdAndEnabledTrueAndTriggerTypeOrderByCreatedAtAscIdAsc(boardId, triggerType);
        }
        var known = (Map<RuleListKey, List<BoardAutomationRuleEntity>>) TransactionSynchronizationManager.getResource(this);
        if (known == null) {
            var created = new HashMap<RuleListKey, List<BoardAutomationRuleEntity>>();
            TransactionSynchronizationManager.bindResource(this, created);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void suspend() {
                    TransactionSynchronizationManager.unbindResource(BoardAutomationEngine.this);
                }

                @Override
                public void resume() {
                    TransactionSynchronizationManager.bindResource(BoardAutomationEngine.this, created);
                }

                @Override
                public void afterCompletion(int status) {
                    TransactionSynchronizationManager.unbindResourceIfPossible(BoardAutomationEngine.this);
                }
            });
            known = created;
        }
        return known.computeIfAbsent(new RuleListKey(boardId, triggerType), key ->
                ruleRepository.findByBoardIdAndEnabledTrueAndTriggerTypeOrderByCreatedAtAscIdAsc(boardId, triggerType));
    }

    private void executeRuleAction(
            BoardEntity board,
            TaskEntity task,
            BoardAutomationRuleEntity rule,
            UUID actorId,
            int currentDepth,
            AutomationChainContext nextContext) {
        try {
            AutomationActionConfig config = parseActionConfig(rule.getActionConfigJson());
            switch (rule.getActionType()) {
                case MOVE_TO_COLUMN -> executeMoveToColumn(board, task, rule, config, actorId, currentDepth, nextContext);
                case SET_PRIORITY -> executeSetPriority(board, task, rule, config, actorId, currentDepth, nextContext);
                case ASSIGN_USER -> executeAssignUser(board, task, rule, config, actorId, currentDepth, nextContext);
                case ADD_LABEL -> executeAddLabel(board, task, rule, config, actorId, currentDepth);
                case ADD_COMMENT -> executeAddComment(board, task, rule, config, actorId, currentDepth);
            }
        } catch (BoardApiException exception) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.FAILED, safeReason(exception.code()), "failed");
        } catch (RuntimeException exception) {
            log.warn("Board automation action failed correlationId={} boardId={} ruleId={} taskId={} exceptionType={}",
                    BoardRequestContext.correlationId(), board.getId(), rule.getId(), task.getId(),
                    exception.getClass().getSimpleName());
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.FAILED, "ACTION_EXECUTION_ERROR", "failed");
        }
    }

    private void executeMoveToColumn(
            BoardEntity board,
            TaskEntity task,
            BoardAutomationRuleEntity rule,
            AutomationActionConfig config,
            UUID actorId,
            int currentDepth,
            AutomationChainContext nextContext) {
        UUID destinationId = config.columnId();
        if (destinationId == null) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.FAILED, "COLUMN_NOT_CONFIGURED", "failed");
            return;
        }
        ColumnEntity destination = columnRepository.findByIdAndBoard_Id(destinationId, board.getId()).orElse(null);
        if (destination == null) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.FAILED, "COLUMN_NOT_FOUND", "failed");
            return;
        }
        ColumnEntity sourceColumn = task.getColumn();
        if (sourceColumn.getId().equals(destination.getId())) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.SUCCEEDED, "ALREADY_IN_COLUMN", "succeeded");
            return;
        }

        UUID sourceColumnId = sourceColumn.getId();
        int fromPosition = task.getPosition();
        StatusCategory previousCategory = sourceColumn.getStatusCategory();
        List<TaskEntity> sourceRemaining = taskRepository
                .findByColumn_IdAndArchivedFalseOrderByPositionAscIdAsc(sourceColumnId).stream()
                .filter(candidate -> !candidate.getId().equals(task.getId()))
                .toList();
        List<TaskEntity> destinationWithoutTask = taskRepository
                .findByColumn_IdAndArchivedFalseOrderByPositionAscIdAsc(destination.getId()).stream()
                .filter(candidate -> !candidate.getId().equals(task.getId()))
                .toList();
        if (destinationWithoutTask.size() >= maxTasksPerColumn) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.FAILED, "TASK_LIMIT_REACHED", "failed");
            return;
        }

        int targetPosition = destinationWithoutTask.size();
        Instant movedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        List<TaskEntity> reorderedTasks = new ArrayList<>();

        boolean applied = executeInsideSavepoint(board.getId(), rule, task.getId(), connection -> {
            Timestamp ts = Timestamp.from(movedAt);
            try (PreparedStatement movePs = connection.prepareStatement(
                    "UPDATE tasks SET column_id = ?, position = ?, last_manual_status_changed_at = ?, "
                            + "version = version + 1, updated_at = ? WHERE id = ?")) {
                movePs.setObject(1, destination.getId());
                movePs.setInt(2, targetPosition);
                movePs.setTimestamp(3, ts);
                movePs.setTimestamp(4, ts);
                movePs.setObject(5, task.getId());
                movePs.executeUpdate();
            }
            try (PreparedStatement posPs = connection.prepareStatement(
                    "UPDATE tasks SET position = ?, version = version + 1, updated_at = ? WHERE id = ?")) {
                for (int i = 0; i < sourceRemaining.size(); i++) {
                    TaskEntity candidate = sourceRemaining.get(i);
                    if (candidate.getPosition() != i) {
                        posPs.setInt(1, i);
                        posPs.setTimestamp(2, ts);
                        posPs.setObject(3, candidate.getId());
                        posPs.executeUpdate();
                        reorderedTasks.add(candidate);
                    }
                }
                for (int i = 0; i < destinationWithoutTask.size(); i++) {
                    TaskEntity candidate = destinationWithoutTask.get(i);
                    if (candidate.getPosition() != i) {
                        posPs.setInt(1, i);
                        posPs.setTimestamp(2, ts);
                        posPs.setObject(3, candidate.getId());
                        posPs.executeUpdate();
                        reorderedTasks.add(candidate);
                    }
                }
            }
            if (previousCategory != destination.getStatusCategory()) {
                try (PreparedStatement transPs = connection.prepareStatement(
                        "INSERT INTO task_status_transitions(id, board_id, task_id, from_category, to_category, occurred_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?)")) {
                    transPs.setObject(1, UUID.randomUUID());
                    transPs.setObject(2, board.getId());
                    transPs.setObject(3, task.getId());
                    transPs.setString(4, previousCategory.name());
                    transPs.setString(5, destination.getStatusCategory().name());
                    transPs.setTimestamp(6, ts);
                    transPs.executeUpdate();
                }
            }
        });
        if (!applied) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.FAILED, "ACTION_EXECUTION_ERROR", "failed");
            return;
        }

        entityManager.refresh(task);
        for (TaskEntity candidate : reorderedTasks) {
            entityManager.refresh(candidate);
        }
        if (Hibernate.isInitialized(sourceColumn.getTasks())) {
            sourceColumn.removeTask(task);
        }
        if (Hibernate.isInitialized(destination.getTasks()) && !destination.getTasks().contains(task)) {
            destination.getTasks().add(task);
        }

        moveExecutor.recordAndPublishAutomatedMove(task, board, sourceColumn, destination, fromPosition, actorId);
        recordExecution(board.getId(), rule, task.getId(), currentDepth,
                AutomationExecutionStatus.SUCCEEDED, null, "succeeded");
        evaluateMoveTriggers(board, task, previousCategory, destination, actorId, nextContext);
    }

    private void executeSetPriority(
            BoardEntity board,
            TaskEntity task,
            BoardAutomationRuleEntity rule,
            AutomationActionConfig config,
            UUID actorId,
            int currentDepth,
            AutomationChainContext nextContext) {
        if (config.priority() == null) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.FAILED, "PRIORITY_NOT_CONFIGURED", "failed");
            return;
        }
        TaskPriority target = TaskPriority.valueOf(config.priority().name());
        if (task.getPriority() == target) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.SUCCEEDED, "ALREADY_AT_PRIORITY", "succeeded");
            return;
        }

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        boolean applied = executeInsideSavepoint(board.getId(), rule, task.getId(), connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE tasks SET priority = ?, version = version + 1, updated_at = ? WHERE id = ?")) {
                ps.setString(1, target.name());
                ps.setTimestamp(2, Timestamp.from(now));
                ps.setObject(3, task.getId());
                ps.executeUpdate();
            }
        });
        if (!applied) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.FAILED, "ACTION_EXECUTION_ERROR", "failed");
            return;
        }

        entityManager.refresh(task);
        UUID columnId = task.getColumn().getId();
        auditService.record(actorId, "UPDATE", "TASK", task.getId(), board.getWorkspaceId(), List.of("priority"));
        realtimePublisher.publish(board.getId(), BoardMutationType.CARD_UPDATED,
                new BoardMutationData(task.getId(), columnId, null, null, null, task.getPosition(),
                        List.of(columnId), List.of("priority"),
                        List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL)),
                actorId);
        recordExecution(board.getId(), rule, task.getId(), currentDepth,
                AutomationExecutionStatus.SUCCEEDED, null, "succeeded");
        evaluate(board, task, AutomationTriggerType.TASK_PRIORITY_CHANGED, null, null, target, null, actorId,
                nextContext);
    }

    private void executeAssignUser(
            BoardEntity board,
            TaskEntity task,
            BoardAutomationRuleEntity rule,
            AutomationActionConfig config,
            UUID actorId,
            int currentDepth,
            AutomationChainContext nextContext) {
        UUID targetAssigneeId = config.assigneeId();
        if (targetAssigneeId == null || !permissionService.isMember(targetAssigneeId, board.getWorkspaceId())) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.FAILED, "ASSIGNEE_NOT_MEMBER", "failed");
            return;
        }
        if (Objects.equals(task.getAssigneeId(), targetAssigneeId)) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.SUCCEEDED, "ALREADY_ASSIGNED", "succeeded");
            return;
        }

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        boolean applied = executeInsideSavepoint(board.getId(), rule, task.getId(), connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE tasks SET assignee_id = ?, version = version + 1, updated_at = ? WHERE id = ?")) {
                ps.setObject(1, targetAssigneeId);
                ps.setTimestamp(2, Timestamp.from(now));
                ps.setObject(3, task.getId());
                ps.executeUpdate();
            }
            try (PreparedStatement deletePs = connection.prepareStatement(
                    "DELETE FROM task_assignees WHERE task_id = ?")) {
                deletePs.setObject(1, task.getId());
                deletePs.executeUpdate();
            }
            try (PreparedStatement insertPs = connection.prepareStatement(
                    "INSERT INTO task_assignees(task_id, user_id, position, assigned_at) VALUES (?, ?, 0, ?)")) {
                insertPs.setObject(1, task.getId());
                insertPs.setObject(2, targetAssigneeId);
                insertPs.setTimestamp(3, Timestamp.from(now));
                insertPs.executeUpdate();
            }
        });
        if (!applied) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.FAILED, "ACTION_EXECUTION_ERROR", "failed");
            return;
        }

        entityManager.refresh(task);
        UUID columnId = task.getColumn().getId();
        auditService.record(actorId, "UPDATE", "TASK", task.getId(), board.getWorkspaceId(), List.of("assigneeId"));
        realtimePublisher.publish(board.getId(), BoardMutationType.CARD_UPDATED,
                new BoardMutationData(task.getId(), columnId, null, null, null, task.getPosition(),
                        List.of(columnId), List.of("assigneeId"),
                        List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL)),
                actorId);
        taskEventPublisher.publishAutomatedAssignment(
                task.getId(), board.getId(), board.getWorkspaceId(), targetAssigneeId,
                // The author of a rule that a Git event started did nothing now, so they are told as well.
                nextContext.withoutUser() ? DeletedUser.ID : actorId);
        recordExecution(board.getId(), rule, task.getId(), currentDepth,
                AutomationExecutionStatus.SUCCEEDED, null, "succeeded");
        evaluate(board, task, AutomationTriggerType.TASK_ASSIGNED, null, null, null, targetAssigneeId, actorId,
                nextContext);
    }

    private void executeAddLabel(
            BoardEntity board,
            TaskEntity task,
            BoardAutomationRuleEntity rule,
            AutomationActionConfig config,
            UUID actorId,
            int currentDepth) {
        UUID labelId = config.labelId();
        if (labelId == null || labelRepository.findByIdAndBoardId(labelId, board.getId()).isEmpty()) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.FAILED, "LABEL_NOT_FOUND", "failed");
            return;
        }
        if (labelMappingRepository.findByTaskIdAndLabelId(task.getId(), labelId).isPresent()) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.SUCCEEDED, "LABEL_ALREADY_ATTACHED", "succeeded");
            return;
        }
        if (labelMappingRepository.countByTaskId(task.getId()) >= MAX_LABELS_PER_TASK) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.FAILED, "TASK_LABEL_LIMIT_REACHED", "failed");
            return;
        }

        boolean applied = executeInsideSavepoint(board.getId(), rule, task.getId(), connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO task_tag_mappings(task_id, tag_id) VALUES (?, ?)")) {
                ps.setObject(1, task.getId());
                ps.setObject(2, labelId);
                ps.executeUpdate();
            }
        });
        if (!applied) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.FAILED, "ACTION_EXECUTION_ERROR", "failed");
            return;
        }

        UUID columnId = task.getColumn().getId();
        auditService.record(actorId, "UPDATE", "TASK", task.getId(), board.getWorkspaceId(), List.of("labels"));
        realtimePublisher.publish(board.getId(), BoardMutationType.CARD_LABELS_CHANGED,
                new BoardMutationData(task.getId(), columnId, null, null, null, null,
                        List.of(columnId), List.of("labels"),
                        List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL)),
                actorId);
        recordExecution(board.getId(), rule, task.getId(), currentDepth,
                AutomationExecutionStatus.SUCCEEDED, null, "succeeded");
    }

    private void executeAddComment(
            BoardEntity board,
            TaskEntity task,
            BoardAutomationRuleEntity rule,
            AutomationActionConfig config,
            UUID actorId,
            int currentDepth) {
        String content = sanitizeComment(config.content());
        if (content == null) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.FAILED, "COMMENT_INVALID", "failed");
            return;
        }

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        UUID commentId = UUID.randomUUID();
        boolean applied = executeInsideSavepoint(board.getId(), rule, task.getId(), connection -> {
            Timestamp ts = Timestamp.from(now);
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO task_comments(id, task_id, author_id, content, version, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, 0, ?, ?)")) {
                ps.setObject(1, commentId);
                ps.setObject(2, task.getId());
                ps.setObject(3, actorId);
                ps.setString(4, content);
                ps.setTimestamp(5, ts);
                ps.setTimestamp(6, ts);
                ps.executeUpdate();
            }
        });
        if (!applied) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.FAILED, "ACTION_EXECUTION_ERROR", "failed");
            return;
        }

        UUID columnId = task.getColumn().getId();
        auditService.record(actorId, "UPDATE", "TASK", task.getId(), board.getWorkspaceId(), List.of("comments"));
        realtimePublisher.publish(board.getId(), BoardMutationType.CARD_UPDATED,
                new BoardMutationData(task.getId(), columnId, null, null, null, task.getPosition(),
                        List.of(columnId), List.of("comments"),
                        List.of(BoardRefreshTarget.TASK_DETAIL)),
                actorId);
        recordExecution(board.getId(), rule, task.getId(), currentDepth,
                AutomationExecutionStatus.SUCCEEDED, null, "succeeded");
    }

    /**
     * Executes an automation action's SQL inside a real JDBC {@link Savepoint} on the active
     * transaction connection. Any {@link SQLException} rolls back strictly to the savepoint so
     * PostgreSQL {@code 25P02} aborted state is cleared immediately without tainting the outer
     * JPA transaction or Hibernate persistence context.
     */
    private boolean executeInsideSavepoint(
            UUID boardId, BoardAutomationRuleEntity rule, UUID taskId, JdbcAction action) {
        entityManager.flush();
        Session session = entityManager.unwrap(Session.class);
        boolean[] succeeded = new boolean[1];
        SQLException[] sqlFailure = new SQLException[1];
        session.doWork(connection -> {
            Savepoint savepoint = connection.setSavepoint();
            try {
                action.execute(connection);
                releaseSavepointQuietly(connection, savepoint);
                succeeded[0] = true;
            } catch (SQLException exception) {
                sqlFailure[0] = exception;
                rollbackSavepoint(connection, savepoint);
            } catch (RuntimeException exception) {
                rollbackSavepoint(connection, savepoint);
                throw exception;
            }
        });
        if (!succeeded[0]) {
            String sqlState = sqlFailure[0] != null ? sqlFailure[0].getSQLState() : "unknown";
            log.warn("Board automation action rolled back to savepoint correlationId={} boardId={} ruleId={} taskId={} sqlState={}",
                    BoardRequestContext.correlationId(), boardId, rule.getId(), taskId, sqlState);
            return false;
        }
        return true;
    }

    private static void rollbackSavepoint(Connection connection, Savepoint savepoint) {
        if (savepoint == null) {
            return;
        }
        try {
            connection.rollback(savepoint);
        } catch (SQLException rollbackError) {
            log.warn("Failed to rollback automation savepoint sqlState={}", rollbackError.getSQLState());
        }
        releaseSavepointQuietly(connection, savepoint);
    }

    private static void releaseSavepointQuietly(Connection connection, Savepoint savepoint) {
        if (savepoint == null) {
            return;
        }
        try {
            connection.releaseSavepoint(savepoint);
        } catch (SQLException ignored) {
            // H2 automatically releases savepoints on rollback; ignore driver-specific no-ops.
        }
    }

    private void recordExecution(
            UUID boardId,
            BoardAutomationRuleEntity rule,
            UUID taskId,
            int depth,
            AutomationExecutionStatus status,
            String reason,
            String metricOutcome) {
        Instant executedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        executionRepository.save(new BoardAutomationExecutionEntity(
                boardId, rule.getId(), taskId, depth, status, safeReason(reason), executedAt));
        metrics.recordAutomationExecutionAfterCommit(
                rule.getTriggerType().name(), rule.getActionType().name(), metricOutcome);
        log.info("Board automation evaluated correlationId={} boardId={} ruleId={} taskId={} depth={} status={} reason={}",
                BoardRequestContext.correlationId(), boardId, rule.getId(), taskId, depth, status,
                reason == null ? "none" : safeReason(reason));
    }

    private static boolean matchesTrigger(
            AutomationTriggerType triggerType,
            AutomationTriggerConfig config,
            UUID movedToColumnId,
            StatusCategory movedToCategory,
            TaskPriority newPriority,
            UUID newAssigneeId) {
        return switch (triggerType) {
            case TASK_CREATED, CHECKLIST_COMPLETED -> true;
            case TASK_MOVED_TO_COLUMN -> config.columnId() != null && config.columnId().equals(movedToColumnId);
            case TASK_MOVED_TO_CATEGORY -> config.statusCategory() != null
                    && movedToCategory != null
                    && config.statusCategory() == ColumnStatusCategory.valueOf(movedToCategory.name());
            case TASK_PRIORITY_CHANGED -> config.priority() != null
                    && newPriority != null
                    && config.priority().name().equals(newPriority.name());
            case TASK_ASSIGNED -> newAssigneeId != null
                    && (config.assigneeId() == null || config.assigneeId().equals(newAssigneeId));
        };
    }

    private AutomationTriggerConfig parseTriggerConfig(String json) {
        if (json == null || json.isBlank()) {
            return AutomationTriggerConfig.empty();
        }
        try {
            AutomationTriggerConfig parsed = objectMapper.readValue(json, AutomationTriggerConfig.class);
            return parsed == null ? AutomationTriggerConfig.empty() : parsed;
        } catch (JsonProcessingException | RuntimeException exception) {
            return AutomationTriggerConfig.empty();
        }
    }

    private AutomationActionConfig parseActionConfig(String json) {
        if (json == null || json.isBlank()) {
            return AutomationActionConfig.empty();
        }
        try {
            AutomationActionConfig parsed = objectMapper.readValue(json, AutomationActionConfig.class);
            return parsed == null ? AutomationActionConfig.empty() : parsed;
        } catch (JsonProcessingException | RuntimeException exception) {
            return AutomationActionConfig.empty();
        }
    }

    private static String sanitizeComment(String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = PlainText.multiLine(raw);
        boolean hasVisible = PlainText.hasVisibleText(cleaned);
        if (!hasVisible || cleaned.codePointCount(0, cleaned.length()) > MAX_COMMENT_CODE_POINTS) {
            return null;
        }
        return cleaned;
    }

    private static String safeReason(String reason) {
        if (reason == null) {
            return null;
        }
        return reason.length() > 255 ? reason.substring(0, 255) : reason;
    }

    @FunctionalInterface
    private interface JdbcAction {
        void execute(Connection connection) throws SQLException;
    }

    private record RuleListKey(UUID boardId, AutomationTriggerType triggerType) {
    }

    record RuleTaskKey(UUID ruleId, UUID taskId) {
    }

    /** @param withoutUser no user caused the chain, although its changes are attributed to one */
    record AutomationChainContext(
            int depth, Set<RuleTaskKey> visited, AtomicInteger totalExecutions, boolean withoutUser) {

        static AutomationChainContext root() {
            return new AutomationChainContext(0, Set.of(), new AtomicInteger(0), false);
        }

        AutomationChainContext next(RuleTaskKey key, boolean startedWithoutUser) {
            Set<RuleTaskKey> updated = new LinkedHashSet<>(visited);
            updated.add(key);
            return new AutomationChainContext(depth + 1, Collections.unmodifiableSet(updated), totalExecutions,
                    withoutUser || startedWithoutUser);
        }
    }
}
