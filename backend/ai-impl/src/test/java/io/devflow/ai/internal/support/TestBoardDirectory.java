package io.devflow.ai.internal.support;

import io.devflow.board.api.BoardApi;
import io.devflow.board.api.BoardSummary;
import io.devflow.board.api.ProjectFacts;
import io.devflow.board.api.TaskCommentThread;
import io.devflow.board.api.TaskContext;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.board.api.TaskSummary;
import io.devflow.board.api.WorkspaceAuditSlice;
import io.devflow.board.api.WorkspaceAuditSliceQuery;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/**
 * Stands in for the Board module's {@link BoardApi} in ai-impl slice tests: tasks, contexts, and comment threads
 * from memory, counting reads so tests can prove no board data is read before the membership check passes.
 */
@Component
public class TestBoardDirectory implements BoardApi {

    private final Map<UUID, List<TaskSummary>> tasksByProject = new ConcurrentHashMap<>();
    private final Map<UUID, ProjectFacts> projectFacts = new ConcurrentHashMap<>();
    private final Map<UUID, TaskContext> contextsByTask = new ConcurrentHashMap<>();
    private final Map<String, TaskCommentThread> commentThreads = new ConcurrentHashMap<>();
    private final Map<UUID, RuntimeException> failures = new ConcurrentHashMap<>();
    private final AtomicInteger projectReads = new AtomicInteger();
    private final AtomicInteger projectFactReads = new AtomicInteger();
    private final AtomicInteger commentThreadReads = new AtomicInteger();

    public void setProjectFacts(UUID workspaceId, ProjectFacts facts) {
        projectFacts.put(workspaceId, facts);
    }

    public void setTasks(UUID projectId, List<TaskSummary> tasks) {
        tasksByProject.put(projectId, List.copyOf(tasks));
    }

    public void setTaskContext(UUID taskId, TaskContext context) {
        contextsByTask.put(taskId, context);
    }

    public void setCommentThread(TaskCommentThread thread) {
        commentThreads.put(threadKey(thread.workspaceId(), thread.taskId()), thread);
    }

    public void failReads(UUID projectId, RuntimeException failure) {
        failures.put(projectId, failure);
    }

    public void clear() {
        tasksByProject.clear();
        projectFacts.clear();
        contextsByTask.clear();
        commentThreads.clear();
        failures.clear();
        projectReads.set(0);
        projectFactReads.set(0);
        commentThreadReads.set(0);
    }

    public int projectReads() {
        return projectReads.get();
    }

    public int projectFactReads() {
        return projectFactReads.get();
    }

    public int commentThreadReads() {
        return commentThreadReads.get();
    }

    @Override
    public Optional<TaskContext> findTaskContext(UUID taskId) {
        return Optional.ofNullable(contextsByTask.get(taskId));
    }

    @Override
    public List<TaskSummary> findTasksByProject(UUID projectId) {
        projectReads.incrementAndGet();
        RuntimeException failure = failures.get(projectId);
        if (failure != null) {
            throw failure;
        }
        return tasksByProject.getOrDefault(projectId, List.of());
    }

    @Override
    public List<TaskDeadlineCandidate> findOpenAssignedTasksDueBetween(Instant from, Instant to, int limit) {
        return List.of();
    }

    @Override
    public ProjectFacts findProjectFacts(UUID workspaceId) {
        projectFactReads.incrementAndGet();
        RuntimeException failure = failures.get(workspaceId);
        if (failure != null) {
            throw failure;
        }
        ProjectFacts facts = projectFacts.get(workspaceId);
        return facts != null ? facts : new ProjectFacts(0, List.of(), List.of(), List.of(), List.of());
    }

    @Override
    public Optional<TaskSummary> findTask(UUID taskId) {
        return tasksByProject.values().stream().flatMap(List::stream)
                .filter(task -> task.taskId().equals(taskId)).findFirst();
    }

    @Override
    public Optional<BoardSummary> findBoard(UUID boardId) {
        return Optional.empty();
    }

    @Override
    public List<UUID> findTaskWatcherIds(UUID taskId) {
        return List.of();
    }

    @Override
    public Optional<TaskCommentThread> findTaskCommentThread(UUID workspaceId, UUID taskId, int maxComments) {
        commentThreadReads.incrementAndGet();
        RuntimeException failure = failures.get(workspaceId);
        if (failure != null) {
            throw failure;
        }
        TaskCommentThread thread = commentThreads.get(threadKey(workspaceId, taskId));
        if (thread == null) {
            return Optional.empty();
        }
        int bound = Math.max(1, Math.min(maxComments, TaskCommentThread.MAX_COMMENTS));
        if (thread.comments().size() <= bound) {
            return Optional.of(thread);
        }
        return Optional.of(new TaskCommentThread(
                thread.taskId(),
                thread.workspaceId(),
                thread.boardId(),
                thread.title(),
                thread.description(),
                thread.status(),
                thread.active(),
                thread.totalCommentCount(),
                true,
                thread.comments().subList(0, bound)));
    }

    @Override
    public WorkspaceAuditSlice findWorkspaceAuditSlice(WorkspaceAuditSliceQuery query) {
        return WorkspaceAuditSlice.empty();
    }

    private static String threadKey(UUID workspaceId, UUID taskId) {
        return workspaceId + "/" + taskId;
    }
}
