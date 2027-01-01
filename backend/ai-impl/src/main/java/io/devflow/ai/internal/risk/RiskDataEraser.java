package io.devflow.ai.internal.risk;

import io.devflow.ai.internal.repository.CiSummaryRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Deletes the AI module's deadline-risk data for removed tasks and deleted workspaces (T-037, design D6). Plain SQL,
 * so a delete inside Board's transaction never flushes or clears Board's persistence context; workspace erasure also
 * removes the workspace's CI summaries (T-064) its records of AI answers and its stored CI analyses with
 * their settings.
 */
@Component
public class RiskDataEraser implements RiskData.ExpiredFlags {

    private final NamedParameterJdbcTemplate jdbc;
    private final CiSummaryRepository ciSummaries;

    public RiskDataEraser(JdbcTemplate jdbc, CiSummaryRepository ciSummaries) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
        this.ciSummaries = ciSummaries;
    }

    /** Upper bound on the daily purge of expired flags. */
    static final int PURGE_TIMEOUT_SECONDS = 60;

    /** Joins the caller's (Board's deleting) transaction, so the delete commits or rolls back with the task. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void eraseTasks(Collection<UUID> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            return;
        }
        Map<String, Object> params = Map.of("ids", taskIds);
        jdbc.update("DELETE FROM ai_deadline_risk_flags WHERE task_id IN (:ids)", params);
        jdbc.update("DELETE FROM ai_task_completions WHERE task_id IN (:ids)", params);
        jdbc.update("DELETE FROM ai_task_summaries WHERE task_id IN (:ids)", params);
    }

    /** Deletes flags whose due date is before {@code cutoff}; returns how many were deleted. */
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = PURGE_TIMEOUT_SECONDS)
    public int purgeFlagsDueBefore(Instant cutoff) {
        return jdbc.update("DELETE FROM ai_deadline_risk_flags WHERE due_date < :cutoff",
                Map.of("cutoff", Timestamp.from(cutoff)));
    }

    /** Joins the caller's (Auth's deleting) transaction, so the delete commits or rolls back with the workspace. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void eraseWorkspace(UUID workspaceId) {
        Map<String, Object> params = Map.of("workspaceId", workspaceId);
        jdbc.update("DELETE FROM ai_deadline_risk_flags WHERE workspace_id = :workspaceId", params);
        jdbc.update("DELETE FROM ai_task_completions WHERE workspace_id = :workspaceId", params);
        jdbc.update("DELETE FROM ai_task_summaries WHERE workspace_id = :workspaceId", params);
        jdbc.update("DELETE FROM ai_answer_outcomes WHERE workspace_id = :workspaceId", params);
        jdbc.update("DELETE FROM ai_ci_analyses WHERE workspace_id = :workspaceId", params);
        jdbc.update("DELETE FROM ai_ci_analysis_settings WHERE workspace_id = :workspaceId", params);
        jdbc.update("DELETE FROM ai_ci_analysis_days WHERE workspace_id = :workspaceId", params);
        ciSummaries.deleteByWorkspaceId(workspaceId);
    }
}
