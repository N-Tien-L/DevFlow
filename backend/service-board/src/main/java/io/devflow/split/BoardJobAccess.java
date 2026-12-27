package io.devflow.split;

import io.devflow.board.internal.BoardRecurringTaskScheduler;
import io.devflow.common.event.DeletedUser;
import io.devflow.common.event.WorkspaceMembershipCheckRequestedEvent;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * A scheduled run has no user session. Before its transaction opens it asks Auth through the signed
 * {@code member} read, then answers the run's membership checks on this thread from those replies.
 */
final class BoardJobAccess implements BoardRecurringTaskScheduler.RunAccess {
    private static final Logger log = LoggerFactory.getLogger(BoardJobAccess.class);

    private final ScopedReads reads;
    private final JdbcTemplate jdbc;
    private final ThreadLocal<Decisions> current = new ThreadLocal<>();

    /** @param reads {@code null} without the internal key, so that every run is skipped */
    BoardJobAccess(ScopedReads reads, JdbcTemplate jdbc) {
        this.reads = reads;
        this.jdbc = jdbc;
    }

    @Override
    public boolean run(UUID scheduleId, BooleanSupplier run) {
        if (reads == null || TransactionSynchronizationManager.isActualTransactionActive()) return false;
        Decisions decisions;
        try {
            decisions = decide(scheduleId);
        } catch (RuntimeException unavailable) {
            // The schedule is not moved on, so the next poll tries this slot again.
            log.warn("Recurring run skipped, membership unavailable scheduleId={} exceptionType={}",
                    scheduleId, unavailable.getClass().getSimpleName());
            return false;
        }
        if (decisions == null) return false;
        current.set(decisions);
        try {
            return run.getAsBoolean();
        } finally {
            current.remove();
        }
    }

    private Decisions decide(UUID scheduleId) {
        // Read the row first: the pooled connection is returned before Auth is called.
        var rows = jdbc.query("""
                SELECT b.workspace_id, r.created_by, r.assignee_id
                FROM board_recurring_tasks r JOIN boards b ON b.id=r.board_id WHERE r.id=?
                """, (row, number) -> new Schedule(row.getObject(1, UUID.class), row.getObject(2, UUID.class),
                row.getObject(3, UUID.class)), scheduleId);
        if (rows.isEmpty()) return null;
        var schedule = rows.getFirst();
        var members = new HashMap<UUID, Boolean>();
        // The creator need not still be a member. Asking proves Auth can answer before anything is written.
        UUID actor = schedule.creator() != null ? schedule.creator() : DeletedUser.ID;
        members.put(actor, reads.member(schedule.workspace(), actor));
        if (schedule.assignee() != null) {
            members.put(schedule.assignee(), reads.member(schedule.workspace(), schedule.assignee()));
        }
        return new Decisions(schedule.workspace(), members);
    }

    @EventListener
    public void onMembership(WorkspaceMembershipCheckRequestedEvent event) {
        Decisions run = current.get();
        if (run == null || !run.workspace().equals(event.workspaceId())) return;
        Boolean member = run.members().get(event.userId());
        // A user nobody asked Auth about gets no answer, which fails the run closed.
        if (member != null) event.recordDecision(member);
    }

    @EventListener
    public void onWorkspaceWrite(WorkspaceWriteAccessRequestedEvent event) {
        // Split cannot delete a workspace yet (W6), so an answered membership read is enough to write.
        Decisions run = current.get();
        if (run != null && run.workspace().equals(event.workspaceId())) event.recordDecision(true);
    }

    private record Schedule(UUID workspace, UUID creator, UUID assignee) {}

    private record Decisions(UUID workspace, Map<UUID, Boolean> members) {}
}
