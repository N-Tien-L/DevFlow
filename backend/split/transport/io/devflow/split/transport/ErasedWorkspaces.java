package io.devflow.split.transport;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * What a service remembers about a workspace that Auth deleted for good: its ID, in {@code split_erased_workspaces}.
 * A late event of the workspace is acknowledged without effect and leaves no row, also when an operator sends it again.
 * The row stays, because a broker can deliver an old event at any time. It names nobody.
 */
public final class ErasedWorkspaces {

    /** Cursors come first: a consumer locks its cursor before it writes any of the others. */
    public static final List<String> CONSUMED = List.of("split_transport_cursors", "split_transport_receipts",
            "split_transport_parked", "split_transport_quarantine");
    /** Sequences come first: a producer locks its sequence before it writes the event. Deliveries go with the event. */
    public static final List<String> PRODUCED = List.of("split_transport_sequences", "split_transport_outbox");

    private ErasedWorkspaces() {
    }

    /** A writer that names no task asks this after {@link RemovedTasks#lock}. */
    public static boolean contains(Connection conn, UUID workspace) throws SQLException {
        try (var find = conn.prepareStatement("SELECT 1 FROM split_erased_workspaces WHERE workspace_id = ?")) {
            find.setObject(1, workspace);
            try (var rows = find.executeQuery()) {
                return rows.next();
            }
        }
    }

    public static void remember(Connection conn, UUID workspace) throws SQLException {
        execute(conn, "INSERT INTO split_erased_workspaces (workspace_id) VALUES (?) ON CONFLICT DO NOTHING", workspace);
    }

    /**
     * Deletes the event bookkeeping of the workspace, one transaction for each list. It must not share a transaction
     * with the data: a consumer takes its cursor before the fence of {@link RemovedTasks}, a cleanup the other way
     * round.
     */
    @SafeVarargs
    public static void forgetEvents(DataSource data, UUID workspace, List<String>... groups) throws SQLException {
        for (var tables : groups) {
            inTransaction(data, conn -> {
                for (String table : tables) execute(conn, "DELETE FROM " + table + " WHERE workspace_id = ?", workspace);
            });
        }
    }

    @FunctionalInterface
    public interface Work {
        void run(Connection conn) throws SQLException;
    }

    /** Waits a bounded time for a lock, so that a call ends with an error instead of holding its locks. */
    public static void inTransaction(DataSource data, Work work) throws SQLException {
        try (var conn = data.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (var limits = conn.createStatement()) {
                    limits.execute("SET LOCAL lock_timeout = '5s'");
                    limits.execute("SET LOCAL statement_timeout = '20s'");
                }
                work.run(conn);
                conn.commit();
            } catch (SQLException | RuntimeException failure) {
                conn.rollback();
                throw failure;
            }
        }
    }

    public static void execute(Connection conn, String sql, UUID workspace) throws SQLException {
        try (var statement = conn.prepareStatement(sql)) {
            statement.setObject(1, workspace);
            statement.executeUpdate();
        }
    }
}
