package io.devflow.board.internal;

import io.devflow.board.api.BoardMutationData;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.api.BoardRefreshTarget;
import io.devflow.board.api.CreateChecklistItemRequest;
import io.devflow.board.api.TaskChecklistItemResponse;
import io.devflow.board.internal.dto.PatchChecklistItemRequest;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.TaskChecklistItemEntity;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.TaskChecklistItemRepository;
import io.devflow.board.internal.repository.TaskRepository;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jsoup.Jsoup;
import org.jsoup.parser.Parser;
import org.jsoup.safety.Safelist;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ordered, bounded task checklist management under the Board write lock protocol (T-065).
 *
 * <p>All mutations acquire the owning Board pessimistic write lock so per-task capacity caps and
 * contiguous zero-based positions stay consistent across concurrent requests.
 */
@Service
public class TaskChecklistService {

    static final int MAX_ITEMS_PER_TASK = 50;
    private static final int MAX_TITLE_CODE_POINTS = 255;

    private static final Logger log = LoggerFactory.getLogger(TaskChecklistService.class);

    private final TaskChecklistItemRepository checklistRepository;
    private final TaskRepository taskRepository;
    private final BoardRepository boardRepository;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardAuditService auditService;
    private final BoardRealtimePublisher realtimePublisher;
    private final TaskChecklistMetrics metrics;
    private final BoardAutomationEngine automationEngine;
    private final EntityManager entityManager;

    public TaskChecklistService(
            TaskChecklistItemRepository checklistRepository,
            TaskRepository taskRepository,
            BoardRepository boardRepository,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardAuditService auditService,
            BoardRealtimePublisher realtimePublisher,
            TaskChecklistMetrics metrics,
            BoardAutomationEngine automationEngine,
            EntityManager entityManager) {
        this.checklistRepository = checklistRepository;
        this.taskRepository = taskRepository;
        this.boardRepository = boardRepository;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.realtimePublisher = realtimePublisher;
        this.metrics = metrics;
        this.automationEngine = automationEngine;
        this.entityManager = entityManager;
    }

    @Transactional(readOnly = true)
    public List<TaskChecklistItemResponse> listItems(UUID taskId) {
        UUID actorId = actorProvider.requireUserId();
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        requireMember(actorId, task.getColumn().getBoard().getWorkspaceId());
        return checklistRepository.findByTaskIdOrderByPositionAscIdAsc(taskId).stream()
                .map(TaskChecklistService::toResponse)
                .toList();
    }

    @Transactional(timeout = 6)
    public TaskChecklistItemResponse createItem(UUID taskId, CreateChecklistItemRequest request) {
        UUID actorId = actorProvider.requireUserId();
        try {
            TaskEntity task = lockAccessibleTask(taskId, actorId);
            BoardEntity board = task.getColumn().getBoard();
            requireWritableTask(task);
            if (request == null) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "Checklist item data is required.");
            }
            String title = cleanTitle(request.title());

            List<TaskChecklistItemEntity> items = new ArrayList<>(
                    checklistRepository.findByTaskIdOrderByPositionAscIdAsc(taskId));
            if (items.size() >= MAX_ITEMS_PER_TASK) {
                throw BoardApiException.conflict("CHECKLIST_LIMIT_REACHED",
                        "A task may have at most 50 checklist items.");
            }
            normalizePositions(items);

            TaskChecklistItemEntity saved = checklistRepository.saveAndFlush(
                    new TaskChecklistItemEntity(taskId, title, items.size(), actorId));
            auditService.record(actorId, "UPDATE", "TASK", taskId, board.getWorkspaceId(), List.of("checklist"));
            publishChecklistChanged(board.getId(), task, actorId);
            metrics.recordChecklistAfterCommit("create", "success");
            log.info("Created checklist item correlationId={} taskId={} boardId={} itemCount={}",
                    BoardRequestContext.correlationId(), taskId, board.getId(), items.size() + 1);
            return toResponse(saved);
        } catch (BoardApiException exception) {
            metrics.recordChecklist("create", "rejected");
            throw exception;
        }
    }

    @Transactional(timeout = 6)
    public TaskChecklistItemResponse updateItem(UUID taskId, UUID itemId, PatchChecklistItemRequest request) {
        UUID actorId = actorProvider.requireUserId();
        try {
            TaskEntity task = lockAccessibleTask(taskId, actorId);
            BoardEntity board = task.getColumn().getBoard();
            requireWritableTask(task);
            validatePatchFields(request == null ? Set.of() : request.unknownFields());
            if (request == null || request.suppliedFields().isEmpty()) {
                throw BoardApiException.badRequest("EMPTY_PATCH", "At least one supported field is required.");
            }

            List<TaskChecklistItemEntity> items = new ArrayList<>(
                    checklistRepository.findByTaskIdOrderByPositionAscIdAsc(taskId));
            int currentIndex = indexOf(items, itemId);
            if (currentIndex < 0) {
                throw BoardApiException.notFound();
            }
            TaskChecklistItemEntity target = items.get(currentIndex);
            boolean wasAllCompleted = !items.isEmpty() && items.stream().allMatch(TaskChecklistItemEntity::isCompleted);
            boolean changed = false;

            if (request.hasTitle()) {
                String title = cleanTitle(request.title());
                if (!title.equals(target.getTitle())) {
                    target.setTitle(title);
                    changed = true;
                }
            }

            if (request.hasCompleted()) {
                Boolean completed = request.completed();
                if (completed == null) {
                    throw BoardApiException.badRequest("INVALID_COMPLETED", "completed cannot be null.");
                }
                if (target.isCompleted() != completed) {
                    target.setCompleted(completed);
                    changed = true;
                }
            }

            if (request.hasPosition()) {
                Integer requestedPosition = request.position();
                if (requestedPosition == null || requestedPosition < 0 || requestedPosition >= items.size()) {
                    throw BoardApiException.badRequest("INVALID_POSITION",
                            "position must be between 0 and " + (items.size() - 1) + ".");
                }
                List<TaskChecklistItemEntity> reordered = new ArrayList<>(items);
                TaskChecklistItemEntity moving = reordered.remove(currentIndex);
                reordered.add(requestedPosition, moving);
                for (int index = 0; index < reordered.size(); index++) {
                    TaskChecklistItemEntity item = reordered.get(index);
                    if (!item.getId().equals(items.get(index).getId()) || item.getPosition() != index) {
                        changed = true;
                    }
                    item.setPosition(index);
                }
            }

            if (changed) {
                checklistRepository.flush();
                auditService.record(actorId, "UPDATE", "TASK", taskId, board.getWorkspaceId(), List.of("checklist"));
                publishChecklistChanged(board.getId(), task, actorId);
                boolean isNowAllCompleted = !items.isEmpty()
                        && items.stream().allMatch(TaskChecklistItemEntity::isCompleted);
                if (!wasAllCompleted && isNowAllCompleted) {
                    automationEngine.onChecklistCompleted(board, task, actorId);
                }
                metrics.recordChecklistAfterCommit("update", "success");
                log.info("Updated checklist item correlationId={} taskId={} boardId={} itemCount={}",
                        BoardRequestContext.correlationId(), taskId, board.getId(), items.size());
            } else {
                metrics.recordChecklistAfterCommit("update", "noop");
            }
            return toResponse(target);
        } catch (BoardApiException exception) {
            metrics.recordChecklist("update", "rejected");
            throw exception;
        }
    }

    @Transactional(timeout = 6)
    public void deleteItem(UUID taskId, UUID itemId) {
        UUID actorId = actorProvider.requireUserId();
        try {
            TaskEntity task = lockAccessibleTask(taskId, actorId);
            BoardEntity board = task.getColumn().getBoard();
            requireWritableTask(task);

            List<TaskChecklistItemEntity> items = new ArrayList<>(
                    checklistRepository.findByTaskIdOrderByPositionAscIdAsc(taskId));
            int index = indexOf(items, itemId);
            if (index < 0) {
                throw BoardApiException.notFound();
            }
            boolean wasAllCompleted = !items.isEmpty() && items.stream().allMatch(TaskChecklistItemEntity::isCompleted);
            TaskChecklistItemEntity target = items.remove(index);
            checklistRepository.delete(target);
            normalizePositions(items);
            checklistRepository.flush();

            auditService.record(actorId, "UPDATE", "TASK", taskId, board.getWorkspaceId(), List.of("checklist"));
            publishChecklistChanged(board.getId(), task, actorId);
            boolean isNowAllCompleted = !items.isEmpty()
                    && items.stream().allMatch(TaskChecklistItemEntity::isCompleted);
            if (!wasAllCompleted && isNowAllCompleted) {
                automationEngine.onChecklistCompleted(board, task, actorId);
            }
            metrics.recordChecklistAfterCommit("delete", "success");
            log.info("Deleted checklist item correlationId={} taskId={} boardId={} itemCount={}",
                    BoardRequestContext.correlationId(), taskId, board.getId(), items.size());
        } catch (BoardApiException exception) {
            metrics.recordChecklist("delete", "rejected");
            throw exception;
        }
    }

    private TaskEntity lockAccessibleTask(UUID taskId, UUID actorId) {
        UUID boardId = taskRepository.findBoardIdByTaskId(taskId).orElseThrow(BoardApiException::notFound);
        UUID workspaceId = boardRepository.findWorkspaceIdByBoardId(boardId).orElseThrow(BoardApiException::notFound);
        requireMember(actorId, workspaceId);
        BoardEntity board = boardRepository.findByIdForUpdate(boardId).orElseThrow(BoardApiException::notFound);
        entityManager.refresh(board);
        requireMember(actorId, board.getWorkspaceId());
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        if (!task.getColumn().getBoard().getId().equals(boardId)) {
            throw BoardApiException.notFound();
        }
        return task;
    }

    private void requireMember(UUID actorId, UUID workspaceId) {
        if (!permissionService.isMember(actorId, workspaceId)) {
            throw BoardApiException.notFound();
        }
    }

    private static void requireWritableTask(TaskEntity task) {
        if (task.getColumn().getBoard().isArchived()) {
            throw BoardApiException.boardArchived();
        }
        TaskManagementService.requireActiveTask(task);
    }

    private void publishChecklistChanged(UUID boardId, TaskEntity task, UUID actorId) {
        UUID columnId = task.getColumn().getId();
        realtimePublisher.publish(boardId, BoardMutationType.CARD_CHECKLIST_CHANGED,
                new BoardMutationData(task.getId(), columnId, null, null, null, null, List.of(columnId),
                        List.of("checklist"),
                        List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL)), actorId);
    }

    private static void validatePatchFields(Set<String> unknownFields) {
        if (!unknownFields.isEmpty()) {
            throw BoardApiException.badRequest("UNKNOWN_FIELDS", "The request contains unsupported fields.");
        }
    }

    private static String cleanTitle(String raw) {
        if (raw == null) {
            throw BoardApiException.badRequest("CHECKLIST_TITLE_REQUIRED", "title is required.");
        }
        String cleaned = Jsoup.clean(raw, Safelist.none()).strip();
        boolean hasVisibleText = Parser.unescapeEntities(cleaned, false).codePoints()
                .anyMatch(point -> !Character.isWhitespace(point) && !Character.isSpaceChar(point)
                        && !Character.isISOControl(point) && Character.getType(point) != Character.FORMAT);
        if (!hasVisibleText) {
            throw BoardApiException.badRequest("CHECKLIST_TITLE_REQUIRED", "title must contain visible text.");
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_TITLE_CODE_POINTS
                || cleaned.length() > MAX_TITLE_CODE_POINTS) {
            throw BoardApiException.badRequest("CHECKLIST_TITLE_TOO_LONG", "title exceeds 255 characters.");
        }
        return cleaned;
    }

    private static int indexOf(List<TaskChecklistItemEntity> items, UUID itemId) {
        for (int index = 0; index < items.size(); index++) {
            if (items.get(index).getId().equals(itemId)) {
                return index;
            }
        }
        return -1;
    }

    private static void normalizePositions(List<TaskChecklistItemEntity> items) {
        for (int index = 0; index < items.size(); index++) {
            items.get(index).setPosition(index);
        }
    }

    private static TaskChecklistItemResponse toResponse(TaskChecklistItemEntity item) {
        return new TaskChecklistItemResponse(
                item.getId(),
                item.getTaskId(),
                item.getTitle(),
                item.isCompleted(),
                item.getPosition(),
                item.getCreatedBy(),
                item.getCreatedAt(),
                item.getUpdatedAt());
    }
}
