package io.devflow.split.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;

/**
 * The completion pace of a workspace: one row for each task that is in a DONE column. The monolith asks Board again
 * because its handlers can finish out of order. Here the transport applies the events of one task in Board's order.
 */
final class AiTaskEvents {
    private static final ObjectMapper JSON = new ObjectMapper();

    private AiTaskEvents() {
    }

    static boolean handles(String eventType) {
        return "task.created".equals(eventType) || "task.status_changed".equals(eventType);
    }

    /** Throws {@link IllegalArgumentException} when the event cannot be read. */
    static void check(SplitEventEnvelope event) {
        read(event);
    }

    static void apply(Connection conn, SplitEventEnvelope event) throws SQLException {
        Move move = read(event);
        if (move.wasDone() == move.isDone()) return;
        if (move.isDone()) {
            try (var record = conn.prepareStatement("""
                    INSERT INTO ai_task_completions (task_id, workspace_id, completed_at) VALUES (?, ?, ?)
                    ON CONFLICT (task_id) DO UPDATE SET completed_at = EXCLUDED.completed_at
                    WHERE ai_task_completions.completed_at < EXCLUDED.completed_at
                    """)) {
                record.setObject(1, event.aggregateId());
                record.setObject(2, event.workspaceId());
                record.setTimestamp(3, Timestamp.from(event.occurredAt()));
                record.executeUpdate();
            }
        } else {
            try (var forget = conn.prepareStatement("DELETE FROM ai_task_completions WHERE task_id = ?")) {
                forget.setObject(1, event.aggregateId());
                forget.executeUpdate();
            }
        }
    }

    private record Move(boolean wasDone, boolean isDone) {}

    private static Move read(SplitEventEnvelope event) {
        JsonNode payload;
        try {
            payload = JSON.readTree(event.payloadJson());
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("Invalid task event payload");
        }
        if (!event.aggregateId().toString().equals(payload.path("taskId").textValue())) {
            throw new IllegalArgumentException("Invalid task event payload");
        }
        JsonNode before = payload.path("oldStatusCategory");
        JsonNode after = payload.path("newStatusCategory");
        // Creation has no categories, and neither have moves from before Board sent them.
        if (before.isMissingNode() || after.isMissingNode()) return new Move(false, false);
        if (!before.isTextual() || !after.isTextual()) {
            throw new IllegalArgumentException("Invalid task event payload");
        }
        return new Move("DONE".equals(before.textValue()), "DONE".equals(after.textValue()));
    }
}
