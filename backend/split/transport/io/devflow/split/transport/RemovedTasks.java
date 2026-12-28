package io.devflow.split.transport;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * {@code task.references_removed} and what its consumers remember about it. GitCI and AI store the ID of each deleted
 * task in {@code split_removed_tasks} with the cleanup. An input that names the task later finds it there and stores
 * nothing. The rows stay, because an operator can replay an old event at any time.
 */
public final class RemovedTasks {

    public static final String EVENT = "task.references_removed";
    public static final int MAX_BATCH = 100;
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private RemovedTasks() {
    }

    /** The payload names the tasks and nothing else. */
    public static String toJson(Collection<UUID> taskIds) {
        var ids = new TreeSet<String>();
        taskIds.forEach(id -> ids.add(id.toString()));
        if (ids.isEmpty() || ids.size() > MAX_BATCH || ids.size() != taskIds.size()) {
            throw new IllegalArgumentException("Invalid task.references_removed batch");
        }
        var payload = JsonNodeFactory.instance.objectNode();
        ids.forEach(payload.putArray("taskIds")::add);
        return payload.toString();
    }

    /** Throws {@link IllegalArgumentException} unless the event holds exactly 1 to 100 different task IDs. */
    public static Set<UUID> read(SplitEventEnvelope event) {
        JsonNode payload;
        try {
            payload = JSON.readTree(event.payloadJson());
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("Invalid task.references_removed payload");
        }
        JsonNode listed = payload.path("taskIds");
        if (!payload.isObject() || payload.size() != 1 || !listed.isArray()
                || listed.isEmpty() || listed.size() > MAX_BATCH) {
            throw new IllegalArgumentException("Invalid task.references_removed payload");
        }
        var ids = new HashSet<UUID>();
        listed.forEach(id -> ids.add(TaskAlertPayloads.id(id)));
        if (ids.size() != listed.size()) throw new IllegalArgumentException("Repeated task ID");
        return ids;
    }

    /**
     * Locks the tasks until the transaction ends and returns those that are gone. Every writer of a row that names a
     * task calls this first, and so does the cleanup. The key order is the same for all, so they cannot deadlock.
     * The transaction must be READ COMMITTED: the second statement has to see what the previous holder committed.
     */
    public static Set<UUID> lock(Connection conn, Collection<UUID> taskIds) throws SQLException {
        var removed = new HashSet<UUID>();
        if (taskIds.isEmpty()) return removed;
        var ids = conn.createArrayOf("uuid", taskIds.toArray());
        try (var lock = conn.prepareStatement("""
                SELECT pg_advisory_xact_lock(k.key) FROM (
                    SELECT DISTINCT hashtextextended('removed-task:' || id, 0) AS key FROM unnest(?::uuid[]) id
                    ORDER BY key) k
                """)) {
            lock.setArray(1, ids);
            lock.execute();
        }
        try (var find = conn.prepareStatement("SELECT task_id FROM split_removed_tasks WHERE task_id = ANY(?)")) {
            find.setArray(1, ids);
            try (var rows = find.executeQuery()) {
                while (rows.next()) removed.add(rows.getObject(1, UUID.class));
            }
        }
        return removed;
    }

    /** Call after {@link #lock}, in the transaction that removes the references. */
    public static void remember(Connection conn, SplitEventEnvelope event, Collection<UUID> taskIds) throws SQLException {
        try (var insert = conn.prepareStatement("""
                INSERT INTO split_removed_tasks (task_id, workspace_id, removed_at)
                SELECT id, ?, ? FROM unnest(?::uuid[]) id ON CONFLICT (task_id) DO NOTHING
                """)) {
            insert.setObject(1, event.workspaceId());
            insert.setTimestamp(2, Timestamp.from(event.occurredAt()));
            insert.setArray(3, conn.createArrayOf("uuid", taskIds.toArray()));
            insert.executeUpdate();
        }
    }
}
