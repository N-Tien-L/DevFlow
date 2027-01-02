package io.devflow.split.ai;

import io.devflow.ai.internal.risk.DeadlineRiskFlagger;
import io.devflow.ai.internal.risk.DeadlineRiskRules;
import io.devflow.ai.internal.risk.RiskData;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.devflow.split.transport.RemovedTasks;
import io.devflow.split.transport.TaskAlertPayloads;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import javax.sql.DataSource;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * The storage of the deadline-risk scan in the split AI service. A flag and its event are one transaction, so a crash
 * neither loses nor repeats an alert. The monolith publishes after its commit and can lose one.
 */
public final class AiRiskStore implements RiskData.Flags, RiskData.Pace, RiskData.ExpiredFlags {
    private static final String FLAGGED = "risk.deadline_flagged";
    private static final int TIMEOUT_SECONDS = 10;
    static final int PURGE_BATCH = 1_000;
    /** The rest of a larger backlog waits for the next day. */
    private static final int MAX_PURGE_BATCHES = 100;

    private final DataSource data;
    private final JdbcTemplate jdbc;
    private final JdbcSplitTransportStore transport;
    private final Predicate<UUID> workspaceExists;
    private final Clock clock;
    /** What Auth answered in this run. Only the thread of the run uses it. */
    private final Map<UUID, Boolean> workspaces = new HashMap<>();

    /** @param workspaceExists asks Auth, and throws unless it got a clear answer */
    public AiRiskStore(DataSource data, JdbcSplitTransportStore transport, Predicate<UUID> workspaceExists, Clock clock) {
        this.data = data;
        this.jdbc = bounded(data);
        this.transport = transport;
        this.workspaceExists = workspaceExists;
        this.clock = clock;
    }

    @Override
    public void startRun() {
        workspaces.clear();
    }

    @Override
    public boolean flag(TaskDeadlineCandidate candidate, DeadlineRiskRules.Assessment assessment) {
        if (alreadyFlagged(candidate, assessment)) return false;
        requireWorkspace(candidate.workspaceId());
        Instant now = clock.instant();
        try (var conn = data.getConnection()) {
            conn.setAutoCommit(false);
            try {
                // The scan read the task from Board some time ago.
                boolean isNew = RemovedTasks.lock(conn, candidate.workspaceId(), List.of(candidate.taskId())).isEmpty()
                        && DeadlineRiskFlagger.store(bounded(new SingleConnectionDataSource(conn, true)),
                                candidate, assessment, now);
                if (isNew) {
                    UUID run = correlation();
                    transport.enqueueInTransaction(conn, "ai", FLAGGED, candidate.workspaceId(), candidate.taskId(),
                            run, run, new TaskAlertPayloads.DeadlineFlagged(candidate.taskId(), candidate.assigneeId(),
                                    candidate.dueDate(), assessment.severity().name(), assessment.text(),
                                    assessment.reasons()).toJson(), now);
                }
                conn.commit();
                return isNew;
            } catch (SQLException | RuntimeException failure) {
                conn.rollback();
                throw failure;
            }
        } catch (SQLException unavailable) {
            throw new DataAccessResourceFailureException("The deadline flag could not be stored", unavailable);
        }
    }

    /** Most tasks of a run are known from the run before. They need neither a lock nor an answer from Auth. */
    private boolean alreadyFlagged(TaskDeadlineCandidate candidate, DeadlineRiskRules.Assessment assessment) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM ai_deadline_risk_flags
                              WHERE task_id=? AND due_date=? AND assignee_id=? AND severity_rank >= ?)
                """, Boolean.class, candidate.taskId(), Timestamp.from(candidate.dueDate()), candidate.assigneeId(),
                DeadlineRiskFlagger.rank(assessment.severity())));
    }

    /** Asked once for each workspace and run. No answer counts as a no until the next run. */
    private void requireWorkspace(UUID workspace) {
        if (!workspaces.containsKey(workspace)) {
            workspaces.put(workspace, false);
            workspaces.put(workspace, workspaceExists.test(workspace));
        }
        if (!workspaces.get(workspace)) throw new IllegalStateException("Workspace not confirmed");
    }

    /** The scan gives every run its own ID, which its log lines carry too. */
    private static UUID correlation() {
        String run = MDC.get("correlationId");
        return run == null ? UUID.randomUUID() : UUID.fromString(run);
    }

    @Override
    public long completionsSince(UUID workspaceId, Instant since) {
        return jdbc.queryForObject("SELECT count(*) FROM ai_task_completions WHERE workspace_id=? AND completed_at > ?",
                Long.class, workspaceId, Timestamp.from(since));
    }

    @Override
    public int purgeOlderThan(Instant cutoff) {
        Timestamp before = Timestamp.from(cutoff);
        return inBatches(size -> jdbc.update("""
                DELETE FROM ai_task_completions WHERE completed_at < ? AND task_id IN (
                    SELECT task_id FROM ai_task_completions WHERE completed_at < ? LIMIT ?)
                """, before, before, size));
    }

    @Override
    public int purgeFlagsDueBefore(Instant cutoff) {
        Timestamp before = Timestamp.from(cutoff);
        return inBatches(size -> jdbc.update("""
                DELETE FROM ai_deadline_risk_flags WHERE (task_id, due_date, assignee_id) IN (
                    SELECT task_id, due_date, assignee_id FROM ai_deadline_risk_flags WHERE due_date < ? LIMIT ?)
                """, before, size));
    }

    /** Each batch is its own short transaction. */
    private static int inBatches(ToIntFunction<Integer> delete) {
        int total = 0;
        for (int batch = 0; batch < MAX_PURGE_BATCHES; batch++) {
            int deleted = delete.applyAsInt(PURGE_BATCH);
            total += deleted;
            if (deleted < PURGE_BATCH) break;
        }
        return total;
    }

    private static JdbcTemplate bounded(DataSource source) {
        var jdbc = new JdbcTemplate(source);
        jdbc.setQueryTimeout(TIMEOUT_SECONDS);
        return jdbc;
    }
}
