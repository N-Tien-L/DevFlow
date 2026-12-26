package io.devflow.split.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.split.contract.transport.BrokerPublishStatus;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * T-085 D4 Task 6.2/6.3: Real RabbitMQ 4 + PostgreSQL 17 Testcontainers end-to-end verification
 * of mandatory per-destination confirms, missing-binding return handling, lease-fenced retry,
 * and crash-before-ACK redelivery duplicate suppression.
 */
class RabbitMqSplitBrokerIntegrationTest {

    @Test
    void givenRealRabbitMqAndPostgres_whenBindingMissingThenRestoredAndCrashBeforeAck_thenDurableInvariantsHold()
            throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:17-alpine")
                .withUsername("postgres").withDatabaseName("devflow_board");
             var rabbit = new RabbitMQContainer(DockerImageName.parse("rabbitmq:4-alpine"))) {
            pg.start();
            rabbit.start();

            var ds = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            try (Connection c = ds.getConnection(); var st = c.createStatement()) {
                st.execute("CREATE SCHEMA history");
                st.execute("CREATE EXTENSION pgcrypto");
                st.execute("CREATE EXTENSION pg_trgm");
            }
            Flyway.configure().dataSource(ds).locations("classpath:db/migration")
                    .schemas("history").defaultSchema("public").load().migrate();

            var store = new JdbcSplitTransportStore(ds, "ops-real-broker-token");
            try (var broker = new RabbitMqSplitBroker(
                    rabbit.getHost(), rabbit.getAmqpPort(),
                    rabbit.getAdminUsername(), rabbit.getAdminPassword(), 5000)) {

                // Bind ONLY notification; intentionally omit ai binding!
                broker.declareAndBindDestinationQueue("notification");

                Instant now = Instant.parse("2026-12-26T07:00:00Z");
                UUID workspaceId = UUID.randomUUID();
                UUID taskId = UUID.randomUUID();
                List<SplitEventEnvelope> envelopes;
                try (Connection c = ds.getConnection()) {
                    c.setAutoCommit(false);
                    envelopes = store.enqueueInTransaction(
                            c, "board", "task.created", workspaceId, taskId,
                            UUID.randomUUID(), UUID.randomUUID(),
                            "{\"taskId\":\"" + taskId + "\"}", now);
                    c.commit();
                }
                UUID eventId = envelopes.getFirst().eventId();

                // Dispatch both destinations: notification CONFIRMS, ai returns UNROUTABLE_RETURNED
                var claims = store.claimPendingDeliveryAttempts("w1", now, Duration.ofSeconds(10), null);
                assertEquals(2, claims.size());
                for (var claim : claims) {
                    BrokerPublishStatus status = broker.publishMandatory(claim.envelope());
                    if ("notification".equals(claim.envelope().destination())) {
                        assertEquals(BrokerPublishStatus.CONFIRMED, status);
                        assertTrue(store.markDestinationConfirmed(claim, now.plusSeconds(1)));
                    } else {
                        assertEquals(BrokerPublishStatus.UNROUTABLE_RETURNED, status);
                    }
                }
                assertFalse(store.isOutboxComplete(eventId), "Parent must stay INCOMPLETE while ai is unbound");
                assertEquals(List.of("ai"), store.pendingDestinations(eventId));

                // Bind ai queue, let lease expire, reclaim and confirm ai -> parent becomes COMPLETE
                broker.declareAndBindDestinationQueue("ai");
                var aiRetryClaims = store.claimPendingDeliveryAttempts("w2", now.plusSeconds(15), Duration.ofSeconds(10), "ai");
                assertEquals(1, aiRetryClaims.size());
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(aiRetryClaims.getFirst().envelope()));
                assertTrue(store.markDestinationConfirmed(aiRetryClaims.getFirst(), now.plusSeconds(16)));
                assertTrue(store.isOutboxComplete(eventId));

                // Consumer crash-before-ACK on real RabbitMQ: commit receipt, NACK(requeue=true), redeliver -> DUPLICATE_SUPPRESSED
                AtomicInteger effectCount = new AtomicInteger();
                ConsumerDeliveryOutcome first = broker.consumeOne("notification", env -> {
                    try {
                        ConsumerDeliveryOutcome out = store.consumeInTransaction("notification", env, now.plusSeconds(20),
                                (conn, e) -> effectCount.incrementAndGet());
                        assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED, out);
                        return ConsumerDeliveryOutcome.CRASHED_BEFORE_ACK;
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                });
                assertEquals(ConsumerDeliveryOutcome.CRASHED_BEFORE_ACK, first);
                assertEquals(1, effectCount.get());

                // RabbitMQ redelivers the unacked message -> suppressed by Postgres receipt!
                ConsumerDeliveryOutcome redelivered = broker.consumeOne("notification", env -> {
                    try {
                        return store.consumeInTransaction("notification", env, now.plusSeconds(21),
                                (conn, e) -> effectCount.incrementAndGet());
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                });
                assertEquals(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED, redelivered);
                assertEquals(1, effectCount.get(), "Effect must execute exactly once across crash-before-ACK redelivery");
            }
        }
    }
}
