package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.common.event.TaskAssignedEvent;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * H2 API integration tests for Multiple Assignees contract:
 * create/update/list, dedupe, max 10 limit, outsider rejection, archived board 409,
 * backward compat assigneeId + precedence, optimistic lock version bump on secondary change,
 * My Tasks, Workload report per-member counts, CSV/PDF export, bulk assign, and assignment events.
 */
@SpringBootTest(properties = {
        "devflow.board.rate-limit.capacity=100"
})
@AutoConfigureMockMvc
@Import(TaskMultiAssigneeApiH2IntegrationTest.EventCaptureConfig.class)
class TaskMultiAssigneeApiH2IntegrationTest {

    @TestConfiguration
    static class EventCaptureConfig {
        @Bean
        AssignmentEventCollector multiAssigneeEventCollector() {
            return new AssignmentEventCollector();
        }
    }

    static class AssignmentEventCollector {
        private final List<TaskAssignedEvent> events = new CopyOnWriteArrayList<>();

        @EventListener
        public void onAssigned(TaskAssignedEvent event) {
            events.add(event);
        }

        void clear() {
            events.clear();
        }

        List<TaskAssignedEvent> events() {
            return List.copyOf(events);
        }
    }

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private ObjectMapper json;
    @Autowired private AssignmentEventCollector assignedEvents;

    private UUID workspaceId;
    private UUID boardId;
    private UUID todoColumnId;
    private UUID ownerId;
    private UUID memberA;
    private UUID memberB;
    private UUID outsiderId;

    @BeforeEach
    void setUp() {
        assignedEvents.clear();
        ownerId = insertUser("Owner One");
        memberA = insertUser("Alice Nguyen");
        memberB = insertUser("Bob Tran");
        outsiderId = insertUser("Outsider User");
        workspaceId = UUID.randomUUID();
        boardId = UUID.randomUUID();
        todoColumnId = UUID.randomUUID();

        Instant now = Instant.now();
        jdbc.update("""
                INSERT INTO workspaces (id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, workspaceId, "Multi Assignee WS", "ma-" + workspaceId.toString().substring(0, 8),
                ownerId, Timestamp.from(now), Timestamp.from(now));
        addMember(workspaceId, ownerId, "OWNER");
        addMember(workspaceId, memberA, "MEMBER");
        addMember(workspaceId, memberB, "MEMBER");

        jdbc.update("""
                INSERT INTO boards (id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, ?, false, ?, ?)
                """, boardId, workspaceId, "Delivery Board", Timestamp.from(now), Timestamp.from(now));
        jdbc.update("""
                INSERT INTO columns (id, board_id, name, position, status_category, created_at, updated_at)
                VALUES (?, ?, ?, 0, 'TODO', ?, ?)
                """, todoColumnId, boardId, "To Do", Timestamp.from(now), Timestamp.from(now));
    }

    @Test
    void createAndUpdateTask_supportsMultiEmptyDedupePrecedenceAndOptimisticLocking() throws Exception {
        // 1. Create with duplicate assigneeIds -> deduped, order preserved, primary = first
        MvcResult createResult = mvc.perform(post("/api/v1/columns/{columnId}/tasks", todoColumnId)
                        .header("Authorization", bearer(ownerId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "title", "Build multi-assignee",
                                "priority", "HIGH",
                                "assigneeId", ownerId.toString(),
                                "assigneeIds", List.of(memberA.toString(), memberA.toString(), memberB.toString())))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.assigneeId").value(memberA.toString()))
                .andExpect(jsonPath("$.assigneeIds[0]").value(memberA.toString()))
                .andExpect(jsonPath("$.assigneeIds[1]").value(memberB.toString()))
                .andExpect(jsonPath("$.assigneeIds.length()").value(2))
                .andReturn();

        JsonNode created = json.readTree(createResult.getResponse().getContentAsString());
        UUID taskId = UUID.fromString(created.get("id").asText());
        long v0 = created.get("version").asLong();

        // List tasks returns assigneeIds and primary assigneeId
        mvc.perform(get("/api/v1/columns/{columnId}/tasks", todoColumnId)
                        .header("Authorization", bearer(ownerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].assigneeId").value(memberA.toString()))
                .andExpect(jsonPath("$.items[0].assigneeIds.length()").value(2));

        // 2. Update: keep primary memberA, remove memberB, add ownerId -> version bumps even though assigneeId[0] unchanged!
        assignedEvents.clear();
        MvcResult updateResult = mvc.perform(put("/api/v1/tasks/{taskId}", taskId)
                        .header("Authorization", bearer(memberB))
                        .header("If-Match", etag(taskId, v0))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "title", "Build multi-assignee",
                                "priority", "HIGH",
                                "assigneeIds", List.of(memberA.toString(), ownerId.toString())))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assigneeId").value(memberA.toString()))
                .andExpect(jsonPath("$.assigneeIds[0]").value(memberA.toString()))
                .andExpect(jsonPath("$.assigneeIds[1]").value(ownerId.toString()))
                .andReturn();

        long v1 = json.readTree(updateResult.getResponse().getContentAsString()).get("version").asLong();
        assertThat(v1).isGreaterThan(v0);
        // Only newly added assignee (ownerId) receives TaskAssignedEvent, NOT existing memberA
        assertThat(assignedEvents.events())
                .extracting(TaskAssignedEvent::assigneeId)
                .containsExactly(ownerId);

        // 3. Stale If-Match returns 412 TASK_CHANGED
        mvc.perform(put("/api/v1/tasks/{taskId}", taskId)
                        .header("Authorization", bearer(ownerId))
                        .header("If-Match", etag(taskId, v0))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "title", "Build multi-assignee",
                                "priority", "HIGH",
                                "assigneeIds", List.of()))))
                .andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.code").value("TASK_CHANGED"));

        // 4. Backward compat: sending only legacy assigneeId replaces assignees with [memberB]
        MvcResult legacyUpdate = mvc.perform(put("/api/v1/tasks/{taskId}", taskId)
                        .header("Authorization", bearer(ownerId))
                        .header("If-Match", etag(taskId, v1))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "title", "Build multi-assignee",
                                "priority", "HIGH",
                                "assigneeId", memberB.toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assigneeId").value(memberB.toString()))
                .andExpect(jsonPath("$.assigneeIds.length()").value(1))
                .andExpect(jsonPath("$.assigneeIds[0]").value(memberB.toString()))
                .andReturn();

        long v2 = json.readTree(legacyUpdate.getResponse().getContentAsString()).get("version").asLong();

        // 5. Clearing assignees with empty array [] sets assigneeId = null
        mvc.perform(put("/api/v1/tasks/{taskId}", taskId)
                        .header("Authorization", bearer(ownerId))
                        .header("If-Match", etag(taskId, v2))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "title", "Build multi-assignee",
                                "priority", "HIGH",
                                "assigneeIds", List.of()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assigneeId").doesNotExist())
                .andExpect(jsonPath("$.assigneeIds.length()").value(0));
    }

    @Test
    void enforcesMaxTenLimitOutsiderCheckAndArchivedBoardRejection() throws Exception {
        List<String> tenMembers = new ArrayList<>();
        tenMembers.add(ownerId.toString());
        tenMembers.add(memberA.toString());
        tenMembers.add(memberB.toString());
        for (int i = 0; i < 7; i++) {
            UUID extra = insertUser("Member " + i);
            addMember(workspaceId, extra, "MEMBER");
            tenMembers.add(extra.toString());
        }

        // 10 members succeeds
        mvc.perform(post("/api/v1/columns/{columnId}/tasks", todoColumnId)
                        .header("Authorization", bearer(ownerId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "title", "Ten assignees ok",
                                "priority", "MEDIUM",
                                "assigneeIds", tenMembers))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.assigneeIds.length()").value(10));

        // 11 members fails with 400 ASSIGNEE_LIMIT_EXCEEDED
        UUID eleventh = insertUser("Member 11");
        addMember(workspaceId, eleventh, "MEMBER");
        List<String> elevenMembers = new ArrayList<>(tenMembers);
        elevenMembers.add(eleventh.toString());

        mvc.perform(post("/api/v1/columns/{columnId}/tasks", todoColumnId)
                        .header("Authorization", bearer(ownerId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "title", "Eleven assignees rejected",
                                "priority", "MEDIUM",
                                "assigneeIds", elevenMembers))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ASSIGNEE_LIMIT_EXCEEDED"));

        // Outsider fails with 400 INVALID_ASSIGNEE
        mvc.perform(post("/api/v1/columns/{columnId}/tasks", todoColumnId)
                        .header("Authorization", bearer(ownerId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "title", "Outsider rejected",
                                "priority", "MEDIUM",
                                "assigneeIds", List.of(memberA.toString(), outsiderId.toString())))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ASSIGNEE"));

        // Archived board returns 409 BOARD_ARCHIVED
        jdbc.update("UPDATE boards SET is_archived = true WHERE id = ?", boardId);
        mvc.perform(post("/api/v1/columns/{columnId}/tasks", todoColumnId)
                        .header("Authorization", bearer(ownerId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "title", "Archived board rejected",
                                "priority", "MEDIUM",
                                "assigneeIds", List.of(memberA.toString())))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOARD_ARCHIVED"));
    }

    @Test
    void myTasksWorkloadReportsExportAndBulkAssignSupportMultipleAssignees() throws Exception {
        // Create task assigned to both memberA and memberB with 5 story points
        MvcResult createResult = mvc.perform(post("/api/v1/columns/{columnId}/tasks", todoColumnId)
                        .header("Authorization", bearer(ownerId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "title", "Shared delivery task",
                                "priority", "HIGH",
                                "storyPoints", 5,
                                "assigneeIds", List.of(memberA.toString(), memberB.toString())))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID taskId = UUID.fromString(json.readTree(createResult.getResponse().getContentAsString()).get("id").asText());

        // My Tasks returns the task for secondary assignee memberB
        mvc.perform(get("/api/v1/tasks/me")
                        .header("Authorization", bearer(memberB)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].taskId").value(taskId.toString()));

        // Workload report counts the task for BOTH memberA and memberB while totalActiveTasks stays 1
        mvc.perform(get("/api/v1/boards/{boardId}/reports/workload", boardId)
                        .header("Authorization", bearer(ownerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalActiveTasks").value(1))
                .andExpect(jsonPath("$.totalActiveStoryPoints").value(5))
                .andExpect(jsonPath("$.unassignedTaskCount").value(0))
                .andExpect(jsonPath("$.members.length()").value(2))
                .andExpect(jsonPath("$.members[0].taskCount").value(1))
                .andExpect(jsonPath("$.members[1].taskCount").value(1));

        // CSV export joins assignee names with ", "
        MvcResult csvResult = mvc.perform(get("/api/v1/boards/{boardId}/export/csv", boardId)
                        .header("Authorization", bearer(ownerId)))
                .andExpect(status().isOk())
                .andReturn();
        String csvBody = new String(csvResult.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(csvBody).contains("Alice Nguyen, Bob Tran");

        // PDF export succeeds with multi-assignees
        MvcResult pdfResult = mvc.perform(get("/api/v1/boards/{boardId}/export/pdf", boardId)
                        .header("Authorization", bearer(ownerId)))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(pdfResult.getResponse().getContentAsByteArray()).startsWith("%PDF".getBytes(StandardCharsets.US_ASCII));

        // Bulk assign replaces assignees with [ownerId, memberB] and only notifies newly added ownerId
        assignedEvents.clear();
        mvc.perform(post("/api/v1/boards/{boardId}/bulk-actions", boardId)
                        .header("Authorization", bearer(memberA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "action", "ASSIGN",
                                "taskIds", List.of(taskId.toString()),
                                "assigneeIds", List.of(ownerId.toString(), memberB.toString())))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.succeededCount").value(1));

        mvc.perform(get("/api/v1/tasks/{taskId}", taskId)
                        .header("Authorization", bearer(ownerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assigneeId").value(ownerId.toString()))
                .andExpect(jsonPath("$.assigneeIds[0]").value(ownerId.toString()))
                .andExpect(jsonPath("$.assigneeIds[1]").value(memberB.toString()));

        assertThat(assignedEvents.events())
                .extracting(TaskAssignedEvent::assigneeId)
                .containsExactly(ownerId);
    }

    private UUID insertUser(String fullName) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, token_version, created_at, updated_at)
                VALUES (?, ?, 'hash', ?, 'ACTIVE', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, "u-" + id.toString().substring(0, 8) + "@devflow.local", fullName);
        return id;
    }

    private void addMember(UUID wsId, UUID userId, String role) {
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), wsId, userId, role);
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, "u-" + userId.toString().substring(0, 8) + "@devflow.local", 0);
    }

    private static String etag(UUID taskId, long version) {
        return "\"task-" + taskId + "-v" + version + "\"";
    }
}
