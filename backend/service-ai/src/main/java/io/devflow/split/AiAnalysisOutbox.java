package io.devflow.split;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.analysis.CiAnalysisEvents;
import io.devflow.common.event.CiAnalysisFinishedEvent;
import io.devflow.split.contract.transport.EventClassification;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Writes {@code ci.analysis_finished} to the outbox in the transaction of the new state. The relay sends it. It has its
 * own insert because its event ID is derived from the run, so that one run is announced once.
 */
final class AiAnalysisOutbox implements CiAnalysisEvents {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final JdbcTemplate jdbc;

    AiAnalysisOutbox(DataSource data) {
        this.jdbc = new JdbcTemplate(data);
    }

    @Override
    public void finished(CiAnalysisFinishedEvent event) {
        String payload;
        try {
            payload = JSON.writeValueAsString(Map.of("workspaceId", event.workspaceId(), "pipelineId",
                    event.pipelineId(), "taskIds", event.taskIds(), "result", event.result(), "repeated",
                    event.repeated(), "occurredAt", event.occurredAt().toString()));
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Could not encode the analysis event");
        }
        jdbc.execute((ConnectionCallback<Void>) conn -> {
            write(conn, event, payload);
            return null;
        });
    }

    private static void write(Connection conn, CiAnalysisFinishedEvent event, String payload) throws SQLException {
        var classification = EventClassification.findByWireName(event.eventType()).orElseThrow();
        UUID id = CiAnalysisFinishedEvent.idFor(event.pipelineId());
        try (PreparedStatement insert = conn.prepareStatement("""
                INSERT INTO split_transport_outbox (event_id, event_type, schema_version, occurred_at, correlation_id,
                    causation_id, workspace_id, aggregate_id, producer, payload_json, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'ai', ?::jsonb, 'PENDING') ON CONFLICT (event_id) DO NOTHING
                """)) {
            insert.setObject(1, id);
            insert.setString(2, event.eventType());
            insert.setInt(3, SplitEventEnvelope.CURRENT_SCHEMA_VERSION);
            insert.setTimestamp(4, Timestamp.from(event.occurredAt()));
            insert.setObject(5, UUID.randomUUID());
            insert.setObject(6, event.pipelineId());
            insert.setObject(7, event.workspaceId());
            insert.setObject(8, event.pipelineId());
            insert.setString(9, payload);
            if (insert.executeUpdate() == 0) return;
        }
        for (String destination : classification.destinations()) {
            try (PreparedStatement next = conn.prepareStatement("""
                    INSERT INTO split_transport_sequences (producer, workspace_id, aggregate_id, destination,
                        last_sequence) VALUES ('ai', ?, ?, ?, 1)
                    ON CONFLICT (producer, workspace_id, aggregate_id, destination)
                    DO UPDATE SET last_sequence = split_transport_sequences.last_sequence + 1
                    RETURNING last_sequence
                    """)) {
                next.setObject(1, event.workspaceId());
                next.setObject(2, event.pipelineId());
                next.setString(3, destination);
                try (var rows = next.executeQuery()) {
                    rows.next();
                    try (PreparedStatement delivery = conn.prepareStatement("""
                            INSERT INTO split_transport_deliveries (event_id, destination, sequence_number, status)
                            VALUES (?, ?, ?, 'PENDING')
                            """)) {
                        delivery.setObject(1, id);
                        delivery.setString(2, destination);
                        delivery.setLong(3, rows.getLong(1));
                        delivery.executeUpdate();
                    }
                }
            }
        }
    }
}
