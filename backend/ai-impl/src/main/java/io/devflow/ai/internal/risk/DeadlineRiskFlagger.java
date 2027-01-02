package io.devflow.ai.internal.risk;

import io.devflow.ai.internal.AiWorkspaceWriteFence;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.common.event.RiskDeadlineFlaggedEvent;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Records a deadline-risk flag and publishes {@code risk.deadline_flagged} at most once per task, assignee, severity
 * and due date (T-037, design D4). A reassigned task is a new key, so its new assignee is alerted too.
 *
 * <p>One short transaction per task: a conditional upsert on {@code (task_id, due_date, assignee_id)} that only
 * raises the stored severity. The database decides races between concurrent scans. The transaction commits and
 * returns its connection to the pool <em>before</em> the event is published, and only when a row was inserted or
 * raised: consumers (Notification, {@code fallbackExecution = true}) therefore never see a flag that was not
 * recorded, and their own delivery transaction never waits for a second pooled connection while the flag's is held.
 * A crash between commit and delivery loses that alert but never duplicates it; the event is advisory, so no
 * outbox is used.
 */
@Component
public class DeadlineRiskFlagger implements RiskData.Flags {

    // PostgreSQL: on conflict the row is updated only to a strictly higher severity; otherwise 0 rows are affected.
    private static final String UPSERT = """
            INSERT INTO ai_deadline_risk_flags
                   (task_id, due_date, assignee_id, workspace_id, severity, severity_rank, flagged_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (task_id, due_date, assignee_id) DO UPDATE
               SET severity = EXCLUDED.severity,
                   severity_rank = EXCLUDED.severity_rank,
                   flagged_at = EXCLUDED.flagged_at
             WHERE ai_deadline_risk_flags.severity_rank < EXCLUDED.severity_rank
            """;

    /** Upper bound on one flag transaction (row lock wait included); a timeout fails only that task. */
    static final int FLAG_TIMEOUT_SECONDS = 10;

    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;
    private final AiWorkspaceWriteFence writeFence;
    private final Clock clock;
    private final TransactionTemplate flagTransaction;

    public DeadlineRiskFlagger(JdbcTemplate jdbc, ApplicationEventPublisher events, AiWorkspaceWriteFence writeFence,
            ObjectProvider<Clock> clock, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.events = events;
        this.writeFence = writeFence;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
        // Its own transaction even if a caller has one, so the flag is committed before anything is published.
        this.flagTransaction = new TransactionTemplate(transactionManager);
        this.flagTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.flagTransaction.setTimeout(FLAG_TIMEOUT_SECONDS);
    }

    /**
     * @return {@code true} when the flag was new or an escalation and the event was published; {@code false} when
     *         the same or a higher severity was already flagged for this task, due date and assignee
     */
    @Override
    public boolean flag(TaskDeadlineCandidate candidate, DeadlineRiskRules.Assessment assessment) {
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(assessment, "assessment");
        Instant now = clock.instant();
        Boolean stored = flagTransaction.execute(status -> {
            // Take the shared workspace lifecycle lease inside the flag transaction before writing the row.
            writeFence.require(candidate.workspaceId());
            return store(jdbc, candidate, assessment, now);
        });
        if (!Boolean.TRUE.equals(stored)) {
            return false;
        }
        events.publishEvent(new RiskDeadlineFlaggedEvent(
                candidate.taskId(), null, assessment.text(), assessment.severity(), now,
                assessment.reasons()));
        return true;
    }

    /** Writes the row in the caller's transaction; {@code true} when it is new or an escalation. */
    public static boolean store(JdbcTemplate jdbc, TaskDeadlineCandidate candidate,
            DeadlineRiskRules.Assessment assessment, Instant now) {
        return jdbc.update(UPSERT, candidate.taskId(), Timestamp.from(candidate.dueDate()), candidate.assigneeId(),
                candidate.workspaceId(), assessment.severity().name(), rank(assessment.severity()),
                Timestamp.from(now)) == 1;
    }

    /** LOW = 1, MEDIUM = 2, HIGH = 3, matching {@code ck_ai_deadline_risk_flags_severity}. */
    public static short rank(RiskDeadlineFlaggedEvent.Severity severity) {
        return switch (severity) {
            case LOW -> 1;
            case MEDIUM -> 2;
            case HIGH -> 3;
        };
    }
}
