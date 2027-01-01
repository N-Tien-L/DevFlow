package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.board.internal.BoardRealtimeBroadcaster;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManagerFactory;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * T-065 H2 API integration tests covering task checklist CRUD, ordering, sanitization,
 * 50-item capacity cap, archived conflicts, cross-task isolation, membership checks,
 * rate limits, STOMP CARD_CHECKLIST_CHANGED, and N+1-free batch card progress loading.
 */
@SpringBootTest(properties = {
        "devflow.board.rate-limit.capacity=15",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
@AutoConfigureMockMvc
class TaskChecklistApiH2IntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private BoardApi boardApi;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private ObjectMapper json;
    @Autowired private MeterRegistry meters;
    @Autowired private EntityManagerFactory entityManagerFactory;
    @MockitoSpyBean private BoardRealtimeBroadcaster broadcaster;

    private UUID workspace;
    private UUID member;
    private UUID outsider;
    private UUID board;
    private UUID column;
    private UUID task;

    @BeforeEach
    void setUp() {
        clearInvocations(broadcaster);
        member = insertUser();
        outsider = insertUser();
        workspace = UUID.randomUUID();
        board = UUID.randomUUID();
        column = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, 'Checklist WS', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, workspace, "chk-" + workspace, member);
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, 'OWNER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), workspace, member);
        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, 'Checklist Board', false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, board, workspace);
        jdbc.update("""
                INSERT INTO columns(id, board_id, name, position, status_category, created_at, updated_at)
                VALUES (?, ?, 'To Do', 0, 'TODO', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, column, board);
        task = insertTask(column, "Checklist Card", 0);
    }

    @Test
    void createsTogglesEditsReordersAndDeletesItemsWithLiveProgressAndStompBroadcast() throws Exception {
        String auth = bearer(member);
        double createsBefore = checklistMetric("create", "success");
        double updatesBefore = checklistMetric("update", "success");
        double deletesBefore = checklistMetric("delete", "success");

        // Create three items (titles are kept as typed, apart from extra spaces).
        UUID first = createItem(auth, task, "  Draft   List<String> & R&D spec  ");
        UUID second = createItem(auth, task, "Implement API");
        UUID third = createItem(auth, task, "Write tests");

        mvc.perform(get("/api/v1/tasks/{taskId}/checklist-items", task).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].id").value(first.toString()))
                .andExpect(jsonPath("$[0].title").value("Draft List<String> & R&D spec"))
                .andExpect(jsonPath("$[0].completed").value(false))
                .andExpect(jsonPath("$[0].position").value(0))
                .andExpect(jsonPath("$[1].id").value(second.toString()))
                .andExpect(jsonPath("$[1].position").value(1))
                .andExpect(jsonPath("$[2].id").value(third.toString()))
                .andExpect(jsonPath("$[2].position").value(2));

        // Toggle completed + edit title + reorder third item to position 0.
        mvc.perform(patch("/api/v1/tasks/{taskId}/checklist-items/{itemId}", task, third)
                        .header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "title", "Write <i>comprehensive</i> tests",
                                "completed", true,
                                "position", 0))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Write <i>comprehensive</i> tests"))
                .andExpect(jsonPath("$.completed").value(true))
                .andExpect(jsonPath("$.position").value(0));

        // Verify contiguous reordered list.
        mvc.perform(get("/api/v1/tasks/{taskId}/checklist-items", task).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(third.toString()))
                .andExpect(jsonPath("$[0].position").value(0))
                .andExpect(jsonPath("$[1].id").value(first.toString()))
                .andExpect(jsonPath("$[1].position").value(1))
                .andExpect(jsonPath("$[2].id").value(second.toString()))
                .andExpect(jsonPath("$[2].position").value(2));

        // Verify progress counters on both task list and detail responses (1/3).
        mvc.perform(get("/api/v1/columns/{columnId}/tasks", column).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].checklistCompleted").value(1))
                .andExpect(jsonPath("$.items[0].checklistTotal").value(3));
        mvc.perform(get("/api/v1/tasks/{taskId}", task).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checklistCompleted").value(1))
                .andExpect(jsonPath("$.checklistTotal").value(3));

        // Delete middle item and verify remaining positions re-compact to 0, 1 and counts become 1/2.
        mvc.perform(delete("/api/v1/tasks/{taskId}/checklist-items/{itemId}", task, first)
                        .header("Authorization", auth))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/tasks/{taskId}/checklist-items", task).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(third.toString()))
                .andExpect(jsonPath("$[0].position").value(0))
                .andExpect(jsonPath("$[1].id").value(second.toString()))
                .andExpect(jsonPath("$[1].position").value(1));
        mvc.perform(get("/api/v1/tasks/{taskId}", task).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checklistCompleted").value(1))
                .andExpect(jsonPath("$.checklistTotal").value(2));

        // Verify STOMP CARD_CHECKLIST_CHANGED broadcast payload.
        verify(broadcaster, atLeastOnce()).broadcast(argThat(message ->
                message.type() == BoardMutationType.CARD_CHECKLIST_CHANGED
                        && board.equals(message.boardId())
                        && task.equals(message.data().taskId())
                        && column.equals(message.data().columnId())
                        && message.data().affectedColumnIds().equals(List.of(column))
                        && message.data().changedFields().equals(List.of("checklist"))
                        && message.data().refresh().containsAll(
                                List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL))));

        // Audit rows contain only field metadata, never checklist item text.
        List<String> auditFields = jdbc.queryForList(
                "SELECT changed_fields FROM board_audit_events WHERE resource_id = ?", String.class, task);
        assertThat(auditFields).isNotEmpty();
        assertThat(auditFields).allSatisfy(fields -> {
            assertThat(fields).contains("checklist");
            assertThat(fields).doesNotContain("Draft");
            assertThat(fields).doesNotContain("comprehensive");
        });

        assertThat(checklistMetric("create", "success")).isEqualTo(createsBefore + 3.0);
        assertThat(checklistMetric("update", "success")).isEqualTo(updatesBefore + 1.0);
        assertThat(checklistMetric("delete", "success")).isEqualTo(deletesBefore + 1.0);
    }

    @Test
    void rejectsInvalidInputsCrossTaskIdsCapacityCapAndArchivedStates() throws Exception {
        String auth = bearer(member);
        UUID otherTask = insertTask(column, "Other Card", 1);
        UUID otherItem = createItem(auth, otherTask, "Belongs elsewhere");

        // Blank, invisible-only, oversized titles.
        mvc.perform(post("/api/v1/tasks/{taskId}/checklist-items", task)
                        .header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", "   "))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(post("/api/v1/tasks/{taskId}/checklist-items", task)
                        .header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", "\u00A0\u200B"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CHECKLIST_TITLE_REQUIRED"));
        mvc.perform(post("/api/v1/tasks/{taskId}/checklist-items", task)
                        .header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", "x".repeat(256)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CHECKLIST_TITLE_TOO_LONG"));
        // Padded 255-char title succeeds once trimmed (consistent with PATCH & CreateTaskRequest).
        UUID maxLenItem = createItem(auth, task, "  " + "a".repeat(255) + "  ");
        mvc.perform(delete("/api/v1/tasks/{taskId}/checklist-items/{itemId}", task, maxLenItem)
                        .header("Authorization", auth))
                .andExpect(status().isNoContent());

        // Cross-task item ID returns generic 404 without modifying otherTask.
        mvc.perform(patch("/api/v1/tasks/{taskId}/checklist-items/{itemId}", task, otherItem)
                        .header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"completed\":true}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(delete("/api/v1/tasks/{taskId}/checklist-items/{itemId}", task, otherItem)
                        .header("Authorization", auth))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        assertThat(jdbc.queryForObject("SELECT is_completed FROM task_checklist_items WHERE id = ?",
                Boolean.class, otherItem)).isFalse();

        // Empty patch, unknown field, invalid position.
        UUID item = createItem(auth, task, "Valid item");
        mvc.perform(patch("/api/v1/tasks/{taskId}/checklist-items/{itemId}", task, item)
                        .header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EMPTY_PATCH"));
        mvc.perform(patch("/api/v1/tasks/{taskId}/checklist-items/{itemId}", task, item)
                        .header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rogue\":true}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNKNOWN_FIELDS"));
        mvc.perform(patch("/api/v1/tasks/{taskId}/checklist-items/{itemId}", task, item)
                        .header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"position\":5}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_POSITION"));

        // 50-item capacity cap: fill up to 50 via JDBC, then 51st fails with 409.
        for (int index = 1; index < 50; index++) {
            insertChecklistItem(task, "Seed " + index, false, index, member);
        }
        clearInvocations(broadcaster);
        mvc.perform(post("/api/v1/tasks/{taskId}/checklist-items", task)
                        .header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", "Item 51"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHECKLIST_LIMIT_REACHED"));
        verify(broadcaster, never()).broadcast(org.mockito.ArgumentMatchers.any());

        // Archived task rejects mutations (409 TASK_ARCHIVED) while still allowing reads.
        jdbc.update("UPDATE tasks SET is_archived = true, archived_at = CURRENT_TIMESTAMP WHERE id = ?", task);
        mvc.perform(get("/api/v1/tasks/{taskId}/checklist-items", task).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(50));
        mvc.perform(patch("/api/v1/tasks/{taskId}/checklist-items/{itemId}", task, item)
                        .header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"completed\":true}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_ARCHIVED"));

        // Archived board rejects mutations (409 BOARD_ARCHIVED).
        jdbc.update("UPDATE tasks SET is_archived = false, archived_at = NULL WHERE id = ?", task);
        jdbc.update("UPDATE boards SET is_archived = true WHERE id = ?", board);
        mvc.perform(delete("/api/v1/tasks/{taskId}/checklist-items/{itemId}", task, item)
                        .header("Authorization", auth))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOARD_ARCHIVED"));
    }

    @Test
    void blocksUnauthenticatedAndNonMemberCallersAndEnforcesMutationRateLimits() throws Exception {
        UUID item = insertChecklistItem(task, "Secret checklist step", false, 0, member);

        // Unauthenticated requests fail with 401.
        mvc.perform(get("/api/v1/tasks/{taskId}/checklist-items", task))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/tasks/{taskId}/checklist-items", task)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Nope\"}"))
                .andExpect(status().isUnauthorized());

        // Foreign workspace outsider receives generic 404 without leaking checklist content.
        String outsiderAuth = bearer(outsider);
        MvcResult outsiderRead = mvc.perform(get("/api/v1/tasks/{taskId}/checklist-items", task)
                        .header("Authorization", outsiderAuth))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"))
                .andReturn();
        assertThat(outsiderRead.getResponse().getContentAsString()).doesNotContain("Secret checklist step");

        mvc.perform(post("/api/v1/tasks/{taskId}/checklist-items", task)
                        .header("Authorization", outsiderAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Injected\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(patch("/api/v1/tasks/{taskId}/checklist-items/{itemId}", task, item)
                        .header("Authorization", outsiderAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"completed\":true}"))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/v1/tasks/{taskId}/checklist-items/{itemId}", task, item)
                        .header("Authorization", outsiderAuth))
                .andExpect(status().isNotFound());

        // Burst mutations exhaust the per-actor rate limit (15) and return 429 with Retry-After.
        UUID burstUser = insertUser();
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, 'MEMBER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), workspace, burstUser);
        String burstAuth = bearer(burstUser);
        for (int attempt = 0; attempt < 15; attempt++) {
            boolean nextCompleted = (attempt % 2) == 0;
            mvc.perform(patch("/api/v1/tasks/{taskId}/checklist-items/{itemId}", task, item)
                            .header("Authorization", burstAuth)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"completed\":" + nextCompleted + "}"))
                    .andExpect(status().isOk());
        }
        Boolean stateBeforeThrottle = jdbc.queryForObject(
                "SELECT is_completed FROM task_checklist_items WHERE id = ?", Boolean.class, item);
        mvc.perform(patch("/api/v1/tasks/{taskId}/checklist-items/{itemId}", task, item)
                        .header("Authorization", burstAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"completed\":" + (!Boolean.TRUE.equals(stateBeforeThrottle)) + "}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));
        assertThat(jdbc.queryForObject("SELECT is_completed FROM task_checklist_items WHERE id = ?",
                Boolean.class, item)).isEqualTo(stateBeforeThrottle);
    }

    @Test
    void loadsChecklistProgressInBatchWithoutNPlusOneQueries() throws Exception {
        String auth = bearer(member);
        insertChecklistItem(task, "A", true, 0, member);
        insertChecklistItem(task, "B", false, 1, member);

        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);

        // Warm up once, then measure statement count for 1 task.
        mvc.perform(get("/api/v1/columns/{columnId}/tasks", column).header("Authorization", auth))
                .andExpect(status().isOk());

        stats.clear();
        mvc.perform(get("/api/v1/columns/{columnId}/tasks", column).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].checklistCompleted").value(1))
                .andExpect(jsonPath("$.items[0].checklistTotal").value(2));
        long queriesForOneTask = stats.getPrepareStatementCount();

        // Add 9 more tasks with varied checklist counts (including 0 items).
        for (int index = 1; index <= 9; index++) {
            UUID extraTask = insertTask(column, "Batch task " + index, index);
            if (index % 2 == 0) {
                insertChecklistItem(extraTask, "Step 1", true, 0, member);
                insertChecklistItem(extraTask, "Step 2", true, 1, member);
                insertChecklistItem(extraTask, "Step 3", false, 2, member);
            }
        }

        stats.clear();
        MvcResult pageResult = mvc.perform(get("/api/v1/columns/{columnId}/tasks", column)
                        .header("Authorization", auth)
                        .param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(10))
                .andReturn();
        long queriesForTenTasks = stats.getPrepareStatementCount();

        // Batch query count must remain constant (zero N+1 scaling with task count).
        assertThat(queriesForTenTasks).isEqualTo(queriesForOneTask);

        JsonNode items = json.readTree(pageResult.getResponse().getContentAsString()).get("items");
        assertThat(items.get(0).get("checklistCompleted").asInt()).isEqualTo(1);
        assertThat(items.get(0).get("checklistTotal").asInt()).isEqualTo(2);
        // Odd-indexed task (no checklist items) defaults cleanly to 0/0.
        assertThat(items.get(1).get("checklistCompleted").asInt()).isZero();
        assertThat(items.get(1).get("checklistTotal").asInt()).isZero();
        // Even-indexed task has 2/3.
        assertThat(items.get(2).get("checklistCompleted").asInt()).isEqualTo(2);
        assertThat(items.get(2).get("checklistTotal").asInt()).isEqualTo(3);
    }

    @Test
    void boardApiChecklistItemsKeepDisplayOrderAndTickedStateAndHideForeignWorkspaces() {
        insertChecklistItem(task, "Third done", true, 2, member);
        insertChecklistItem(task, "Second open", false, 1, member);
        insertChecklistItem(task, "First done", true, 0, member);

        assertThat(boardApi.findTaskChecklistItems(workspace, task)).containsExactly(
                new TaskChecklistItem("First done", true),
                new TaskChecklistItem("Second open", false),
                new TaskChecklistItem("Third done", true));
        assertThat(boardApi.findTaskChecklistItems(UUID.randomUUID(), task)).isEmpty();
        assertThat(boardApi.findTaskChecklistItems(workspace, UUID.randomUUID())).isEmpty();
    }

    private UUID createItem(String auth, UUID targetTask, String title) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/tasks/{taskId}/checklist-items", targetTask)
                        .header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", title))))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andReturn();
        return UUID.fromString(json.readTree(result.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID insertUser() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, token_version, created_at, updated_at)
                VALUES (?, ?, 'hash', 'Test User', 'ACTIVE', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, "t065-" + id + "@devflow.test");
        return id;
    }

    private UUID insertTask(UUID colId, String title, int position) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO tasks(id, column_id, title, position, priority, version, is_archived, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'MEDIUM', 0, false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, colId, title, position);
        return id;
    }

    private UUID insertChecklistItem(UUID targetTask, String title, boolean completed, int position, UUID createdBy) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO task_checklist_items(id, task_id, title, is_completed, position, created_by, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, targetTask, title, completed, position, createdBy);
        return id;
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, "t065-" + userId + "@devflow.test");
    }

    private double checklistMetric(String action, String outcome) {
        var counter = meters.find("devflow.board.checklist.mutations")
                .tag("action", action)
                .tag("outcome", outcome)
                .counter();
        return counter == null ? 0.0 : counter.count();
    }
}
