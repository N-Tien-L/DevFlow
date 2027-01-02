package io.devflow.board.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Public interface of the Board module (ARCHITECTURE.md Section 3: Board owns boards,
 * lists, cards/tasks, assignees, due dates, comments, activity history). This is the ONLY
 * way other modules may read Board state synchronously — e.g. the AI service needs it to
 * answer project Q&amp;A (PRODUCT_SPEC.md Section 5.2b). Mutations requested by other
 * modules go through the event bus (Section 4).
 *
 * <p>Implementations live in {@code board-impl} and are never imported directly.
 */
public interface BoardApi {
    default Optional<TaskContext> findTaskContext(UUID taskId) { return Optional.empty(); }

    /** Resolve a page of at most 100 task IDs for notification eligibility and mute handling. */
    default Map<UUID, TaskContext> findTaskContexts(Set<UUID> taskIds) {
        if (taskIds.size() > 100) throw new IllegalArgumentException("At most 100 task IDs are supported");
        var contexts = new java.util.HashMap<UUID, TaskContext>();
        taskIds.forEach(id -> findTaskContext(id).ifPresent(context -> contexts.put(id, context)));
        return Map.copyOf(contexts);
    }

    /** All tasks of a project — input for conversational project Q&amp;A (PRODUCT_SPEC 5.2b). */
    List<TaskSummary> findTasksByProject(UUID projectId);

    /** The facts that project questions, planning and alerts are answered from. Read-only, scoped to one workspace. */
    default ProjectFacts findProjectFacts(UUID workspaceId) {
        throw new UnsupportedOperationException("findProjectFacts is not implemented");
    }

    /** Titles of the checklist of one task in display order, at most 100. Empty for a task of another workspace. */
    default List<String> findTaskChecklist(UUID workspaceId, UUID taskId) {
        throw new UnsupportedOperationException("findTaskChecklist is not implemented");
    }

    /** Items of the checklist of one task in display order with their ticked state, at most 100. Empty for a task of another workspace. */
    default List<TaskChecklistItem> findTaskChecklistItems(UUID workspaceId, UUID taskId) {
        throw new UnsupportedOperationException("findTaskChecklistItems is not implemented");
    }

    /** Single task lookup, e.g. to attach a CI failure summary (PRODUCT_SPEC 5.2a). */
    Optional<TaskSummary> findTask(UUID taskId);

    /**
     * Single board lookup, used by Git &amp; CI to prove a selected board belongs to the requesting
     * workspace before an external connection is mapped to it (T-058). Read-only.
     */
    Optional<BoardSummary> findBoard(UUID boardId);

    /**
     * Open tasks due in {@code [from, to]} across all workspaces, for the AI deadline-risk scan (T-037,
     * PRODUCT_SPEC 5.2b). Only tasks with an assignee, outside DONE columns and on boards that are not archived are
     * returned, earliest due date first, at most {@code limit} of them.
     *
     * @throws IllegalArgumentException if a bound is {@code null}, {@code from} is after {@code to}, or
     *                                  {@code limit} is outside 1..5000
     */
    List<TaskDeadlineCandidate> findOpenAssignedTasksDueBetween(Instant from, Instant to, int limit);

    /**
     * Read-only lookup of user IDs watching one task, used by Notification to fan out task alerts to watchers
     * without crossing module internals (T-065). Returns an empty list when {@code taskId} is null or has no watchers.
     */
    List<UUID> findTaskWatcherIds(UUID taskId);

    /** Those of at most 100 tasks that are open in this workspace now. The caller must check each membership. */
    default List<OpenTaskDeadline> findOpenTaskDeadlines(UUID workspaceId, Set<UUID> taskIds) {
        throw new UnsupportedOperationException("findOpenTaskDeadlines is not implemented");
    }

    /**
     * Read-only task fields plus up to {@code maxComments} newest comments ({@code createdAt DESC, id DESC})
     * strictly scoped to {@code workspaceId}, with privacy-safe author display names (never email) (T-073).
     *
     * @param workspaceId workspace that must own the task
     * @param taskId      task identifier
     * @param maxComments maximum comments to return, bounded to {@code 1..200}
     */
    default Optional<TaskCommentThread> findTaskCommentThread(UUID workspaceId, UUID taskId, int maxComments) {
        return Optional.empty();
    }

    /**
     * Read-only privacy-safe Board audit projection slice for one workspace, ordered newest-first by
     * {@code (occurredAt DESC, localId DESC)} using unsigned 128-bit UUID ordering (T-064).
     */
    default WorkspaceAuditSlice findWorkspaceAuditSlice(WorkspaceAuditSliceQuery query) {
        throw new UnsupportedOperationException("findWorkspaceAuditSlice is not implemented");
    }
}
