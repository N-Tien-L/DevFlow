package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.board.internal.BoardRecurringTaskScheduler;
import io.devflow.board.internal.BoardTaskTemplateService;
import io.devflow.common.event.TaskAssignedEvent;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * T-075 H2 API integration tests covering automation rules CRUD & execution across triggers/actions,
 * non-fatal failing actions, built-in Bug/Feature & custom task templates, atomic from-template task
 * instantiation, recurring schedules CRUD, archived board handling, caps, and payload limits.
 */
@SpringBootTest(properties = {
        "devflow.board.rate-limit.capacity=1000",
        "devflow.board.tasks.max-per-column=5",
        "devflow.board.automation.max-depth=3",
        "devflow.board.recurring.enabled=false"
})
@AutoConfigureMockMvc
@RecordApplicationEvents
class BoardAutomationAndTemplatesApiH2IntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private ObjectMapper json;
    @Autowired private MeterRegistry meters;
    @Autowired private BoardRecurringTaskScheduler recurringScheduler;
    @Autowired private ApplicationEvents applicationEvents;

    private UUID workspaceId;
    private UUID foreignWorkspaceId;
    private UUID ownerId;
    private UUID adminId;
    private UUID memberId;
    private UUID outsiderId;
    private UUID boardId;
    private UUID foreignBoardId;
    private UUID todoCol;
    private UUID inProgressCol;
    private UUID inReviewCol;
    private UUID doneCol;
    private UUID foreignCol;
    private UUID labelId;
    private UUID foreignLabelId;

    @BeforeEach
    void setUp() {
        ownerId = insertUser("owner");
        adminId = insertUser("admin");
        memberId = insertUser("member");
        outsiderId = insertUser("outsider");

        workspaceId = insertWorkspace(ownerId, "Auto WS");
        insertMember(workspaceId, ownerId, "OWNER");
        insertMember(workspaceId, adminId, "ADMIN");
        insertMember(workspaceId, memberId, "MEMBER");

        foreignWorkspaceId = insertWorkspace(outsiderId, "Foreign WS");
        insertMember(foreignWorkspaceId, outsiderId, "OWNER");

        boardId = insertBoard(workspaceId, "Automation Board", false);
        todoCol = insertColumn(boardId, "To Do", 0, "TODO");
        inProgressCol = insertColumn(boardId, "In Progress", 1, "IN_PROGRESS");
        inReviewCol = insertColumn(boardId, "In Review", 2, "IN_REVIEW");
        doneCol = insertColumn(boardId, "Done", 3, "DONE");
        labelId = insertLabel(boardId, "needs-triage", "#4F46E5");

        foreignBoardId = insertBoard(foreignWorkspaceId, "Foreign Board", false);
        foreignCol = insertColumn(foreignBoardId, "Foreign To Do", 0, "TODO");
        foreignLabelId = insertLabel(foreignBoardId, "foreign-label", "#DC2626");
    }

    @Test
    void enforcesAdminGovernanceValidationCapsAndSanitizationOnAutomationRules() throws Exception {
        // MEMBER cannot create rule -> 403 AUTOMATION_FORBIDDEN
        mvc.perform(post("/api/v1/boards/{boardId}/automation-rules", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "Member attempt",
                                "triggerType", "TASK_CREATED",
                                "actionType", "SET_PRIORITY",
                                "actionConfig", Map.of("priority", "HIGH")))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTOMATION_FORBIDDEN"));

        // Outsider gets generic 404 on both GET and POST
        mvc.perform(get("/api/v1/boards/{boardId}/automation-rules", boardId)
                        .header("Authorization", bearer(outsiderId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(post("/api/v1/boards/{boardId}/automation-rules", boardId)
                        .header("Authorization", bearer(outsiderId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "Outsider",
                                "triggerType", "TASK_CREATED",
                                "actionType", "SET_PRIORITY",
                                "actionConfig", Map.of("priority", "HIGH")))))
                .andExpect(status().isNotFound());

        // Invalid targets: foreign column, foreign label, non-member assignee -> 400
        mvc.perform(post("/api/v1/boards/{boardId}/automation-rules", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "Bad Col",
                                "triggerType", "TASK_MOVED_TO_COLUMN",
                                "triggerConfig", Map.of("columnId", foreignCol),
                                "actionType", "SET_PRIORITY",
                                "actionConfig", Map.of("priority", "HIGH")))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TRIGGER_CONFIG"));

        mvc.perform(post("/api/v1/boards/{boardId}/automation-rules", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "Bad Label",
                                "triggerType", "TASK_CREATED",
                                "actionType", "ADD_LABEL",
                                "actionConfig", Map.of("labelId", foreignLabelId)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ACTION_CONFIG"));

        mvc.perform(post("/api/v1/boards/{boardId}/automation-rules", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "Bad Assignee",
                                "triggerType", "TASK_CREATED",
                                "actionType", "ASSIGN_USER",
                                "actionConfig", Map.of("assigneeId", outsiderId)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ACTION_CONFIG"));

        // Markup is plain text: stored as typed and escaped by whoever renders it
        MvcResult created = mvc.perform(post("/api/v1/boards/{boardId}/automation-rules", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "  <b>Auto</b> <script>alert(1)</script> Comment ",
                                "triggerType", "TASK_CREATED",
                                "actionType", "ADD_COMMENT",
                                "actionConfig", Map.of("content", "<img src=x onerror=alert(1)>Welcome team!")))))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.name").value("<b>Auto</b> <script>alert(1)</script> Comment"))
                .andExpect(jsonPath("$.actionConfig.content").value("<img src=x onerror=alert(1)>Welcome team!"))
                .andReturn();
        UUID ruleId = UUID.fromString(json.readTree(created.getResponse().getContentAsString()).path("id").asText());

        // MEMBER can list rules & executions
        mvc.perform(get("/api/v1/boards/{boardId}/automation-rules", boardId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));

        // Admin updates & toggles rule, then deletes it
        mvc.perform(patch("/api/v1/boards/{boardId}/automation-rules/{ruleId}", boardId, ruleId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));

        mvc.perform(delete("/api/v1/boards/{boardId}/automation-rules/{ruleId}", boardId, ruleId)
                        .header("Authorization", bearer(ownerId)))
                .andExpect(status().isNoContent());

        // Enforce 50-rule cap per board
        for (int i = 0; i < 50; i++) {
            jdbc.update("""
                    INSERT INTO board_automation_rules(id, board_id, name, enabled, trigger_type, trigger_config_json,
                                                       action_type, action_config_json, created_by, created_at, updated_at)
                    VALUES (?, ?, ?, true, 'TASK_CREATED', '{}', 'SET_PRIORITY', '{"priority":"HIGH"}', ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """, UUID.randomUUID(), boardId, "Rule " + i, adminId);
        }
        mvc.perform(post("/api/v1/boards/{boardId}/automation-rules", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "Rule 51",
                                "triggerType", "TASK_CREATED",
                                "actionType", "SET_PRIORITY",
                                "actionConfig", Map.of("priority", "HIGH")))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AUTOMATION_RULE_LIMIT_REACHED"));

        // Oversized payload rejected by TaskRequestSizeLimitFilter (413)
        mvc.perform(post("/api/v1/boards/{boardId}/automation-rules", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + "x".repeat(70_000) + "\"}"))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
    }

    @Test
    void executesRulesAcrossTriggersAndIsolatesFailingActionsWithoutRollingBackUserMutation() throws Exception {
        // Rule 1: TASK_CREATED -> ADD_LABEL(labelId)
        UUID labelRuleId = createRuleAndReturnId(
                adminId, "Auto Label New", "TASK_CREATED", Map.of(), "ADD_LABEL", Map.of("labelId", labelId));
        // Rule 2: TASK_MOVED_TO_CATEGORY(IN_REVIEW) -> SET_PRIORITY(HIGH)
        createRule(adminId, "Review High Priority", "TASK_MOVED_TO_CATEGORY",
                Map.of("statusCategory", "IN_REVIEW"), "SET_PRIORITY", Map.of("priority", "HIGH"));
        // Rule 3: TASK_MOVED_TO_COLUMN(inReviewCol) -> ASSIGN_USER(adminId)
        createRule(adminId, "Assign Reviewer", "TASK_MOVED_TO_COLUMN",
                Map.of("columnId", inReviewCol), "ASSIGN_USER", Map.of("assigneeId", adminId));
        // Rule 4: TASK_ASSIGNED(adminId) -> ADD_COMMENT("Assigned for review")
        createRule(adminId, "Comment Reviewer", "TASK_ASSIGNED",
                Map.of("assigneeId", adminId), "ADD_COMMENT", Map.of("content", "Assigned for review"));
        // Rule 5: CHECKLIST_COMPLETED -> MOVE_TO_COLUMN(doneCol)
        createRule(adminId, "Complete Checklist Done", "CHECKLIST_COMPLETED",
                Map.of(), "MOVE_TO_COLUMN", Map.of("columnId", doneCol));

        // Create task -> triggers Rule 1 (ADD_LABEL)
        MvcResult createdRes = mvc.perform(post("/api/v1/columns/{columnId}/tasks", todoCol)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Ship T-075\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.labels.length()").value(1))
                .andExpect(jsonPath("$.labels[0].id").value(labelId.toString()))
                .andReturn();
        UUID taskId = UUID.fromString(json.readTree(createdRes.getResponse().getContentAsString()).path("id").asText());

        // Move task to In Review -> fires Rule 2 (SET_PRIORITY=HIGH), Rule 3 (ASSIGN_USER=adminId),
        // which chains into Rule 4 (TASK_ASSIGNED -> ADD_COMMENT)!
        mvc.perform(patch("/api/v1/tasks/{taskId}/move", taskId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("columnId", inReviewCol, "position", 0))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.task.priority").value("HIGH"))
                .andExpect(jsonPath("$.task.assigneeId").value(adminId.toString()));

        mvc.perform(get("/api/v1/tasks/{taskId}/comments", taskId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].content").value("Assigned for review"));

        // Add checklist item and complete it -> fires Rule 5 (CHECKLIST_COMPLETED -> MOVE_TO_COLUMN(doneCol))
        MvcResult itemRes = mvc.perform(post("/api/v1/tasks/{taskId}/checklist-items", taskId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Run tests\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID itemId = UUID.fromString(json.readTree(itemRes.getResponse().getContentAsString()).path("id").asText());

        mvc.perform(patch("/api/v1/tasks/{taskId}/checklist-items/{itemId}", taskId, itemId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"completed\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(true));

        mvc.perform(get("/api/v1/tasks/{taskId}", taskId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.columnId").value(doneCol.toString()));

        // Verify execution log shows SUCCEEDED entries with rule names
        mvc.perform(get("/api/v1/boards/{boardId}/automation-rules/executions", boardId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(5))
                .andExpect(jsonPath("$[0].status").value("SUCCEEDED"))
                .andExpect(jsonPath("$[0].ruleName").value("Complete Checklist Done"));

        // Failing action isolation: delete label referenced by Rule 1 AND fill doneCol to capacity 5,
        // then create a new task & trigger priority -> MOVE_TO_COLUMN(doneCol)
        jdbc.update("DELETE FROM task_tag_mappings WHERE tag_id = ?", labelId);
        jdbc.update("DELETE FROM task_tags WHERE id = ?", labelId);

        // Creating a task still succeeds even though Rule 1's label was deleted!
        MvcResult task2Res = mvc.perform(post("/api/v1/columns/{columnId}/tasks", todoCol)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Task survives deleted label\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.title").value("Task survives deleted label"))
                .andReturn();
        UUID task2Id = UUID.fromString(json.readTree(task2Res.getResponse().getContentAsString()).path("id").asText());
        String etag2 = task2Res.getResponse().getHeader("ETag");
        if (etag2 == null) {
            etag2 = mvc.perform(get("/api/v1/tasks/{taskId}", task2Id).header("Authorization", bearer(memberId)))
                    .andReturn().getResponse().getHeader("ETag");
        }

        // Fill doneCol to max-per-column (5 total active tasks; 1 is already there so add 4 more)
        for (int i = 0; i < 4; i++) {
            jdbc.update("""
                    INSERT INTO tasks(id, column_id, title, position, priority, issue_type, is_archived, version, created_at, updated_at)
                    VALUES (?, ?, ?, ?, 'MEDIUM', 'TASK', false, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """, UUID.randomUUID(), doneCol, "Filler " + i, i + 1);
        }
        createRule(adminId, "Urgent to Full Done", "TASK_PRIORITY_CHANGED",
                Map.of("priority", "URGENT"), "MOVE_TO_COLUMN", Map.of("columnId", doneCol));

        // Updating priority to URGENT succeeds even though target column is full (TASK_LIMIT_REACHED)!
        mvc.perform(put("/api/v1/tasks/{taskId}", task2Id)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", etag2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Task survives full column\",\"priority\":\"URGENT\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priority").value("URGENT"))
                .andExpect(jsonPath("$.columnId").value(todoCol.toString()));

        MvcResult execRes = mvc.perform(get("/api/v1/boards/{boardId}/automation-rules/executions", boardId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode executions = json.readTree(execRes.getResponse().getContentAsString());
        assertThat(executions.get(0).path("status").asText()).isEqualTo("FAILED");
        assertThat(executions.get(0).path("reason").asText()).isEqualTo("TASK_LIMIT_REACHED");
        assertThat(executions.get(1).path("status").asText()).isEqualTo("FAILED");
        assertThat(executions.get(1).path("reason").asText()).isEqualTo("LABEL_NOT_FOUND");
        assertThat(meters.counter("devflow.board.automation.executions",
                "trigger", "task_priority_changed", "action", "move_to_column", "outcome", "failed").count())
                .isGreaterThanOrEqualTo(1.0);

        // W2: Admin can still disable a broken rule after its referenced label was deleted,
        // while re-enabling it without fixing the deleted label is rejected (400).
        mvc.perform(patch("/api/v1/boards/{boardId}/automation-rules/{ruleId}", boardId, labelRuleId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
        mvc.perform(patch("/api/v1/boards/{boardId}/automation-rules/{ruleId}", boardId, labelRuleId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ACTION_CONFIG"));

        // W3: In replaceTask updating both priority and assigneeId, if TASK_PRIORITY_CHANGED reassigns
        // the task to another user, stale TASK_ASSIGNED for the overwritten assignee is NOT fired.
        createRule(adminId, "Low Reassign Admin", "TASK_PRIORITY_CHANGED",
                Map.of("priority", "LOW"), "ASSIGN_USER", Map.of("assigneeId", adminId));
        createRule(adminId, "Comment On Member Assign", "TASK_ASSIGNED",
                Map.of("assigneeId", memberId), "ADD_COMMENT", Map.of("content", "Should not fire for overwritten member"));

        String latestEtag2 = mvc.perform(get("/api/v1/tasks/{taskId}", task2Id).header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getHeader("ETag");
        mvc.perform(put("/api/v1/tasks/{taskId}", task2Id)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", latestEtag2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "title", "Combined priority and assignee",
                                "priority", "LOW",
                                "assigneeId", memberId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assigneeId").value(adminId.toString()));

        assertThat(applicationEvents.stream(TaskAssignedEvent.class)
                .filter(event -> event.taskId().equals(task2Id))
                .map(TaskAssignedEvent::assigneeId).toList()).containsExactly(adminId);

        mvc.perform(get("/api/v1/tasks/{taskId}/comments", task2Id)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].content").value("Assigned for review"));
    }

    @Test
    void servesBuiltInBugAndFeatureTemplatesManagesCustomTemplatesAndInstantiatesAtomically() throws Exception {
        UUID bugTemplateId = BoardTaskTemplateService.builtInTemplateId(boardId, "BUG");
        UUID featureTemplateId = BoardTaskTemplateService.builtInTemplateId(boardId, "FEATURE");

        // Built-in BUG & FEATURE served immediately on every board
        mvc.perform(get("/api/v1/boards/{boardId}/task-templates", boardId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(bugTemplateId.toString()))
                .andExpect(jsonPath("$[0].builtIn").value(true))
                .andExpect(jsonPath("$[0].builtInKey").value("BUG"))
                .andExpect(jsonPath("$[0].checklistItems.length()").value(4))
                .andExpect(jsonPath("$[1].id").value(featureTemplateId.toString()))
                .andExpect(jsonPath("$[1].builtInKey").value("FEATURE"));

        // Built-in cannot be edited or deleted -> 409 BUILT_IN_TEMPLATE_IMMUTABLE
        mvc.perform(delete("/api/v1/boards/{boardId}/task-templates/{templateId}", boardId, bugTemplateId)
                        .header("Authorization", bearer(adminId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BUILT_IN_TEMPLATE_IMMUTABLE"));
        mvc.perform(patch("/api/v1/boards/{boardId}/task-templates/{templateId}", boardId, featureTemplateId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Renamed\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BUILT_IN_TEMPLATE_IMMUTABLE"));

        // MEMBER cannot create custom template -> 403
        mvc.perform(post("/api/v1/boards/{boardId}/task-templates", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Custom\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TASK_TEMPLATE_FORBIDDEN"));

        // Admin creates custom template with checklist items and Fibonacci story points
        MvcResult customRes = mvc.perform(post("/api/v1/boards/{boardId}/task-templates", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "Release Prep",
                                "descriptionTemplate", "## Release Steps",
                                "defaultIssueType", "CHORE",
                                "defaultPriority", "HIGH",
                                "defaultStoryPoints", 8,
                                "checklistItems", List.of("Tag release", "Run smoke test")))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.builtIn").value(false))
                .andExpect(jsonPath("$.defaultStoryPoints").value(8))
                .andExpect(jsonPath("$.checklistItems.length()").value(2))
                .andReturn();
        UUID customId = UUID.fromString(json.readTree(customRes.getResponse().getContentAsString()).path("id").asText());

        // Duplicate name (case-insensitive) rejected -> 409 TASK_TEMPLATE_NAME_TAKEN
        mvc.perform(post("/api/v1/boards/{boardId}/task-templates", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"  release prep \"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_TEMPLATE_NAME_TAKEN"));

        // Atomic instantiation from built-in BUG template triggers TASK_CREATED automation and creates checklist items
        createRule(adminId, "Label From Template", "TASK_CREATED", Map.of(), "ADD_LABEL", Map.of("labelId", labelId));
        MvcResult taskFromBug = mvc.perform(post("/api/v1/columns/{columnId}/tasks/from-template", todoCol)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "templateId", bugTemplateId,
                                "title", "Fix OAuth redirect"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.title").value("Fix OAuth redirect"))
                .andExpect(jsonPath("$.issueType").value("BUG"))
                .andExpect(jsonPath("$.priority").value("HIGH"))
                .andExpect(jsonPath("$.storyPoints").value(3))
                .andExpect(jsonPath("$.checklistTotal").value(4))
                .andExpect(jsonPath("$.checklistCompleted").value(0))
                .andExpect(jsonPath("$.labels[0].id").value(labelId.toString()))
                .andReturn();
        UUID bugTaskId = UUID.fromString(json.readTree(taskFromBug.getResponse().getContentAsString()).path("id").asText());

        mvc.perform(get("/api/v1/tasks/{taskId}/checklist-items", bugTaskId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(4))
                .andExpect(jsonPath("$[0].position").value(0))
                .andExpect(jsonPath("$[3].position").value(3));

        // Update and delete custom template
        mvc.perform(patch("/api/v1/boards/{boardId}/task-templates/{templateId}", boardId, customId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"defaultStoryPoints\":13}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultStoryPoints").value(13));
        mvc.perform(delete("/api/v1/boards/{boardId}/task-templates/{templateId}", boardId, customId)
                        .header("Authorization", bearer(adminId)))
                .andExpect(status().isNoContent());

        assertThat(meters.counter("devflow.board.templates.instantiations",
                "kind", "built_in", "outcome", "success").count()).isGreaterThanOrEqualTo(1.0);
    }

    @Test
    void managesRecurringTasksEnforcesValidationAndSkipsArchivedBoardsCleanly() throws Exception {
        // MEMBER rejected -> 403
        mvc.perform(post("/api/v1/boards/{boardId}/recurring-tasks", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "columnId", todoCol,
                                "title", "Member recurring",
                                "cadence", "DAILY",
                                "intervalValue", 1))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("RECURRING_TASK_FORBIDDEN"));

        // Invalid recurrence configs rejected -> 400 INVALID_RECURRENCE_CONFIG
        mvc.perform(post("/api/v1/boards/{boardId}/recurring-tasks", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "columnId", todoCol,
                                "title", "Bad Monthly",
                                "cadence", "MONTHLY",
                                "intervalValue", 1,
                                "dayOfMonth", 31))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_RECURRENCE_CONFIG"));

        mvc.perform(post("/api/v1/boards/{boardId}/recurring-tasks", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "columnId", todoCol,
                                "title", "Bad Weekly",
                                "cadence", "WEEKLY",
                                "intervalValue", 1))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_RECURRENCE_CONFIG"));

        // Valid schedule due in the past
        Instant dueSlot = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
        MvcResult createdRes = mvc.perform(post("/api/v1/boards/{boardId}/recurring-tasks", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "columnId", todoCol,
                                "title", "Daily Standup Prep",
                                "cadence", "DAILY",
                                "intervalValue", 1,
                                "nextRunAt", dueSlot.toString()))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.enabled").value(true))
                .andReturn();
        UUID scheduleId = UUID.fromString(json.readTree(createdRes.getResponse().getContentAsString()).path("id").asText());

        // Archive the board -> scheduler skips cleanly with 0 tasks created
        jdbc.update("UPDATE boards SET is_archived = true WHERE id = ?", boardId);
        int skippedCount = recurringScheduler.runDueNow();
        assertThat(skippedCount).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tasks WHERE column_id = ?", Long.class, todoCol)).isZero();

        // Restore board -> scheduler creates 1 task and advances next_run_at strictly into the future
        jdbc.update("UPDATE boards SET is_archived = false WHERE id = ?", boardId);
        int executed = recurringScheduler.runDueNow();
        assertThat(executed).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tasks WHERE column_id = ?", Long.class, todoCol))
                .isEqualTo(1L);

        // Second immediate run creates 0 tasks
        assertThat(recurringScheduler.runDueNow()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tasks WHERE column_id = ?", Long.class, todoCol))
                .isEqualTo(1L);

        // Toggle disabled & delete
        mvc.perform(patch("/api/v1/boards/{boardId}/recurring-tasks/{id}", boardId, scheduleId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
        mvc.perform(delete("/api/v1/boards/{boardId}/recurring-tasks/{id}", boardId, scheduleId)
                        .header("Authorization", bearer(adminId)))
                .andExpect(status().isNoContent());
    }

    private void createRule(
            UUID actor, String name, String triggerType, Map<String, Object> triggerConfig,
            String actionType, Map<String, Object> actionConfig) throws Exception {
        createRuleAndReturnId(actor, name, triggerType, triggerConfig, actionType, actionConfig);
    }

    private UUID createRuleAndReturnId(
            UUID actor, String name, String triggerType, Map<String, Object> triggerConfig,
            String actionType, Map<String, Object> actionConfig) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/boards/{boardId}/automation-rules", boardId)
                        .header("Authorization", bearer(actor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", name,
                                "triggerType", triggerType,
                                "triggerConfig", triggerConfig,
                                "actionType", actionType,
                                "actionConfig", actionConfig))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(json.readTree(result.getResponse().getContentAsString()).path("id").asText());
    }

    private UUID insertUser(String prefix) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, token_version, created_at, updated_at)
                VALUES (?, ?, 'hash', ?, 'ACTIVE', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, prefix + "-" + id + "@devflow.test", prefix);
        return id;
    }

    private UUID insertWorkspace(UUID owner, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, name, "ws-" + id, owner);
        return id;
    }

    private void insertMember(UUID wsId, UUID userId, String role) {
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), wsId, userId, role);
    }

    private UUID insertBoard(UUID wsId, String name, boolean archived) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, wsId, name, archived);
        return id;
    }

    private UUID insertColumn(UUID bId, String name, int pos, String category) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO columns(id, board_id, name, position, status_category, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, bId, name, pos, category);
        return id;
    }

    private UUID insertLabel(UUID bId, String name, String color) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO task_tags(id, board_id, name, color) VALUES (?, ?, ?, ?)
                """, id, bId, name, color);
        return id;
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, userId + "@devflow.test", 0);
    }
}
