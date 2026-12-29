package io.devflow.gitci.internal;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/**
 * The relay of the split stack sends {@code split_transport_deliveries}, one row per destination, and marks an event
 * FAILED when it gives up on one of them. Only those rows go back, so a destination that has the event gets no second copy.
 */
final class SplitGitOutboxRequeue implements GitOutboxRequeue {
    private final NamedParameterJdbcTemplate jdbc;
    private final WorkspaceWriteFence writeFence;
    private final MeterRegistry metrics;

    SplitGitOutboxRequeue(JdbcTemplate jdbc, WorkspaceWriteFence writeFence, MeterRegistry metrics) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
        this.writeFence = writeFence;
        this.metrics = metrics;
    }

    @Override
    public boolean requeueInWorkspace(UUID workspaceId, UUID eventId) {
        return !requeue(workspaceId, "id = :eventId", new MapSqlParameterSource("eventId", eventId), 1).isEmpty();
    }

    @Override
    public List<UUID> requeueFilteredInWorkspace(UUID workspaceId, UUID repositoryId, String eventType, int limit) {
        var params = new MapSqlParameterSource("repositoryId", repositoryId).addValue("eventType", eventType);
        String filter = (repositoryId == null ? "TRUE" : "repository_id = :repositoryId")
                + (eventType == null ? "" : " AND event_type = :eventType");
        return requeue(workspaceId, filter, params, limit);
    }

    private List<UUID> requeue(UUID workspaceId, String filter, MapSqlParameterSource params, int limit) {
        writeFence.require(workspaceId);
        // Deliveries before events, like the relay. A second request waits here and then finds nothing left to send.
        Set<UUID> locked = new HashSet<>(jdbc.queryForList("""
                SELECT event_id FROM split_transport_deliveries
                WHERE status = 'QUARANTINED' AND event_id IN (
                    SELECT id FROM git_domain_event_outbox
                    WHERE workspace_id = :workspaceId AND status = 'FAILED' AND %s
                    ORDER BY created_at, id LIMIT :limit)
                ORDER BY id FOR UPDATE
                """.formatted(filter), params.addValue("workspaceId", workspaceId).addValue("limit", limit), UUID.class));
        if (locked.isEmpty()) return List.of();
        List<UUID> requeued = jdbc.query("""
                UPDATE git_domain_event_outbox
                SET status = 'PENDING', attempts = 0, next_attempt_at = CURRENT_TIMESTAMP, claim_token = NULL, lease_until = NULL
                WHERE id IN (:events) AND status = 'FAILED'
                RETURNING id, event_type
                """, new MapSqlParameterSource("events", locked), (row, n) -> {
                    metrics.counter("devflow.gitci.outbox.events", "type", row.getString("event_type"),
                            "outcome", "requeued").increment();
                    return row.getObject("id", UUID.class);
                });
        if (!requeued.isEmpty()) {
            jdbc.update("""
                    UPDATE split_transport_deliveries
                    SET status = 'PENDING', attempt_count = 0, last_error = NULL, lease_owner = NULL, lease_expires_at = NULL
                    WHERE event_id IN (:events) AND status = 'QUARANTINED'
                    """, new MapSqlParameterSource("events", requeued));
        }
        return requeued;
    }
}
