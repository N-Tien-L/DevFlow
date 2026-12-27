package io.devflow.split.notification;

import io.devflow.common.event.CiTaskFailedEvent;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/** Serializes inbox creation and enrichment for the same workspace and CI attempt. */
final class NotificationCiSummaryProjection {
    private NotificationCiSummaryProjection() {
    }

    static String lock(Connection conn, UUID workspace, UUID pipeline) throws SQLException {
        try (var insert = conn.prepareStatement("""
                INSERT INTO split_ci_summary_projection (workspace_id, pipeline_id)
                VALUES (?, ?) ON CONFLICT DO NOTHING
                """)) {
            insert.setObject(1, workspace);
            insert.setObject(2, pipeline);
            insert.executeUpdate();
        }
        try (var select = conn.prepareStatement("""
                SELECT summary FROM split_ci_summary_projection
                WHERE workspace_id = ? AND pipeline_id = ? FOR UPDATE
                """)) {
            select.setObject(1, workspace);
            select.setObject(2, pipeline);
            try (var rows = select.executeQuery()) {
                rows.next();
                return rows.getString(1);
            }
        }
    }

    static void enrich(Connection conn, UUID workspace, UUID pipeline, String summary) throws SQLException {
        if (lock(conn, workspace, pipeline) != null) {
            return;
        }
        try (var projection = conn.prepareStatement("""
                UPDATE split_ci_summary_projection SET summary = ? WHERE workspace_id = ? AND pipeline_id = ?
                """);
             var inbox = conn.prepareStatement("""
                UPDATE notifications SET content = ?
                WHERE workspace_id = ? AND type = 'ci.task_failed' AND ci_pipeline_id = ?
                """)) {
            for (var statement : new java.sql.PreparedStatement[]{projection, inbox}) {
                statement.setString(1, summary);
                statement.setObject(2, workspace);
                statement.setObject(3, pipeline);
                statement.executeUpdate();
            }
        }
        enrichLegacyInbox(conn, workspace, pipeline, summary);
    }

    private static void enrichLegacyInbox(Connection conn, UUID workspace, UUID pipeline, String summary)
            throws SQLException {
        // Older split rows only carried the stable failure event ID and task reference.
        try (var select = conn.prepareStatement("""
                SELECT id, event_id, reference_id FROM notifications
                WHERE workspace_id = ? AND type = 'ci.task_failed'
                    AND ci_pipeline_id IS NULL AND reference_id IS NOT NULL
                """);
             var update = conn.prepareStatement("""
                UPDATE notifications SET content = ?, ci_pipeline_id = ?
                WHERE id = ? AND ci_pipeline_id IS NULL
                """)) {
            select.setObject(1, workspace);
            try (var rows = select.executeQuery()) {
                while (rows.next()) {
                    UUID task = rows.getObject("reference_id", UUID.class);
                    if (CiTaskFailedEvent.idFor(pipeline, task).equals(rows.getObject("event_id", UUID.class))) {
                        update.setString(1, summary);
                        update.setObject(2, pipeline);
                        update.setObject(3, rows.getObject("id", UUID.class));
                        update.executeUpdate();
                    }
                }
            }
        }
    }
}
