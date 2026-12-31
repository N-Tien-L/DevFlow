package io.devflow.notification.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The tables {@code ci_held_alerts} and {@code ci_analysis_results}, shared by both runners (ci-ai-flow-redesign D7).
 * A failed run's alert waits here until the analysis has finished or its time is up. No user ID is stored.
 * Every call runs in the transaction of the given template.
 */
public final class CiHeldAlertStore {
    /** How long a claimed alert is left alone, so a sender that died is followed by another try. */
    public static final Duration LEASE = Duration.ofMinutes(2);
    public static final Duration RESULT_RETENTION = Duration.ofDays(1);
    public static final int BATCH = 20;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final JdbcTemplate jdbc;

    public CiHeldAlertStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** One held alert. {@code repositoryId} may be null. {@code attempts} counts the failed sends. */
    public record Alert(UUID eventId, UUID workspaceId, UUID repositoryId, UUID pipelineId, UUID taskId,
            UUID correlationId, Instant occurredAt, int attempts) {
    }

    public record Result(String result, boolean repeated) {
    }

    /** What the alert says when the analysis finished. */
    public record Words(String title, String content) {
    }

    /** Null means that the runner keeps its own words for a failed run. */
    public static Words words(Result result) {
        return switch (result == null ? "" : result.result()) {
            case "READY" -> new Words("CI failure analyzed",
                    "A CI failure linked to your task has been analyzed. Open the task to review it.");
            case "TEAM_FIX" -> new Words("CI failure: team fix available",
                    "Your team has a fix for a CI failure linked to your task. Open the task to review it.");
            default -> null;
        };
    }

    /** Orders the alert and the result of one run, whichever transaction comes first. */
    public void lockPipeline(UUID workspace, UUID pipeline) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 7089))", rows -> { },
                "ci_alert:" + workspace + ":" + pipeline);
    }

    public Optional<Result> result(UUID workspace, UUID pipeline) {
        return jdbc.query("""
                SELECT result, repeated FROM ci_analysis_results WHERE workspace_id = ? AND pipeline_id = ?
                """, (rows, row) -> new Result(rows.getString(1), rows.getBoolean(2)), workspace, pipeline)
                .stream().findFirst();
    }

    public void hold(Alert alert, Instant due, Instant now) {
        jdbc.update("""
                INSERT INTO ci_held_alerts (event_id, workspace_id, pipeline_id, task_id, payload, due_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (event_id) DO NOTHING
                """, alert.eventId(), alert.workspaceId(), alert.pipelineId(), alert.taskId(), write(alert),
                Timestamp.from(due), Timestamp.from(now));
    }

    /**
     * Stores the result and makes the held alerts of the run due now, or deletes them when the failure is a
     * repetition. Returns the number of deleted alerts.
     */
    public int finish(UUID workspace, UUID pipeline, String result, boolean repeated, Instant now) {
        jdbc.update("""
                INSERT INTO ci_analysis_results (workspace_id, pipeline_id, result, repeated, created_at)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT (workspace_id, pipeline_id) DO NOTHING
                """, workspace, pipeline, result, repeated, Timestamp.from(now));
        if (repeated) {
            return jdbc.update("DELETE FROM ci_held_alerts WHERE workspace_id = ? AND pipeline_id = ?",
                    workspace, pipeline);
        }
        jdbc.update("UPDATE ci_held_alerts SET due_at = ? WHERE workspace_id = ? AND pipeline_id = ? AND due_at > ?",
                Timestamp.from(now), workspace, pipeline, Timestamp.from(now));
        return 0;
    }

    /** Takes up to {@link #BATCH} due alerts for {@link #LEASE}. Another sweep skips them. */
    public List<Alert> claimDue(Instant now) {
        return jdbc.query("""
                UPDATE ci_held_alerts SET due_at = ? WHERE event_id IN (
                    SELECT event_id FROM ci_held_alerts WHERE due_at <= ?
                    ORDER BY due_at LIMIT ? FOR UPDATE SKIP LOCKED)
                RETURNING payload
                """, (rows, row) -> read(rows.getString(1)),
                Timestamp.from(now.plus(LEASE)), Timestamp.from(now), BATCH);
    }

    public Optional<Alert> claim(UUID event, Instant now) {
        return jdbc.query("""
                UPDATE ci_held_alerts SET due_at = ? WHERE event_id IN (
                    SELECT event_id FROM ci_held_alerts WHERE event_id = ? AND due_at <= ? FOR UPDATE SKIP LOCKED)
                RETURNING payload
                """, (rows, row) -> read(rows.getString(1)),
                Timestamp.from(now.plus(LEASE)), event, Timestamp.from(now)).stream().findFirst();
    }

    /** False when another transaction took the alert or erased it. */
    public boolean delete(UUID event) {
        return jdbc.update("DELETE FROM ci_held_alerts WHERE event_id = ?", event) == 1;
    }

    /** Due again later: 5 seconds, doubled with each failure, at most one hour. */
    public void retry(Alert alert, Instant now) {
        var next = new Alert(alert.eventId(), alert.workspaceId(), alert.repositoryId(), alert.pipelineId(),
                alert.taskId(), alert.correlationId(), alert.occurredAt(), alert.attempts() + 1);
        long seconds = Math.min(3600, 5L << Math.min(alert.attempts(), 10));
        jdbc.update("UPDATE ci_held_alerts SET payload = ?, due_at = ? WHERE event_id = ?",
                write(next), Timestamp.from(now.plusSeconds(seconds)), alert.eventId());
    }

    public void forgetOldResults(Instant now) {
        jdbc.update("DELETE FROM ci_analysis_results WHERE created_at < ?",
                Timestamp.from(now.minus(RESULT_RETENTION)));
    }

    public void eraseWorkspace(UUID workspace) {
        jdbc.update("DELETE FROM ci_held_alerts WHERE workspace_id = ?", workspace);
        jdbc.update("DELETE FROM ci_analysis_results WHERE workspace_id = ?", workspace);
    }

    private static String write(Alert alert) {
        var values = new LinkedHashMap<String, String>();
        values.put("eventId", alert.eventId().toString());
        values.put("workspaceId", alert.workspaceId().toString());
        if (alert.repositoryId() != null) {
            values.put("repositoryId", alert.repositoryId().toString());
        }
        values.put("pipelineId", alert.pipelineId().toString());
        values.put("taskId", alert.taskId().toString());
        values.put("correlationId", alert.correlationId().toString());
        values.put("occurredAt", alert.occurredAt().toString());
        values.put("attempts", Integer.toString(alert.attempts()));
        try {
            return MAPPER.writeValueAsString(values);
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException("Cannot store the held alert", impossible);
        }
    }

    private static Alert read(String payload) {
        try {
            Map<String, String> values = MAPPER.readValue(payload, new TypeReference<>() { });
            String repository = values.get("repositoryId");
            return new Alert(UUID.fromString(values.get("eventId")), UUID.fromString(values.get("workspaceId")),
                    repository == null ? null : UUID.fromString(repository),
                    UUID.fromString(values.get("pipelineId")), UUID.fromString(values.get("taskId")),
                    UUID.fromString(values.get("correlationId")), Instant.parse(values.get("occurredAt")),
                    Integer.parseInt(values.get("attempts")));
        } catch (JsonProcessingException broken) {
            throw new IllegalStateException("Cannot read the held alert");
        }
    }
}
