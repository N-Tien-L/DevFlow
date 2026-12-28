package io.devflow.split.gitci;

import io.devflow.split.transport.ErasedWorkspaces;
import io.devflow.split.transport.RemovedTasks;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * Deletes everything GitCI holds of a deleted workspace, one repository after the other. An event that was not sent
 * yet goes with its repository. Its delivery has to go first: the relay locks a delivery before the event it names, and
 * a delivery whose event is missing would be quarantined.
 *
 * <p>The commits and pipelines of a repository go in batches, each in its own transaction. In one statement, 200,000
 * commits and 50,000 failed pipelines took 14 s of the 20 s a statement may take. Past that limit nothing would be
 * deleted, however often Auth repeats the call. With batches a call that ends early leaves less for the next one.
 */
public final class GitCiWorkspaceErasure {

    static final int COMMITS = 10_000;
    static final int PIPELINES = 2_000;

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
                if (repository != null && eraseBatch(conn, repository) == 0) erase(conn, "repository_id", repository);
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

    /** Returns how many commits and pipelines it deleted. What belongs to them goes by its foreign key. */
    private static int eraseBatch(Connection conn, UUID repository) throws SQLException {
        int commits = execute(conn, "DELETE FROM git_commits WHERE id IN "
                + "(SELECT id FROM git_commits WHERE repository_id = ? LIMIT " + COMMITS + ")", repository);
        if (commits > 0) return commits;
        // The same order twice within one transaction: the repository is locked, so no pipeline can appear in between.
        String pipelines = "(SELECT id FROM ci_pipelines WHERE repository_id = ? ORDER BY id LIMIT " + PIPELINES + ")";
        execute(conn, "DELETE FROM split_transport_deliveries WHERE event_id IN "
                + "(SELECT id FROM ci_failure_event_outbox WHERE pipeline_id IN " + pipelines + ")", repository);
        return execute(conn, "DELETE FROM ci_pipelines WHERE id IN " + pipelines, repository);
    }

    private static int execute(Connection conn, String sql, UUID id) throws SQLException {
        try (var statement = conn.prepareStatement(sql)) {
            statement.setObject(1, id);
            return statement.executeUpdate();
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
