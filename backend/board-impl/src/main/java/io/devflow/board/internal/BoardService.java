package io.devflow.board.internal;

import io.devflow.board.api.BoardApi;
import io.devflow.board.api.BoardSummary;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.board.api.TaskSummary;
import io.devflow.board.api.TaskContext;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.board.internal.repository.TaskWatcherRepository;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read-only public BoardApi implementation. Project ids represent workspace ids. */
@Service
@Transactional(readOnly = true)
public class BoardService implements BoardApi {

    /** Upper bound on one deadline-candidate read, whatever the caller asks for. */
    static final int MAX_DEADLINE_CANDIDATES = 5000;

    private final TaskRepository taskRepository;
    private final BoardRepository boardRepository;
    private final TaskWatcherRepository watcherRepository;

    public BoardService(
            TaskRepository taskRepository,
            BoardRepository boardRepository,
            TaskWatcherRepository watcherRepository) {
        this.taskRepository = taskRepository;
        this.boardRepository = boardRepository;
        this.watcherRepository = watcherRepository;
    }

    @Override
    public List<TaskSummary> findTasksByProject(UUID projectId) {
        return taskRepository.findActiveByWorkspaceIdInDisplayOrder(projectId).stream()
                .map(this::toSummary)
                .toList();
    }

    @Override
    public Optional<TaskContext> findTaskContext(UUID taskId) {
        return taskRepository.findTaskWithBoard(taskId).map(BoardService::taskContext);
    }

    @Override
    public Map<UUID, TaskContext> findTaskContexts(Set<UUID> taskIds) {
        if (taskIds.size() > 100) throw new IllegalArgumentException("At most 100 task IDs are supported");
        if (taskIds.isEmpty()) return Map.of();
        return taskRepository.findByIdIn(taskIds).stream().collect(Collectors.toUnmodifiableMap(
                TaskEntity::getId, BoardService::taskContext));
    }

    private static TaskContext taskContext(TaskEntity task) {
        var board = task.getColumn().getBoard();
        return new TaskContext(board.getWorkspaceId(), board.getId(), task.getAssigneeId(),
                !board.isArchived() && !task.isArchived());
    }

    @Override
    public Optional<TaskSummary> findTask(UUID taskId) {
        return taskRepository.findTaskWithBoard(taskId).map(this::toSummary);
    }

    @Override
    public Optional<BoardSummary> findBoard(UUID boardId) {
        if (boardId == null) return Optional.empty();
        return boardRepository.findById(boardId).map(board -> new BoardSummary(
                board.getId(),
                board.getWorkspaceId(),
                board.getName(),
                board.getDescription(),
                board.isArchived(),
                board.getCreatedAt(),
                board.getUpdatedAt()));
    }

    /** A stuck candidate read fails after this long instead of holding the caller (the AI scan thread). */
    static final int DEADLINE_CANDIDATES_TIMEOUT_SECONDS = 10;

    @Override
    @Transactional(readOnly = true, timeout = DEADLINE_CANDIDATES_TIMEOUT_SECONDS)
    public List<TaskDeadlineCandidate> findOpenAssignedTasksDueBetween(Instant from, Instant to, int limit) {
        if (from == null || to == null || from.isAfter(to)) {
            throw new IllegalArgumentException("A valid due-date range is required");
        }
        if (limit < 1 || limit > MAX_DEADLINE_CANDIDATES) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_DEADLINE_CANDIDATES);
        }
        return taskRepository.findOpenAssignedDueBetween(from, to, PageRequest.of(0, limit)).stream()
                .map(row -> new TaskDeadlineCandidate(row.taskId(), row.workspaceId(), row.assigneeId(),
                        row.dueDate(), ColumnStatusCategory.valueOf(row.statusCategory().name())))
                .toList();
    }

    @Override
    public List<UUID> findTaskWatcherIds(UUID taskId) {
        if (taskId == null) {
            return List.of();
        }
        return watcherRepository.findWatcherUserIdsByTaskId(taskId);
    }

    private TaskSummary toSummary(TaskEntity task) {
        UUID workspaceId = task.getColumn().getBoard().getWorkspaceId();
        String status = task.getColumn().getStatusCategory().name();
        return new TaskSummary(
                task.getId(),
                workspaceId,
                task.getTitle(),
                status,
                task.getAssigneeId(),
                task.getDueDate() == null ? null : task.getDueDate().atZone(ZoneOffset.UTC).toLocalDate());
    }
}
