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
import io.devflow.board.internal.entity.CommentEntity;
import io.devflow.board.internal.entity.StatusCategory;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.entity.TaskLabelMappingEntity;
import io.devflow.board.internal.entity.TaskLabelMappingId;
import io.devflow.board.internal.entity.TaskPriority;
import io.devflow.board.internal.repository.BoardAutomationExecutionRepository;
import io.devflow.board.internal.repository.BoardAutomationRuleRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import io.devflow.board.internal.repository.CommentRepository;
import io.devflow.board.internal.repository.TaskLabelMappingRepository;
import io.devflow.board.internal.repository.TaskLabelRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.common.event.DeletedUser;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.jsoup.Jsoup;
import org.jsoup.parser.Parser;
import org.jsoup.safety.Safelist;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Bounded Butler-lite automation execution engine (T-075).
 *
 * <p>Callers MUST hold the owning Board write lock inside an active transaction. Recursion depth
 * and visited {@code (ruleId, taskId)} cycles are tracked via an explicit call-stack
 * {@link AutomationChainContext} with zero {@code synchronized} blocks (virtual-thread safe).
 * Any failing rule action records {@link AutomationExecutionStatus#FAILED} without rolling back
 * the originating user mutation.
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
    private final CommentRepository commentRepository;
    private final TaskMoveExecutor moveExecutor;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardAuditService auditService;
    private final BoardRealtimePublisher realtimePublisher;
    private final BoardAutomationMetrics metrics;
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
            CommentRepository commentRepository,
            TaskMoveExecutor moveExecutor,
            WorkspaceMembershipPermissionService permissionService,
            BoardAuditService auditService,
            BoardRealtimePublisher realtimePublisher,
            BoardAutomationMetrics metrics,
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
        this.commentRepository = commentRepository;
        this.moveExecutor = moveExecutor;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.realtimePublisher = realtimePublisher;
        this.metrics = metrics;
        this.objectMapper = objectMapper;
        this.clock = clockProvider.getIfAvailable(Clock::systemUTC);
        this.maxDepth = Math.min(MAX_DEPTH_CAP, Math.max(MIN_DEPTH, configuredMaxDepth));
        this.maxTasksPerColumn = maxTasksPerColumn;
    }

    int maxDepth() {
        return maxDepth;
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

    public void onTaskPriorityChanged(BoardEntity board, TaskEntity task, TaskPriority newPriority, UUID actorId) {
        evaluate(board, task, AutomationTriggerType.TASK_PRIORITY_CHANGED, null, null, newPriority, null, actorId,
                AutomationChainContext.root());
    }

    public void onTaskAssigned(BoardEntity board, TaskEntity task, UUID newAssigneeId, UUID actorId) {
        if (newAssigneeId == null) {
            return;
        }
        evaluate(board, task, AutomationTriggerType.TASK_ASSIGNED, null, null, null, newAssigneeId, actorId,
                AutomationChainContext.root());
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
        List<BoardAutomationRuleEntity> rules =
                ruleRepository.findByBoardIdAndEnabledTrueAndTriggerTypeOrderByCreatedAtAscIdAsc(
                        board.getId(), triggerType);
        if (rules.isEmpty()) {
            return;
        }
        for (BoardAutomationRuleEntity rule : rules) {
            if (task.isArchived()) {
                return;
            }
            AutomationTriggerConfig triggerConfig = parseTriggerConfig(rule.getTriggerConfigJson());
            if (!matchesTrigger(triggerType, triggerConfig, movedToColumnId, movedToCategory, newPriority,
                    newAssigneeId)) {
                continue;
            }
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
            AutomationChainContext nextContext = context.next(key);
            UUID effectiveActorId = actorId != null
                    ? actorId
                    : (rule.getCreatedBy() != null ? rule.getCreatedBy() : DeletedUser.ID);
            executeRuleAction(board, task, rule, effectiveActorId, context.depth(), nextContext);
        }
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
        if (task.getColumn().getId().equals(destination.getId())) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.SUCCEEDED, "ALREADY_IN_COLUMN", "succeeded");
            return;
        }
        List<TaskEntity> destinationTasks =
                taskRepository.findByColumn_IdAndArchivedFalseOrderByPositionAscIdAsc(destination.getId());
        if (destinationTasks.size() >= maxTasksPerColumn) {
            recordExecution(board.getId(), rule, task.getId(), currentDepth,
                    AutomationExecutionStatus.FAILED, "TASK_LIMIT_REACHED", "failed");
            return;
        }

        StatusCategory previousCategory = task.getColumn().getStatusCategory();
        moveExecutor.moveForAutomation(task, board, destination, actorId);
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
        task.setPriority(target);
        taskRepository.flush();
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
        task.setAssigneeId(targetAssigneeId);
        taskRepository.flush();
        UUID columnId = task.getColumn().getId();
        auditService.record(actorId, "UPDATE", "TASK", task.getId(), board.getWorkspaceId(), List.of("assigneeId"));
        realtimePublisher.publish(board.getId(), BoardMutationType.CARD_UPDATED,
                new BoardMutationData(task.getId(), columnId, null, null, null, task.getPosition(),
                        List.of(columnId), List.of("assigneeId"),
                        List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL)),
                actorId);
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
        labelMappingRepository.saveAndFlush(new TaskLabelMappingEntity(new TaskLabelMappingId(task.getId(), labelId)));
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
        commentRepository.saveAndFlush(new CommentEntity(task, actorId, content));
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

    private void recordExecution(
            UUID boardId,
            BoardAutomationRuleEntity rule,
            UUID taskId,
            int depth,
            AutomationExecutionStatus status,
            String reason,
            String metricOutcome) {
        Instant executedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        executionRepository.saveAndFlush(new BoardAutomationExecutionEntity(
                boardId, rule.getId(), taskId, depth, status, safeReason(reason), executedAt));
        metrics.recordAutomationExecution(rule.getTriggerType().name(), rule.getActionType().name(), metricOutcome);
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
        String cleaned = Jsoup.clean(raw, Safelist.none()).strip();
        boolean hasVisible = Parser.unescapeEntities(cleaned, false).codePoints()
                .anyMatch(point -> !Character.isWhitespace(point) && !Character.isSpaceChar(point)
                        && !Character.isISOControl(point) && Character.getType(point) != Character.FORMAT);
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

    record RuleTaskKey(UUID ruleId, UUID taskId) {
    }

    record AutomationChainContext(int depth, Set<RuleTaskKey> visited, AtomicInteger totalExecutions) {

        static AutomationChainContext root() {
            return new AutomationChainContext(0, Set.of(), new AtomicInteger(0));
        }

        AutomationChainContext next(RuleTaskKey key) {
            Set<RuleTaskKey> updated = new LinkedHashSet<>(visited);
            updated.add(key);
            return new AutomationChainContext(depth + 1, Collections.unmodifiableSet(updated), totalExecutions);
        }
    }
}
