package io.devflow.split.board;

import io.devflow.split.contract.board.BoardActionOutcome;
import io.devflow.split.contract.board.BoardTransactionPhase;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread-safe in-memory {@link BoardOperationStore} used by the default no-arg SPI provider
 * when no PostgreSQL {@link BoardSplitJdbcStore} is wired. Enforces identical workspace scoping,
 * optimistic versioning, ordered assignees, transaction phases, and {@link WriteTransactionNetworkGuard}.
 */
final class InMemoryBoardStore implements BoardOperationStore {

    private final Map<UUID, UUID> boardWorkspace = new ConcurrentHashMap<>();
    private final Map<UUID, BoardTaskRecord> tasks = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicInteger> workspaceCounters = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicInteger> columnPositions = new ConcurrentHashMap<>();

    @Override
    public synchronized BoardActionOutcome createTask(
            UUID workspaceId,
            UUID boardId,
            UUID columnId,
            String title,
            List<UUID> assigneeIds,
            List<BoardTransactionPhase> observedPhases
    ) {
        try (WriteTransactionNetworkGuard.Scope guard = WriteTransactionNetworkGuard.enterWriteTransaction()) {
            observedPhases.add(BoardTransactionPhase.LOCAL_TX_BEGIN);

            UUID existingWorkspace = boardWorkspace.putIfAbsent(boardId, workspaceId);
            if (existingWorkspace != null && !existingWorkspace.equals(workspaceId)) {
                observedPhases.add(BoardTransactionPhase.LOCAL_TX_ROLLBACK);
                return new BoardActionOutcome(false, 403, "AUTH_FORBIDDEN", null, 0L,
                        observedPhases, guard.networkCallAttempted());
            }

            UUID taskId = UUID.randomUUID();
            int taskNumber = workspaceCounters.computeIfAbsent(workspaceId, ignored -> new AtomicInteger())
                    .incrementAndGet();
            int position = columnPositions.computeIfAbsent(columnId, ignored -> new AtomicInteger())
                    .getAndIncrement();
            List<UUID> orderedAssignees = distinctNonNull(assigneeIds);

            tasks.put(taskId, new BoardTaskRecord(
                    taskId, workspaceId, boardId, columnId, title, orderedAssignees, 1L, position, taskNumber));
            observedPhases.add(BoardTransactionPhase.LOCAL_TX_COMMIT);
            return new BoardActionOutcome(true, 201, null, taskId, 1L,
                    observedPhases, guard.networkCallAttempted());
        }
    }

    @Override
    public BoardActionOutcome listBoardTasks(
            UUID workspaceId,
            UUID boardId,
            List<BoardTransactionPhase> observedPhases
    ) {
        UUID ownerWorkspace = boardWorkspace.get(boardId);
        if (ownerWorkspace != null && !ownerWorkspace.equals(workspaceId)) {
            return new BoardActionOutcome(false, 403, "AUTH_FORBIDDEN", null, 0L, observedPhases, false);
        }
        return new BoardActionOutcome(true, 200, null, boardId, 0L, observedPhases, false);
    }

    synchronized List<BoardTaskRecord> fetchBoardTasks(UUID workspaceId, UUID boardId) {
        UUID ownerWorkspace = boardWorkspace.get(boardId);
        if (ownerWorkspace != null && !ownerWorkspace.equals(workspaceId)) {
            return List.of();
        }
        List<BoardTaskRecord> result = new ArrayList<>();
        for (BoardTaskRecord task : tasks.values()) {
            if (task.workspaceId().equals(workspaceId) && task.boardId().equals(boardId)) {
                result.add(task);
            }
        }
        return List.copyOf(result);
    }

    @Override
    public synchronized BoardActionOutcome moveTask(
            UUID workspaceId,
            UUID taskId,
            UUID targetColumnId,
            long expectedVersion,
            List<BoardTransactionPhase> observedPhases
    ) {
        try (WriteTransactionNetworkGuard.Scope guard = WriteTransactionNetworkGuard.enterWriteTransaction()) {
            observedPhases.add(BoardTransactionPhase.LOCAL_TX_BEGIN);

            BoardTaskRecord current = tasks.get(taskId);
            if (current == null || !current.workspaceId().equals(workspaceId)) {
                observedPhases.add(BoardTransactionPhase.LOCAL_TX_ROLLBACK);
                return new BoardActionOutcome(false, 404, BoardSplitJdbcStore.CODE_NOT_FOUND, null, 0L,
                        observedPhases, guard.networkCallAttempted());
            }

            if (current.version() != expectedVersion) {
                observedPhases.add(BoardTransactionPhase.LOCAL_TX_ROLLBACK);
                return new BoardActionOutcome(false, 409, BoardSplitJdbcStore.CODE_OPTIMISTIC_CONFLICT,
                        taskId, current.version(), observedPhases, guard.networkCallAttempted());
            }

            long newVersion = current.version() + 1L;
            tasks.put(taskId, new BoardTaskRecord(
                    current.id(),
                    current.workspaceId(),
                    current.boardId(),
                    targetColumnId,
                    current.title(),
                    current.assigneeIds(),
                    newVersion,
                    current.position(),
                    current.taskNumber()
            ));
            observedPhases.add(BoardTransactionPhase.LOCAL_TX_COMMIT);
            return new BoardActionOutcome(true, 200, null, taskId, newVersion,
                    observedPhases, guard.networkCallAttempted());
        }
    }

    private static List<UUID> distinctNonNull(List<UUID> assigneeIds) {
        if (assigneeIds == null || assigneeIds.isEmpty()) {
            return List.of();
        }
        Set<UUID> ordered = new LinkedHashSet<>();
        for (UUID id : assigneeIds) {
            if (id != null) {
                ordered.add(id);
            }
        }
        return List.copyOf(ordered);
    }
}
