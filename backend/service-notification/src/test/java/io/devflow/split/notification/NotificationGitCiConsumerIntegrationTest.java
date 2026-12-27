package io.devflow.split.notification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.common.event.CiTaskFailedEvent;
import io.devflow.split.contract.transport.BrokerPublishStatus;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.devflow.split.transport.RabbitMqSplitBroker;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;

/**
 * T-085 D5 Task 7.1/7.2: Real RabbitMQ + PostgreSQL 17 ({@code devflow_notification} V54+V56)
 * integration test for GitCI & Board status events ({@code task.status_changed},
 * {@code git.pr_opened}, {@code git.pr_merged}, {@code ci.task_failed}).
 */
class NotificationGitCiConsumerIntegrationTest {

    private static final Instant BASE = Instant.parse("2026-12-26T12:30:00Z");

    @Test
    void notificationConsumesGitCiAndBoardEventsOverRealRabbitMqWithDeterministicCiDedupAndScopedRecipients()
            throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:17-alpine")
                .withUsername("postgres").withDatabaseName("devflow_notification");
             var rabbit = new RabbitMQContainer("rabbitmq:3.13-management-alpine")) {
            pg.start();
            rabbit.start();

            var ds = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            try (Connection c = ds.getConnection(); var st = c.createStatement()) {
                st.execute("CREATE SCHEMA history");
                st.execute("CREATE EXTENSION pgcrypto");
            }
            String notifMig = "filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath();
            Flyway.configure().dataSource(ds).locations(notifMig).schemas("history").defaultSchema("public").load().migrate();

            UUID wsId = UUID.randomUUID();
            UUID taskId = UUID.randomUUID();
            UUID pipelineId = UUID.randomUUID();
            UUID memberA = UUID.randomUUID();
            UUID removedAssignee = UUID.randomUUID();
            UUID outsider = UUID.randomUUID();

            Set<UUID> members = Set.of(memberA);
            NotificationScopedReadGateway scopedReads = new NotificationScopedReadGateway() {
                @Override
                public java.util.Optional<UUID> activeBoardId(UUID workspaceId, UUID taskId) {
                    return java.util.Optional.of(new UUID(0, 1));
                }

                @Override
                public boolean isWorkspaceMember(UUID wId, UUID userId) {
                    return wsId.equals(wId) && members.contains(userId);
                }

                @Override
                public List<UUID> currentOrderedAssigneeIds(UUID wId, UUID tId) {
                    return wsId.equals(wId) && taskId.equals(tId) ? List.of(memberA, removedAssignee) : List.of();
                }
            };

            var store = new JdbcSplitTransportStore(ds, "ops-token");
            var consumer = new NotificationSplitConsumer(ds, store, scopedReads);

            try (var broker = new RabbitMqSplitBroker(
                    rabbit.getHost(), rabbit.getAmqpPort(), rabbit.getAdminUsername(), rabbit.getAdminPassword(), 5000)) {
                broker.declareAndBindDestinationQueue("notification");

                // 1. task.status_changed from board
                SplitEventEnvelope statusEnv = new SplitEventEnvelope(
                        UUID.randomUUID(), "task.status_changed", 1, BASE,
                        UUID.randomUUID(), UUID.randomUUID(), wsId, taskId,
                        "board", "notification", 1L,
                        "{\"taskId\":\"" + taskId + "\",\"cause\":\"GIT\"}");
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(statusEnv));
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                        broker.consumeOne("notification", env -> consumeUnchecked(consumer, env, BASE.plusSeconds(1))));

                // 2. git.pr_opened & git.pr_merged from gitci
                SplitEventEnvelope prOpen = new SplitEventEnvelope(
                        UUID.randomUUID(), "git.pr_opened", 1, BASE.plusSeconds(2),
                        UUID.randomUUID(), UUID.randomUUID(), wsId, taskId,
                        "gitci", "notification", 1L,
                        "{\"taskId\":\"" + taskId + "\",\"repositoryId\":\"" + UUID.randomUUID() + "\"}");
                SplitEventEnvelope prMerge = new SplitEventEnvelope(
                        UUID.randomUUID(), "git.pr_merged", 1, BASE.plusSeconds(3),
                        UUID.randomUUID(), UUID.randomUUID(), wsId, taskId,
                        "gitci", "notification", 2L,
                        "{\"taskId\":\"" + taskId + "\",\"repositoryId\":\"" + UUID.randomUUID() + "\"}");
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(prOpen));
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(prMerge));
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                        broker.consumeOne("notification", env -> consumeUnchecked(consumer, env, BASE.plusSeconds(4))));
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                        broker.consumeOne("notification", env -> consumeUnchecked(consumer, env, BASE.plusSeconds(5))));

                // 3. ci.task_failed with deterministic CiTaskFailedEvent.idFor(pipelineId, taskId)
                UUID ciEventId = CiTaskFailedEvent.idFor(pipelineId, taskId);
                SplitEventEnvelope ciFailed = new SplitEventEnvelope(
                        ciEventId, "ci.task_failed", 1, BASE.plusSeconds(6),
                        UUID.randomUUID(), pipelineId, wsId, taskId,
                        "gitci", "notification", 3L,
                        "{\"taskId\":\"" + taskId + "\",\"pipelineId\":\"" + pipelineId + "\"}");
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(ciFailed));
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                        broker.consumeOne("notification", env -> consumeUnchecked(consumer, env, BASE.plusSeconds(7))));

                // Duplicate replay of ci.task_failed -> suppressed!
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(ciFailed));
                assertEquals(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED,
                        broker.consumeOne("notification", env -> consumeUnchecked(consumer, env, BASE.plusSeconds(8))));

                // Tampered ci.task_failed with wrong eventId -> QUARANTINED!
                SplitEventEnvelope forgedCi = new SplitEventEnvelope(
                        UUID.randomUUID(), "ci.task_failed", 1, BASE.plusSeconds(9),
                        UUID.randomUUID(), pipelineId, wsId, taskId,
                        "gitci", "notification", 4L,
                        "{\"taskId\":\"" + taskId + "\",\"pipelineId\":\"" + pipelineId + "\"}");
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(forgedCi));
                assertEquals(ConsumerDeliveryOutcome.QUARANTINED,
                        broker.consumeOne("notification", env -> consumeUnchecked(consumer, env, BASE.plusSeconds(10))));

                var inbox = consumer.listInboxForRecipient(wsId, memberA);
                assertEquals(4, inbox.size());
                assertEquals(List.of("task.status_changed", "git.pr_opened", "git.pr_merged", "ci.task_failed"),
                        inbox.stream().map(NotificationSplitConsumer.InboxItem::type).toList());
                assertEquals(ciEventId, inbox.get(3).eventId());
                assertTrue(consumer.listInboxForRecipient(wsId, removedAssignee).isEmpty());
                assertTrue(consumer.listInboxForRecipient(wsId, outsider).isEmpty());
            }
        }
    }

    private static ConsumerDeliveryOutcome consumeUnchecked(
            NotificationSplitConsumer consumer, SplitEventEnvelope env, Instant now) {
        try {
            return consumer.consume(env, now);
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }
}
