package io.devflow.ai.internal.taskhelp;

import io.devflow.ai.internal.exception.AiApiException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionOperations;

/**
 * The SQL of the shared summaries, the same in both runners. Whoever holds the claim of a row asks the model. The
 * claim ends by itself, so a crash blocks nobody for long. The database's clock decides. PostgreSQL only.
 */
public class TaskSummaryStore {
    static final int LEASE_SECONDS = 120;
    private static final Logger log = LoggerFactory.getLogger(TaskSummaryStore.class);

    private final Supplier<DataSource> data;
    private final Supplier<TransactionOperations> transactions;
    private final TaskSummaryFence fence;

    /** @param data gives null when the service runs without a database */
    public TaskSummaryStore(Supplier<DataSource> data, Supplier<TransactionOperations> transactions,
            TaskSummaryFence fence) {
        this.data = data;
        this.transactions = transactions;
        this.fence = fence;
    }

    /**
     * @param content null, as the hash and the time, while there is no text
     * @param claimed somebody asks the model now
     */
    public record Row(String inputHash, String content, Instant createdAt, boolean claimed) {
    }

    public Optional<Row> find(UUID workspaceId, UUID taskId, String language) {
        return available(() -> jdbc().query("""
                SELECT input_hash, content, created_at, COALESCE(claimed_until > now(), FALSE) AS claimed
                FROM ai_task_summaries WHERE task_id = ? AND language = ? AND workspace_id = ?
                """, (row, index) -> {
                    var created = row.getObject("created_at", OffsetDateTime.class);
                    return new Row(row.getString("input_hash"), row.getString("content"),
                            created == null ? null : created.toInstant(), row.getBoolean("claimed"));
                }, taskId, language, workspaceId).stream().findFirst());
    }

    /**
     * Empty when somebody else has the claim or a text for {@code inputHash} is there already.
     *
     * @throws AiApiException 403 when the task or its workspace is gone
     */
    public Optional<UUID> claim(UUID workspaceId, UUID taskId, String language, String inputHash) {
        UUID claim = UUID.randomUUID();
        JdbcTemplate jdbc = jdbc();
        return available(() -> transactions.get().execute(status -> {
            if (!fence.writable(workspaceId, taskId)) {
                throw AiApiException.forbidden();
            }
            int claimed = jdbc.update("""
                    INSERT INTO ai_task_summaries AS stored (task_id, language, workspace_id, claim_id, claimed_until)
                    VALUES (?, ?, ?, ?, now() + make_interval(secs => ?))
                    ON CONFLICT (task_id, language) DO UPDATE
                    SET claim_id = EXCLUDED.claim_id, claimed_until = EXCLUDED.claimed_until
                    WHERE (stored.claimed_until IS NULL OR stored.claimed_until <= now())
                        AND stored.input_hash IS DISTINCT FROM ?
                    """, taskId, language, workspaceId, claim, LEASE_SECONDS, inputHash);
            return claimed == 1 ? Optional.of(claim) : Optional.<UUID>empty();
        }));
    }

    /** Ends the claim with its text. False, and nothing is stored, when the claim or the task is gone. */
    public boolean save(UUID workspaceId, UUID taskId, String language, UUID claim, String inputHash, String content) {
        JdbcTemplate jdbc = jdbc();
        return available(() -> transactions.get().execute(status -> {
            if (!fence.writable(workspaceId, taskId)) {
                // A deletion that ran at the same moment as the claim did not see its row.
                jdbc.update("DELETE FROM ai_task_summaries WHERE task_id = ?", taskId);
                return false;
            }
            return jdbc.update("""
                    UPDATE ai_task_summaries SET input_hash = ?, content = ?, created_at = now(), claim_id = NULL,
                        claimed_until = NULL
                    WHERE task_id = ? AND language = ? AND claim_id = ?
                    """, inputHash, content, taskId, language, claim) == 1;
        }));
    }

    /** Lets the next person try at once. Never throws: without it the claim runs out. */
    public void release(UUID taskId, String language, UUID claim) {
        try {
            jdbc().update("""
                    UPDATE ai_task_summaries SET claim_id = NULL, claimed_until = NULL
                    WHERE task_id = ? AND language = ? AND claim_id = ?
                    """, taskId, language, claim);
        } catch (RuntimeException failure) {
            log.warn("Summary claim could not be released taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
        }
    }

    private static <T> T available(Supplier<T> work) {
        try {
            return work.get();
        } catch (DataAccessException | TransactionException failure) {
            log.error("Task summary store failed exceptionType={}", failure.getClass().getSimpleName());
            throw unavailable();
        }
    }

    private JdbcTemplate jdbc() {
        DataSource source = data.get();
        if (source == null) {
            throw unavailable();
        }
        var jdbc = new JdbcTemplate(source);
        jdbc.setQueryTimeout(5);
        return jdbc;
    }

    private static AiApiException unavailable() {
        return AiApiException.serviceUnavailable("AI_SUMMARY_UNAVAILABLE",
                "The summary could not be loaded. Please try again later.");
    }
}
