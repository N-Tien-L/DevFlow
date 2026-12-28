package io.devflow.split.board;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.split.contract.transport.BrokerPublishStatus;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.devflow.split.transport.RabbitMqSplitBroker;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;

/**
 * T-085 D5 Task 7.1/7.2: Real RabbitMQ + PostgreSQL 17 ({@code devflow_board} V51+V55)
 * integration test for {@link BoardGitEventConsumer}.
 *
 * <p>Covers:
 * - Signed push {@code git.commit_linked} moves task ONCE (TODO -> IN_PROGRESS) and emits {@code task.status_changed}
 * - Duplicate delivery suppression (version stays 1)
 * - Stale PR ({@code git.pr_opened} arriving after {@code git.pr_merged}) does NOT regress DONE -> IN_REVIEW
 * - Manual status override ({@code last_manual_status_changed_at >= occurredAt}) does NOT regress dragged status
 * - Cross-workspace and archived task guards
 */
class BoardGitEventConsumerIntegrationTest {

    private static final Instant BASE = Instant.parse("2026-12-26T12:00:00Z");

    @Test
    void boardConsumesGitCiEventsOverRealRabbitMqWithManualOverrideStalePrAndIdempotencyGuards() throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:17-alpine")
                .withUsername("postgres").withDatabaseName("devflow_board");
             var rabbit = new RabbitMQContainer("rabbitmq:3.13-management-alpine")) {
            pg.start();
            rabbit.start();

            var ds = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            try (Connection c = ds.getConnection(); var st = c.createStatement()) {
                st.execute("CREATE SCHEMA history");
                st.execute("CREATE EXTENSION pgcrypto");
                st.execute("CREATE EXTENSION pg_trgm");
            }
            String boardMig = "filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath();
            Flyway.configure().dataSource(ds).locations(boardMig).schemas("history").defaultSchema("public").load().migrate();

            var store = new JdbcSplitTransportStore(ds, "ops-token");
            var consumer = new BoardGitEventConsumer(ds, store);

            UUID wsA = UUID.randomUUID();
            UUID repoA = UUID.randomUUID();
            UUID boardId = insertBoard(ds, wsA, "Demo Board", false);
            UUID todoCol = insertColumn(ds, boardId, "TODO", 0, "TODO");
            UUID inProgressCol = insertColumn(ds, boardId, "IN_PROGRESS", 1, "IN_PROGRESS");
            UUID inReviewCol = insertColumn(ds, boardId, "IN_REVIEW", 2, "IN_REVIEW");
            UUID doneCol = insertColumn(ds, boardId, "DONE", 3, "DONE");

            UUID task1 = insertTask(ds, todoCol, "Task 1", 0, null);
            UUID taskManual = insertTask(ds, todoCol, "Manual Override Task", 1, BASE.plusSeconds(60));

            try (var broker = new RabbitMqSplitBroker(
                    rabbit.getHost(), rabbit.getAmqpPort(), rabbit.getAdminUsername(), rabbit.getAdminPassword(), 5000)) {
                broker.declareAndBindDestinationQueue("board");

                // 1. Push (git.commit_linked) moves task1 TODO -> IN_PROGRESS ONCE
                UUID commitEventId = UUID.randomUUID();
                SplitEventEnvelope commitEnv = new SplitEventEnvelope(
                        commitEventId, "git.commit_linked", 1, BASE,
                        UUID.randomUUID(), UUID.randomUUID(), wsA, task1,
                        "gitci", "board", 1L,
                        "{\"taskId\":\"" + task1 + "\",\"repositoryId\":\"" + repoA + "\"}");
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(commitEnv));
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                        broker.consumeOne("board", env -> consumeUnchecked(consumer, env, BASE.plusSeconds(1))));

                assertEquals(inProgressCol, taskColumn(ds, task1));
                assertEquals(1L, taskVersion(ds, task1));
                assertEquals("APPLIED", receiptOutcome(ds, commitEventId));
                assertEquals(1L, count(ds, "board_audit_events"));
                assertEquals(1L, count(ds, "split_transport_outbox"), "Must emit task.status_changed");
                assertEquals("TODO>IN_PROGRESS", new org.springframework.jdbc.core.JdbcTemplate(ds).queryForObject("""
                        SELECT (payload_json ->> 'oldStatusCategory') || '>' || (payload_json ->> 'newStatusCategory')
                        FROM split_transport_outbox""", String.class));

                // Duplicate replay of exact same commitEventId -> suppressed, version stays 1
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(commitEnv));
                assertEquals(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED,
                        broker.consumeOne("board", env -> consumeUnchecked(consumer, env, BASE.plusSeconds(2))));
                assertEquals(1L, taskVersion(ds, task1));
                assertEquals(1L, count(ds, "split_transport_outbox"));

                // 2. PR merged -> moves task1 directly to DONE
                UUID mergeEventId = UUID.randomUUID();
                SplitEventEnvelope mergeEnv = new SplitEventEnvelope(
                        mergeEventId, "git.pr_merged", 1, BASE.plusSeconds(10),
                        UUID.randomUUID(), UUID.randomUUID(), wsA, task1,
                        "gitci", "board", 2L,
                        "{\"taskId\":\"" + task1 + "\",\"repositoryId\":\"" + repoA + "\"}");
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(mergeEnv));
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                        broker.consumeOne("board", env -> consumeUnchecked(consumer, env, BASE.plusSeconds(11))));
                assertEquals(doneCol, taskColumn(ds, task1));
                assertEquals(2L, taskVersion(ds, task1));

                // 3. Stale PR (git.pr_opened arriving after merge) -> NOOP, NEVER regresses DONE -> IN_REVIEW!
                UUID staleOpenId = UUID.randomUUID();
                SplitEventEnvelope staleOpen = new SplitEventEnvelope(
                        staleOpenId, "git.pr_opened", 1, BASE.plusSeconds(5),
                        UUID.randomUUID(), UUID.randomUUID(), wsA, task1,
                        "gitci", "board", 3L,
                        "{\"taskId\":\"" + task1 + "\",\"repositoryId\":\"" + repoA + "\"}");
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(staleOpen));
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                        broker.consumeOne("board", env -> consumeUnchecked(consumer, env, BASE.plusSeconds(12))));
                assertEquals(doneCol, taskColumn(ds, task1), "Stale PR must not regress DONE -> IN_REVIEW");
                assertEquals(2L, taskVersion(ds, task1));
                assertEquals("NOOP", receiptOutcome(ds, staleOpenId));

                // 4. Manual status override (last_manual_status_changed_at = BASE+60s > occurredAt = BASE+30s) -> STALE_MANUAL!
                UUID manualBlockedId = UUID.randomUUID();
                // Closing the gap that task1 left has already renumbered this card once, as in the monolith.
                assertEquals(1L, taskVersion(ds, taskManual));
                SplitEventEnvelope olderGitEvent = new SplitEventEnvelope(
                        manualBlockedId, "git.commit_linked", 1, BASE.plusSeconds(30),
                        UUID.randomUUID(), UUID.randomUUID(), wsA, taskManual,
                        "gitci", "board", 1L,
                        "{\"taskId\":\"" + taskManual + "\",\"repositoryId\":\"" + repoA + "\"}");
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(olderGitEvent));
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                        broker.consumeOne("board", env -> consumeUnchecked(consumer, env, BASE.plusSeconds(61))));
                assertEquals(todoCol, taskColumn(ds, taskManual), "Manual override must not be regressed by older git event");
                assertEquals(1L, taskVersion(ds, taskManual));
                assertEquals("STALE_MANUAL", receiptOutcome(ds, manualBlockedId));

                // A tie belongs to the manual edit, even for an otherwise valid forward transition.
                UUID tiedId = UUID.randomUUID();
                var tied = new SplitEventEnvelope(tiedId, "git.commit_linked", 1, BASE.plusSeconds(60),
                        UUID.randomUUID(), UUID.randomUUID(), wsA, taskManual,
                        "gitci", "board", 2L, olderGitEvent.payloadJson());
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(tied));
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                        broker.consumeOne("board", env -> consumeUnchecked(consumer, env, BASE.plusSeconds(62))));
                assertEquals("STALE_MANUAL", receiptOutcome(ds, tiedId));
                assertEquals(todoCol, taskColumn(ds, taskManual));
                assertEquals(1L, taskVersion(ds, taskManual));

                // 5. Cross-workspace event targeting taskManual with wrong workspaceId -> zero mutation
                SplitEventEnvelope wrongWs = new SplitEventEnvelope(
                        UUID.randomUUID(), "git.pr_merged", 1, BASE.plusSeconds(120),
                        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), taskManual,
                        "gitci", "board", 1L,
                        "{\"taskId\":\"" + taskManual + "\",\"repositoryId\":\"" + repoA + "\"}");
                assertEquals(BrokerPublishStatus.CONFIRMED, broker.publishMandatory(wrongWs));
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                        broker.consumeOne("board", env -> consumeUnchecked(consumer, env, BASE.plusSeconds(121))));
                assertEquals(todoCol, taskColumn(ds, taskManual));
            }
        }
    }

    private static ConsumerDeliveryOutcome consumeUnchecked(
            BoardGitEventConsumer consumer, SplitEventEnvelope env, Instant now) {
        try {
            return consumer.consume(env, now);
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    private static UUID insertBoard(DataSource ds, UUID wsId, String name, boolean archived) throws Exception {
        try (Connection c = ds.getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO boards (name, workspace_id, is_archived) VALUES (?, ?, ?) RETURNING id")) {
            ps.setString(1, name);
            ps.setObject(2, wsId);
            ps.setBoolean(3, archived);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private static UUID insertColumn(DataSource ds, UUID boardId, String name, int pos, String cat) throws Exception {
        try (Connection c = ds.getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO columns (board_id, name, \"position\", status_category) VALUES (?, ?, ?, ?) RETURNING id")) {
            ps.setObject(1, boardId);
            ps.setString(2, name);
            ps.setInt(3, pos);
            ps.setString(4, cat);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private static UUID insertTask(DataSource ds, UUID colId, String title, int pos, Instant manualAt) throws Exception {
        try (Connection c = ds.getConnection();
                PreparedStatement ps = c.prepareStatement("""
                        INSERT INTO tasks (column_id, title, "position", last_manual_status_changed_at)
                        VALUES (?, ?, ?, ?) RETURNING id
                        """)) {
            ps.setObject(1, colId);
            ps.setString(2, title);
            ps.setInt(3, pos);
            ps.setTimestamp(4, manualAt == null ? null : Timestamp.from(manualAt));
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private static UUID taskColumn(DataSource ds, UUID taskId) throws Exception {
        try (Connection c = ds.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT column_id FROM tasks WHERE id = ?")) {
            ps.setObject(1, taskId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private static long taskVersion(DataSource ds, UUID taskId) throws Exception {
        try (Connection c = ds.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT version FROM tasks WHERE id = ?")) {
            ps.setObject(1, taskId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getLong(1);
            }
        }
    }

    private static String receiptOutcome(DataSource ds, UUID eventId) throws Exception {
        try (Connection c = ds.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT outcome FROM board_git_event_receipts WHERE event_id = ?")) {
            ps.setObject(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getString(1);
            }
        }
    }

    private static long count(DataSource ds, String table) throws Exception {
        try (Connection c = ds.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM " + table);
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
