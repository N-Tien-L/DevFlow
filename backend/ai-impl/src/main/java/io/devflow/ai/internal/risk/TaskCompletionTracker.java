package io.devflow.ai.internal.risk;

import io.devflow.ai.internal.AiWorkspaceWriteFence;
import io.devflow.ai.internal.repository.TaskCompletionRepository;
import io.devflow.board.api.BoardApi;
import io.devflow.common.event.TaskStatusChangedEvent;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Completion pace of each workspace (T-037, design D3): a row per task currently in a DONE column, as observed from
 * {@code task.status_changed}. Writes run in their own transaction because they are called after the board's
 * transaction committed; a failure here can never affect the board move.
 */
@Component
public class TaskCompletionTracker implements RiskData.Pace {

    private static final String DONE = "DONE";

    /** Upper bound on one pace write, the Board re-read included. */
    static final int WRITE_TIMEOUT_SECONDS = 10;
    /** Upper bound on the scan's pace count, so a stuck query cannot hold the scan thread. */
    static final int READ_TIMEOUT_SECONDS = 10;
    /** Upper bound on the daily purge of old pace rows. */
    static final int PURGE_TIMEOUT_SECONDS = 60;

    // No conflict target: H2's PostgreSQL mode accepts only this form, and the primary key is the table's only
    // unique constraint, so it means the same on PostgreSQL. Concurrent inserts of one task never fail.
    private static final String INSERT_IF_ABSENT = """
            INSERT INTO ai_task_completions (task_id, workspace_id, completed_at)
            VALUES (?, ?, ?)
            ON CONFLICT DO NOTHING
            """;

    // Only moves the timestamp forward: a late handler of an older completion never pushes a recent one back.
    private static final String MOVE_FORWARD = """
            UPDATE ai_task_completions
               SET workspace_id = ?, completed_at = ?
             WHERE task_id = ? AND completed_at < ?
            """;

    private final TaskCompletionRepository completions;
    private final BoardApi boardApi;
    private final JdbcTemplate jdbc;
    private final AiWorkspaceWriteFence writeFence;
    private final TransactionTemplate ownTransaction;

    public TaskCompletionTracker(TaskCompletionRepository completions, BoardApi boardApi, JdbcTemplate jdbc,
            AiWorkspaceWriteFence writeFence, PlatformTransactionManager transactionManager) {
        this.completions = completions;
        this.boardApi = boardApi;
        this.jdbc = jdbc;
        this.writeFence = writeFence;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.ownTransaction.setTimeout(WRITE_TIMEOUT_SECONDS);
    }

    /**
     * Records a move into DONE (keyed by task, so a re-completion moves the timestamp forward) and forgets a move out
     * of DONE. Moves between two DONE columns, moves that never touch DONE and legacy payloads without categories
     * return before any transaction is opened, so most board moves never borrow a second pooled connection.
     *
     * <p>Handlers of two quick moves of the same task run on their own request threads and may finish out of order.
     * So both directions re-read the task from Board inside this method's own transaction (a read in the caller's
     * after-commit callback would see Board's cached entity, not a later move): a completion is recorded only if
     * Board still shows the task in DONE, and forgotten only if Board no longer does. A late handler therefore never
     * records a reopened task nor deletes a re-completed one, and a deleted task is never recorded.
     */
    public void onStatusChanged(TaskStatusChangedEvent event) {
        if (event.workspaceId() == null || event.oldStatusCategory() == null || event.newStatusCategory() == null) {
            return;
        }
        boolean wasDone = DONE.equals(event.oldStatusCategory());
        boolean isDone = DONE.equals(event.newStatusCategory());
        if (wasDone == isDone) {
            return;
        }
        ownTransaction.executeWithoutResult(status -> {
            boolean boardShowsDone = boardApi.findTask(event.taskId())
                    .map(task -> DONE.equals(task.status()))
                    .orElse(false);
            if (isDone && boardShowsDone) {
                // Take the shared workspace lifecycle lease inside the write transaction before inserting the row.
                writeFence.require(event.workspaceId());
                recordCompletion(event.taskId(), event.workspaceId(), event.occurredAt());
            } else if (!isDone && !boardShowsDone) {
                completions.deleteByTask(event.taskId());
            }
        });
    }

    private void recordCompletion(UUID taskId, UUID workspaceId, Instant completedAt) {
        Timestamp at = Timestamp.from(completedAt);
        if (jdbc.update(INSERT_IF_ABSENT, taskId, workspaceId, at) == 0) {
            jdbc.update(MOVE_FORWARD, workspaceId, at, taskId, at);
        }
    }

    /** Completions of {@code workspaceId} strictly after {@code since}. */
    @Override
    @Transactional(readOnly = true, timeout = READ_TIMEOUT_SECONDS)
    public long completionsSince(UUID workspaceId, Instant since) {
        return completions.countByWorkspaceIdAndCompletedAtAfter(workspaceId, since);
    }

    /** Deletes completions older than {@code cutoff}; returns how many were deleted. */
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = PURGE_TIMEOUT_SECONDS)
    public int purgeOlderThan(Instant cutoff) {
        return completions.deleteCompletedBefore(cutoff);
    }
}
