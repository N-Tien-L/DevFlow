package io.devflow.split.board;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.devflow.auth.api.AuthApi;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * T-085 D4 Task 6.3: Verifies all five Board atomic outbox producers on real PostgreSQL 17 (V51+V55).
 */
class BoardAtomicOutboxServiceTest {

    @Test
    void givenAllFiveBoardProducers_whenExecuted_thenCommitAtomicallyAndRespectPrivacyGuards() throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:17-alpine")
                .withUsername("postgres").withDatabaseName("devflow_board")) {
            pg.start();
            var ds = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            try (Connection c = ds.getConnection(); var st = c.createStatement()) {
                st.execute("CREATE SCHEMA history");
                st.execute("CREATE EXTENSION pgcrypto");
                st.execute("CREATE EXTENSION pg_trgm");
            }
            Flyway.configure().dataSource(ds).locations("classpath:db/migration").schemas("history").defaultSchema("public").load().migrate();

            UUID workspaceId = UUID.randomUUID();
            UUID actorId = UUID.randomUUID();
            UUID assigneeId = UUID.randomUUID();
            UUID secondAssigneeId = UUID.randomUUID();
            UUID nonMemberId = UUID.randomUUID();
            UUID watcherId = UUID.randomUUID();
            UUID otherWatcherId = UUID.randomUUID();
            UUID boardId;
            UUID todoCol;
            UUID doneCol;
            try (Connection c = ds.getConnection()) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO boards (name, workspace_id) VALUES ('Board', ?) RETURNING id")) {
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
                        todoCol = rs.getObject(1, UUID.class);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO columns (board_id, name, position, status_category) VALUES (?, 'DONE', 1, 'DONE') RETURNING id")) {
                    ps.setObject(1, boardId);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        doneCol = rs.getObject(1, UUID.class);
                    }
                }
            }

            var store = new JdbcSplitTransportStore(ds, "ops-token");
            AuthApi authApi = mock(AuthApi.class);
            when(authApi.isWorkspaceMember(assigneeId, workspaceId)).thenReturn(true);
            when(authApi.isWorkspaceMember(secondAssigneeId, workspaceId)).thenReturn(true);
            var svc = new BoardAtomicOutboxService(ds, store, authApi);
            Instant now = Instant.parse("2026-12-26T06:40:00Z");

            assertThrows(SQLException.class, () -> svc.createTaskWithOutbox(
                    workspaceId, todoCol, "Rejected", actorId, List.of(assigneeId, nonMemberId), UUID.randomUUID(), now));
            assertEquals(0L, store.countOutboxRows());

            // 1. task.created (ai + notification) and task.assigned (notification)
            var created = svc.createTaskWithOutbox(
                    workspaceId, todoCol, "Task 1", actorId, List.of(assigneeId), UUID.randomUUID(), now);
            assertEquals(3, created.envelopes().size());
            assertEquals("task.assigned", created.envelopes().getLast().eventType());
            assertTrue(created.envelopes().getLast().payloadJson().contains(assigneeId.toString()));

            // 2. task.assigned (notification)
            var assigned = svc.assignTaskWithOutbox(
                    workspaceId, created.resourceId(), actorId, secondAssigneeId, 1, UUID.randomUUID(), now.plusSeconds(1));
            assertEquals(1, assigned.envelopes().size());
            var duplicate = svc.assignTaskWithOutbox(
                    workspaceId, created.resourceId(), actorId, assigneeId, 3, UUID.randomUUID(), now.plusSeconds(1));
            assertTrue(duplicate.envelopes().isEmpty());
            assertThrows(SQLException.class, () -> svc.assignTaskWithOutbox(workspaceId, created.resourceId(),
                    actorId, nonMemberId, 2, UUID.randomUUID(), now.plusSeconds(1)));

            // 3. task.status_changed (ai + notification) with optimistic version check + foreign/stale denial
            var moved = svc.moveTaskStatusWithOutbox(
                    workspaceId, created.resourceId(), doneCol, created.version(), actorId, "DONE",
                    UUID.randomUUID(), now.plusSeconds(2));
            assertEquals(2, moved.envelopes().size());
            assertEquals(created.version() + 1, moved.version());

            // Stale version and foreign workspace must be refused with zero extra outbox rows
            org.junit.jupiter.api.Assertions.assertThrows(java.sql.SQLException.class, () ->
                    svc.moveTaskStatusWithOutbox(workspaceId, created.resourceId(), todoCol, created.version(),
                            actorId, "TODO", UUID.randomUUID(), now.plusSeconds(2)));
            org.junit.jupiter.api.Assertions.assertThrows(java.sql.SQLException.class, () ->
                    svc.moveTaskStatusWithOutbox(UUID.randomUUID(), created.resourceId(), todoCol, moved.version(),
                            actorId, "TODO", UUID.randomUUID(), now.plusSeconds(2)));

            // 4. task.commented (notification; MUST NOT leak comment body)
            var commented = svc.commentOnTaskWithOutbox(
                    workspaceId, created.resourceId(), actorId, "CONFIDENTIAL_COMMENT_TEXT",
                    List.of(assigneeId), UUID.randomUUID(), now.plusSeconds(3));
            assertEquals(1, commented.envelopes().size());
            assertFalse(commented.envelopes().getFirst().payloadJson().contains("CONFIDENTIAL_COMMENT_TEXT"));

            // 5. task.watcher_subscribed (notification; MUST NOT leak other watchers)
            var watched = svc.subscribeWatcherWithOutbox(
                    workspaceId, created.resourceId(), watcherId, UUID.randomUUID(), now.plusSeconds(4));
            assertEquals(1, watched.envelopes().size());
            assertTrue(watched.envelopes().getFirst().payloadJson().contains(watcherId.toString()));
            assertFalse(watched.envelopes().getFirst().payloadJson().contains(otherWatcherId.toString()));

            assertEquals(6L, store.countOutboxRows());
        }
    }
}
