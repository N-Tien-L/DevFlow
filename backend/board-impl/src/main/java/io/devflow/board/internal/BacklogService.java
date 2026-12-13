package io.devflow.board.internal;

import io.devflow.board.api.BacklogResponse;
import io.devflow.board.api.BacklogTaskItem;
import io.devflow.board.api.BoardMutationData;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.api.BoardRefreshTarget;
import io.devflow.board.api.ReorderBacklogTaskRequest;
import io.devflow.board.api.ReorderBacklogTaskResponse;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Product backlog listing and O(1)-row fractional LexoRank reprioritization under the Board write lock.
 */
@Service
public class BacklogService {

    private static final Logger log = LoggerFactory.getLogger(BacklogService.class);

    private final BoardRepository boardRepository;
    private final TaskRepository taskRepository;
    private final BacklogTaskAssembler taskAssembler;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardAuditService auditService;
    private final BoardRealtimePublisher realtimePublisher;
    private final EntityManager entityManager;
    private final TransactionTemplate readTx;
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    public BacklogService(
            BoardRepository boardRepository,
            TaskRepository taskRepository,
            BacklogTaskAssembler taskAssembler,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardAuditService auditService,
            BoardRealtimePublisher realtimePublisher,
            EntityManager entityManager,
            PlatformTransactionManager transactionManager,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.boardRepository = boardRepository;
        this.taskRepository = taskRepository;
        this.taskAssembler = taskAssembler;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.realtimePublisher = realtimePublisher;
        this.entityManager = entityManager;
        this.meterRegistryProvider = meterRegistryProvider;
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
        this.readTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        this.readTx.setTimeout(5);
    }

    public BacklogResponse getBacklog(UUID boardId) {
        UUID actorId = actorProvider.requireUserId();
        UUID workspaceId = boardRepository.findWorkspaceIdByBoardId(boardId)
                .orElseThrow(BoardApiException::notFound);
        requireMember(actorId, workspaceId);

        return readTx.execute(ignored -> {
            List<TaskEntity> tasks = taskRepository.findActiveBacklogByBoardId(boardId);
            List<BacklogTaskItem> items = taskAssembler.toItems(tasks);
            int totalPoints = items.stream()
                    .mapToInt(item -> item.storyPoints() == null ? 0 : item.storyPoints())
                    .sum();
            return new BacklogResponse(boardId, workspaceId, items.size(), totalPoints, items);
        });
    }

    @Transactional(timeout = 6)
    public ReorderBacklogTaskResponse reorderTask(UUID boardId, ReorderBacklogTaskRequest request) {
        String outcome = "success";
        try {
            UUID actorId = actorProvider.requireUserId();
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            if (board.isArchived()) {
                throw BoardApiException.boardArchived();
            }
            if (request == null || request.taskId() == null) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "taskId is required.");
            }

            UUID taskId = request.taskId();
            UUID previousTaskId = request.previousTaskId();
            UUID nextTaskId = request.nextTaskId();
            if (taskId.equals(previousTaskId) || taskId.equals(nextTaskId)
                    || (previousTaskId != null && previousTaskId.equals(nextTaskId))) {
                throw BoardApiException.badRequest("INVALID_ANCHOR",
                        "taskId, previousTaskId, and nextTaskId must reference distinct backlog tasks.");
            }

            Set<UUID> requestedIds = new LinkedHashSet<>();
            requestedIds.add(taskId);
            if (previousTaskId != null) {
                requestedIds.add(previousTaskId);
            }
            if (nextTaskId != null) {
                requestedIds.add(nextTaskId);
            }

            Map<UUID, TaskEntity> loadedById = taskRepository.findAllByBoardIdAndIdIn(boardId, requestedIds).stream()
                    .collect(Collectors.toMap(TaskEntity::getId, Function.identity()));
            if (loadedById.size() != requestedIds.size()) {
                throw BoardApiException.notFound();
            }

            TaskEntity targetTask = loadedById.get(taskId);
            if (targetTask.isArchived()) {
                throw BoardApiException.conflict("TASK_ARCHIVED", "Restore the card before reordering it.");
            }
            if (targetTask.getSprintId() != null) {
                throw BoardApiException.conflict("TASK_NOT_IN_BACKLOG",
                        "Remove the task from its sprint before reordering it in the backlog.");
            }

            if (previousTaskId != null) {
                TaskEntity prev = loadedById.get(previousTaskId);
                if (prev.isArchived()) {
                    throw BoardApiException.conflict("TASK_ARCHIVED", "Cannot anchor relative to an archived card.");
                }
                if (prev.getSprintId() != null) {
                    throw BoardApiException.badRequest("INVALID_ANCHOR", "Anchor tasks must belong to the backlog.");
                }
            }
            if (nextTaskId != null) {
                TaskEntity next = loadedById.get(nextTaskId);
                if (next.isArchived()) {
                    throw BoardApiException.conflict("TASK_ARCHIVED", "Cannot anchor relative to an archived card.");
                }
                if (next.getSprintId() != null) {
                    throw BoardApiException.badRequest("INVALID_ANCHOR", "Anchor tasks must belong to the backlog.");
                }
            }

            List<TaskEntity> backlog = taskRepository.findActiveBacklogByBoardId(boardId);
            List<TaskEntity> withoutTarget = backlog.stream()
                    .filter(candidate -> !candidate.getId().equals(taskId))
                    .toList();

            if (previousTaskId == null && nextTaskId == null) {
                if (withoutTarget.isEmpty()) {
                    if (LexoRankUtil.needsRebalance(targetTask.getBacklogRank())) {
                        targetTask.setBacklogRank(LexoRankUtil.initialRank(0));
                        taskRepository.flush();
                    }
                    return new ReorderBacklogTaskResponse(taskId, boardId, targetTask.getBacklogRank(), false);
                }
                throw BoardApiException.badRequest("INVALID_ANCHOR",
                        "Either previousTaskId or nextTaskId must be specified when reordering multiple backlog tasks.");
            }

            int prevIdx = previousTaskId == null ? -1 : indexOf(withoutTarget, previousTaskId);
            int nextIdx = nextTaskId == null ? -1 : indexOf(withoutTarget, nextTaskId);
            if ((previousTaskId != null && prevIdx < 0) || (nextTaskId != null && nextIdx < 0)) {
                throw BoardApiException.badRequest("INVALID_ANCHOR", "Anchor tasks must belong to the active backlog.");
            }
            if (prevIdx >= 0 && nextIdx >= 0 && prevIdx >= nextIdx) {
                throw BoardApiException.badRequest("INVALID_ANCHOR",
                        "previousTaskId must precede nextTaskId in backlog order.");
            }

            int insertIdx = prevIdx >= 0 ? prevIdx + 1 : nextIdx;
            TaskEntity left = insertIdx > 0 ? withoutTarget.get(insertIdx - 1) : null;
            TaskEntity right = insertIdx < withoutTarget.size() ? withoutTarget.get(insertIdx) : null;

            String leftRank = left == null ? null : left.getBacklogRank();
            String rightRank = right == null ? null : right.getBacklogRank();

            boolean leftValid = left == null || (leftRank != null && LexoRankUtil.isValidRank(leftRank));
            boolean rightValid = right == null || (rightRank != null && LexoRankUtil.isValidRank(rightRank));
            boolean strictlyOrderedNeighbors = leftValid && rightValid
                    && (leftRank == null || rightRank == null || leftRank.compareTo(rightRank) < 0);

            String existingRank = targetTask.getBacklogRank();
            boolean alreadyInPlace = strictlyOrderedNeighbors
                    && !LexoRankUtil.needsRebalance(existingRank)
                    && (leftRank == null || leftRank.compareTo(existingRank) < 0)
                    && (rightRank == null || existingRank.compareTo(rightRank) < 0);
            if (alreadyInPlace) {
                return new ReorderBacklogTaskResponse(taskId, boardId, existingRank, false);
            }

            boolean rebalanced = false;
            Optional<String> candidateRank = strictlyOrderedNeighbors
                    ? LexoRankUtil.tryBetween(leftRank, rightRank)
                    : Optional.empty();

            if (candidateRank.isPresent()) {
                targetTask.setBacklogRank(candidateRank.get());
            } else {
                List<TaskEntity> reordered = new ArrayList<>(withoutTarget.size() + 1);
                reordered.addAll(withoutTarget);
                reordered.add(insertIdx, targetTask);
                List<String> freshRanks = LexoRankUtil.generateInitialRanks(reordered.size());
                for (int i = 0; i < reordered.size(); i++) {
                    reordered.get(i).setBacklogRank(freshRanks.get(i));
                }
                rebalanced = true;
                outcome = "rebalanced";
                log.info("Rebalanced backlog ranks boardId={} taskCount={}", boardId, reordered.size());
            }

            taskRepository.flush();
            auditService.record(actorId, "REORDER", "TASK", taskId, board.getWorkspaceId(), List.of("backlogRank"));
            realtimePublisher.publish(boardId, BoardMutationType.BACKLOG_UPDATED,
                    new BoardMutationData(taskId, targetTask.getColumn().getId(), null, null, null, null,
                            List.of(), List.of("backlogRank"), List.of(BoardRefreshTarget.BACKLOG)),
                    actorId);

            return new ReorderBacklogTaskResponse(taskId, boardId, targetTask.getBacklogRank(), rebalanced);
        } catch (BoardApiException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            recordReorderMetric(outcome);
        }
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

    private static int indexOf(List<TaskEntity> tasks, UUID targetId) {
        for (int i = 0; i < tasks.size(); i++) {
            if (tasks.get(i).getId().equals(targetId)) {
                return i;
            }
        }
        return -1;
    }

    private static String outcomeFor(BoardApiException ex) {
        return switch (ex.status().value()) {
            case 400 -> "invalid";
            case 401, 403, 404 -> "denied";
            case 409 -> "conflict";
            case 429 -> "rate_limited";
            default -> "error";
        };
    }

    private void recordReorderMetric(String outcome) {
        try {
            MeterRegistry registry = meterRegistryProvider.getIfAvailable();
            if (registry != null) {
                registry.counter("devflow.board.backlog.reorders", "outcome", outcome).increment();
            }
        } catch (RuntimeException ignored) {
            // Metrics failures must never fail backlog writes.
        }
    }
}
