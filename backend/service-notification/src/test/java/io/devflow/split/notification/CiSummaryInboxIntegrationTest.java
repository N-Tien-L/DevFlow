package io.devflow.split.notification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;

class CiSummaryInboxIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-12-27T04:00:00Z");
    private static final String SUMMARY = "A parser test failed after accepting an invalid date.";

    private enum ArrivalOrder { FAILURE_FIRST, SUMMARY_FIRST, CONCURRENT, LEGACY_ITEM }

    @ParameterizedTest
    @EnumSource(ArrivalOrder.class)
    void convergesOnOneInboxItem(ArrivalOrder arrival) throws Exception {
        try (var postgres = new PostgreSQLContainer<>("postgres:17-alpine")
                     .withUsername("postgres").withDatabaseName("devflow_notification");
                var rabbit = new RabbitMQContainer("rabbitmq:3.13-management-alpine")) {
            postgres.start();
            rabbit.start();
            var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            var jdbc = new JdbcTemplate(dataSource);
            jdbc.execute("CREATE SCHEMA history");
            jdbc.execute("CREATE EXTENSION pgcrypto");
            Flyway.configure().dataSource(dataSource)
                    .locations("filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath())
                    .schemas("history").defaultSchema("public").load().migrate();

            UUID workspace = UUID.randomUUID();
            UUID pipeline = UUID.randomUUID();
            UUID task = UUID.randomUUID();
            UUID recipient = UUID.randomUUID();
            UUID nonMember = UUID.randomUUID();
            var scopedReads = new NotificationScopedReadGateway() {
                @Override
                public java.util.Optional<UUID> activeBoardId(UUID workspaceId, UUID taskId) {
                    return java.util.Optional.of(new UUID(0, 1));
                }

                @Override
                public boolean isWorkspaceMember(UUID workspaceId, UUID userId) {
                    return workspace.equals(workspaceId) && recipient.equals(userId);
                }

                @Override
                public List<UUID> currentOrderedAssigneeIds(UUID workspaceId, UUID taskId) {
                    return workspace.equals(workspaceId) && task.equals(taskId)
                            ? List.of(recipient, nonMember) : List.of();
                }
            };
            var consumer = new NotificationSplitConsumer(dataSource,
                    new JdbcSplitTransportStore(dataSource, null), scopedReads);
            var failedTask = new SplitEventEnvelope(CiTaskFailedEvent.idFor(pipeline, task), "ci.task_failed", 1,
                    NOW, UUID.randomUUID(), pipeline, workspace, task, "gitci", "notification", 1,
                    """
                    {"pipelineId":"%s","taskId":"%s","providerRunId":"5001","runAttempt":1}
                    """.formatted(pipeline, task));
            var summary = summary(workspace, pipeline, 1, SUMMARY);

            try (var broker = new RabbitMqSplitBroker(
                    rabbit.getHost(), rabbit.getAmqpPort(), rabbit.getAdminUsername(), rabbit.getAdminPassword(), 5000)) {
                broker.declareAndBindDestinationQueue("notification");
                if (arrival == ArrivalOrder.CONCURRENT) {
                    deliverConcurrently(broker, consumer, failedTask, summary);
                } else {
                    if (arrival == ArrivalOrder.SUMMARY_FIRST) {
                        deliver(broker, consumer, summary, ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
                        assertTrue(inbox(jdbc, workspace, recipient).isEmpty());
                    }
                    deliver(broker, consumer, failedTask, ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
                }

                var item = inbox(jdbc, workspace, recipient).getFirst();
                OffsetDateTime readAt = OffsetDateTime.parse("2026-12-27T04:01:00Z");
                assertEquals(1, jdbc.update("UPDATE notifications SET read_at = ? WHERE id = ?", readAt, item.id()));

                if (arrival == ArrivalOrder.LEGACY_ITEM) {
                    assertEquals(1, jdbc.update("UPDATE notifications SET ci_pipeline_id = NULL WHERE id = ?", item.id()));
                    assertEquals(1, jdbc.update("""
                            DELETE FROM split_ci_summary_projection WHERE workspace_id = ? AND pipeline_id = ?
                            """, workspace, pipeline));
                }
                if (arrival == ArrivalOrder.FAILURE_FIRST || arrival == ArrivalOrder.LEGACY_ITEM) {
                    assertFalse(item.content().contains(SUMMARY));
                    deliver(broker, consumer, summary, ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
                }
                var enriched = inbox(jdbc, workspace, recipient);
                assertEquals(1, enriched.size());
                assertEquals(item.id(), enriched.getFirst().id());
                assertEquals(readAt.toInstant(), enriched.getFirst().readAt().toInstant());
                assertTrue(enriched.getFirst().content().contains(SUMMARY));
                assertEquals(enriched, inbox(jdbc, workspace, recipient));

                deliver(broker, consumer, summary, ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED);
                deliver(broker, consumer, failedTask, ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED);
                assertEquals(enriched, inbox(jdbc, workspace, recipient));
                assertTrue(inbox(jdbc, workspace, nonMember).isEmpty());

                UUID rerunPipeline = UUID.randomUUID();
                UUID foreignWorkspace = UUID.randomUUID();
                deliver(broker, consumer, summary(workspace, rerunPipeline, 2, "Different attempt"),
                        ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
                deliver(broker, consumer, summary(foreignWorkspace, pipeline, 1, "Different workspace"),
                        ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
                assertEquals(enriched, inbox(jdbc, workspace, recipient));
                assertTrue(inbox(jdbc, foreignWorkspace, recipient).isEmpty());
                deliver(broker, consumer, summary(workspace, UUID.randomUUID(), 1, "<b>Unfiltered markup</b>"),
                        ConsumerDeliveryOutcome.QUARANTINED);
                deliver(broker, consumer, summary(workspace, UUID.randomUUID(), 1, "<script>alert(1)</script>"),
                        ConsumerDeliveryOutcome.QUARANTINED);
                deliver(broker, consumer, summary(workspace, UUID.randomUUID(), 1, "<!-- hidden -->"),
                        ConsumerDeliveryOutcome.QUARANTINED);
                deliver(broker, consumer, summary(workspace, UUID.randomUUID(), 1,
                        "AssertionFailedError: expected: <200> but was: <500> (count <= 0)"),
                        ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
                assertEquals(enriched, inbox(jdbc, workspace, recipient));
            }
        }
    }

    private static SplitEventEnvelope summary(UUID workspace, UUID pipeline, int attempt, String message) {
        return new SplitEventEnvelope(UUID.randomUUID(), "ci.failure_summarized", 1,
                NOW, UUID.randomUUID(), pipeline, workspace, pipeline, "ai", "notification", 1,
                """
                {"pipelineId":"%s","relatedTaskId":null,"summary":"%s","providerRunId":"5001","runAttempt":%d}
                """.formatted(pipeline, message, attempt));
    }

    private static void deliver(RabbitMqSplitBroker broker, NotificationSplitConsumer consumer,
                                SplitEventEnvelope event, ConsumerDeliveryOutcome expected) throws Exception {
        assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(event));
        assertEquals(expected, broker.consumeOne("notification", envelope -> consume(consumer, envelope)),
                event.eventType());
    }

    private static void deliverConcurrently(RabbitMqSplitBroker broker, NotificationSplitConsumer consumer,
                                            SplitEventEnvelope failure, SplitEventEnvelope summary) throws Exception {
        assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(failure));
        assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(summary));
        var bothReceived = new CountDownLatch(2);
        Callable<ConsumerDeliveryOutcome> receive = () -> broker.consumeOne("notification", envelope -> {
            bothReceived.countDown();
            try {
                assertTrue(bothReceived.await(5, TimeUnit.SECONDS), "Both deliveries must reach the handler");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted at the delivery barrier", interrupted);
            }
            return consume(consumer, envelope);
        });
        try (var threads = Executors.newFixedThreadPool(2)) {
            var first = threads.submit(receive);
            var second = threads.submit(receive);
            assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED, first.get(10, TimeUnit.SECONDS));
            assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED, second.get(10, TimeUnit.SECONDS));
        }
    }

    private static ConsumerDeliveryOutcome consume(NotificationSplitConsumer consumer, SplitEventEnvelope envelope) {
        try {
            return consumer.consume(envelope, NOW);
        } catch (SQLException unavailable) {
            throw new AssertionError("Notification consumer failed", unavailable);
        }
    }

    private static List<InboxItem> inbox(JdbcTemplate jdbc, UUID workspace, UUID recipient) {
        return jdbc.query("""
                SELECT id, content, read_at FROM notifications
                WHERE workspace_id = ? AND recipient_id = ? AND type = 'ci.task_failed'
                """, (row, index) -> new InboxItem(row.getObject("id", UUID.class),
                row.getString("content"), row.getObject("read_at", OffsetDateTime.class)), workspace, recipient);
    }

    private record InboxItem(UUID id, String content, OffsetDateTime readAt) {
    }
}
