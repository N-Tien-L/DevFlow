package io.devflow.split.gitci;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import io.devflow.split.contract.transport.BrokerPublishStatus;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.RabbitMqSplitBroker;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;

class GitCiOutboxRelayConcurrencyIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-26T10:00:00Z");
    private static final Instant RECLAIMED_AT = NOW.plusSeconds(31);
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withUsername("postgres").withDatabaseName("devflow_gitci");
    private static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:3.13-management-alpine");
    private static DataSource dataSource;

    @BeforeAll
    static void startServices() throws Exception {
        POSTGRES.start();
        RABBIT.start();
        dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        try (var conn = dataSource.getConnection(); var statement = conn.createStatement()) {
            statement.execute("CREATE SCHEMA history");
            statement.execute("CREATE EXTENSION pgcrypto");
        }
        String migrations = "filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath();
        Flyway.configure().dataSource(dataSource).locations(migrations)
                .schemas("history").defaultSchema("public").load().migrate();
    }

    @AfterAll
    static void stopServices() {
        try {
            RABBIT.stop();
        } finally {
            POSTGRES.stop();
        }
    }

    @Test
    void concurrentDestinationConfirmsPublishTheirParent() throws Exception {
        UUID eventId = seedOutbox("git.pr_opened", "board", "notification");
        try (var broker = broker();
                var workers = Executors.newFixedThreadPool(2);
                var gate = dataSource.getConnection();
                var statement = gate.createStatement()) {
            broker.declareAndBindDestinationQueue("board");
            broker.declareAndBindDestinationQueue("notification");
            statement.execute("""
                    CREATE FUNCTION gate_test_confirms() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        PERFORM pg_advisory_xact_lock_shared(8504);
                        RETURN NEW;
                    END $$;
                    CREATE TRIGGER gate_test_confirms AFTER UPDATE ON split_transport_deliveries
                    FOR EACH ROW WHEN (NEW.status = 'CONFIRMED') EXECUTE FUNCTION gate_test_confirms()
                    """);
            statement.execute("SELECT pg_advisory_lock(8504)");
            var boardOrNotification = workers.submit(() -> new GitCiOutboxRelayWorker(dataSource, broker).relayOne(NOW));
            var otherDestination = workers.submit(() -> new GitCiOutboxRelayWorker(dataSource, broker).relayOne(NOW));
            try {
                // Both confirmations are uncommitted before either worker can inspect its sibling delivery.
                awaitTwoWaiters("""
                        SELECT count(*) FROM pg_locks
                        WHERE locktype = 'advisory' AND objid = 8504 AND NOT granted
                        """);
                gate.setAutoCommit(false);
                try (var lockParent = gate.prepareStatement("SELECT id FROM git_domain_event_outbox WHERE id = ? FOR UPDATE")) {
                    lockParent.setObject(1, eventId);
                    lockParent.executeQuery().close();
                }
                statement.execute("SELECT pg_advisory_unlock(8504)");
                // Accept both the old parent UPDATE and the new parent lock as the point of contention.
                awaitTwoWaiters("""
                        SELECT count(*) FROM pg_stat_activity
                        WHERE datname = current_database() AND wait_event_type = 'Lock'
                          AND query LIKE '%git_domain_event_outbox%'
                        """);
            } finally {
                if (!gate.getAutoCommit()) {
                    gate.rollback();
                    gate.setAutoCommit(true);
                }
                statement.execute("SELECT pg_advisory_unlock_all()");
            }
            assertTrue(boardOrNotification.get(15, TimeUnit.SECONDS));
            assertTrue(otherDestination.get(15, TimeUnit.SECONDS));
            assertEquals("board=CONFIRMED,notification=CONFIRMED", readString("""
                    SELECT string_agg(destination || '=' || status, ',' ORDER BY destination)
                    FROM split_transport_deliveries WHERE event_id = ?
                    """, eventId));
            assertEquals("PUBLISHED/" + Timestamp.from(NOW).toInstant(), parentState(eventId));
            assertEquals(0, new GitCiOutboxRelayWorker(dataSource, broker).relayPending(NOW.plusSeconds(60), 2));
        } finally {
            try (var conn = dataSource.getConnection(); var statement = conn.createStatement()) {
                statement.execute("DROP TRIGGER IF EXISTS gate_test_confirms ON split_transport_deliveries");
                statement.execute("DROP FUNCTION IF EXISTS gate_test_confirms()");
            }
        }
    }

    @Test
    void staleRetryableAndTerminalFailuresPreserveAReclaimedConfirmation() throws Exception {
        UUID eventId = seedOutbox("git.commit_linked", "board");
        try (var broker = broker()) {
            broker.declareAndBindDestinationQueue("board");
            var firstWorker = new GitCiOutboxRelayWorker(dataSource, broker);
            // Split the first attempt around the broker publish to delay the failure result past lease expiry.
            var claimDelivery = GitCiOutboxRelayWorker.class.getDeclaredMethod("claimNextDelivery", Instant.class);
            claimDelivery.setAccessible(true);
            Object staleClaim = claimDelivery.invoke(firstWorker, NOW);
            assertNotNull(staleClaim);
            var envelope = staleClaim.getClass().getDeclaredMethod("envelope");
            envelope.setAccessible(true);
            broker.unbindDestinationQueue("board");
            assertEquals(BrokerPublishStatus.UNROUTABLE_RETURNED,
                    broker.publishMandatory((SplitEventEnvelope) envelope.invoke(staleClaim)));

            broker.declareAndBindDestinationQueue("board");
            var secondWorker = new GitCiOutboxRelayWorker(dataSource, broker);
            assertTrue(secondWorker.relayOne(RECLAIMED_AT));
            String publishedState = "PUBLISHED/" + RECLAIMED_AT;
            assertEquals(publishedState, parentState(eventId));

            var recordFailure = GitCiOutboxRelayWorker.class.getDeclaredMethod(
                    "recordFailure", staleClaim.getClass(), String.class, Instant.class, Instant.class);
            recordFailure.setAccessible(true);
            recordFailure.invoke(firstWorker, staleClaim, "UNROUTABLE_RETURNED", NOW, NOW.plusSeconds(1));
            String afterRetryableFailure = parentState(eventId);
            recordFailure.invoke(firstWorker, staleClaim, "ACL_DENIED", NOW, null);
            String afterTerminalFailure = parentState(eventId);

            assertAll(
                    () -> assertEquals(publishedState, afterRetryableFailure),
                    () -> assertEquals(publishedState, afterTerminalFailure),
                    () -> assertEquals("CONFIRMED/2", readString("""
                            SELECT status || '/' || attempt_count
                            FROM split_transport_deliveries WHERE event_id = ?
                            """, eventId)),
                    () -> assertEquals(0, secondWorker.relayPending(NOW.plusSeconds(60), 2)));
        }
    }

    private static RabbitMqSplitBroker broker() throws Exception {
        return new RabbitMqSplitBroker(
                RABBIT.getHost(), RABBIT.getAmqpPort(), RABBIT.getAdminUsername(), RABBIT.getAdminPassword(), 5000);
    }

    private static UUID seedOutbox(String eventType, String... destinations) throws SQLException {
        UUID eventId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID repositoryId = UUID.randomUUID();
        try (var conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try (var insert = conn.prepareStatement("""
                    INSERT INTO repositories (id, workspace_id, provider, remote_repo_id, name, repository_url, webhook_secret_ref)
                    VALUES (?, ?, 'GITHUB', '41001', 'devflow/test', 'https://github.com/devflow/test', 'test-key')
                    """)) {
                insert.setObject(1, repositoryId);
                insert.setObject(2, workspaceId);
                insert.executeUpdate();
            }
            try (var insert = conn.prepareStatement("""
                    INSERT INTO git_domain_event_outbox
                        (id, repository_id, workspace_id, task_id, event_type, git_object_key, repo, pr_url, occurred_at)
                    VALUES (?, ?, ?, ?, ?, 'test-object', 'devflow/test', ?, ?)
                    """)) {
                insert.setObject(1, eventId);
                insert.setObject(2, repositoryId);
                insert.setObject(3, workspaceId);
                insert.setObject(4, UUID.randomUUID());
                insert.setString(5, eventType);
                insert.setString(6, "git.pr_opened".equals(eventType) ? "https://github.com/devflow/test/pull/1" : null);
                insert.setTimestamp(7, Timestamp.from(NOW));
                insert.executeUpdate();
            }
            try (var insert = conn.prepareStatement("""
                    INSERT INTO split_transport_deliveries (event_id, destination, sequence_number) VALUES (?, ?, 1)
                    """)) {
                insert.setObject(1, eventId);
                for (String destination : destinations) {
                    insert.setString(2, destination);
                    insert.executeUpdate();
                }
            }
            conn.commit();
        }
        return eventId;
    }

    private static void awaitTwoWaiters(String sql) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        try (Connection conn = dataSource.getConnection(); var statement = conn.createStatement()) {
            while (System.nanoTime() < deadline) {
                try (var rows = statement.executeQuery(sql)) {
                    rows.next();
                    if (rows.getInt(1) == 2) {
                        return;
                    }
                }
                Thread.sleep(25);
            }
        }
        fail("Both relay workers did not reach the database lock");
    }

    private static String parentState(UUID eventId) throws SQLException {
        try (var conn = dataSource.getConnection();
                var query = conn.prepareStatement("SELECT status, published_at FROM git_domain_event_outbox WHERE id = ?")) {
            query.setObject(1, eventId);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                Timestamp publishedAt = rows.getTimestamp("published_at");
                return rows.getString("status") + "/" + (publishedAt == null ? null : publishedAt.toInstant());
            }
        }
    }

    private static String readString(String sql, UUID eventId) throws SQLException {
        try (var conn = dataSource.getConnection(); var query = conn.prepareStatement(sql)) {
            query.setObject(1, eventId);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                return rows.getString(1);
            }
        }
    }
}
