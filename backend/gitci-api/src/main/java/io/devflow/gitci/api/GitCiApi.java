package io.devflow.gitci.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Legacy Git/CI scaffold. CI excerpts are served through the authorized
 * {@code CiFailureLogReadRequestedEvent} contract in common.
 */
public interface GitCiApi {

    /** Unsupported legacy lookup. Use the typed event with workspace context. */
    @Deprecated
    Optional<CiFailureInfo> findFailure(String pipelineId);

    /**
     * Returns the task's newest linked failed CI attempt by chronology
     * ({@code COALESCE(finished_at, started_at, created_at) DESC, run_attempt DESC, id DESC}),
     * strictly scoped to {@code workspaceId} and resolved through {@code ci_failed_task_links}.
     * The winning attempt is selected before its {@code log_status} is inspected, so a pending or
     * terminally failed newest attempt is never replaced by an older ready one. Empty when the task
     * has no linked failure (attempts recorded before that link table are not backfilled).
     */
    Optional<TaskFailedCiAttempt> findLatestFailedAttemptForTask(UUID workspaceId, UUID taskId);

    /**
     * Returns the linked failed attempt identified by {@code pipelineId}, matching either the
     * internal attempt UUID or the provider run id, but only when {@code ci_failed_task_links} links
     * it to {@code taskId} inside {@code workspaceId}. A run belonging to another task or another
     * workspace matches nothing. Blank or null {@code pipelineId} yields {@link Optional#empty()}.
     */
    Optional<TaskFailedCiAttempt> findLinkedFailedAttemptForTask(UUID workspaceId, UUID taskId, String pipelineId);

    /**
     * Read-only workspace-and-task-scoped Git &amp; CI summary lookup for internal callers (T-073).
     * Never reads {@code SecurityContextHolder} or consumes HTTP GitCI rate-limit quota; enforces the
     * existing 50-task batch ceiling and returns an empty list when no records match the workspace/task scope.
     */
    default TaskGitSummaryBatchResponse findTaskGitSummaries(UUID workspaceId, List<UUID> taskIds) {
        return new TaskGitSummaryBatchResponse(workspaceId, List.of());
    }

    /** The same summaries for all tasks of the workspace that Git knows, newest task link first. A failed read throws. */
    default ProjectGitFacts findProjectGitFacts(UUID workspaceId) {
        throw new UnsupportedOperationException("findProjectGitFacts");
    }

    /**
     * Facts about one failed run of the workspace, or empty when the workspace has no such run. A failed read throws, so
     * that an outage never looks like a failure without a task or a fix.
     */
    default Optional<CiFailureContext> findFailureContext(UUID workspaceId, UUID pipelineId) {
        throw new UnsupportedOperationException("findFailureContext");
    }

    /**
     * What fixed rules took from the full log of one failed run. Empty when the workspace has no such run, the log has
     * expired, the rules found nothing or the feature is off. A failed read throws.
     */
    default Optional<CiFailureEvidence> findFailureEvidence(UUID workspaceId, UUID pipelineId) {
        throw new UnsupportedOperationException("findFailureEvidence");
    }
}
