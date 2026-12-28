package io.devflow.split.gitci;

import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.devflow.split.transport.RemovedTasks;
import io.devflow.split.transport.TransportBrokerAcl;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;

/**
 * Removes the links to tasks that Board deleted, as {@code GitTaskReferenceCleanup} does in the monolith. Commits,
 * pull requests, runs and the links of other tasks stay.
 *
 * <p>Unlike the monolith it leaves the unsent Git events of the task alone. Their deliveries would lose their source
 * and block the relay. Board and Notification ignore events of a missing task.
 */
public final class GitCiTaskRemovalConsumer {

    static final String CONSUMER = "gitci";
    private final JdbcSplitTransportStore transport;

    public GitCiTaskRemovalConsumer(JdbcSplitTransportStore transport) {
        this.transport = transport;
    }

    public ConsumerDeliveryOutcome consume(SplitEventEnvelope event, Instant now) throws SQLException {
        if (TransportBrokerAcl.isConsumeAuthorized(CONSUMER, event)
                && event.schemaVersion() == SplitEventEnvelope.CURRENT_SCHEMA_VERSION) {
            try {
                RemovedTasks.read(event);
            } catch (IllegalArgumentException invalid) {
                transport.quarantine(CONSUMER, event, "INVALID_TASK_REMOVAL", 1, now);
                return ConsumerDeliveryOutcome.QUARANTINED;
            }
        }
        return transport.consumeInTransaction(CONSUMER, event, now, GitCiTaskRemovalConsumer::remove);
    }

    private static void remove(Connection conn, SplitEventEnvelope event) throws SQLException {
        var tasks = RemovedTasks.read(event);
        try (var statement = conn.createStatement()) {
            statement.execute("SET LOCAL lock_timeout = '5s'");
            statement.execute("SET LOCAL statement_timeout = '10s'");
        }
        RemovedTasks.lockForRemoval(conn, event.workspaceId());
        RemovedTasks.remember(conn, event, tasks);
        Object[] ids = tasks.toArray();
        update(conn, "DELETE FROM ci_failed_task_links WHERE task_id = ANY(?)", ids);
        unlink(conn, "git_commits", "git_commit_task_links", "commit_id", ids);
        unlink(conn, "pull_requests", "git_pull_request_task_links", "pull_request_id", ids);
    }

    /**
     * Locks the parents in ID order before it touches a link, and recomputes the mirror in a later statement. So it
     * counts the links that a webhook, or the cleanup of another task, committed to the same parent just before.
     */
    private static void unlink(Connection conn, String parent, String links, String key, Object[] tasks)
            throws SQLException {
        UUID[] parents;
        try (var lock = conn.prepareStatement("SELECT id FROM " + parent + " WHERE task_id = ANY(?) OR id IN (SELECT "
                + key + " FROM " + links + " WHERE task_id = ANY(?)) ORDER BY id FOR NO KEY UPDATE")) {
            lock.setArray(1, conn.createArrayOf("uuid", tasks));
            lock.setArray(2, conn.createArrayOf("uuid", tasks));
            try (var rows = lock.executeQuery()) {
                var found = new ArrayList<UUID>();
                while (rows.next()) found.add(rows.getObject(1, UUID.class));
                parents = found.toArray(UUID[]::new);
            }
        }
        update(conn, "DELETE FROM " + links + " WHERE task_id = ANY(?)", tasks);
        update(conn, "UPDATE " + parent + " p SET task_id = (SELECT CASE WHEN count(*) = 1 THEN (array_agg(l.task_id))[1] END"
                + " FROM " + links + " l WHERE l." + key + " = p.id) WHERE p.id = ANY(?)", parents);
    }

    private static void update(Connection conn, String sql, Object[] ids) throws SQLException {
        try (var statement = conn.prepareStatement(sql)) {
            statement.setArray(1, conn.createArrayOf("uuid", ids));
            statement.executeUpdate();
        }
    }
}
