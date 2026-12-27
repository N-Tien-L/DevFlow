package io.devflow.split;

import io.devflow.board.internal.BoardRecurringTaskScheduler;
import io.devflow.common.event.DeletedUser;
import io.devflow.common.event.WorkspaceMembershipCheckRequestedEvent;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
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
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(2);
    /** For everybody a run asks about: a board has up to 50 rules, and one slow answer must not become 50. */
    private static final Duration READ_BUDGET = Duration.ofSeconds(5);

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
        if (reads == null || TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Membership reads unavailable");
        }
        Decisions decisions = decide(scheduleId);
        if (decisions == null) return false;
        current.set(decisions);
        try {
            return run.getAsBoolean();
        } finally {
            current.remove();
        }
    }

    /**
     * Runs a Git delivery with the answers about the people whom its board's rules assign. The move must not wait
     * for them, so a rule whose assignee Auth did not answer for is recorded as failed.
     */
    <T> T withRuleAssignees(UUID workspace, UUID task, Delivery<T> delivery) throws SQLException {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Membership reads must come before the transaction");
        }
        var members = new HashMap<UUID, Boolean>();
        var board = jdbc.queryForList("""
                SELECT b.id FROM tasks t JOIN columns c ON c.id=t.column_id JOIN boards b ON b.id=c.board_id
                WHERE t.id=? AND b.workspace_id=?
                """, UUID.class, task, workspace);
        if (reads != null && !board.isEmpty()) {
            try {
                ask(workspace, RuleAssignees.ofBoard(jdbc, "?", board.getFirst()), members);
            } catch (IllegalStateException unanswered) {
                // The service is stopping. The broker delivers the event again.
                if (Thread.currentThread().isInterrupted()) throw unanswered;
                log.warn("Git delivery goes on without all rule assignees taskId={}", task);
            }
        }
        current.set(new Decisions(workspace, members));
        try {
            return delivery.run();
        } finally {
            current.remove();
        }
    }

    interface Delivery<T> {
        T run() throws SQLException;
    }

    private Decisions decide(UUID scheduleId) {
        // Read the row first: the pooled connection is returned before Auth is called.
        var rows = jdbc.query("""
                SELECT b.workspace_id, r.created_by, r.assignee_id, b.id
                FROM board_recurring_tasks r JOIN boards b ON b.id=r.board_id WHERE r.id=?
                """, (row, number) -> new Schedule(row.getObject(1, UUID.class), row.getObject(2, UUID.class),
                row.getObject(3, UUID.class), row.getObject(4, UUID.class)), scheduleId);
        if (rows.isEmpty()) return null;
        var schedule = rows.getFirst();
        var users = new LinkedHashSet<UUID>();
        // The creator need not still be a member. Asking proves Auth can answer before anything is written.
        users.add(schedule.creator() != null ? schedule.creator() : DeletedUser.ID);
        if (schedule.assignee() != null) users.add(schedule.assignee());
        // The new task runs the rules of its board. The run waits for all answers: nobody is waiting for it.
        users.addAll(RuleAssignees.ofBoard(jdbc, "?", schedule.board()));
        var members = new HashMap<UUID, Boolean>();
        ask(schedule.workspace(), users, members);
        return new Decisions(schedule.workspace(), members);
    }

    /** Fills {@code answers} until everybody is known. Throws when Auth fails or the budget for all of them ends. */
    private void ask(UUID workspace, Collection<UUID> users, Map<UUID, Boolean> answers) {
        long deadline = System.nanoTime() + READ_BUDGET.toNanos();
        for (UUID user : users) {
            var left = Duration.ofNanos(deadline - System.nanoTime());
            answers.put(user, "true".equals(reads.get("auth", "member/" + workspace + "/" + user,
                    left.compareTo(READ_TIMEOUT) < 0 ? left : READ_TIMEOUT)));
        }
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

    private record Schedule(UUID workspace, UUID creator, UUID assignee, UUID board) {}

    private record Decisions(UUID workspace, Map<UUID, Boolean> members) {}
}
