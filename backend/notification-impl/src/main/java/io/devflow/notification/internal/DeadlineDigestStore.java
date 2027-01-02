package io.devflow.notification.internal;

import io.devflow.common.event.RiskDeadlineFlaggedEvent.Reason;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Severity;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The table {@code deadline_risk_pending}, shared by both runners: MEDIUM and LOW deadline alerts that wait for the
 * digest time of their recipient. Every call runs in the transaction of the given template.
 */
public final class DeadlineDigestStore {
    private final JdbcTemplate jdbc;

    public DeadlineDigestStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    record Key(UUID task, Instant dueDate) {
    }

    record Pending(UUID task, Instant dueDate, UUID workspace, boolean assigned, List<Reason> reasons) {
        Key key() {
            return new Key(task, dueDate);
        }
    }

    /** {@code zone} and {@code time} are null without a saved preference. */
    record Waiting(UUID recipient, Instant oldest, ZoneId zone, LocalTime time) {
    }

    /** A second alert about the same date keeps its place in the queue, and never lowers the severity. */
    public void add(UUID recipient, UUID workspace, UUID task, Instant dueDate, boolean assigned, Severity severity,
            List<Reason> reasons, Instant now) {
        jdbc.update("""
                INSERT INTO deadline_risk_pending AS pending
                    (recipient_id, task_id, due_date, workspace_id, severity, assigned, reasons, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?)
                ON CONFLICT (recipient_id, task_id, due_date) DO UPDATE
                    SET severity = EXCLUDED.severity, assigned = EXCLUDED.assigned, reasons = EXCLUDED.reasons
                    WHERE pending.severity = 'LOW' OR EXCLUDED.severity = 'MEDIUM'
                """, recipient, task, Timestamp.from(dueDate), workspace, severity.name(), assigned,
                NotificationDetailsJson.writeReasons(reasons), Timestamp.from(now));
    }

    /** For a HIGH alert, which says more than the waiting one. */
    public void remove(UUID recipient, UUID task) {
        jdbc.update("DELETE FROM deadline_risk_pending WHERE recipient_id = ? AND task_id = ?", recipient, task);
    }

    void removeTasks(Collection<UUID> tasks) {
        jdbc.update("DELETE FROM deadline_risk_pending WHERE task_id = ANY(?)", (Object) tasks.toArray(UUID[]::new));
    }

    /** Also the sent alerts that name the workspace among others and so carry none themselves. */
    void eraseWorkspace(UUID workspace) {
        jdbc.update("DELETE FROM deadline_risk_pending WHERE workspace_id = ?", workspace);
        jdbc.update("DELETE FROM notifications WHERE workspace_id IS NULL AND " + NAMES_WORKSPACE, workspace);
    }

    /** One parameter: the workspace. */
    public static final String NAMES_WORKSPACE = "details @> jsonb_build_object('tasks', "
            + "jsonb_build_array(jsonb_build_object('workspaceId', (?)::text)))";

    int expire(Instant before) {
        return jdbc.update("DELETE FROM deadline_risk_pending WHERE created_at < ?", Timestamp.from(before));
    }

    List<Waiting> waiting() {
        return jdbc.query("""
                SELECT pending.recipient_id, min(pending.created_at) AS oldest, preference.zone_id,
                    preference.digest_time
                FROM deadline_risk_pending pending
                LEFT JOIN notification_preferences preference
                    ON preference.user_id = pending.recipient_id AND preference.version > 0
                GROUP BY pending.recipient_id, preference.zone_id, preference.digest_time
                """, (row, index) -> new Waiting(row.getObject("recipient_id", UUID.class),
                row.getTimestamp("oldest").toInstant(),
                row.getString("zone_id") == null ? null : ZoneId.of(row.getString("zone_id")),
                row.getObject("digest_time", LocalTime.class)));
    }

    List<Pending> pending(UUID recipient) {
        return pending(recipient, "");
    }

    /** Takes the rows until the transaction ends. Another worker gets none of them. */
    List<Pending> claim(UUID recipient) {
        return pending(recipient, "FOR UPDATE SKIP LOCKED");
    }

    private List<Pending> pending(UUID recipient, String locking) {
        return jdbc.query("SELECT * FROM deadline_risk_pending WHERE recipient_id = ? ORDER BY due_date, task_id "
                + locking, (row, index) -> new Pending(row.getObject("task_id", UUID.class),
                row.getTimestamp("due_date").toInstant(), row.getObject("workspace_id", UUID.class),
                row.getBoolean("assigned"), NotificationDetailsJson.readReasons(row.getString("reasons"))), recipient);
    }

    void delete(UUID recipient, Key key) {
        jdbc.update("DELETE FROM deadline_risk_pending WHERE recipient_id = ? AND task_id = ? AND due_date = ?",
                recipient, key.task(), Timestamp.from(key.dueDate()));
    }
}
