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
import java.sql.SQLTransientException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;

class NotificationRecipientLookupIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:30:00Z");

    @Test
    void missingAssigneeLookupRequeuesWithoutAReceiptWhileEmptyResultsAreAcknowledged() throws Exception {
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
            String migrations = "filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath();
            Flyway.configure().dataSource(dataSource).locations(migrations)
                    .schemas("history").defaultSchema("public").load().migrate();

            UUID workspaceId = UUID.randomUUID();
            UUID recipientId = UUID.randomUUID();
            var response = new AtomicReference<List<UUID>>();
            var scopedReads = new NotificationScopedReadGateway() {
                @Override
                public java.util.Optional<UUID> activeBoardId(UUID workspaceId, UUID taskId) {
                    return java.util.Optional.of(new UUID(0, 1));
                }

                @Override
                public boolean isWorkspaceMember(UUID workspace, UUID user) {
                    return workspaceId.equals(workspace) && recipientId.equals(user);
                }

                @Override
                public List<UUID> currentOrderedAssigneeIds(UUID workspace, UUID task) {
                    assertEquals(workspaceId, workspace);
                    return response.get();
                }
            };
            var store = new JdbcSplitTransportStore(dataSource, "test-replay-token");
            var consumer = new NotificationSplitConsumer(dataSource, store, scopedReads);

            try (var broker = new RabbitMqSplitBroker(
                    rabbit.getHost(), rabbit.getAmqpPort(), rabbit.getAdminUsername(), rabbit.getAdminPassword(), 5000)) {
                broker.declareAndBindDestinationQueue("notification");
                SplitEventEnvelope missingLookup = ciFailure(workspaceId);
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(missingLookup));
                assertEquals(ConsumerDeliveryOutcome.RETRY_SCHEDULED,
                        broker.consumeOne("notification", event -> consumeForBroker(consumer, event)));
                assertEquals(0, receiptCount(dataSource, missingLookup.eventId()));
                assertEquals(0, consumer.countAllNotifications());

                response.set(List.of(recipientId));
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                        broker.consumeOne("notification", event -> consumeForBroker(consumer, event)));
                assertEquals(1, receiptCount(dataSource, missingLookup.eventId()));
                assertEquals(List.of(missingLookup.eventId()), consumer.listInboxForRecipient(workspaceId, recipientId)
                        .stream().map(NotificationSplitConsumer.InboxItem::eventId).toList());

                response.set(List.of());
                SplitEventEnvelope noAssignees = ciFailure(workspaceId);
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(noAssignees));
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                        broker.consumeOne("notification", event -> consumeForBroker(consumer, event)));
                assertEquals(1, receiptCount(dataSource, noAssignees.eventId()));
                assertNull(broker.consumeOne("notification", event -> consumeForBroker(consumer, event)));

                response.set(List.of(recipientId));
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(noAssignees));
                assertEquals(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED,
                        broker.consumeOne("notification", event -> consumeForBroker(consumer, event)));
                assertEquals(1, consumer.countAllNotifications());
            }
        }
    }

    private static SplitEventEnvelope ciFailure(UUID workspaceId) {
        UUID taskId = UUID.randomUUID();
        UUID pipelineId = UUID.randomUUID();
        return new SplitEventEnvelope(
                CiTaskFailedEvent.idFor(pipelineId, taskId), "ci.task_failed", 1, NOW,
                UUID.randomUUID(), pipelineId, workspaceId, taskId, "gitci", "notification", 1L,
                """
                {"taskId":"%s","pipelineId":"%s"}
                """.formatted(taskId, pipelineId));
    }

    private static ConsumerDeliveryOutcome consumeForBroker(NotificationSplitConsumer consumer, SplitEventEnvelope event) {
        try {
            return consumer.consume(event, NOW);
        } catch (SQLTransientException ex) {
            return ConsumerDeliveryOutcome.RETRY_SCHEDULED;
        } catch (SQLException ex) {
            throw new AssertionError(ex);
        }
    }

    private static long receiptCount(DataSource dataSource, UUID eventId) throws SQLException {
        try (var conn = dataSource.getConnection();
                var query = conn.prepareStatement("SELECT count(*) FROM split_transport_receipts WHERE event_id = ?")) {
            query.setObject(1, eventId);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                return rows.getLong(1);
            }
        }
    }
}
