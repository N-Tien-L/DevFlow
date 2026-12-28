package io.devflow.split.gitci;

import io.devflow.split.transport.ErasedWorkspaces;
import io.devflow.split.transport.RemovedTasks;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * Deletes everything GitCI holds of a deleted workspace, one repository in each transaction. An event that was not sent
 * yet goes with its repository. Its delivery has to go first: the relay locks a delivery before the event it names, and
 * a delivery whose event is missing would be quarantined.
 */
public final class GitCiWorkspaceErasure {

    private GitCiWorkspaceErasure() {
    }

    public static void erase(DataSource data, UUID workspace) throws SQLException {
        ErasedWorkspaces.inTransaction(data, conn -> {
            RemovedTasks.lockForRemoval(conn, workspace);
            ErasedWorkspaces.remember(conn, workspace);
            ErasedWorkspaces.execute(conn, "DELETE FROM split_removed_tasks WHERE workspace_id = ?", workspace);
        });
        var more = new boolean[] {true};
        while (more[0]) {
            ErasedWorkspaces.inTransaction(data, conn -> {
                UUID repository = lockNext(conn, workspace);
                more[0] = repository != null;
                if (repository != null) erase(conn, "repository_id", repository);
            });
        }
        // What a repository that somebody unbound earlier left behind.
        ErasedWorkspaces.inTransaction(data, conn -> erase(conn, "workspace_id", workspace));
        // GitCI keeps its events in the two outboxes above, so of the bookkeeping only the sequences are its own.
        ErasedWorkspaces.forgetEvents(data, workspace, ErasedWorkspaces.CONSUMED, List.of("split_transport_sequences"));
    }

    private static UUID lockNext(Connection conn, UUID workspace) throws SQLException {
        try (var next = conn.prepareStatement(
                "SELECT id FROM repositories WHERE workspace_id = ? ORDER BY id LIMIT 1 FOR UPDATE")) {
            next.setObject(1, workspace);
            try (var row = next.executeQuery()) {
                return row.next() ? row.getObject(1, UUID.class) : null;
            }
        }
    }

    private static void erase(Connection conn, String column, UUID id) throws SQLException {
        for (String[] events : new String[][] {{"git_domain_event_outbox", "id"}, {"ci_failure_event_outbox", "id"},
                {"split_ci_task_failed_intents", "event_id"}}) {
            ErasedWorkspaces.execute(conn, "DELETE FROM split_transport_deliveries WHERE event_id IN (SELECT "
                    + events[1] + " FROM " + events[0] + " WHERE " + column + " = ?)", id);
        }
        ErasedWorkspaces.execute(conn, "DELETE FROM split_ci_task_failed_intents WHERE " + column + " = ?", id);
        if ("repository_id".equals(column)) {
            ErasedWorkspaces.execute(conn, "DELETE FROM repositories WHERE id = ?", id);
        }
    }
}
