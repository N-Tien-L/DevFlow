package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.integration.MultiModulePostgresSupport;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;

/** Exercises both discovery endpoints against the production PostgreSQL schema and Flyway migrations. */
@AutoConfigureMockMvc
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "devflow.board.discovery.rate-limit.capacity=100",
                "devflow.board.tasks.max-per-column=2000"
        })
class WorkspaceTaskDiscoveryPostgresIntegrationTest extends MultiModulePostgresSupport {

    private TenantFixture fixture;

    @BeforeEach
    void setupFixture() {
        fixture = seedStandardFixture();
    }

    @Test
    void searchScopesActiveCardsToTheWorkspaceAndRanksKeysFirst() throws Exception {
        String actor = bearer(fixture.assigneeA());
        String base = "/api/v1/workspaces/" + fixture.wsA() + "/tasks/search";

        mvc.perform(get(base).header("Authorization", actor).param("q", "Task A1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].taskId").value(fixture.taskA1().toString()))
                .andExpect(jsonPath("$.items[0].taskKey").value("T-001"))
                .andExpect(jsonPath("$.items[0].boardName").value("Sprint Board A"))
                .andExpect(jsonPath("$.items[0].description").doesNotExist());

        mvc.perform(get(base).header("Authorization", actor).param("q", "Task").param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(4));

        mvc.perform(get(base).header("Authorization", actor).param("q", "Task A5"))
                .andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(get("/api/v1/workspaces/" + fixture.wsB() + "/tasks/search")
                        .header("Authorization", bearer(fixture.assigneeB())).param("q", "Task A1"))
                .andExpect(jsonPath("$.totalElements").value(0));

        mvc.perform(get(base).header("Authorization", actor).param("q", "t-001"))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].taskId").value(fixture.taskA1().toString()));

        jdbc.update("UPDATE board_task_key_counters SET last_number=999 WHERE workspace_id=?", fixture.wsA());
        UUID fourDigit = jdbc.queryForObject("""
                INSERT INTO tasks(column_id,title,description,position,assignee_id,priority)
                VALUES (?,'Four digit card','',0,?,'MEDIUM') RETURNING id
                """, UUID.class, fixture.colsA().get("TODO"), fixture.assigneeA());
        mvc.perform(get(base).header("Authorization", actor).param("q", "t-1000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].taskId").value(fourDigit.toString()))
                .andExpect(jsonPath("$.items[0].taskKey").value("T-1000"));
    }

    @Test
    void myTasksSpansAuthorizedWorkspacesAndHonorsFiltersAndSorting() throws Exception {
        addMember(fixture.wsB(), fixture.assigneeA(), "MEMBER");
        UUID early = insertTask(fixture.colsA().get("TODO"), "Early high", 10, fixture.assigneeA());
        UUID late = insertTask(fixture.colsA().get("DONE"), "Late urgent", 11, fixture.assigneeA());
        UUID middle = insertTask(fixture.colsB().get("IN_REVIEW"), "Middle medium", 10, fixture.assigneeA());
        jdbc.update("UPDATE tasks SET due_date=?, priority='HIGH' WHERE id=?",
                Timestamp.from(Instant.parse("2026-12-11T09:00:00Z")), early);
        jdbc.update("UPDATE tasks SET due_date=?, priority='URGENT' WHERE id=?",
                Timestamp.from(Instant.parse("2026-12-13T09:00:00Z")), late);
        jdbc.update("UPDATE tasks SET due_date=?, priority='MEDIUM' WHERE id=?",
                Timestamp.from(Instant.parse("2026-12-12T09:00:00Z")), middle);

        String path = "/api/v1/tasks/me";
        String actor = bearer(fixture.assigneeA());
        mvc.perform(get(path).header("Authorization", actor)
                        .param("dueFrom", "2026-12-10").param("dueTo", "2026-12-14"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.items[0].taskId").value(early.toString()))
                .andExpect(jsonPath("$.items[1].taskId").value(middle.toString()))
                .andExpect(jsonPath("$.items[2].taskId").value(late.toString()));

        mvc.perform(get(path).header("Authorization", actor).param("workspaceId", fixture.wsB().toString()))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].taskId").value(middle.toString()))
                .andExpect(jsonPath("$.items[0].workspaceName").value("Workspace B"));
        mvc.perform(get(path).header("Authorization", actor).param("priority", "URGENT"))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].taskId").value(late.toString()));
        mvc.perform(get(path).header("Authorization", actor).param("status", "DONE"))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].taskId").value(late.toString()));
        mvc.perform(get(path).header("Authorization", actor).param("sort", "priority")
                        .param("direction", "desc").param("dueFrom", "2026-12-10").param("dueTo", "2026-12-14"))
                .andExpect(jsonPath("$.items[0].taskId").value(late.toString()))
                .andExpect(jsonPath("$.items[1].taskId").value(early.toString()))
                .andExpect(jsonPath("$.items[2].taskId").value(middle.toString()));
        mvc.perform(get(path).header("Authorization", actor).param("sort", "status")
                        .param("direction", "asc").param("dueFrom", "2026-12-10").param("dueTo", "2026-12-14"))
                .andExpect(jsonPath("$.items[0].taskId").value(early.toString()))
                .andExpect(jsonPath("$.items[1].taskId").value(middle.toString()))
                .andExpect(jsonPath("$.items[2].taskId").value(late.toString()));

        jdbc.update("DELETE FROM workspace_members WHERE workspace_id=? AND user_id=?",
                fixture.wsB(), fixture.assigneeA());
        mvc.perform(get(path).header("Authorization", actor).param("workspaceId", fixture.wsB().toString()))
                .andExpect(status().isNotFound());
        mvc.perform(get(path).header("Authorization", actor)
                        .param("dueFrom", "2026-12-10").param("dueTo", "2026-12-14"))
                .andExpect(jsonPath("$.totalElements").value(2));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tasks WHERE id=?", Integer.class, middle)).isEqualTo(1);
    }

    @Test
    void myTasksReportsAndFiltersActiveBlockersOnTheServer() throws Exception {
        UUID blocked = insertTask(fixture.colsA().get("TODO"), "Blocked", 20, fixture.assigneeA());
        UUID released = insertTask(fixture.colsA().get("TODO"), "Released", 21, fixture.assigneeA());
        UUID openBlocker = insertTask(fixture.colsA().get("IN_REVIEW"), "Open blocker", 20, fixture.assigneeA());
        UUID doneBlocker = insertTask(fixture.colsA().get("DONE"), "Done blocker", 20, fixture.assigneeA());
        UUID boardId = jdbc.queryForObject("SELECT board_id FROM columns WHERE id=?", UUID.class,
                fixture.colsA().get("TODO"));
        insertLink(boardId, openBlocker, blocked);
        insertLink(boardId, doneBlocker, released);

        String path = "/api/v1/tasks/me";
        String actor = bearer(fixture.assigneeA());
        mvc.perform(get(path).header("Authorization", actor).param("blocked", "true").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.totalPages").value(1))
                .andExpect(jsonPath("$.items[0].taskId").value(blocked.toString()))
                .andExpect(jsonPath("$.items[0].blocked").value(true));
        for (String sort : new String[] {"dueDate", "priority", "status"}) {
            for (String direction : new String[] {"asc", "desc"}) {
                mvc.perform(get(path).header("Authorization", actor).param("blocked", "TRUE")
                                .param("sort", sort).param("direction", direction))
                        .andExpect(jsonPath("$.totalElements").value(1))
                        .andExpect(jsonPath("$.items[0].taskId").value(blocked.toString()));
            }
        }
        // A finished blocker no longer blocks, exactly like the board and backlog badges.
        mvc.perform(get(path).header("Authorization", actor).param("blocked", "false").param("size", "50"))
                .andExpect(jsonPath("$.items[?(@.blocked == true)]").isEmpty())
                .andExpect(jsonPath("$.items[?(@.taskId == '" + released + "')]").isNotEmpty())
                .andExpect(jsonPath("$.items[?(@.taskId == '" + blocked + "')]").isEmpty());
        mvc.perform(get(path).header("Authorization", actor).param("blocked", "maybe"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_BLOCKED"));
    }

    private void insertLink(UUID boardId, UUID blocker, UUID blockedTask) {
        jdbc.update("""
                INSERT INTO task_links(id, board_id, blocker_task_id, blocked_task_id, created_at)
                VALUES (?,?,?,?,CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), boardId, blocker, blockedTask);
    }

    @Test
    void repeatableReadSnapshotKeepsResultsAndCountStableAcrossConcurrentInserts() throws Exception {
        int before = countActiveTasks(fixture.wsA());
        try (Connection reader = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            reader.setAutoCommit(false);
            reader.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            int first = countActiveTasks(reader, fixture.wsA());
            insertTask(fixture.colsA().get("TODO"), "Inserted after the snapshot", 10, fixture.assigneeA());
            int second = countActiveTasks(reader, fixture.wsA());
            assertThat(second).isEqualTo(first);
            reader.rollback();
        }
        assertThat(countActiveTasks(fixture.wsA())).isEqualTo(before + 1);
    }

    private int countActiveTasks(UUID workspaceId) throws Exception {
        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            return countActiveTasks(connection, workspaceId);
        }
    }

    private static int countActiveTasks(Connection connection, UUID workspaceId) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT count(*) FROM tasks t
                JOIN columns c ON c.id = t.column_id
                JOIN boards b ON b.id = c.board_id
                WHERE b.workspace_id = ? AND NOT b.is_archived AND NOT t.is_archived
                """)) {
            statement.setObject(1, workspaceId);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        }
    }
}
