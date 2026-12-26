package io.devflow.split.board;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * T-085 D4 Task 6.4: Offline Board fixture command verification on PostgreSQL 17 (V51+V55).
 * Proves partial-commit interruption recovery, idempotent reruns, stable IDs & parsed T-001 key,
 * refusal of client suppression flags, and ZERO business outbox rows or broker deliveries.
 */
class BoardOfflineFixtureCommandTest {

    @Test
    void givenInterruptedAndRepeatedRuns_whenExecutingOfflineBoardFixture_thenStableIdsParsedKeyAndZeroOutbox()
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
            Flyway.configure().dataSource(ds).locations("classpath:db/migration").schemas("history").defaultSchema("public").load().migrate();

            var cmd = new BoardOfflineFixtureCommand(ds);
            UUID workspaceId = UUID.randomUUID();
            UUID memberId = UUID.randomUUID();

            // Refuse HTTP invocation and client suppression flag
            var httpReq = new FixtureRunRequest(
                    FixtureEnvironment.STAGING_ISOLATED, "staging.local", Set.of("staging.local"),
                    "v1", FixtureInvocationMode.HTTP_REQUEST, false, "ops-tien", null);
            assertThrows(IllegalStateException.class, () -> cmd.execute(httpReq, workspaceId, memberId));

            var suppressedReq = new FixtureRunRequest(
                    FixtureEnvironment.STAGING_ISOLATED, "staging.local", Set.of("staging.local"),
                    "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, true, "ops-tien", null);
            assertThrows(IllegalStateException.class, () -> cmd.execute(suppressedReq, workspaceId, memberId));

            // Interrupt after board commit, then after columns commit, then complete twice
            var interruptBoard = new FixtureRunRequest(
                    FixtureEnvironment.STAGING_ISOLATED, "staging.local", Set.of("staging.local"),
                    "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "ops-tien", "board");
            assertThrows(IllegalStateException.class, () -> cmd.execute(interruptBoard, workspaceId, memberId));

            var interruptCols = new FixtureRunRequest(
                    FixtureEnvironment.STAGING_ISOLATED, "staging.local", Set.of("staging.local"),
                    "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "ops-tien", "columns");
            assertThrows(IllegalStateException.class, () -> cmd.execute(interruptCols, workspaceId, memberId));

            var fullReq = new FixtureRunRequest(
                    FixtureEnvironment.STAGING_ISOLATED, "staging.local", Set.of("staging.local"),
                    "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "ops-tien", null);
            var first = cmd.execute(fullReq, workspaceId, memberId);
            var second = cmd.execute(fullReq, workspaceId, memberId);

            assertEquals(first.boardId(), second.boardId());
            assertEquals(first.taskId(), second.taskId());
            assertEquals("T-001", first.taskKey());
            assertEquals(first.taskKey(), second.taskKey());
            assertTrue(BoardOfflineFixtureCommand.TASK_KEY_PATTERN.matcher(first.taskKey()).matches());

            // Exact domain counts, ZERO duplicate rows, ZERO business outbox / deliveries
            assertEquals(1L, count(ds, "boards"));
            assertEquals(4L, count(ds, "columns"));
            assertEquals(1L, count(ds, "tasks"));
            assertEquals(1L, count(ds, "task_assignees"));
            assertEquals(0L, count(ds, "split_transport_outbox"));
            assertEquals(0L, count(ds, "split_transport_deliveries"));

            var jdbc = new org.springframework.jdbc.core.JdbcTemplate(ds);
            jdbc.update("UPDATE split_fixture_idempotency SET resource_key = 'T-099' WHERE resource_id = ?", first.taskId());
            assertThrows(IllegalStateException.class, () -> cmd.execute(fullReq, workspaceId, memberId));
            jdbc.update("UPDATE split_fixture_idempotency SET resource_key = ? WHERE resource_id = ?",
                    first.taskKey(), first.taskId());
            jdbc.update("UPDATE tasks SET column_id = (SELECT id FROM columns WHERE board_id = ? AND name = 'DONE') WHERE id = ?",
                    first.boardId(), first.taskId());
            var movedTask = assertThrows(IllegalStateException.class, () -> cmd.execute(fullReq, workspaceId, memberId));
            assertTrue(movedTask.getMessage().contains("task"));
            jdbc.update("DELETE FROM columns WHERE board_id = ? AND name = 'IN_PROGRESS'", first.boardId());
            var missingColumn = assertThrows(IllegalStateException.class, () -> cmd.execute(fullReq, workspaceId, memberId));
            assertTrue(missingColumn.getMessage().contains("column"));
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
