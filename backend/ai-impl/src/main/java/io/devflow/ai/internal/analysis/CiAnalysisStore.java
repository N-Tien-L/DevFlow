package io.devflow.ai.internal.analysis;

import io.devflow.ai.internal.exception.AiApiException;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionOperations;

/**
 * The SQL of the stored analyses, their settings and daily count, the same in both runners. {@code attempts} counts the
 * claims and requests of a row and is the token of a lease: a write of a claimer matches only while nobody has taken the
 * row since.
 */
public class CiAnalysisStore {

    /** How long a new row waits, so that quick pushes lead to one analysis. */
    static final Duration FIRST_DELAY = Duration.ofSeconds(45);
    /** A claim of a waiting row that was never decided, for example because the process died. */
    static final Duration DECIDE_LEASE = Duration.ofMinutes(1);
    /** Longer than every retry of one analysis, so that a live call never loses its lease. */
    static final Duration CALL_LEASE = Duration.ofMinutes(5);

    /** Marks of a run that a person asked for, kept in {@code reason} while the row is RUNNING. */
    static final String REQUEST = "REQUEST";
    static final String REQUEST_TEAM_FIX = "REQUEST_TEAM_FIX";
    /** Requested before the rules had decided: people have not been told about the failure yet. */
    static final String REQUEST_WAITING = "REQUEST_WAITING";

    private static final String COLUMNS = "pipeline_id, workspace_id, failure_id, group_id, state, reason, "
            + "source_pipeline_id, content, model, last_attempt_failed, attempts, created_at, updated_at";

    private final Supplier<DataSource> data;
    private final Supplier<TransactionOperations> transactions;
    private volatile JdbcTemplate jdbc;

    public CiAnalysisStore(Supplier<DataSource> data, Supplier<TransactionOperations> transactions) {
        this.data = data;
        this.transactions = transactions;
    }

    record Row(UUID pipelineId, UUID workspaceId, UUID failureId, UUID groupId, String state, String reason,
            UUID sourcePipelineId, String content, String model, boolean lastAttemptFailed, int attempts,
            Instant createdAt, Instant updatedAt) {

        boolean requested() {
            return REQUEST.equals(reason) || REQUEST_TEAM_FIX.equals(reason) || REQUEST_WAITING.equals(reason);
        }

        /** Whether the notification about the failure still waits for the end of this run. */
        boolean announced() {
            return !requested() || REQUEST_WAITING.equals(reason);
        }
    }

    record Summary(UUID pipelineId, String repo, String commitSha, String providerRunId, Integer runAttempt,
            String markdown) {}

    record Settings(boolean enabled, int dailyLimit, String language) {
        static final Settings DEFAULT = new Settings(true, 50, "vi");
    }

    JdbcTemplate jdbc() {
        JdbcTemplate current = jdbc;
        if (current == null) {
            DataSource source = data.get();
            if (source == null) {
                throw AiApiException.serviceUnavailable("CI_DATA_UNAVAILABLE",
                        "The CI failure data could not be loaded. Please try again later.");
            }
            current = new JdbcTemplate(source);
            current.setQueryTimeout(5);
            jdbc = current;
        }
        return current;
    }

    <T> T inTransaction(Supplier<T> work) {
        return transactions.get().execute(status -> work.get());
    }

    // ------------------------------------------------------------------ rows

    /** Marks a READY row whose text was made after the team's fix had failed. Never shown to a client. */
    private static final String AFTER_FIX = "AFTER_FIX";

    /** In {@code model}: no model was asked. Other runs of the group do not use such a text. */
    static final String RULES = "rules";

    private static final String INSERT_WAITING = """
            INSERT INTO ai_ci_analyses (pipeline_id, workspace_id, failure_id, state, due_at, created_at, updated_at)
            SELECT ?, ?, ?, 'WAITING', ?, ?, ?
            WHERE NOT EXISTS (SELECT 1 FROM ai_ci_analyses WHERE pipeline_id = ?)
            """;

    /** For the split, inside the transaction that stores the summary. */
    public static void insertWaiting(Connection conn, UUID workspaceId, UUID pipelineId, UUID failureId, Instant now)
            throws SQLException {
        try (PreparedStatement insert = conn.prepareStatement(INSERT_WAITING)) {
            Object[] values = waiting(workspaceId, pipelineId, failureId, now);
            for (int i = 0; i < values.length; i++) {
                insert.setObject(i + 1, values[i]);
            }
            insert.executeUpdate();
        }
    }

    /** For the monolith, inside the transaction that stores the summary. */
    public void insertWaiting(UUID workspaceId, UUID pipelineId, UUID failureId, Instant now) {
        jdbc().update(INSERT_WAITING, waiting(workspaceId, pipelineId, failureId, now));
    }

    private static Object[] waiting(UUID workspaceId, UUID pipelineId, UUID failureId, Instant now) {
        return new Object[] {pipelineId, workspaceId, failureId, at(now.plus(FIRST_DELAY)), at(now), at(now),
                pipelineId};
    }

    Optional<Row> find(UUID workspaceId, UUID pipelineId) {
        return jdbc().query("SELECT " + COLUMNS + " FROM ai_ci_analyses WHERE workspace_id = ? AND pipeline_id = ?",
                (rows, n) -> row(rows), workspaceId, pipelineId).stream().findFirst();
    }

    /** The row that holds the text of {@code row}: its source, or itself. */
    Row effective(Row row) {
        return row.sourcePipelineId() == null ? row
                : find(row.workspaceId(), row.sourcePipelineId()).orElse(row);
    }

    List<Row> findAll(UUID workspaceId, Collection<UUID> pipelineIds) {
        if (pipelineIds.isEmpty()) {
            return List.of();
        }
        return jdbc().query("SELECT " + COLUMNS + " FROM ai_ci_analyses WHERE workspace_id = ? AND pipeline_id IN ("
                + marks(pipelineIds.size()) + ")", (rows, n) -> row(rows), arguments(workspaceId, pipelineIds));
    }

    /** Stored summaries of the workspace, by the internal ID of the run. */
    List<Summary> summaries(UUID workspaceId, Collection<UUID> pipelineIds) {
        if (pipelineIds.isEmpty()) {
            return List.of();
        }
        List<String> ids = pipelineIds.stream().map(UUID::toString).toList();
        return jdbc().query("""
                SELECT pipeline_id, repo, commit_sha, provider_run_id, run_attempt, summary_markdown
                FROM ai_ci_summaries WHERE workspace_id = ? AND pipeline_id IN (""" + marks(ids.size()) + ")",
                (rows, n) -> new Summary(UUID.fromString(rows.getString("pipeline_id")), rows.getString("repo"),
                        rows.getString("commit_sha"), rows.getString("provider_run_id"),
                        rows.getObject("run_attempt", Integer.class), rows.getString("summary_markdown")),
                arguments(workspaceId, ids));
    }

    Optional<Summary> summary(UUID workspaceId, UUID pipelineId) {
        return summaries(workspaceId, List.of(pipelineId)).stream().findFirst();
    }

    // ------------------------------------------------------------------ claims (PostgreSQL only)

    /** A waiting row that is due, to be decided by the rules. */
    Optional<Row> claimWaiting(Instant now) {
        return claim("state = 'WAITING' AND due_at <= ? AND (lease_until IS NULL OR lease_until <= ?)", "due_at",
                now.plus(DECIDE_LEASE), at(now), at(now));
    }

    /** A request of a person that no call has started for. */
    Optional<Row> claimRequested(Instant now) {
        return claim("state = 'RUNNING' AND lease_until IS NULL", "due_at", now.plus(CALL_LEASE));
    }

    /** A call that did not come back in time. */
    Optional<Row> claimExpired(Instant now) {
        return claim("state = 'RUNNING' AND lease_until <= ?", "lease_until", now.plus(CALL_LEASE), at(now));
    }

    private Optional<Row> claim(String condition, String order, Instant leaseUntil, Object... values) {
        Object[] all = new Object[values.length + 1];
        all[0] = at(leaseUntil);
        System.arraycopy(values, 0, all, 1, values.length);
        return inTransaction(() -> jdbc().query("UPDATE ai_ci_analyses SET lease_until = ?, attempts = attempts + 1 "
                + "WHERE pipeline_id = (SELECT pipeline_id FROM ai_ci_analyses WHERE " + condition + " ORDER BY "
                + order + " LIMIT 1 FOR UPDATE SKIP LOCKED) RETURNING " + COLUMNS, (rows, n) -> row(rows), all)
                .stream().findFirst());
    }

    // ------------------------------------------------------------------ writes of a claimer

    boolean waitAgain(Row claimed, Instant due, Instant now) {
        return jdbc().update("""
                UPDATE ai_ci_analyses SET due_at = ?, lease_until = NULL, updated_at = ?
                WHERE pipeline_id = ? AND state = 'WAITING' AND attempts = ?
                """, at(due), at(now), claimed.pipelineId(), claimed.attempts()) == 1;
    }

    /** Ends the decision about a waiting row, or starts its model call. */
    boolean decide(Row claimed, String state, String reason, UUID sourcePipelineId, UUID failureId, UUID groupId,
            Instant now) {
        return jdbc().update("""
                UPDATE ai_ci_analyses SET state = ?, reason = ?, source_pipeline_id = ?,
                    failure_id = COALESCE(?, failure_id), group_id = COALESCE(?, group_id), lease_until = ?,
                    updated_at = ?
                WHERE pipeline_id = ? AND state = 'WAITING' AND attempts = ?
                """, state, reason, sourcePipelineId, failureId, groupId,
                "RUNNING".equals(state) ? at(now.plus(CALL_LEASE)) : null, at(now), claimed.pipelineId(),
                claimed.attempts()) == 1;
    }

    /**
     * Locks the claimed row until the transaction ends, so that a person's request waits. False when one already took
     * the row over.
     */
    boolean lockClaim(Row claimed) {
        return !jdbc().query("""
                SELECT 1 FROM ai_ci_analyses WHERE pipeline_id = ? AND state = 'WAITING' AND attempts = ? FOR UPDATE
                """, (rows, n) -> 1, claimed.pipelineId(), claimed.attempts()).isEmpty();
    }

    /** Stores the answer only while the claim still holds. {@code afterFix}: the team's fix had already failed. */
    boolean complete(Row claimed, String content, String model, boolean afterFix, Instant now) {
        return jdbc().update("""
                UPDATE ai_ci_analyses SET state = 'READY', reason = ?, source_pipeline_id = NULL, content = ?,
                    model = ?, last_attempt_failed = FALSE, lease_until = NULL, updated_at = ?
                WHERE pipeline_id = ? AND state = 'RUNNING' AND attempts = ?
                """, afterFix ? AFTER_FIX : null, content, model, at(now), claimed.pipelineId(),
                claimed.attempts()) == 1;
    }

    /** What a run that gave nothing leaves: the earlier text or team fix after a request, otherwise FAILED. */
    boolean fail(Row claimed, Instant now) {
        String state = claimed.content() != null || claimed.sourcePipelineId() != null ? "READY"
                : REQUEST_TEAM_FIX.equals(claimed.reason()) ? "TEAM_FIX" : "FAILED";
        return jdbc().update("""
                UPDATE ai_ci_analyses SET state = ?, reason = NULL, last_attempt_failed = ?, lease_until = NULL,
                    updated_at = ?
                WHERE pipeline_id = ? AND state = ? AND attempts = ?
                """, state, claimed.requested(), at(now), claimed.pipelineId(), claimed.state(),
                claimed.attempts()) == 1;
    }

    // ------------------------------------------------------------------ requests of a person

    /**
     * Turns the row into a queued run unless one is already queued or running, and creates it for an older failure that
     * has none. Call inside a transaction.
     */
    boolean request(UUID workspaceId, UUID pipelineId, UUID failureId, UUID groupId, Instant now) {
        jdbc().update("""
                INSERT INTO ai_ci_analyses (pipeline_id, workspace_id, failure_id, state, due_at, created_at, updated_at)
                VALUES (?, ?, ?, 'SKIPPED', ?, ?, ?) ON CONFLICT DO NOTHING
                """, pipelineId, workspaceId, failureId, at(now), at(now), at(now));
        return jdbc().update("""
                UPDATE ai_ci_analyses SET state = 'RUNNING',
                    reason = CASE state WHEN 'TEAM_FIX' THEN 'REQUEST_TEAM_FIX'
                        WHEN 'WAITING' THEN 'REQUEST_WAITING' ELSE 'REQUEST' END,
                    lease_until = NULL, due_at = ?, attempts = attempts + 1, last_attempt_failed = FALSE,
                    failure_id = COALESCE(?, failure_id), group_id = COALESCE(?, group_id), updated_at = ?
                WHERE pipeline_id = ? AND workspace_id = ? AND state <> 'RUNNING'
                """, at(now), failureId, groupId, at(now), pipelineId, workspaceId) == 1;
    }

    // ------------------------------------------------------------------ groups

    /** Makes the decisions about one failure group wait for each other until the transaction ends. */
    void lockGroup(UUID workspaceId, UUID groupId) {
        jdbc().query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rows -> {
        }, "ai-ci-analysis:" + workspaceId + ":" + groupId);
    }

    /** {@code afterFixOnly}: an analysis from before the team's fix failed says nothing new, so it does not count. */
    Optional<UUID> readyOfGroup(UUID workspaceId, UUID groupId, UUID except, boolean afterFixOnly) {
        return jdbc().query("""
                SELECT pipeline_id FROM ai_ci_analyses
                WHERE workspace_id = ? AND group_id = ? AND pipeline_id <> ? AND state = 'READY' AND content IS NOT NULL
                    AND model IS DISTINCT FROM 'rules'
                    AND (? = FALSE OR reason = 'AFTER_FIX')
                ORDER BY updated_at DESC LIMIT 1
                """, (rows, n) -> rows.getObject(1, UUID.class), workspaceId, groupId, except, afterFixOnly).stream().findFirst();
    }

    boolean runningInGroup(UUID workspaceId, UUID groupId, UUID except) {
        return jdbc().queryForObject("""
                SELECT COUNT(*) FROM ai_ci_analyses
                WHERE workspace_id = ? AND group_id = ? AND pipeline_id <> ? AND state = 'RUNNING'
                """, Integer.class, workspaceId, groupId, except) > 0;
    }

    // ------------------------------------------------------------------ settings and count

    Settings settings(UUID workspaceId) {
        return jdbc().query("SELECT enabled, daily_limit, language FROM ai_ci_analysis_settings WHERE workspace_id = ?",
                (rows, n) -> new Settings(rows.getBoolean(1), rows.getInt(2), rows.getString(3)), workspaceId)
                .stream().findFirst().orElse(Settings.DEFAULT);
    }

    void saveSettings(UUID workspaceId, Settings settings, Instant now) {
        jdbc().update("""
                INSERT INTO ai_ci_analysis_settings (workspace_id, enabled, daily_limit, language, updated_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (workspace_id) DO UPDATE SET enabled = EXCLUDED.enabled,
                    daily_limit = EXCLUDED.daily_limit, language = EXCLUDED.language, updated_at = EXCLUDED.updated_at
                """, workspaceId, settings.enabled(), settings.dailyLimit(), settings.language(), at(now));
    }

    /** One atomic statement, so that parallel callers cannot pass the limit. */
    boolean consume(UUID workspaceId, LocalDate day, int limit) {
        return jdbc().update("""
                INSERT INTO ai_ci_analysis_days (workspace_id, day, used) VALUES (?, ?, 1)
                ON CONFLICT (workspace_id, day) DO UPDATE SET used = ai_ci_analysis_days.used + 1
                WHERE ai_ci_analysis_days.used < ?
                """, workspaceId, Date.valueOf(day), limit) == 1;
    }

    int used(UUID workspaceId, LocalDate day) {
        return jdbc().query("SELECT used FROM ai_ci_analysis_days WHERE workspace_id = ? AND day = ?",
                (rows, n) -> rows.getInt(1), workspaceId, Date.valueOf(day)).stream().findFirst().orElse(0);
    }

    // ------------------------------------------------------------------ helpers

    private static Timestamp at(Instant instant) {
        return Timestamp.from(instant);
    }

    private static String marks(int count) {
        return String.join(",", Collections.nCopies(count, "?"));
    }

    private static Object[] arguments(UUID first, Collection<?> rest) {
        List<Object> all = new ArrayList<>(rest.size() + 1);
        all.add(first);
        all.addAll(rest);
        return all.toArray();
    }

    private static Row row(ResultSet rows) throws SQLException {
        return new Row(rows.getObject("pipeline_id", UUID.class), rows.getObject("workspace_id", UUID.class),
                rows.getObject("failure_id", UUID.class), rows.getObject("group_id", UUID.class),
                rows.getString("state"), rows.getString("reason"),
                rows.getObject("source_pipeline_id", UUID.class), rows.getString("content"), rows.getString("model"),
                rows.getBoolean("last_attempt_failed"), rows.getInt("attempts"),
                rows.getObject("created_at", OffsetDateTime.class).toInstant(),
                rows.getObject("updated_at", OffsetDateTime.class).toInstant());
    }
}
