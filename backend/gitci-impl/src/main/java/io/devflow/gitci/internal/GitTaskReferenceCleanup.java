package io.devflow.gitci.internal;

import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskSummary;
import io.devflow.common.event.TaskReferencesRemovedEvent;
import io.devflow.common.event.UserAccountDeletedEvent;
import io.devflow.common.event.WorkspaceDeletedEvent;
import io.devflow.common.event.WorkspaceErasureRequestedEvent;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
class GitTaskReferenceCleanup {
    /** Keeps expanded IN lists bounded on PostgreSQL and H2. */
    private static final int TASK_REFERENCE_BATCH = 500;

    private final JdbcTemplate jdbc;
    private final BoardApi boardApi;

    GitTaskReferenceCleanup(JdbcTemplate jdbc) {
        this(jdbc, null);
    }

    @Autowired
    GitTaskReferenceCleanup(JdbcTemplate jdbc, BoardApi boardApi) {
        this.jdbc = jdbc;
        this.boardApi = boardApi;
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void remove(TaskReferencesRemovedEvent event) {
        clearTaskReferences(event.taskIds());
    }

    /**
     * T-064 workspace erasure: delete all repositories owned by the erased workspace (which cascades
     * commits, PRs, associations, pipelines, failures, clusters, receipts, jobs and outboxes), clear
     * remaining legacy cross-workspace soft task references without deleting foreign repositories,
     * and acknowledge {@code GITCI} only after every database mutation succeeds.
     */
    @EventListener
    @Order(Ordered.HIGHEST_PRECEDENCE)
    @Transactional(propagation = Propagation.MANDATORY)
    public void eraseWorkspace(WorkspaceErasureRequestedEvent event) {
        UUID workspaceId = event.workspaceId();
        var taskIds = new LinkedHashSet<UUID>();
        if (boardApi != null) {
            List<TaskSummary> tasks = boardApi.findTasksByProject(workspaceId);
            if (tasks != null) {
                for (TaskSummary task : tasks) {
                    if (task != null && task.taskId() != null) {
                        taskIds.add(task.taskId());
                    }
                }
            }
        }
        removeWorkspaceData(workspaceId);
        clearTaskReferences(taskIds);
        event.acknowledge(WorkspaceErasureRequestedEvent.Participant.GITCI);
    }

    private void clearTaskReferences(Collection<UUID> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            return;
        }
        List<UUID> distinct = taskIds.stream().filter(Objects::nonNull).distinct().toList();
        for (int from = 0; from < distinct.size(); from += TASK_REFERENCE_BATCH) {
            List<UUID> ids = distinct.subList(from, Math.min(distinct.size(), from + TASK_REFERENCE_BATCH));
            String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
            Object[] params = ids.toArray();
            jdbc.update("DELETE FROM github_app_flows WHERE task_id IN (" + placeholders + ")", params);
            jdbc.update("DELETE FROM github_draft_operations WHERE task_id IN (" + placeholders + ")", params);
            // Cross-workspace cleanup touches associations/outboxes by soft task id but never repositories.
            jdbc.update("DELETE FROM git_domain_event_outbox WHERE task_id IN (" + placeholders + ")", params);
            jdbc.update("DELETE FROM ci_failed_task_links WHERE task_id IN (" + placeholders + ")", params);
            jdbc.update("UPDATE git_commits SET task_id=NULL WHERE task_id IN (" + placeholders + ")", params);
            jdbc.update("UPDATE pull_requests SET task_id=NULL WHERE task_id IN (" + placeholders + ")", params);
            // Return the surviving parent IDs to restore compatibility mirrors after multi -> single cleanup.
            var commits = jdbc.queryForList(
                    "DELETE FROM git_commit_task_links WHERE task_id IN (" + placeholders + ") RETURNING commit_id",
                    UUID.class, params);
            var prs = jdbc.queryForList(
                    "DELETE FROM git_pull_request_task_links WHERE task_id IN (" + placeholders + ") RETURNING pull_request_id",
                    UUID.class, params);
            commits.stream().distinct().forEach(id -> jdbc.update(
                    "UPDATE git_commits SET task_id=(SELECT CASE WHEN count(*)=1 THEN (array_agg(task_id))[1] END FROM git_commit_task_links WHERE commit_id=?) WHERE id=?",
                    id, id));
            prs.stream().distinct().forEach(id -> jdbc.update(
                    "UPDATE pull_requests SET task_id=(SELECT CASE WHEN count(*)=1 THEN (array_agg(task_id))[1] END FROM git_pull_request_task_links WHERE pull_request_id=?) WHERE id=?",
                    id, id));
        }
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void removeWorkspace(WorkspaceDeletedEvent event) {
        removeWorkspaceData(event.workspaceId());
    }

    private void removeWorkspaceData(UUID workspaceId) {
        // Setup flows may predate repository selection. Draft previews cascade from their grants.
        jdbc.update("DELETE FROM github_app_flows WHERE workspace_id=?", workspaceId);
        jdbc.update("DELETE FROM repositories WHERE workspace_id=?", workspaceId);
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void removeActor(UserAccountDeletedEvent event) {
        jdbc.update("DELETE FROM github_app_flows WHERE actor_id=?", event.userId());
        jdbc.update("DELETE FROM github_draft_operations WHERE actor_id=?", event.userId());
    }
}
