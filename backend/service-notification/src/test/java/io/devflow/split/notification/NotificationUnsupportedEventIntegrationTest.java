package io.devflow.split.notification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.common.event.CiTaskFailedEvent;
import io.devflow.split.contract.transport.BrokerPublishStatus;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.devflow.split.transport.RabbitMqSplitBroker;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;

/** Events without a handler must not hold the queue ahead of CI alerts. */
class NotificationUnsupportedEventIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-27T10:00:00Z");

    @Test
    void malformedEventsAreQuarantinedWithoutBlockingLaterAlertsAndClosedRiskAlertsNeverDeliver() throws Exception {
        try (var postgres = new PostgreSQLContainer<>("postgres:17-alpine")
                     .withUsername("postgres").withDatabaseName("devflow_notification");
                var rabbit = new RabbitMQContainer("rabbitmq:3.13-management-alpine")) {
            postgres.start();
            rabbit.start();
            var dataSource = new DriverManagerDataSource(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            try (var conn = dataSource.getConnection(); var statement = conn.createStatement()) {
                statement.execute("CREATE SCHEMA history");
                statement.execute("CREATE EXTENSION pgcrypto");
            }
            Flyway.configure().dataSource(dataSource)
                    .locations("filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath())
                    .schemas("history").defaultSchema("public").load().migrate();

            UUID workspace = UUID.randomUUID();
            UUID recipient = UUID.randomUUID();
            var reads = new AssigneeOnlyReads() {
                @Override
                public java.util.Optional<UUID> activeBoardId(UUID workspaceId, UUID taskId) {
                    return java.util.Optional.of(new UUID(0, 1));
                }

                @Override
                public boolean isWorkspaceMember(UUID workspaceId, UUID user) {
                    return workspace.equals(workspaceId) && recipient.equals(user);
                }

                @Override
                public List<UUID> currentOrderedAssigneeIds(UUID workspaceId, UUID task) {
                    return List.of(recipient);
                }
            };
            var consumer = new NotificationSplitConsumer(
                    dataSource, new JdbcSplitTransportStore(dataSource, "test-replay-token"), reads);

            try (var broker = new RabbitMqSplitBroker(rabbit.getHost(), rabbit.getAmqpPort(),
                    rabbit.getAdminUsername(), rabbit.getAdminPassword(), 5000)) {
                broker.declareAndBindDestinationQueue("notification");
                var commented = event(UUID.randomUUID(), "task.commented", "board", workspace, UUID.randomUUID(), "");
                var watched = event(
                        UUID.randomUUID(), "task.watcher_subscribed", "board", workspace, UUID.randomUUID(), "");
                UUID failedTask = UUID.randomUUID();
                UUID pipeline = UUID.randomUUID();
                var failed = event(CiTaskFailedEvent.idFor(pipeline, failedTask), "ci.task_failed", "gitci",
                        workspace, failedTask, ",\"pipelineId\":\"" + pipeline + "\"");
                for (var envelope : List.of(commented, watched, failed)) {
                    assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(envelope));
                }

                assertEquals(ConsumerDeliveryOutcome.QUARANTINED, consumeOne(broker, consumer));
                assertEquals(ConsumerDeliveryOutcome.QUARANTINED, consumeOne(broker, consumer));
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED, consumeOne(broker, consumer));
                assertNull(consumeOne(broker, consumer));

                assertEquals(2L, count(dataSource, """
                        SELECT count(*) FROM split_transport_quarantine
                        WHERE reason IN ('INVALID_TASK_COMMENTED_PAYLOAD', 'INVALID_TASK_WATCHER_PAYLOAD')
                          AND replayed_at IS NULL
                        """));
                assertEquals(1L, count(dataSource, "SELECT count(*) FROM split_transport_receipts"));
                assertEquals(List.of(failed.eventId()), consumer.listInboxForRecipient(workspace, recipient)
                        .stream().map(NotificationSplitConsumer.InboxItem::eventId).toList());

                // No service sends the deletion of a workspace as an event: Auth calls the others instead. The publisher
                // and the consumer both refuse it, and also a deadline alert that does not come from AI.
                var deleted = event(UUID.randomUUID(), "workspace.deleted", "auth", workspace, UUID.randomUUID(), "");
                assertEquals(BrokerPublishStatus.ACL_DENIED, broker.publishMandatory(deleted));
                assertEquals(ConsumerDeliveryOutcome.QUARANTINED, consumer.consume(deleted, NOW));
                var risk = event(UUID.randomUUID(), "risk.deadline_flagged", "board", workspace, UUID.randomUUID(), "");
                assertEquals(BrokerPublishStatus.ACL_DENIED, broker.publishMandatory(risk));
                assertEquals(ConsumerDeliveryOutcome.QUARANTINED, consumer.consume(risk, NOW));
                // The producer check must come first, so this is a refusal and not a missing handler.
                assertEquals(2L, count(dataSource, "SELECT count(*) FROM split_transport_quarantine"
                        + " WHERE reason = 'INVALID_OR_POISON_ENVELOPE' AND event_id IN ('" + deleted.eventId()
                        + "', '" + risk.eventId() + "')"));
                assertEquals(1L, consumer.countAllNotifications());
                assertEquals(1L, count(dataSource, "SELECT count(*) FROM split_transport_receipts"));
            }
        }
    }

    private static ConsumerDeliveryOutcome consumeOne(RabbitMqSplitBroker broker, NotificationSplitConsumer consumer)
            throws Exception {
        return broker.consumeOne("notification", envelope -> {
            try {
                return consumer.consume(envelope, NOW);
            } catch (SQLException failure) {
                throw new AssertionError(failure);
            }
        });
    }

    private static SplitEventEnvelope event(
            UUID id, String type, String producer, UUID workspace, UUID task, String extraFields) {
        return new SplitEventEnvelope(id, type, 1, NOW, UUID.randomUUID(), UUID.randomUUID(), workspace, task,
                producer, "notification", 1L, "{\"taskId\":\"" + task + "\"" + extraFields + "}");
    }

    private static long count(DataSource dataSource, String sql) throws SQLException {
        try (var conn = dataSource.getConnection();
                var query = conn.prepareStatement(sql);
                var rows = query.executeQuery()) {
            assertTrue(rows.next());
            return rows.getLong(1);
        }
    }
}
