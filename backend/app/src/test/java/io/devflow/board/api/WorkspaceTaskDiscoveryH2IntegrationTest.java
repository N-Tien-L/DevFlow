package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.auth.internal.security.JwtTokenProvider;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "devflow.board.discovery.rate-limit.capacity=100"
})
@AutoConfigureMockMvc
class WorkspaceTaskDiscoveryH2IntegrationTest {

    private static final Instant BASE = Instant.parse("2026-12-10T10:00:00Z");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtTokenProvider tokens;
    @Autowired io.micrometer.core.instrument.MeterRegistry meters;

    private UUID workspace;
    private UUID otherWorkspace;
    private UUID foreignWorkspace;
    private UUID owner;
    private UUID member;
    private UUID outsider;
    private UUID boardA;
    private UUID boardB;
    private UUID boardC;
    private UUID archivedBoard;
    private UUID todoA;
    private UUID doneA;
    private UUID progressA;
    private UUID todoB;
    private UUID todoC;
    private UUID todoArchivedBoard;
    private UUID todoForeign;

    @BeforeEach
    void fixture() {
        owner = insertUser();
        member = insertUser();
        outsider = insertUser();
        workspace = insertWorkspace("Discovery workspace", owner);
        otherWorkspace = insertWorkspace("Second workspace", owner);
        foreignWorkspace = insertWorkspace("Foreign workspace", outsider);
        addMember(workspace, member);
        addMember(otherWorkspace, member);

        boardA = insertBoard(workspace, "Board A", false);
        boardB = insertBoard(otherWorkspace, "Board B", false);
        boardC = insertBoard(workspace, "Board C", false);
        archivedBoard = insertBoard(workspace, "Archived board", true);
        UUID foreignBoard = insertBoard(foreignWorkspace, "Foreign board", false);
        todoA = insertColumn(boardA, "Todo", 0, "TODO");
        doneA = insertColumn(boardA, "Done", 1, "DONE");
        progressA = insertColumn(boardA, "In progress", 2, "IN_PROGRESS");
        todoB = insertColumn(boardB, "Todo B", 0, "TODO");
        todoC = insertColumn(boardC, "Todo C", 0, "TODO");
        todoArchivedBoard = insertColumn(archivedBoard, "Archived todo", 0, "TODO");
        todoForeign = insertColumn(foreignBoard, "Foreign todo", 0, "TODO");
    }

    @Test
    void rejectsAuthenticationMalformedQueriesPagingAndForeignWorkspaces() throws Exception {
        String actor = bearer(member);
        String search = "/api/v1/workspaces/" + workspace + "/tasks/search";
        mvc.perform(get(search).param("q", "needle")).andExpect(status().isUnauthorized());
        mvc.perform(get(search).header("Authorization", actor))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_QUERY"));
        mvc.perform(get(search).header("Authorization", actor).param("q", "ab"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_QUERY"));
        mvc.perform(get(search).header("Authorization", actor).param("q", "x".repeat(121)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_QUERY"));
        mvc.perform(get(search).header("Authorization", actor).param("q", "needle").param("page", "-1"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PAGE"));
        mvc.perform(get(search).header("Authorization", actor).param("q", "needle").param("size", "0"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(search).header("Authorization", actor).param("q", "needle").param("size", "51"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(search).header("Authorization", actor).param("q", "needle")
                        .param("page", "501").param("size", "20"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PAGE"));
        mvc.perform(get("/api/v1/workspaces/{id}/tasks/search", foreignWorkspace)
                        .header("Authorization", actor).param("q", "needle"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"))
                .andExpect(header().string("Cache-Control",
                        allOf(containsString("private"), containsString("no-store"))));
        mvc.perform(get(search).header("Authorization", bearer(outsider)).param("q", "needle"))
                .andExpect(status().isNotFound());
    }

    @Test
    void searchMatchesAcrossBoardsRanksKeysFirstAndExcludesArchivedOrForeignCards() throws Exception {
        UUID first = insertTask(todoA, 101, "Needle alpha", null, "MEDIUM", null, null,
                BASE, false, null);
        UUID description = insertTask(todoA, 102, "Other card", "Body contains needle text", "LOW", null, null,
                BASE.plusSeconds(60), false, null);
        UUID secondBoard = insertTask(todoC, 103, "NEEDLE beta", null, "HIGH", null, null,
                BASE.plusSeconds(120), false, null);
        insertTask(todoA, 104, "Needle archived", null, "MEDIUM", null, null,
                BASE.plusSeconds(180), true, BASE.plusSeconds(200));
        insertTask(todoArchivedBoard, 105, "Needle on archived board", null, "MEDIUM", null, null,
                BASE.plusSeconds(240), false, null);
        insertTask(todoForeign, 106, "Needle foreign workspace", null, "MEDIUM", null, null,
                BASE.plusSeconds(300), false, null);
        UUID keyMatch = insertTask(todoA, 1000, "Four digit card", null, "MEDIUM", null, null,
                BASE.minusSeconds(60), false, null);
        UUID textKeyReference = insertTask(todoC, 107, "Follow-up for T-1000", null, "MEDIUM", null, null,
                BASE.plusSeconds(360), false, null);

        String search = "/api/v1/workspaces/" + workspace + "/tasks/search";
        String actor = bearer(member);
        mvc.perform(get(search).header("Authorization", actor).param("q", "NEEDLE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.items[0].taskId").value(secondBoard.toString()))
                .andExpect(jsonPath("$.items[1].taskId").value(description.toString()))
                .andExpect(jsonPath("$.items[2].taskId").value(first.toString()))
                .andExpect(jsonPath("$.items[0].boardName").value("Board C"))
                .andExpect(jsonPath("$.items[0].status").value("TODO"))
                .andExpect(jsonPath("$.items[0].description").doesNotExist());

        mvc.perform(get(search).header("Authorization", actor).param("q", "needle").param("size", "1")
                        .param("page", "0"))
                .andExpect(jsonPath("$.items[0].taskId").value(secondBoard.toString()))
                .andExpect(jsonPath("$.totalPages").value(3));
        mvc.perform(get(search).header("Authorization", actor).param("q", "needle").param("size", "1")
                        .param("page", "2"))
                .andExpect(jsonPath("$.items[0].taskId").value(first.toString()));

        mvc.perform(get(search).header("Authorization", actor).param("q", "t-1000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.items[0].taskId").value(keyMatch.toString()))
                .andExpect(jsonPath("$.items[1].taskId").value(textKeyReference.toString()))
                .andExpect(jsonPath("$.items[0].taskKey").value("T-1000"));

        mvc.perform(get(search).header("Authorization", actor).param("q", "T-9999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(get(search).header("Authorization", actor).param("q", "text"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].taskId").value(description.toString()));
        assertThat(meters.find("devflow.board.discovery.requests").tag("endpoint", "search").counter().count())
                .isGreaterThan(0);
        assertThat(meters.find("devflow.board.discovery.duration").tag("endpoint", "search").timer().count())
                .isGreaterThan(0);
    }

    @Test
    void myTasksListsCallerAssignmentsAcrossWorkspacesWithFiltersSortingAndPaging() throws Exception {
        UUID dueTwelve = insertTask(todoA, 201, "Due twelfth", null, "HIGH", member,
                Instant.parse("2026-12-12T10:00:00Z"), BASE, false, null);
        UUID undated = insertTask(doneA, 202, "Undated done", null, "LOW", member, null,
                BASE.plusSeconds(30), false, null);
        UUID dueEleven = insertTask(progressA, 203, "Due eleventh", null, "URGENT", member,
                Instant.parse("2026-12-11T10:00:00Z"), BASE.plusSeconds(60), false, null);
        UUID otherWorkspaceTask = insertTask(todoB, 204, "Second workspace", null, "MEDIUM", member,
                Instant.parse("2026-12-13T00:00:00Z"), BASE.plusSeconds(90), false, null);
        insertTask(todoA, 205, "Someone else", null, "URGENT", owner,
                Instant.parse("2026-12-11T00:00:00Z"), BASE, false, null);
        insertTask(todoA, 206, "Archived assignment", null, "URGENT", member,
                Instant.parse("2026-12-11T00:00:00Z"), BASE, true, BASE);
        insertTask(todoArchivedBoard, 207, "Archived board assignment", null, "URGENT", member,
                Instant.parse("2026-12-11T00:00:00Z"), BASE, false, null);
        insertTask(todoForeign, 208, "Foreign assignment", null, "URGENT", member,
                Instant.parse("2026-12-11T00:00:00Z"), BASE, false, null);

        String path = "/api/v1/tasks/me";
        String actor = bearer(member);
        mvc.perform(get(path).header("Authorization", actor))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control",
                        allOf(containsString("private"), containsString("no-store"))))
                .andExpect(jsonPath("$.totalElements").value(4))
                .andExpect(jsonPath("$.items[0].taskId").value(dueEleven.toString()))
                .andExpect(jsonPath("$.items[1].taskId").value(dueTwelve.toString()))
                .andExpect(jsonPath("$.items[2].taskId").value(otherWorkspaceTask.toString()))
                .andExpect(jsonPath("$.items[3].taskId").value(undated.toString()))
                .andExpect(jsonPath("$.items[2].boardName").value("Board B"))
                .andExpect(jsonPath("$.items[2].workspaceName").value("Second workspace"));

        mvc.perform(get(path).header("Authorization", actor).param("priority", "URGENT"))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].taskId").value(dueEleven.toString()));
        mvc.perform(get(path).header("Authorization", actor).param("status", "DONE"))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].taskId").value(undated.toString()));
        mvc.perform(get(path).header("Authorization", actor)
                        .param("dueFrom", "2026-12-12").param("dueTo", "2026-12-12"))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].taskId").value(dueTwelve.toString()));
        mvc.perform(get(path).header("Authorization", actor).param("workspaceId", otherWorkspace.toString()))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].taskId").value(otherWorkspaceTask.toString()));
        mvc.perform(get(path).header("Authorization", actor).param("workspaceId", foreignWorkspace.toString()))
                .andExpect(status().isNotFound());

        mvc.perform(get(path).header("Authorization", actor).param("sort", "priority")
                        .param("direction", "desc"))
                .andExpect(jsonPath("$.items[0].taskId").value(dueEleven.toString()))
                .andExpect(jsonPath("$.items[1].taskId").value(dueTwelve.toString()))
                .andExpect(jsonPath("$.items[2].taskId").value(otherWorkspaceTask.toString()))
                .andExpect(jsonPath("$.items[3].taskId").value(undated.toString()));
        List<UUID> todoTieOrder = jdbc.queryForList(
                "SELECT id FROM tasks WHERE id IN (?,?) ORDER BY id", UUID.class, dueTwelve, otherWorkspaceTask);
        mvc.perform(get(path).header("Authorization", actor).param("sort", "status")
                        .param("direction", "desc"))
                .andExpect(jsonPath("$.items[0].taskId").value(undated.toString()))
                .andExpect(jsonPath("$.items[1].taskId").value(dueEleven.toString()))
                .andExpect(jsonPath("$.items[2].taskId").value(todoTieOrder.get(0).toString()))
                .andExpect(jsonPath("$.items[3].taskId").value(todoTieOrder.get(1).toString()));

        mvc.perform(get(path).header("Authorization", actor).param("size", "2").param("page", "0"))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.items[0].taskId").value(dueEleven.toString()))
                .andExpect(jsonPath("$.items[1].taskId").value(dueTwelve.toString()));
        mvc.perform(get(path).header("Authorization", actor).param("size", "2").param("page", "1"))
                .andExpect(jsonPath("$.items[0].taskId").value(otherWorkspaceTask.toString()))
                .andExpect(jsonPath("$.items[1].taskId").value(undated.toString()));

        jdbc.update("DELETE FROM workspace_members WHERE workspace_id=? AND user_id=?", otherWorkspace, member);
        mvc.perform(get(path).header("Authorization", actor))
                .andExpect(jsonPath("$.totalElements").value(3));
        mvc.perform(get(path).header("Authorization", actor).param("workspaceId", otherWorkspace.toString()))
                .andExpect(status().isNotFound());
    }

    @Test
    void myTasksValidatesAllowlistsAndDateRangesBeforeQuerying() throws Exception {
        String path = "/api/v1/tasks/me";
        String actor = bearer(member);
        for (String[] invalid : new String[][] {
                {"sort", "title"}, {"direction", "sideways"}, {"priority", "CRITICAL"}, {"status", "BLOCKED"},
                {"dueFrom", "12-12-2026"}, {"timeZone", "Mars/Olympus"}, {"dueFrom", "2026-12-12", "dueTo", "2026-12-11"}}) {
            var request = get(path).header("Authorization", actor);
            for (int index = 0; index < invalid.length; index += 2) {
                request = request.param(invalid[index], invalid[index + 1]);
            }
            mvc.perform(request).andExpect(status().isBadRequest());
        }
        mvc.perform(get(path).header("Authorization", actor).param("page", "501").param("size", "20"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PAGE"));
        mvc.perform(get(path).header("Authorization", actor).param("size", "51"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void myTasksReadsDueDatesAsCalendarDaysInTheCallersTimeZone() throws Exception {
        // 00:30 and 23:30 on 12 December in Viet Nam (UTC+7), then 00:00 on the 13th.
        UUID early = insertTask(todoB, 311, "Early", null, "MEDIUM", member,
                Instant.parse("2026-12-11T17:30:00Z"), BASE, false, null);
        UUID late = insertTask(todoB, 312, "Late", null, "MEDIUM", member,
                Instant.parse("2026-12-12T16:30:00Z"), BASE, false, null);
        UUID nextDay = insertTask(todoB, 313, "Next day", null, "MEDIUM", member,
                Instant.parse("2026-12-12T17:00:00Z"), BASE, false, null);
        String actor = bearer(member);
        mvc.perform(get("/api/v1/tasks/me").header("Authorization", actor)
                        .param("dueFrom", "2026-12-12").param("dueTo", "2026-12-12")
                        .param("timeZone", "Asia/Ho_Chi_Minh"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.items[0].taskId").value(early.toString()))
                .andExpect(jsonPath("$.items[1].taskId").value(late.toString()));
        // Without a zone the days stay UTC, so existing API clients see no change.
        mvc.perform(get("/api/v1/tasks/me").header("Authorization", actor)
                        .param("dueFrom", "2026-12-12").param("dueTo", "2026-12-12"))
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.items[0].taskId").value(late.toString()))
                .andExpect(jsonPath("$.items[1].taskId").value(nextDay.toString()));
    }

    @Test
    void myTasksUsesCurrentMembershipOnEveryRequest() throws Exception {
        UUID assigned = insertTask(todoB, 301, "Only in other workspace", null, "MEDIUM", member,
                Instant.parse("2026-12-12T10:00:00Z"), BASE, false, null);
        String path = "/api/v1/tasks/me";
        String actor = bearer(member);
        mvc.perform(get(path).header("Authorization", actor))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].taskId").value(assigned.toString()));
        jdbc.update("DELETE FROM workspace_members WHERE workspace_id=? AND user_id=?", otherWorkspace, member);
        mvc.perform(get(path).header("Authorization", actor))
                .andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    void myTasksReportsAndFiltersActiveBlockersOnTheServer() throws Exception {
        UUID blocked = insertTask(todoA, 401, "Blocked", null, "LOW", member, null, BASE, false, null);
        UUID released = insertTask(todoA, 402, "Released", null, "LOW", member, null, BASE, false, null);
        UUID freed = insertTask(todoA, 403, "Freed by archive", null, "LOW", member, null, BASE, false, null);
        UUID openBlocker = insertTask(progressA, 404, "Open blocker", null, "LOW", owner, null, BASE, false, null);
        UUID secondBlocker = insertTask(todoA, 405, "Second blocker", null, "LOW", owner, null, BASE, false, null);
        UUID doneBlocker = insertTask(doneA, 406, "Done blocker", null, "LOW", owner, null, BASE, false, null);
        UUID archivedBlocker = insertTask(todoA, 407, "Archived blocker", null, "LOW", owner, null, BASE, true, BASE);
        insertLink(boardA, openBlocker, blocked);
        insertLink(boardA, secondBlocker, blocked);
        insertLink(boardA, doneBlocker, released);
        insertLink(boardA, archivedBlocker, freed);

        String path = "/api/v1/tasks/me";
        String actor = bearer(member);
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

    private UUID insertUser() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id,email,password_hash,full_name,status,created_at,updated_at)
                VALUES (?,?,'test-hash','Fixture','ACTIVE',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, id, id + "@devflow.test");
        return id;
    }

    private UUID insertWorkspace(String name, UUID workspaceOwner) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO workspaces(id,name,slug,owner_id,created_at,updated_at)
                VALUES (?,?,?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, id, name, "ws-" + id, workspaceOwner);
        return id;
    }

    private void addMember(UUID workspaceId, UUID userId) {
        jdbc.update("""
                INSERT INTO workspace_members(id,workspace_id,user_id,role,created_at,updated_at)
                VALUES (?,?,?,'MEMBER',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), workspaceId, userId);
    }

    private UUID insertBoard(UUID workspaceId, String name, boolean archived) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO boards(id,workspace_id,name,is_archived,created_at,updated_at)
                VALUES (?,?,?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, id, workspaceId, name, archived);
        return id;
    }

    private UUID insertColumn(UUID boardId, String name, int position, String statusCategory) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO columns(id,board_id,name,position,status_category,created_at,updated_at)
                VALUES (?,?,?,?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, id, boardId, name, position, statusCategory);
        return id;
    }

    private UUID insertTask(
            UUID columnId,
            int taskNumber,
            String title,
            String description,
            String priority,
            UUID assigneeId,
            Instant dueDate,
            Instant updatedAt,
            boolean archived,
            Instant archivedAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO tasks(id,column_id,title,description,position,priority,assignee_id,due_date,task_number,
                                  is_archived,archived_at,version,created_at,updated_at)
                VALUES (?,?,?,?,0,?,?,?,?,?,?,0,CURRENT_TIMESTAMP,?)
                """, id, columnId, title, description, priority, assigneeId,
                dueDate == null ? null : Timestamp.from(dueDate), taskNumber, archived,
                archivedAt == null ? null : Timestamp.from(archivedAt), Timestamp.from(updatedAt));
        return id;
    }

    private String bearer(UUID user) {
        return "Bearer " + tokens.generateAccessToken(user, user + "@devflow.test");
    }
}
