package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.common.event.DeletedUser;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-052 integration test validating Board Progress Dashboard and Board/Task Activity History APIs
 * on PostgreSQL 17 + Flyway V1..V24 with anti-IDOR, validation, privacy, GDPR, and metrics assertions.
 */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "devflow.gitci.outbox.worker-enabled=false",
        "devflow.gitci.ci.fetch-enabled=false",
        "devflow.gitci.ci.publish-enabled=false",
        "devflow.board.analytics.rate-limit.capacity=200"
})
class BoardAnalyticsApiIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_t052")
            .withUsername("devflow")
            .withPassword("devflow_t052_test");

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private MeterRegistry metrics;

    private UUID memberA;
    private UUID outsiderB;
    private UUID wsA;
    private UUID boardId;
    private UUID todoCol;
    private UUID inProgCol;
    private UUID inReviewCol;
    private UUID doneCol;

    @BeforeEach
    void setup() throws Exception {
        jdbc.update("DELETE FROM board_audit_events");
        jdbc.update("DELETE FROM task_comments");
        jdbc.update("DELETE FROM tasks");
        jdbc.update("DELETE FROM columns");
        jdbc.update("DELETE FROM boards");
        jdbc.update("DELETE FROM workspace_members");
        jdbc.update("DELETE FROM workspaces");
        jdbc.update("DELETE FROM users");

        memberA = insertUser("member-a");
        outsiderB = insertUser("outsider-b");
        wsA = insertWorkspace(memberA, "Analytics WS");
        addMember(wsA, memberA, "OWNER");

        boardId = createBoard(wsA, "Sprint Analytics Board", memberA);
        todoCol = createColumn(boardId, "To Do", "TODO", memberA);
        inProgCol = createColumn(boardId, "In Progress", "IN_PROGRESS", memberA);
        inReviewCol = createColumn(boardId, "In Review", "IN_REVIEW", memberA);
        doneCol = createColumn(boardId, "Done", "DONE", memberA);
    }

    @Test
    void rejectsUnauthenticatedInvalidParametersAndForeignTenantAccess() throws Exception {
        mvc.perform(get("/api/v1/boards/{boardId}/progress", boardId))
                .andExpect(status().isUnauthorized());

        mvc.perform(get("/api/v1/boards/{boardId}/progress", boardId)
                        .param("days", "3")
                        .header("Authorization", bearer(memberA)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_WINDOW_DAYS"));

        mvc.perform(get("/api/v1/boards/{boardId}/activity", boardId)
                        .param("size", "51")
                        .header("Authorization", bearer(memberA)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PAGE"));

        // Anti-IDOR: outsider receives 404 (never reveals board/task existence).
        UUID taskId = createTask(todoCol, "Private Task", "HIGH", memberA, null, memberA);
        mvc.perform(get("/api/v1/boards/{boardId}/progress", boardId)
                        .header("Authorization", bearer(outsiderB)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(get("/api/v1/boards/{boardId}/activity", boardId)
                        .header("Authorization", bearer(outsiderB)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/tasks/{taskId}/activity", taskId)
                        .header("Authorization", bearer(outsiderB)))
                .andExpect(status().isNotFound());
    }

    @Test
    void returnsAccurateProgressMetricsPrioritiesOverdueAndDailySeries() throws Exception {
        // Empty board edge case (0 columns)
        UUID emptyBoardId = createBoard(wsA, "Empty Board", memberA);
        mvc.perform(get("/api/v1/boards/{boardId}/progress", emptyBoardId)
                        .param("days", "7")
                        .header("Authorization", bearer(memberA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalTasks").value(0))
                .andExpect(jsonPath("$.completionRatePercent").value(0))
                .andExpect(jsonPath("$.columns.length()").value(0))
                .andExpect(jsonPath("$.priorities.length()").value(4))
                .andExpect(jsonPath("$.dailySeries.length()").value(7));

        Instant yesterday = Instant.now().minus(1, ChronoUnit.DAYS);
        Instant nextWeek = Instant.now().plus(7, ChronoUnit.DAYS);

        // Task 1: URGENT, overdue, unassigned, stays in TODO
        createTask(todoCol, "Overdue Urgent Bug", "URGENT", null, yesterday, memberA);
        // Task 2: HIGH, assigned, moved manually TODO -> IN_PROGRESS -> DONE (even with past due date, DONE is NOT overdue)
        UUID t2 = createTask(todoCol, "Completed Feature", "HIGH", memberA, yesterday, memberA);
        moveTask(t2, inProgCol, memberA);
        moveTask(t2, doneCol, memberA);
        // Task 3: MEDIUM, assigned, in IN_PROGRESS (simulated GIT auto move in audit)
        UUID t3 = createTask(todoCol, "Git Moved Task", "MEDIUM", memberA, nextWeek, memberA);
        moveTask(t3, inProgCol, memberA);
        jdbc.update("""
                INSERT INTO board_audit_events(actor_id, action, resource_type, resource_id, workspace_id,
                    correlation_id, changed_fields, source_column_id, destination_column_id, cause, source_event_id)
                VALUES (NULL, 'MOVE', 'TASK', ?, ?, ?, '["columnId","position"]', ?, ?, 'GIT', ?)
                """, t3, wsA, UUID.randomUUID(), inProgCol, inReviewCol, UUID.randomUUID());
        // Task 4: LOW, created directly inside DONE column (must count as done & completed today)
        createTask(doneCol, "Direct Done Chore", "LOW", memberA, null, memberA);

        double progressBefore = metrics.counter("devflow.board.analytics.requests",
                "endpoint", "progress", "outcome", "success").count();

        String todayStr = LocalDate.now(ZoneOffset.UTC).toString();
        mvc.perform(get("/api/v1/boards/{boardId}/progress", boardId)
                        .param("days", "14")
                        .header("Authorization", bearer(memberA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.boardId").value(boardId.toString()))
                .andExpect(jsonPath("$.workspaceId").value(wsA.toString()))
                .andExpect(jsonPath("$.windowDays").value(14))
                .andExpect(jsonPath("$.totalTasks").value(4))
                .andExpect(jsonPath("$.doneTasks").value(2))
                .andExpect(jsonPath("$.pendingTasks").value(2))
                .andExpect(jsonPath("$.todoTasks").value(1))
                .andExpect(jsonPath("$.inProgressTasks").value(1))
                .andExpect(jsonPath("$.inReviewTasks").value(0))
                .andExpect(jsonPath("$.overdueTasks").value(1))
                .andExpect(jsonPath("$.unassignedTasks").value(1))
                .andExpect(jsonPath("$.completionRatePercent").value(50))
                .andExpect(jsonPath("$.columns.length()").value(4))
                .andExpect(jsonPath("$.priorities[0].priority").value("URGENT"))
                .andExpect(jsonPath("$.priorities[0].pendingCount").value(1))
                .andExpect(jsonPath("$.priorities[1].priority").value("HIGH"))
                .andExpect(jsonPath("$.priorities[1].doneCount").value(1))
                .andExpect(jsonPath("$.dailySeries.length()").value(14))
                .andExpect(jsonPath("$.dailySeries[13].date").value(todayStr))
                .andExpect(jsonPath("$.dailySeries[13].createdCount").value(4))
                .andExpect(jsonPath("$.dailySeries[13].completedCount").value(2))
                .andExpect(jsonPath("$.dailySeries[13].gitAutoMovesCount").value(1));

        assertThat(metrics.counter("devflow.board.analytics.requests",
                "endpoint", "progress", "outcome", "success").count())
                .isEqualTo(progressBefore + 1);
    }

    @Test
    void returnsPaginatedPrivacySafeBoardAndTaskActivityIncludingGitAndDeletedUsers() throws Exception {
        UUID taskId = createTask(todoCol, "Audited Task", "MEDIUM", memberA, null, memberA);

        // Edit title via PUT with If-Match ETag
        MvcResult fetched = mvc.perform(get("/api/v1/tasks/{taskId}", taskId)
                        .header("Authorization", bearer(memberA)))
                .andExpect(status().isOk())
                .andReturn();
        String etag = fetched.getResponse().getHeader("ETag");
        mvc.perform(put("/api/v1/tasks/{taskId}", taskId)
                        .header("Authorization", bearer(memberA))
                        .header("If-Match", etag)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "title", "Audited Task Renamed",
                                "description", "Updated body",
                                "priority", "HIGH",
                                "assigneeId", memberA.toString()))))
                .andExpect(status().isOk());

        // Move task manually TODO -> IN_PROGRESS
        moveTask(taskId, inProgCol, memberA);

        // Simulate a GIT automated move audit event (newer timestamp) and a GDPR anonymized actor event
        Instant future1 = Instant.now().plusSeconds(5);
        jdbc.update("""
                INSERT INTO board_audit_events(actor_id, action, resource_type, resource_id, workspace_id,
                    correlation_id, client_ip, changed_fields, source_column_id, destination_column_id,
                    cause, source_event_id, created_at, updated_at)
                VALUES (NULL, 'MOVE', 'TASK', ?, ?, ?, NULL, '["columnId","position"]', ?, ?, 'GIT', ?, ?, ?)
                """, taskId, wsA, UUID.randomUUID(), inProgCol, inReviewCol, UUID.randomUUID(),
                Timestamp.from(future1), Timestamp.from(future1));

        Instant future2 = Instant.now().plusSeconds(10);
        jdbc.update("""
                INSERT INTO board_audit_events(actor_id, action, resource_type, resource_id, workspace_id,
                    correlation_id, client_ip, changed_fields, cause, created_at, updated_at)
                VALUES (?, 'UPDATE', 'TASK', ?, ?, ?, '192.0.2.99', '["comments"]', 'MANUAL', ?, ?)
                """, DeletedUser.ID, taskId, wsA, UUID.randomUUID(),
                Timestamp.from(future2), Timestamp.from(future2));

        // Task Activity page 0 (size 2): newest first -> DeletedUser UPDATE, then GIT MOVE
        MvcResult taskActRes = mvc.perform(get("/api/v1/tasks/{taskId}/activity", taskId)
                        .param("page", "0")
                        .param("size", "2")
                        .header("Authorization", bearer(memberA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(5))
                .andExpect(jsonPath("$.totalPages").value(3))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].action").value("UPDATE"))
                .andExpect(jsonPath("$.items[0].actorId").value(DeletedUser.ID.toString()))
                .andExpect(jsonPath("$.items[0].changedFields[0]").value("comments"))
                .andExpect(jsonPath("$.items[1].action").value("MOVE"))
                .andExpect(jsonPath("$.items[1].cause").value("GIT"))
                .andExpect(jsonPath("$.items[1].actorId").doesNotExist())
                .andExpect(jsonPath("$.items[1].sourceColumnName").value("In Progress"))
                .andExpect(jsonPath("$.items[1].destinationColumnName").value("In Review"))
                .andExpect(jsonPath("$.items[1].resourceLabel").value("T-001 · Audited Task Renamed"))
                .andReturn();

        // Privacy guarantee: NEVER leak client_ip or correlation_id
        String taskBody = taskActRes.getResponse().getContentAsString();
        assertThat(taskBody).doesNotContain("clientIp", "client_ip", "correlationId", "correlation_id", "192.0.2.99");

        // Board Activity includes board creation, 4 columns, and all 5 task events = 10 total
        MvcResult boardActRes = mvc.perform(get("/api/v1/boards/{boardId}/activity", boardId)
                        .param("page", "0")
                        .param("size", "20")
                        .header("Authorization", bearer(memberA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(10))
                .andExpect(jsonPath("$.items[0].resourceType").value("TASK"))
                .andReturn();
        assertThat(boardActRes.getResponse().getContentAsString())
                .doesNotContain("clientIp", "client_ip", "correlationId", "correlation_id", "192.0.2.99");
    }

    private UUID insertUser(String prefix) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name, status) VALUES (?, ?, 'hash', ?, 'ACTIVE')",
                id, prefix + "-" + id + "@devflow.test", "User " + prefix);
        return id;
    }

    private UUID insertWorkspace(UUID ownerId, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces(id, name, slug, owner_id) VALUES (?, ?, ?, ?)",
                id, name, "ws-" + id, ownerId);
        return id;
    }

    private void addMember(UUID wsId, UUID userId, String role) {
        jdbc.update("INSERT INTO workspace_members(workspace_id, user_id, role) VALUES (?, ?, ?)", wsId, userId, role);
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, userId + "@devflow.test", 0);
    }

    private UUID createBoard(UUID wsId, String name, UUID actor) throws Exception {
        MvcResult res = mvc.perform(post("/api/v1/boards")
                        .header("Authorization", bearer(actor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("workspaceId", wsId, "name", name))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(json.readTree(res.getResponse().getContentAsString()).path("id").asText());
    }

    private UUID createColumn(UUID bId, String name, String category, UUID actor) throws Exception {
        MvcResult res = mvc.perform(post("/api/v1/boards/{boardId}/columns", bId)
                        .header("Authorization", bearer(actor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", name, "statusCategory", category))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(json.readTree(res.getResponse().getContentAsString()).path("id").asText());
    }

    private UUID createTask(UUID colId, String title, String priority, UUID assignee, Instant dueDate, UUID actor)
            throws Exception {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("title", title);
        body.put("priority", priority);
        if (assignee != null) body.put("assigneeId", assignee.toString());
        if (dueDate != null) body.put("dueDate", dueDate.toString());
        MvcResult res = mvc.perform(post("/api/v1/columns/{columnId}/tasks", colId)
                        .header("Authorization", bearer(actor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode root = json.readTree(res.getResponse().getContentAsString());
        return UUID.fromString(root.path("id").asText());
    }

    private void moveTask(UUID taskId, UUID destColId, UUID actor) throws Exception {
        mvc.perform(patch("/api/v1/tasks/{taskId}/move", taskId)
                        .header("Authorization", bearer(actor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("columnId", destColId, "position", 0))))
                .andExpect(status().isOk());
    }
}
