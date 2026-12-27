package io.devflow.split;

import io.devflow.board.api.BoardApi;
import io.devflow.board.api.BoardSummary;
import io.devflow.board.api.TaskContext;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.board.api.TaskSummary;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Only repository registration needs BoardApi. The private result contains a scoped existence decision. */
record GitCiOwnerBoardReads(GitCiOwnerAccess access) implements BoardApi {
    @Override
    public Optional<BoardSummary> findBoard(UUID boardId) {
        UUID workspace = access.authorizedWorkspace();
        return access.boardRead("board", workspace, boardId)
                ? Optional.of(new BoardSummary(boardId, workspace, null, null, false, null, null))
                : Optional.empty();
    }

    @Override public Optional<TaskSummary> findTask(UUID taskId) { throw unsupported(); }
    @Override public Optional<TaskContext> findTaskContext(UUID taskId) { throw unsupported(); }
    @Override public Map<UUID, TaskContext> findTaskContexts(Set<UUID> taskIds) { throw unsupported(); }
    @Override public List<TaskSummary> findTasksByProject(UUID projectId) { throw unsupported(); }
    @Override public List<UUID> findTaskWatcherIds(UUID taskId) { throw unsupported(); }
    @Override public List<TaskDeadlineCandidate> findOpenAssignedTasksDueBetween(Instant from, Instant to, int limit) {
        throw unsupported();
    }

    private static UnsupportedOperationException unsupported() {
        return new UnsupportedOperationException("Board read unavailable to GitCI REST");
    }
}
