package io.devflow.notification.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ChatWebhookSchemaIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    @Test
    void migratesAndEnforcesChatWebhookConstraintsIndexesAndCascades() throws Exception {
        String url = POSTGRES.getJdbcUrl();
        String user = POSTGRES.getUsername();
        String password = POSTGRES.getPassword();

        // Migrate to V40 first so Flyway validates all earlier checksums remain intact before applying V41.
        Flyway.configure().dataSource(url, user, password).target("40").load().migrate();
        Flyway flyway = Flyway.configure().dataSource(url, user, password).load();
        flyway.migrate();
        flyway.validate();

        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            UUID workspaceA = UUID.randomUUID();
            UUID workspaceB = UUID.randomUUID();
            UUID creator = UUID.randomUUID();

            // 1. Insert valid destination
            UUID destinationId = insertDestination(connection, workspaceA, "CI Alerts", "SLACK", creator);

            // 2. Functional unique index on (workspace_id, lower(label))
            assertThatThrownBy(() -> insertDestination(connection, workspaceA, "ci alerts", "DISCORD", creator))
                    .isInstanceOf(SQLException.class);
            // Same label in a different workspace is allowed
            UUID otherWorkspaceDest = insertDestination(connection, workspaceB, "ci alerts", "TEAMS", creator);
            assertThat(otherWorkspaceDest).isNotNull();

            // 3. Blank/trimmed label CHECK and platform CHECK
            assertThatThrownBy(() -> insertDestination(connection, workspaceA, "   ", "SLACK", creator))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> insertDestination(connection, workspaceA, "Bad Platform", "MATTERMOST", creator))
                    .isInstanceOf(SQLException.class);

            // 4. chat_webhook_destination_events PK and CHECK
            insertDestinationEvent(connection, destinationId, "CI_FAILURE");
            insertDestinationEvent(connection, destinationId, "PR_OPENED");
            insertDestinationEvent(connection, destinationId, "PR_MERGED");
            insertDestinationEvent(connection, destinationId, "DEADLINE_RISK");
            // Duplicate (destination_id, event_type) rejected by PK
            assertThatThrownBy(() -> insertDestinationEvent(connection, destinationId, "CI_FAILURE"))
                    .isInstanceOf(SQLException.class);
            // Invalid event_type rejected by CHECK
            assertThatThrownBy(() -> insertDestinationEvent(connection, destinationId, "PR_UPDATED"))
                    .isInstanceOf(SQLException.class);

            // 5. chat_webhook_deliveries valid insert, (destination_id, event_id) dedupe, CHECK constraints
            UUID eventId = UUID.randomUUID();
            UUID taskId = UUID.randomUUID();
            UUID correlationId = UUID.randomUUID();
            String maxPayload = "x".repeat(16384);
            insertDelivery(connection, destinationId, workspaceA, eventId, "ci.task_failed", taskId, correlationId,
                    maxPayload, "PENDING", 0);

            // Duplicate (destination_id, event_id) rejected
            assertThatThrownBy(() -> insertDelivery(connection, destinationId, workspaceA, eventId, "ci.task_failed",
                    taskId, correlationId, "{}", "PENDING", 0))
                    .isInstanceOf(SQLException.class);

            // Invalid event_type rejected
            assertThatThrownBy(() -> insertDelivery(connection, destinationId, workspaceA, UUID.randomUUID(),
                    "git.pr_updated", taskId, correlationId, "{}", "PENDING", 0))
                    .isInstanceOf(SQLException.class);

            // Invalid status rejected
            assertThatThrownBy(() -> insertDelivery(connection, destinationId, workspaceA, UUID.randomUUID(),
                    "test", null, correlationId, "{}", "RETRYING", 0))
                    .isInstanceOf(SQLException.class);

            // Negative attempts rejected
            assertThatThrownBy(() -> insertDelivery(connection, destinationId, workspaceA, UUID.randomUUID(),
                    "test", null, correlationId, "{}", "PENDING", -1))
                    .isInstanceOf(SQLException.class);

            // Payload > 16384 chars rejected by TEXT CHECK
            String oversizedPayload = "x".repeat(16385);
            assertThatThrownBy(() -> insertDelivery(connection, destinationId, workspaceA, UUID.randomUUID(),
                    "git.pr_merged", taskId, correlationId, oversizedPayload, "PENDING", 0))
                    .isInstanceOf(SQLException.class);

            // All allowed delivery statuses and event types accepted
            insertDelivery(connection, destinationId, workspaceA, UUID.randomUUID(), "git.pr_opened", taskId,
                    correlationId, "{}", "PROCESSING", 1);
            insertDelivery(connection, destinationId, workspaceA, UUID.randomUUID(), "git.pr_merged", taskId,
                    correlationId, "{}", "SENT", 1);
            insertDelivery(connection, destinationId, workspaceA, UUID.randomUUID(), "risk.deadline_flagged", taskId,
                    correlationId, "{}", "FAILED", 5);
            insertDelivery(connection, destinationId, workspaceA, UUID.randomUUID(), "test", null,
                    correlationId, "{}", "CANCELLED", 0);

            // 6. Verify required unique, partial, and workspace indexes exist
            try (Statement statement = connection.createStatement();
                 var rs = statement.executeQuery("""
                         SELECT indexname, indexdef
                         FROM pg_indexes
                         WHERE tablename IN ('chat_webhook_destinations', 'chat_webhook_deliveries')
                         """)) {
                var indexDefs = new java.util.HashMap<String, String>();
                while (rs.next()) {
                    indexDefs.put(rs.getString("indexname"), rs.getString("indexdef"));
                }
                assertThat(indexDefs).containsKey("uq_chat_webhook_destinations_ws_label");
                assertThat(indexDefs.get("uq_chat_webhook_destinations_ws_label"))
                        .containsIgnoringCase("UNIQUE")
                        .containsIgnoringCase("lower");
                assertThat(indexDefs.values()).anyMatch(def ->
                        def.contains("chat_webhook_destinations") && def.contains("WHERE enabled"));
                assertThat(indexDefs.values()).anyMatch(def ->
                        def.contains("chat_webhook_deliveries") && def.contains("next_attempt_at")
                                && def.contains("PENDING"));
                assertThat(indexDefs.values()).anyMatch(def ->
                        def.contains("chat_webhook_deliveries") && def.contains("lease_until")
                                && def.contains("PROCESSING"));
                assertThat(indexDefs.values()).anyMatch(def ->
                        def.contains("chat_webhook_deliveries") && def.contains("(workspace_id)"));
            }

            // 7. Verify CASCADE from chat_webhook_destinations to events and deliveries
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM chat_webhook_destinations WHERE id = ?")) {
                delete.setObject(1, destinationId);
                assertThat(delete.executeUpdate()).isOne();
            }
            assertThat(countByDestination(connection, "chat_webhook_destination_events", destinationId)).isZero();
            assertThat(countByDestination(connection, "chat_webhook_deliveries", destinationId)).isZero();
        }
    }

    private static UUID insertDestination(
            Connection connection, UUID workspaceId, String label, String platform, UUID createdBy) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("""
                INSERT INTO chat_webhook_destinations
                    (workspace_id, label, platform, url_ciphertext, masked_url, host, created_by)
                VALUES (?, ?, ?, 'v1:1:ciphertext', 'https://hooks.slack.com/services/.../****1234', 'hooks.slack.com', ?)
                RETURNING id
                """)) {
            ps.setObject(1, workspaceId);
            ps.setString(2, label);
            ps.setString(3, platform);
            ps.setObject(4, createdBy);
            try (var rs = ps.executeQuery()) {
                assertThat(rs.next()).isTrue();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private static void insertDestinationEvent(Connection connection, UUID destinationId, String eventType)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO chat_webhook_destination_events (destination_id, event_type) VALUES (?, ?)")) {
            ps.setObject(1, destinationId);
            ps.setString(2, eventType);
            ps.executeUpdate();
        }
    }

    private static void insertDelivery(
            Connection connection,
            UUID destinationId,
            UUID workspaceId,
            UUID eventId,
            String eventType,
            UUID taskId,
            UUID correlationId,
            String payload,
            String status,
            int attempts) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("""
                INSERT INTO chat_webhook_deliveries
                    (destination_id, workspace_id, event_id, event_type, task_id, correlation_id, payload, status, attempts)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            ps.setObject(1, destinationId);
            ps.setObject(2, workspaceId);
            ps.setObject(3, eventId);
            ps.setString(4, eventType);
            ps.setObject(5, taskId);
            ps.setObject(6, correlationId);
            ps.setString(7, payload);
            ps.setString(8, status);
            ps.setInt(9, attempts);
            ps.executeUpdate();
        }
    }

    private static long countByDestination(Connection connection, String table, UUID destinationId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT count(*) FROM " + table + " WHERE destination_id = ?")) {
            ps.setObject(1, destinationId);
            try (var rs = ps.executeQuery()) {
                assertThat(rs.next()).isTrue();
                return rs.getLong(1);
            }
        }
    }
}
