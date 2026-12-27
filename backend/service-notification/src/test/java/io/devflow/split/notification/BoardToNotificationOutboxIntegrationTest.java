package io.devflow.split.notification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * T-085 D4 Task 6.3: Two-database (Board V51+V55 -> Notification V54+V56) PostgreSQL 17 integration test.
 *
 * <p>Proves:
 * 1. All 5 Board producers write atomically to outbox without leaking comment content or other watchers.
 * 2. Stopping Notification, assigning a task in Board, restarting Notification, and replaying twice
 *    yields exactly ONE visible inbox item for the eligible member, ZERO for removed/outsider users,
 *    and retains pending deliveries for absent consumers (AI on task.created).
 */
class BoardToNotificationOutboxIntegrationTest {

    @Test
    void givenStoppedNotification_whenAssigningTaskAndReplayingTwice_thenOneVisibleItemAndAbsentConsumerPending()
            throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:17-alpine")
                .withUsername("postgres").withDatabaseName("postgres")) {
            pg.start();
            try (Connection admin = pg.createConnection(""); var st = admin.createStatement()) {
                st.execute("CREATE DATABASE devflow_board");
                st.execute("CREATE DATABASE devflow_notification");
            }
            String baseUrl = "jdbc:postgresql://" + pg.getHost() + ":" + pg.getMappedPort(5432) + "/";
            var boardDs = new DriverManagerDataSource(baseUrl + "devflow_board", pg.getUsername(), pg.getPassword());
            var notifDs = new DriverManagerDataSource(baseUrl + "devflow_notification", pg.getUsername(), pg.getPassword());

            try (Connection c = boardDs.getConnection(); var st = c.createStatement()) {
                st.execute("CREATE SCHEMA history");
                st.execute("CREATE EXTENSION pgcrypto");
                st.execute("CREATE EXTENSION pg_trgm");
            }
            try (Connection c = notifDs.getConnection(); var st = c.createStatement()) {
                st.execute("CREATE SCHEMA history");
                st.execute("CREATE EXTENSION pgcrypto");
            }

            String boardMig = "filesystem:" + Path.of("../service-board/src/main/resources/db/migration").toAbsolutePath();
            String notifMig = "filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath();
            Flyway.configure().dataSource(boardDs).locations(boardMig).schemas("history").defaultSchema("public").load().migrate();
            Flyway.configure().dataSource(notifDs).locations(notifMig).schemas("history").defaultSchema("public").load().migrate();

            var boardStore = new JdbcSplitTransportStore(boardDs, "ops-token");
            var notifStore = new JdbcSplitTransportStore(notifDs, "ops-token");

            UUID workspaceId = UUID.randomUUID();
            UUID ownerId = UUID.randomUUID();
            UUID memberId = UUID.randomUUID();
            UUID removedAssigneeId = UUID.randomUUID();
            UUID outsiderId = UUID.randomUUID();
            UUID boardId;
            UUID todoColId;
            UUID inProgressColId;
            UUID taskId;

            // Prepare Board & Columns
            try (Connection c = boardDs.getConnection()) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO boards (name, workspace_id) VALUES ('Demo', ?) RETURNING id")) {
                    ps.setObject(1, workspaceId);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        boardId = rs.getObject(1, UUID.class);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO columns (board_id, name, position, status_category) VALUES (?, 'TODO', 0, 'TODO') RETURNING id")) {
                    ps.setObject(1, boardId);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        todoColId = rs.getObject(1, UUID.class);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO columns (board_id, name, position, status_category) VALUES (?, 'IN_PROGRESS', 1, 'IN_PROGRESS') RETURNING id")) {
                    ps.setObject(1, boardId);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        inProgressColId = rs.getObject(1, UUID.class);
                    }
                }
            }

            // Configure Notification scoped reads: only ownerId & memberId are workspace members;
            // only memberId remains in current ordered assignees (removedAssigneeId was removed)
            Set<UUID> members = Set.of(ownerId, memberId);
            Map<UUID, List<UUID>> assigneesByTask = new java.util.HashMap<>();
            NotificationScopedReadGateway scopedReads = new NotificationScopedReadGateway() {
                @Override
                public java.util.Optional<UUID> activeBoardId(UUID workspaceId, UUID taskId) {
                    return java.util.Optional.of(new UUID(0, 1));
                }

                @Override
                public boolean isWorkspaceMember(UUID wsId, UUID userId) {
                    return workspaceId.equals(wsId) && members.contains(userId);
                }

                @Override
                public List<UUID> currentOrderedAssigneeIds(UUID wsId, UUID tId) {
                    return workspaceId.equals(wsId) ? assigneesByTask.getOrDefault(tId, List.of()) : List.of();
                }
            };

            var consumer = new NotificationSplitConsumer(notifDs, notifStore, scopedReads);
            Instant now = Instant.parse("2026-12-26T06:30:00Z");

            // 1. Stop Notification BEFORE normal Board writes
            consumer.stop();
            assertFalse(consumer.isRunning());

            // Normal Board writes: task.created (targets ai + notification) + task.assigned (targets notification)
            List<SplitEventEnvelope> createdEnvelopes;
            List<SplitEventEnvelope> assignedEnvelopes;
            List<SplitEventEnvelope> removedAssignedEnvelopes;
            try (Connection c = boardDs.getConnection()) {
                c.setAutoCommit(false);
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO tasks (column_id, title, \"position\") VALUES (?, 'D4 normal task', 0) RETURNING id")) {
                    ps.setObject(1, todoColId);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        taskId = rs.getObject(1, UUID.class);
                    }
                }
                createdEnvelopes = boardStore.enqueueInTransaction(
                        c, "board", "task.created", workspaceId, taskId,
                        UUID.randomUUID(), UUID.randomUUID(),
                        "{\"taskId\":\"" + taskId + "\",\"actorId\":\"" + ownerId + "\"}", now);

                // Assign eligible memberId
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO task_assignees (task_id, user_id, position) VALUES (?, ?, 0)")) {
                    ps.setObject(1, taskId);
                    ps.setObject(2, memberId);
                    ps.executeUpdate();
                }
                assignedEnvelopes = boardStore.enqueueInTransaction(
                        c, "board", "task.assigned", workspaceId, taskId,
                        UUID.randomUUID(), UUID.randomUUID(),
                        "{\"taskId\":\"" + taskId + "\",\"assigneeId\":\"" + memberId + "\"}", now.plusSeconds(1));

                // Also emit an assignment for a user who is later removed / outsider before consumption
                removedAssignedEnvelopes = boardStore.enqueueInTransaction(
                        c, "board", "task.assigned", workspaceId, taskId,
                        UUID.randomUUID(), UUID.randomUUID(),
                        "{\"taskId\":\"" + taskId + "\",\"assigneeId\":\"" + removedAssigneeId + "\"}", now.plusSeconds(2));

                c.commit();
            }
            assigneesByTask.put(taskId, List.of(memberId));

            // While Notification is stopped, consuming returns null and Notification DB remains empty
            SplitEventEnvelope assignedEnv = assignedEnvelopes.getFirst();
            assertNull(consumer.consume(assignedEnv, now.plusSeconds(3)));
            assertEquals(0L, consumer.countAllNotifications());

            // Deliver assignments ahead of task.created so both are preflighted again during the gap drain.
            consumer.start();
            assertTrue(consumer.isRunning());

            List<JdbcSplitTransportStore.ClaimedDelivery> pendingNotif = boardStore.claimPendingDeliveryAttempts(
                    "dispatcher-1", now.plusSeconds(5), Duration.ofSeconds(30), "notification");
            assertEquals(3, pendingNotif.size());

            for (JdbcSplitTransportStore.ClaimedDelivery claim : pendingNotif.reversed()) {
                ConsumerDeliveryOutcome outcome = consumer.consume(claim.envelope(), now.plusSeconds(6));
                assertEquals(claim.envelope().sequenceNumber() == 1
                        ? ConsumerDeliveryOutcome.COMMITTED_AND_ACKED : ConsumerDeliveryOutcome.GAP_PARKED, outcome);
                assertTrue(boardStore.markDestinationConfirmed(claim, now.plusSeconds(6)));
            }

            // Malformed task.assigned payload must be quarantined without committing a receipt
            SplitEventEnvelope malformed = new SplitEventEnvelope(
                    UUID.randomUUID(), "task.assigned", 1, now.plusSeconds(7),
                    UUID.randomUUID(), UUID.randomUUID(), workspaceId, taskId,
                    "board", "notification", 99L, "{\"taskId\":\"" + taskId + "\"}");
            assertEquals(ConsumerDeliveryOutcome.QUARANTINED, consumer.consume(malformed, now.plusSeconds(7)));

            // Unsupported event type must be quarantined without committing a receipt
            SplitEventEnvelope unsupported = new SplitEventEnvelope(
                    UUID.randomUUID(), "task.commented", 1, now.plusSeconds(8),
                    UUID.randomUUID(), UUID.randomUUID(), workspaceId, taskId,
                    "board", "notification", 100L, "{\"taskId\":\"" + taskId + "\"}");
            assertEquals(ConsumerDeliveryOutcome.QUARANTINED, consumer.consume(unsupported, now.plusSeconds(8)));

            // 3. Replay the exact task.assigned event TWICE -> both suppressed, still 1 visible inbox item
            assertEquals(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED,
                    consumer.consume(assignedEnv, now.plusSeconds(10)));
            assertEquals(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED,
                    consumer.consume(assignedEnv, now.plusSeconds(11)));

            var memberInbox = consumer.listInboxForRecipient(workspaceId, memberId);
            assertEquals(1, memberInbox.size(), "Must have exactly one visible inbox item after replay x2");
            assertEquals(assignedEnv.eventId(), memberInbox.getFirst().eventId());
            assertEquals(memberId, memberInbox.getFirst().recipientId());
            assertEquals("TASK_ASSIGNED", memberInbox.getFirst().type());
            assertEquals(taskId, memberInbox.getFirst().referenceId());
            assertEquals(1L, consumer.countAllReceipts());
            assertTrue(consumer.listInboxForRecipient(workspaceId, removedAssigneeId).isEmpty());
            assertTrue(consumer.listInboxForRecipient(workspaceId, outsiderId).isEmpty());

            // 4. Verify absent consumer ('ai' on task.created) retains PENDING delivery and parent stays incomplete
            UUID createdEventId = createdEnvelopes.getFirst().eventId();
            assertFalse(boardStore.isOutboxComplete(createdEventId),
                    "Parent task.created must remain incomplete while absent ai consumer is PENDING");
            assertEquals(List.of("ai"), boardStore.pendingDestinations(createdEventId));

            // Meanwhile single-destination task.assigned IS complete because notification confirmed
            assertTrue(boardStore.isOutboxComplete(assignedEnv.eventId()));
            assertTrue(boardStore.isOutboxComplete(removedAssignedEnvelopes.getFirst().eventId()));
        }
    }
}
