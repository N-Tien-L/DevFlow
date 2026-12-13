package io.devflow.board.internal;

import io.devflow.board.api.BoardMutationData;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.api.BoardRefreshTarget;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.CreateTaskLinkRequest;
import io.devflow.board.api.TaskIssueType;
import io.devflow.board.api.TaskLinkDirection;
import io.devflow.board.api.TaskLinkItemResponse;
import io.devflow.board.api.TaskLinkResponse;
import io.devflow.board.api.TaskLinksResponse;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.entity.TaskLinkEntity;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.TaskLinkDetailRow;
import io.devflow.board.internal.repository.TaskLinkEdgeRow;
import io.devflow.board.internal.repository.TaskLinkRepository;
import io.devflow.board.internal.repository.TaskRepository;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Same-board directed blocking dependencies with atomic Board-locked DFS cycle detection (T-066).
 *
 * <p>Every link write acquires the parent Board row lock ({@code FOR UPDATE}) and checks workspace
 * membership both before and after locking so concurrent writes cannot race into a cycle or
 * violate the per-direction link cap.
 */
@Service
public class TaskLinkService {

    static final int MAX_LINKS_PER_DIRECTION = 25;

    private static final Logger log = LoggerFactory.getLogger(TaskLinkService.class);

    private final TaskLinkRepository linkRepository;
    private final TaskRepository taskRepository;
    private final BoardRepository boardRepository;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardAuditService auditService;
    private final BoardRealtimePublisher realtimePublisher;
    private final TaskLinkMetrics metrics;
    private final EntityManager entityManager;
    private final Clock clock;

    public TaskLinkService(
            TaskLinkRepository linkRepository,
            TaskRepository taskRepository,
            BoardRepository boardRepository,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardAuditService auditService,
            BoardRealtimePublisher realtimePublisher,
            TaskLinkMetrics metrics,
            EntityManager entityManager,
            ObjectProvider<Clock> clockProvider) {
        this.linkRepository = linkRepository;
        this.taskRepository = taskRepository;
        this.boardRepository = boardRepository;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.realtimePublisher = realtimePublisher;
        this.metrics = metrics;
        this.entityManager = entityManager;
        this.clock = clockProvider.getIfAvailable(Clock::systemUTC);
    }

    @Transactional(readOnly = true, timeout = 4)
    public TaskLinksResponse listLinks(UUID taskId) {
        UUID actorId = actorProvider.requireUserId();
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        requireMember(actorId, task.getColumn().getBoard().getWorkspaceId());

        List<TaskLinkItemResponse> blocks = linkRepository.findBlocksByBlockerTaskId(taskId).stream()
                .map(TaskLinkService::toItemResponse)
                .toList();
        List<TaskLinkItemResponse> blockedBy = linkRepository.findBlockedByByBlockedTaskId(taskId).stream()
                .map(TaskLinkService::toItemResponse)
                .toList();
        int blockedByCount = (int) blockedBy.stream()
                .filter(item -> !item.archived() && item.statusCategory() != ColumnStatusCategory.DONE)
                .count();
        return new TaskLinksResponse(taskId, blockedByCount, blockedByCount > 0, blocks, blockedBy);
    }

    @Transactional(timeout = 6)
    public TaskLinkResponse createLink(UUID taskId, CreateTaskLinkRequest request) {
        UUID actorId = actorProvider.requireUserId();
        UUID boardId = null;
        try {
            if (request == null || request.direction() == null || request.targetTaskId() == null) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "direction and targetTaskId are required.");
            }
            boardId = taskRepository.findBoardIdByTaskId(taskId).orElseThrow(BoardApiException::notFound);
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            requireActive(board);

            TaskEntity sourceTask = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
            if (!sourceTask.getColumn().getBoard().getId().equals(boardId)) {
                throw BoardApiException.notFound();
            }
            if (taskId.equals(request.targetTaskId())) {
                throw BoardApiException.badRequest("TASK_SELF_LINK", "A task cannot depend on itself.");
            }

            TaskEntity targetTask = taskRepository.findTaskWithBoard(request.targetTaskId())
                    .orElseThrow(BoardApiException::notFound);
            if (!targetTask.getColumn().getBoard().getId().equals(boardId)) {
                // Generic 404 prevents leaking whether targetTaskId exists on another board or workspace.
                throw BoardApiException.notFound();
            }

            TaskManagementService.requireActiveTask(sourceTask);
            TaskManagementService.requireActiveTask(targetTask);

            TaskEntity blocker = request.direction() == TaskLinkDirection.BLOCKS ? sourceTask : targetTask;
            TaskEntity blocked = request.direction() == TaskLinkDirection.BLOCKS ? targetTask : sourceTask;

            if (linkRepository.existsByBlockerTaskIdAndBlockedTaskId(blocker.getId(), blocked.getId())) {
                throw BoardApiException.conflict("TASK_LINK_ALREADY_EXISTS",
                        "This dependency link already exists.");
            }
            if (linkRepository.countByBlockerTaskId(blocker.getId()) >= MAX_LINKS_PER_DIRECTION) {
                throw BoardApiException.conflict("TASK_LINK_LIMIT_REACHED",
                        "A task may block at most " + MAX_LINKS_PER_DIRECTION + " tasks.");
            }
            if (linkRepository.countByBlockedTaskId(blocked.getId()) >= MAX_LINKS_PER_DIRECTION) {
                throw BoardApiException.conflict("TASK_LINK_LIMIT_REACHED",
                        "A task may be blocked by at most " + MAX_LINKS_PER_DIRECTION + " tasks.");
            }

            List<TaskLinkEdgeRow> existingEdges = linkRepository.findEdgesByBoardId(boardId);
            if (introducesCycle(blocker.getId(), blocked.getId(), existingEdges)) {
                throw BoardApiException.unprocessableEntity("TASK_DEPENDENCY_CYCLE",
                        "Adding this dependency would create a circular dependency cycle.");
            }

            Instant createdAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
            TaskLinkEntity saved = linkRepository.saveAndFlush(
                    new TaskLinkEntity(boardId, blocker.getId(), blocked.getId(), actorId, createdAt));

            auditService.record(actorId, "LINK_CREATED", "TASK", taskId, board.getWorkspaceId(), List.of("links"));
            publishLinksChanged(boardId, blocker.getColumn().getId(), blocked.getColumn().getId(), actorId);
            metrics.record("create", "success");

            TaskLinkItemResponse targetItem = new TaskLinkItemResponse(
                    saved.getId(),
                    targetTask.getId(),
                    targetTask.getTaskKey(),
                    targetTask.getTitle(),
                    targetTask.getColumn().getId(),
                    ColumnStatusCategory.valueOf(targetTask.getColumn().getStatusCategory().name()),
                    TaskIssueType.valueOf(targetTask.getIssueType().name()),
                    targetTask.getStoryPoints(),
                    targetTask.isArchived(),
                    saved.getCreatedAt());
            return new TaskLinkResponse(
                    saved.getId(),
                    boardId,
                    blocker.getId(),
                    blocked.getId(),
                    request.direction(),
                    targetItem,
                    saved.getCreatedAt());
        } catch (BoardApiException exception) {
            metrics.record("create", outcomeFor(exception));
            logRejection("create", boardId, taskId, exception.code());
            throw exception;
        }
    }

    @Transactional(timeout = 6)
    public void deleteLink(UUID taskId, UUID linkId) {
        UUID actorId = actorProvider.requireUserId();
        UUID boardId = null;
        try {
            boardId = taskRepository.findBoardIdByTaskId(taskId).orElseThrow(BoardApiException::notFound);
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            requireActive(board);

            TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
            if (!task.getColumn().getBoard().getId().equals(boardId)) {
                throw BoardApiException.notFound();
            }
            TaskManagementService.requireActiveTask(task);

            TaskLinkEntity link = linkRepository.findByIdAndBoardId(linkId, boardId)
                    .orElseThrow(BoardApiException::notFound);
            if (!link.getBlockerTaskId().equals(taskId) && !link.getBlockedTaskId().equals(taskId)) {
                throw BoardApiException.notFound();
            }

            UUID peerTaskId = link.getBlockerTaskId().equals(taskId)
                    ? link.getBlockedTaskId()
                    : link.getBlockerTaskId();
            TaskEntity peerTask = taskRepository.findTaskWithBoard(peerTaskId)
                    .orElseThrow(BoardApiException::notFound);
            if (!peerTask.getColumn().getBoard().getId().equals(boardId)) {
                throw BoardApiException.notFound();
            }
            TaskManagementService.requireActiveTask(peerTask);

            UUID firstColumnId = task.getColumn().getId();
            UUID secondColumnId = peerTask.getColumn().getId();

            linkRepository.delete(link);
            linkRepository.flush();

            auditService.record(actorId, "LINK_DELETED", "TASK", taskId, board.getWorkspaceId(), List.of("links"));
            publishLinksChanged(boardId, firstColumnId, secondColumnId, actorId);
            metrics.record("delete", "success");
        } catch (BoardApiException exception) {
            metrics.record("delete", outcomeFor(exception));
            logRejection("delete", boardId, taskId, exception.code());
            throw exception;
        }
    }

    /**
     * Iterative DFS starting from {@code blockedId} over {@code blocker -> blocked} edges.
     * Adding {@code blockerId -> blockedId} creates a cycle iff {@code blockerId} is already
     * reachable from {@code blockedId}.
     */
    static boolean introducesCycle(UUID blockerId, UUID blockedId, List<TaskLinkEdgeRow> existingEdges) {
        if (blockerId.equals(blockedId)) {
            return true;
        }
        if (existingEdges == null || existingEdges.isEmpty()) {
            return false;
        }
        Map<UUID, List<UUID>> adjacency = new HashMap<>();
        for (TaskLinkEdgeRow edge : existingEdges) {
            adjacency.computeIfAbsent(edge.blockerTaskId(), ignored -> new ArrayList<>())
                    .add(edge.blockedTaskId());
        }
        Deque<UUID> stack = new ArrayDeque<>();
        Set<UUID> visited = new HashSet<>();
        stack.push(blockedId);
        visited.add(blockedId);
        while (!stack.isEmpty()) {
            UUID current = stack.pop();
            List<UUID> neighbors = adjacency.get(current);
            if (neighbors == null) {
                continue;
            }
            for (UUID next : neighbors) {
                if (next.equals(blockerId)) {
                    return true;
                }
                if (visited.add(next)) {
                    stack.push(next);
                }
            }
        }
        return false;
    }

    private void publishLinksChanged(UUID boardId, UUID firstColumnId, UUID secondColumnId, UUID actorId) {
        Set<UUID> affected = new LinkedHashSet<>();
        if (firstColumnId != null) {
            affected.add(firstColumnId);
        }
        if (secondColumnId != null) {
            affected.add(secondColumnId);
        }
        realtimePublisher.publish(boardId, BoardMutationType.CARD_LINKS_CHANGED,
                new BoardMutationData(null, null, null, null, null, null, List.copyOf(affected),
                        List.of("links"), List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL)),
                actorId);
    }

    private BoardEntity lockAccessibleBoard(UUID boardId, UUID actorId) {
        UUID workspaceId = boardRepository.findWorkspaceIdByBoardId(boardId)
                .orElseThrow(BoardApiException::notFound);
        requireMember(actorId, workspaceId);
        BoardEntity locked = boardRepository.findByIdForUpdate(boardId).orElseThrow(BoardApiException::notFound);
        entityManager.refresh(locked);
        requireMember(actorId, locked.getWorkspaceId());
        return locked;
    }

    private void requireMember(UUID actorId, UUID workspaceId) {
        if (!permissionService.isMember(actorId, workspaceId)) {
            throw BoardApiException.notFound();
        }
    }

    private static void requireActive(BoardEntity board) {
        if (board.isArchived()) {
            throw BoardApiException.boardArchived();
        }
    }

    private static TaskLinkItemResponse toItemResponse(TaskLinkDetailRow row) {
        String taskKey = row.taskNumber() == null
                ? null
                : String.format(Locale.ROOT, "T-%03d", row.taskNumber());
        return new TaskLinkItemResponse(
                row.linkId(),
                row.relatedTaskId(),
                taskKey,
                row.title(),
                row.columnId(),
                ColumnStatusCategory.valueOf(row.statusCategory().name()),
                row.issueType() == null ? TaskIssueType.TASK : TaskIssueType.valueOf(row.issueType().name()),
                row.storyPoints(),
                row.archived(),
                row.createdAt());
    }

    private static String outcomeFor(BoardApiException exception) {
        if ("TASK_DEPENDENCY_CYCLE".equals(exception.code())) {
            return "cycle_rejected";
        }
        return switch (exception.status().value()) {
            case 404 -> "not_found";
            case 409 -> "conflict";
            default -> "invalid";
        };
    }

    private static void logRejection(String action, UUID boardId, UUID taskId, String code) {
        log.info("Task link mutation rejected action={} boardId={} taskId={} code={} correlationId={}",
                action, boardId, taskId, code, BoardRequestContext.correlationId());
    }
}
