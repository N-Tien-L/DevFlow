package io.devflow.notification.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.OpenTaskDeadline;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Severity;
import io.devflow.common.event.TaskReferencesRemovedEvent;
import io.devflow.common.event.WorkspaceDeletedEvent;
import io.devflow.notification.internal.NotificationService.TaskAlert;
import java.sql.Connection;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Keeps MEDIUM and LOW deadline alerts of the monolith for the digest. It cannot without the table, as on H2. */
@Component
class DeadlineAlertCollector {
    private final JdbcTemplate jdbc;
    private final DeadlineDigestStore store;
    private final BoardApi board;
    private final boolean enabled;
    private volatile Boolean table;

    DeadlineAlertCollector(JdbcTemplate jdbc, BoardApi board,
            @Value("${devflow.notification.deadline-digest.enabled:true}") boolean enabled) {
        this.jdbc = jdbc;
        this.store = new DeadlineDigestStore(jdbc);
        this.board = board;
        this.enabled = enabled;
    }

    /** In the transaction of the alert. True when the alert waits for the digest and must not be sent now. */
    boolean collect(TaskAlert alert, Instant now) {
        if (!hasTable()) {
            return false;
        }
        if (alert.severity() == Severity.HIGH) {
            store.remove(alert.recipient(), alert.task());
            return false;
        }
        if (!enabled) {
            return false;
        }
        // A task that was closed or lost its date since the scan has nothing to report.
        board.findOpenTaskDeadlines(alert.workspace(), Set.of(alert.task())).stream()
                .filter(task -> task.dueAt() != null)
                .forEach(task -> store.add(alert.recipient(), alert.workspace(), alert.task(), task.dueAt(),
                        task.assigneeIds().contains(alert.recipient()), alert.severity(), alert.risk().reasons(), now));
        return true;
    }

    boolean hasTable() {
        Boolean known = table;
        if (known == null) {
            known = jdbc.execute((ConnectionCallback<Boolean>) DeadlineAlertCollector::detect);
            table = known;
        }
        return Boolean.TRUE.equals(known);
    }

    private static Boolean detect(Connection connection) throws java.sql.SQLException {
        if (!"PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) {
            return false;
        }
        try (var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT to_regclass('deadline_risk_pending') IS NOT NULL")) {
            return rows.next() && rows.getBoolean(1);
        }
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void removeTasks(TaskReferencesRemovedEvent event) {
        if (hasTable()) {
            store.removeTasks(event.taskIds());
        }
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void removeWorkspace(WorkspaceDeletedEvent event) {
        if (hasTable()) {
            store.eraseWorkspace(event.workspaceId());
        }
    }

    /** The questions of the digest, answered in this process. */
    DeadlineDigest.Owners owners(AuthApi auth, NotificationWorkspaceWriteFence fence) {
        return new DeadlineDigest.Owners() {
            @Override
            public boolean isMember(UUID workspace, UUID user) {
                return auth.isWorkspaceMember(user, workspace);
            }

            @Override
            public List<OpenTaskDeadline> openTasks(UUID workspace, Set<UUID> tasks) {
                return board.findOpenTaskDeadlines(workspace, tasks);
            }

            @Override
            public boolean writable(UUID workspace) {
                try {
                    fence.require(workspace);
                    return true;
                } catch (NotificationWorkspaceWriteDeniedException erased) {
                    return false;
                }
            }
        };
    }
}
