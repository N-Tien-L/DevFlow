package io.devflow.board.internal;

import io.devflow.board.api.TaskWatchersResponse;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.entity.TaskWatcherEntity;
import io.devflow.board.internal.entity.TaskWatcherId;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.board.internal.repository.TaskWatcherRepository;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persistent, bounded, idempotent task watcher subscriptions under the Board write lock protocol (T-065).
 *
 * <p>Newly persisted subscriptions publish an after-commit {@code task.watcher_subscribed} event via
 * {@link TaskEventPublisher}; idempotent repeats and rollbacks emit no event.
 */
@Service
public class TaskWatcherService {

    static final int MAX_WATCHERS_PER_TASK = 100;

    private static final Logger log = LoggerFactory.getLogger(TaskWatcherService.class);

    public record SubscribeResult(TaskWatchersResponse response, boolean created) {
    }

    private final TaskWatcherRepository watcherRepository;
    private final TaskRepository taskRepository;
    private final BoardRepository boardRepository;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardAuditService auditService;
    private final TaskEventPublisher taskEventPublisher;
    private final TaskChecklistMetrics metrics;
    private final EntityManager entityManager;
    private final Clock clock;

    public TaskWatcherService(
            TaskWatcherRepository watcherRepository,
            TaskRepository taskRepository,
            BoardRepository boardRepository,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardAuditService auditService,
            TaskEventPublisher taskEventPublisher,
            TaskChecklistMetrics metrics,
            EntityManager entityManager,
            ObjectProvider<Clock> clockProvider) {
        this.watcherRepository = watcherRepository;
        this.taskRepository = taskRepository;
        this.boardRepository = boardRepository;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.taskEventPublisher = taskEventPublisher;
        this.metrics = metrics;
        this.entityManager = entityManager;
        this.clock = clockProvider.getIfAvailable(Clock::systemUTC);
    }

    @Transactional(readOnly = true)
    public TaskWatchersResponse getWatchers(UUID taskId) {
        UUID actorId = actorProvider.requireUserId();
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        requireMember(actorId, task.getColumn().getBoard().getWorkspaceId());
        return snapshot(taskId, actorId);
    }

    @Transactional(timeout = 6)
    public SubscribeResult subscribe(UUID taskId) {
        UUID actorId = actorProvider.requireUserId();
        try {
            TaskEntity task = lockAccessibleTask(taskId, actorId);
            BoardEntity board = task.getColumn().getBoard();
            requireWritableTask(task);

            if (watcherRepository.findByTaskIdAndUserId(taskId, actorId).isPresent()) {
                metrics.recordWatcherAfterCommit("subscribe", "noop");
                return new SubscribeResult(snapshot(taskId, actorId), false);
            }
            if (watcherRepository.countByTaskId(taskId) >= MAX_WATCHERS_PER_TASK) {
                throw BoardApiException.conflict("WATCHER_LIMIT_REACHED",
                        "A task may have at most 100 watchers.");
            }

            watcherRepository.saveAndFlush(new TaskWatcherEntity(
                    new TaskWatcherId(taskId, actorId), clock.instant()));
            auditService.record(actorId, "UPDATE", "TASK", taskId, board.getWorkspaceId(), List.of("watchers"));
            taskEventPublisher.publishWatcherSubscribed(
                    taskId, board.getId(), board.getWorkspaceId(), actorId, actorId);
            metrics.recordWatcherAfterCommit("subscribe", "success");
            TaskWatchersResponse response = snapshot(taskId, actorId);
            log.info("Subscribed task watcher correlationId={} taskId={} boardId={} watcherCount={}",
                    BoardRequestContext.correlationId(), taskId, board.getId(), response.watcherCount());
            return new SubscribeResult(response, true);
        } catch (BoardApiException exception) {
            metrics.recordWatcher("subscribe", "rejected");
            throw exception;
        }
    }

    @Transactional(timeout = 6)
    public void unsubscribe(UUID taskId) {
        UUID actorId = actorProvider.requireUserId();
        try {
            TaskEntity task = lockAccessibleTask(taskId, actorId);
            BoardEntity board = task.getColumn().getBoard();
            requireWritableTask(task);

            TaskWatcherEntity existing = watcherRepository.findByTaskIdAndUserId(taskId, actorId).orElse(null);
            if (existing == null) {
                metrics.recordWatcherAfterCommit("unsubscribe", "noop");
                return;
            }
            watcherRepository.delete(existing);
            watcherRepository.flush();
            auditService.record(actorId, "UPDATE", "TASK", taskId, board.getWorkspaceId(), List.of("watchers"));
            metrics.recordWatcherAfterCommit("unsubscribe", "success");
            log.info("Unsubscribed task watcher correlationId={} taskId={} boardId={}",
                    BoardRequestContext.correlationId(), taskId, board.getId());
        } catch (BoardApiException exception) {
            metrics.recordWatcher("unsubscribe", "rejected");
            throw exception;
        }
    }

    private TaskWatchersResponse snapshot(UUID taskId, UUID actorId) {
        List<UUID> watcherIds = watcherRepository.findWatcherUserIdsByTaskId(taskId);
        return new TaskWatchersResponse(taskId, watcherIds.size(), watcherIds.contains(actorId), watcherIds);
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
}
