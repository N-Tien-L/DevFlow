package io.devflow.split.ai;

import io.devflow.split.transport.ErasedWorkspaces;
import io.devflow.split.transport.RemovedTasks;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;

/** Deletes everything AI holds of a deleted workspace. */
public final class AiWorkspaceErasure {
    /** The jobs come first: a summary that is just finishing holds its job and writes its row under that lock. */
    private static final List<String> TABLES = List.of("split_ai_ci_summary_jobs", "ai_ci_summaries",
            "ai_ci_analyses", "ai_ci_analysis_settings", "ai_ci_analysis_days", "ai_deadline_risk_flags",
            "ai_task_completions", "ai_task_summaries", "ai_answer_outcomes", "split_removed_tasks");

    private AiWorkspaceErasure() {
    }

    public static void erase(DataSource data, UUID workspace) throws SQLException {
        ErasedWorkspaces.inTransaction(data, conn -> {
            // Waits for a scan or an event that is storing a row, and later ones see the marker.
            RemovedTasks.lockForRemoval(conn, workspace);
            ErasedWorkspaces.remember(conn, workspace);
            for (String table : TABLES) {
                ErasedWorkspaces.execute(conn, "DELETE FROM " + table + " WHERE workspace_id = ?", workspace);
            }
        });
        ErasedWorkspaces.forgetEvents(data, workspace, ErasedWorkspaces.CONSUMED, ErasedWorkspaces.PRODUCED);
    }
}
