package io.devflow.split.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.flywaydb.core.Flyway;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.ReplayAuthorization;
import io.devflow.split.contract.transport.ReplayResult;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * T-085 D4 Task 6.2: PostgreSQL 17 Testcontainers verification of local transport tables (V55),
 * atomic outbox/sequence allocation, lease expiry reclaim, receipt dedup, gap parking/draining,
 * quarantine, and operator-authenticated replay audit.
 */
class JdbcSplitTransportStoreTest {

    @Test
    void givenRealPostgresV55TransportTables_whenEnqueuingConfirmingParkingAndReplaying_thenAllInvariantsHold()
            throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:17-alpine")
                .withUsername("postgres").withDatabaseName("devflow_board")) {
            pg.start();
            var ds = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            try (Connection c = ds.getConnection(); var st = c.createStatement()) {
                st.execute("CREATE SCHEMA history");
                st.execute("CREATE EXTENSION pgcrypto");
                st.execute("CREATE EXTENSION pg_trgm");
            }
            Flyway.configure()
                    .dataSource(ds)
                    .locations("classpath:db/migration")
                    .schemas("history")
                    .defaultSchema("public")
                    .load()
                    .migrate();

            var store = new JdbcSplitTransportStore(ds, "ops-secret-token");
            Instant now = Instant.parse("2026-12-26T06:00:00Z");
            UUID workspaceId = UUID.randomUUID();
            UUID taskId = UUID.randomUUID();

            // 1. Atomic outbox enqueue for multi-destination task.created (ai + notification)
            List<SplitEventEnvelope> firstBatch;
            List<SplitEventEnvelope> secondBatch;
            try (Connection c = ds.getConnection()) {
                c.setAutoCommit(false);
                firstBatch = store.enqueueInTransaction(
                        c, "board", "task.created", workspaceId, taskId,
                        UUID.randomUUID(), UUID.randomUUID(), "{\"step\":1}", now);
                secondBatch = store.enqueueInTransaction(
                        c, "board", "task.created", workspaceId, taskId,
                        UUID.randomUUID(), UUID.randomUUID(), "{\"step\":2}", now.plusSeconds(1));
                c.commit();
            }
            assertEquals(2, firstBatch.size());
            assertEquals(1L, firstBatch.getFirst().sequenceNumber());
            assertEquals(2L, secondBatch.getFirst().sequenceNumber());

            // 2. Claim & lease expiry reclaim + attempt fencing (stale worker cannot confirm after expiry)
            var claimed = store.claimPendingDeliveryAttempts("w1", now, Duration.ofSeconds(30), "notification");
            assertEquals(2, claimed.size());
            assertTrue(store.claimPendingDeliveryAttempts("w2", now.plusSeconds(5), Duration.ofSeconds(30), "notification").isEmpty());
            var reclaimed = store.claimPendingDeliveryAttempts("w2", now.plusSeconds(35), Duration.ofSeconds(30), "notification");
            assertEquals(2, reclaimed.size());

            // Stale w1 attempt must be fenced out
            assertFalse(store.markDestinationConfirmed(claimed.getFirst(), now.plusSeconds(36)),
                    "Stale worker attempt must be rejected after lease expiry");

            // 3. Confirming only notification via live w2 attempt leaves ai PENDING and parent INCOMPLETE
            UUID event1Id = firstBatch.getFirst().eventId();
            assertTrue(store.markDestinationConfirmed(reclaimed.getFirst(), now.plusSeconds(36)));
            assertFalse(store.isOutboxComplete(event1Id));
            assertEquals(List.of("ai"), store.pendingDestinations(event1Id));

            // Confirming ai via live attempt completes parent
            var aiClaims = store.claimPendingDeliveryAttempts("w2", now.plusSeconds(36), Duration.ofSeconds(30), "ai");
            assertEquals(2, aiClaims.size());
            assertTrue(store.markDestinationConfirmed(aiClaims.getFirst(), now.plusSeconds(37)));
            assertTrue(store.isOutboxComplete(event1Id));
            assertTrue(store.pendingDestinations(event1Id).isEmpty());

            // 4. Consumer gap parking & ordered drain + duplicate suppression
            SplitEventEnvelope notif1 = firstBatch.stream().filter(e -> "notification".equals(e.destination())).findFirst().orElseThrow();
            SplitEventEnvelope notif2 = secondBatch.stream().filter(e -> "notification".equals(e.destination())).findFirst().orElseThrow();
            List<Long> applied = new ArrayList<>();

            assertEquals(ConsumerDeliveryOutcome.GAP_PARKED,
                    store.consumeInTransaction("notification", notif2, now, (c, e) -> applied.add(e.sequenceNumber())));
            assertTrue(applied.isEmpty());

            assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                    store.consumeInTransaction("notification", notif1, now, (c, e) -> applied.add(e.sequenceNumber())));
            assertEquals(List.of(1L, 2L), applied);

            assertEquals(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED,
                    store.consumeInTransaction("notification", notif1, now, (c, e) -> applied.add(e.sequenceNumber())));
            assertEquals(List.of(1L, 2L), applied);

            // 5. Quarantine + unauthorized vs authorized operator replay
            SplitEventEnvelope notif3;
            try (Connection c = ds.getConnection()) {
                c.setAutoCommit(false);
                notif3 = store.enqueueInTransaction(
                        c, "board", "task.assigned", workspaceId, taskId,
                        UUID.randomUUID(), UUID.randomUUID(), "{\"step\":3}", now.plusSeconds(40)).getFirst();
                c.commit();
            }
            store.quarantine("notification", notif3, "TRANSIENT_RETRIES_EXHAUSTED", 5, now.plusSeconds(41));

            ReplayResult denied = store.replayFromQuarantine(
                    "notification", notif3.eventId(),
                    new ReplayAuthorization("ops", "wrong-token", "test", UUID.randomUUID(), now.plusSeconds(42)),
                    now.plusSeconds(42), (c, e) -> applied.add(e.sequenceNumber()));
            assertFalse(denied.authorized());
            assertEquals(403, denied.httpStatus());

            ReplayResult ok = store.replayFromQuarantine(
                    "notification", notif3.eventId(),
                    new ReplayAuthorization("ops-tien", "ops-secret-token", "recovery", UUID.randomUUID(), now.plusSeconds(43)),
                    now.plusSeconds(43), (c, e) -> applied.add(e.sequenceNumber()));
            assertTrue(ok.authorized());
            assertTrue(ok.replayed());
            assertEquals(notif3.eventId(), ok.eventId());
            assertEquals(3L, ok.preservedSequence());
            assertEquals(List.of(1L, 2L, 3L), applied);
        }
    }
}
