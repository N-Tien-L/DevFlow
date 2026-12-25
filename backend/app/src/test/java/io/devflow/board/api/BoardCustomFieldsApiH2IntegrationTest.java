package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.board.internal.BoardRealtimeBroadcaster;
import io.micrometer.core.instrument.MeterRegistry;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * T-076 H2 API integration tests for board custom field definitions CRUD and strictly validated
 * task custom field values (roles, 20-field cap, duplicate names, immutable type, strict type
 * matching, foreign field ID isolation, archived guards, STOMP CARD_UPDATED, size limits, metrics).
 */
@SpringBootTest(properties = {
        "devflow.board.rate-limit.capacity=100"
})
@AutoConfigureMockMvc
class BoardCustomFieldsApiH2IntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private ObjectMapper json;
    @Autowired private MeterRegistry meters;
    @MockitoSpyBean private BoardRealtimeBroadcaster broadcaster;

    private UUID workspaceId;
    private UUID otherWorkspaceId;
    private UUID ownerId;
    private UUID adminId;
    private UUID memberId;
    private UUID outsiderId;
    private UUID boardId;
    private UUID otherBoardId;
    private UUID columnId;
    private UUID taskId;

    @BeforeEach
    void setUp() {
        clearInvocations(broadcaster);
        ownerId = insertUser();
        adminId = insertUser();
        memberId = insertUser();
        outsiderId = insertUser();
        workspaceId = UUID.randomUUID();
        otherWorkspaceId = UUID.randomUUID();
        boardId = UUID.randomUUID();
        otherBoardId = UUID.randomUUID();
        columnId = UUID.randomUUID();
        taskId = UUID.randomUUID();

        insertWorkspace(workspaceId, "Custom WS", ownerId);
        insertWorkspace(otherWorkspaceId, "Other WS", outsiderId);
        insertMember(workspaceId, ownerId, "OWNER");
        insertMember(workspaceId, adminId, "ADMIN");
        insertMember(workspaceId, memberId, "MEMBER");
        insertMember(otherWorkspaceId, outsiderId, "OWNER");

        insertBoard(boardId, workspaceId, "Main Board", false);
        insertBoard(otherBoardId, otherWorkspaceId, "Foreign Board", false);
        insertColumn(columnId, boardId, "To Do", 0, "TODO");
        insertTask(taskId, columnId, "Custom field task", 0, false);
    }

    @Test
    void adminCrudAndTypedTaskValuesPersistReloadAndEmitStompCardUpdated() throws Exception {
        double createMetricBefore = customFieldMetric("create", "success");
        double setValuesMetricBefore = customFieldMetric("set_values", "success");

        // Admin creates TEXT, NUMBER, SELECT, DATE fields (names and options are kept as typed).
        UUID textFieldId = createField(adminId, boardId, Map.of(
                "name", "  Environment <prod>   R&D ",
                "fieldType", "TEXT",
                "required", true));
        UUID numberFieldId = createField(ownerId, boardId, Map.of(
                "name", "Budget USD",
                "fieldType", "NUMBER"));
        UUID selectFieldId = createField(adminId, boardId, Map.of(
                "name", "Severity",
                "fieldType", "SELECT",
                "options", List.of(" P1 ", "<P2>", "P3")));
        UUID dateFieldId = createField(adminId, boardId, Map.of(
                "name", "Target Deploy",
                "fieldType", "DATE"));

        // Member lists all 4 in order with normalized names & options.
        mvc.perform(get("/api/v1/boards/{boardId}/custom-fields", boardId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(4))
                .andExpect(jsonPath("$[0].id").value(textFieldId.toString()))
                .andExpect(jsonPath("$[0].name").value("Environment <prod> R&D"))
                .andExpect(jsonPath("$[0].fieldType").value("TEXT"))
                .andExpect(jsonPath("$[0].required").value(true))
                .andExpect(jsonPath("$[0].position").value(0))
                .andExpect(jsonPath("$[1].fieldType").value("NUMBER"))
                .andExpect(jsonPath("$[2].options[0]").value("P1"))
                .andExpect(jsonPath("$[2].options[1]").value("<P2>"))
                .andExpect(jsonPath("$[3].fieldType").value("DATE"));

        // Admin updates name, required, options, and position; changing fieldType returns 409 FIELD_TYPE_IMMUTABLE.
        mvc.perform(patch("/api/v1/boards/{boardId}/custom-fields/{fieldId}", boardId, selectFieldId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fieldType", "TEXT"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FIELD_TYPE_IMMUTABLE"));

        mvc.perform(patch("/api/v1/boards/{boardId}/custom-fields/{fieldId}", boardId, selectFieldId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "Priority Tier",
                                "options", List.of("P1", "P2", "P3", "P4"),
                                "position", 1))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Priority Tier"))
                .andExpect(jsonPath("$.options.length()").value(4))
                .andExpect(jsonPath("$.position").value(1));

        clearInvocations(broadcaster);

        // Member saves valid typed values for all 4 fields on the task.
        String putPayload = """
                {
                  "values": [
                    {"fieldId": "%s", "value": "<b>Production</b> & QA\\nRegion AP"},
                    {"fieldId": "%s", "value": 1250.5},
                    {"fieldId": "%s", "value": "P1"},
                    {"fieldId": "%s", "value": "2026-12-31"}
                  ]
                }
                """.formatted(textFieldId, numberFieldId, selectFieldId, dateFieldId);

        mvc.perform(put("/api/v1/tasks/{taskId}/custom-fields", taskId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(putPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.taskId").value(taskId.toString()))
                .andExpect(jsonPath("$.fields.length()").value(4))
                .andExpect(jsonPath("$.fields[0].value").value("<b>Production</b> & QA\nRegion AP"))
                .andExpect(jsonPath("$.fields[1].value").value("P1"))
                .andExpect(jsonPath("$.fields[2].value").value(1250.5))
                .andExpect(jsonPath("$.fields[3].value").value("2026-12-31"));

        // Verify STOMP CARD_UPDATED broadcast was emitted.
        verify(broadcaster, atLeastOnce()).broadcast(argThat(message ->
                message.type() == BoardMutationType.CARD_UPDATED
                        && boardId.equals(message.boardId())
                        && taskId.equals(message.data().taskId())
                        && message.data().changedFields().contains("customFields")
                        && message.data().refresh().contains(BoardRefreshTarget.TASK_DETAIL)));

        // Reload via GET returns exact stored values.
        mvc.perform(get("/api/v1/tasks/{taskId}/custom-fields", taskId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fields[0].value").value("<b>Production</b> & QA\nRegion AP"))
                .andExpect(jsonPath("$.fields[2].value").value(1250.5))
                .andExpect(jsonPath("$.fields[3].value").value("2026-12-31"));

        // Removing option "P1" from SELECT keeps historical task value readable without crashing.
        mvc.perform(patch("/api/v1/boards/{boardId}/custom-fields/{fieldId}", boardId, selectFieldId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("options", List.of("P2", "P3")))))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/tasks/{taskId}/custom-fields", taskId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fields[1].value").value("P1"));

        // Optional NUMBER field can be cleared to null; deleting a definition removes its values.
        mvc.perform(put("/api/v1/tasks/{taskId}/custom-fields", taskId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"values\":[{\"fieldId\":\"" + numberFieldId + "\",\"value\":null}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fields[2].value").doesNotExist());

        mvc.perform(delete("/api/v1/boards/{boardId}/custom-fields/{fieldId}", boardId, dateFieldId)
                        .header("Authorization", bearer(ownerId)))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/boards/{boardId}/custom-fields", boardId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3));

        assertThat(customFieldMetric("create", "success")).isEqualTo(createMetricBefore + 4.0);
        assertThat(customFieldMetric("set_values", "success")).isEqualTo(setValuesMetricBefore + 2.0);
    }

    @Test
    void enforcesRolesDuplicateNamesSelectOptionsTwentyFieldCapAndForeignIsolation() throws Exception {
        // Regular MEMBER cannot create, update, or delete custom fields -> 403 CUSTOM_FIELD_FORBIDDEN.
        mvc.perform(post("/api/v1/boards/{boardId}/custom-fields", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Blocked", "fieldType", "TEXT"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CUSTOM_FIELD_FORBIDDEN"));

        UUID existingFieldId = createField(adminId, boardId, Map.of("name", "Environment", "fieldType", "TEXT"));

        mvc.perform(patch("/api/v1/boards/{boardId}/custom-fields/{fieldId}", boardId, existingFieldId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Hack"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CUSTOM_FIELD_FORBIDDEN"));

        mvc.perform(delete("/api/v1/boards/{boardId}/custom-fields/{fieldId}", boardId, existingFieldId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CUSTOM_FIELD_FORBIDDEN"));

        // Outsider receives generic 404 on every endpoint (no workspace existence leak).
        mvc.perform(get("/api/v1/boards/{boardId}/custom-fields", boardId)
                        .header("Authorization", bearer(outsiderId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(post("/api/v1/boards/{boardId}/custom-fields", boardId)
                        .header("Authorization", bearer(outsiderId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Probe", "fieldType", "TEXT"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(get("/api/v1/tasks/{taskId}/custom-fields", taskId)
                        .header("Authorization", bearer(outsiderId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));

        // Case-insensitive duplicate name rejected -> 409 CUSTOM_FIELD_NAME_TAKEN.
        mvc.perform(post("/api/v1/boards/{boardId}/custom-fields", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "environment", "fieldType", "NUMBER"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CUSTOM_FIELD_NAME_TAKEN"));

        // SELECT without options or with duplicate options rejected; non-SELECT with options rejected.
        mvc.perform(post("/api/v1/boards/{boardId}/custom-fields", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "EmptySel", "fieldType", "SELECT"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CUSTOM_FIELD_OPTIONS"));
        mvc.perform(post("/api/v1/boards/{boardId}/custom-fields", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "DupSel", "fieldType", "SELECT", "options", List.of("Prod", "prod")))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CUSTOM_FIELD_OPTIONS"));
        mvc.perform(post("/api/v1/boards/{boardId}/custom-fields", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "TextOpt", "fieldType", "TEXT", "options", List.of("A")))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CUSTOM_FIELD_OPTIONS"));

        // Fill up to 20 fields; 21st returns 409 CUSTOM_FIELD_LIMIT_REACHED.
        for (int i = 2; i <= 20; i++) {
            createField(adminId, boardId, Map.of("name", "Field " + i, "fieldType", "TEXT"));
        }
        mvc.perform(post("/api/v1/boards/{boardId}/custom-fields", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Field 21", "fieldType", "TEXT"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CUSTOM_FIELD_LIMIT_REACHED"));
    }

    @Test
    void rejectsTypeMismatchesInvalidDatesUnlistedOptionsRequiredClearForeignFieldsAndArchivedTargets()
            throws Exception {
        UUID textFieldId = createField(adminId, boardId, Map.of(
                "name", "Release", "fieldType", "TEXT", "required", true));
        UUID numberFieldId = createField(adminId, boardId, Map.of("name", "Cost", "fieldType", "NUMBER"));
        UUID selectFieldId = createField(adminId, boardId, Map.of(
                "name", "Tier", "fieldType", "SELECT", "options", List.of("Gold", "Silver")));
        UUID dateFieldId = createField(adminId, boardId, Map.of("name", "Launch", "fieldType", "DATE"));
        UUID foreignFieldId = createField(outsiderId, otherBoardId, Map.of("name", "Secret", "fieldType", "TEXT"));

        // String sent for NUMBER field -> 400 CUSTOM_FIELD_TYPE_MISMATCH.
        mvc.perform(put("/api/v1/tasks/{taskId}/custom-fields", taskId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"values\":[{\"fieldId\":\"" + numberFieldId + "\",\"value\":\"123\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CUSTOM_FIELD_TYPE_MISMATCH"));

        // Number with > 4 decimal places or out of NUMERIC(18,4) bounds (including Integer.MIN_VALUE scale overflow) -> 400.
        for (String outOfRangeNumber : new String[] {"1.12345", "1e2147483648", "0e2147483648"}) {
            mvc.perform(put("/api/v1/tasks/{taskId}/custom-fields", taskId)
                            .header("Authorization", bearer(memberId))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"values\":[{\"fieldId\":\"" + numberFieldId + "\",\"value\":" + outOfRangeNumber + "}]}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("CUSTOM_FIELD_NUMBER_OUT_OF_RANGE"));
        }

        // Unlisted SELECT option -> 400 INVALID_CUSTOM_FIELD_OPTION.
        mvc.perform(put("/api/v1/tasks/{taskId}/custom-fields", taskId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"values\":[{\"fieldId\":\"" + selectFieldId + "\",\"value\":\"Bronze\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CUSTOM_FIELD_OPTION"));

        // Invalid ISO dates (impossible calendar date, year 0000, array coercion) rejected.
        for (String badDate : new String[] {"\"2026-02-30\"", "\"0000-01-01\"", "\"2026-1-5\"", "[2026,12,31]"}) {
            mvc.perform(put("/api/v1/tasks/{taskId}/custom-fields", taskId)
                            .header("Authorization", bearer(memberId))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"values\":[{\"fieldId\":\"" + dateFieldId + "\",\"value\":" + badDate + "}]}"))
                    .andExpect(status().isBadRequest());
        }

        // Clearing required field -> 400 CUSTOM_FIELD_REQUIRED.
        mvc.perform(put("/api/v1/tasks/{taskId}/custom-fields", taskId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"values\":[{\"fieldId\":\"" + textFieldId + "\",\"value\":null}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CUSTOM_FIELD_REQUIRED"));

        // Foreign board field ID rejected with exact same generic INVALID_CUSTOM_FIELD error as random UUID.
        mvc.perform(put("/api/v1/tasks/{taskId}/custom-fields", taskId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"values\":[{\"fieldId\":\"" + foreignFieldId + "\",\"value\":\"probe\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CUSTOM_FIELD"));

        // Oversized payload blocked by TaskRequestSizeLimitFilter (413 PAYLOAD_TOO_LARGE).
        String hugePayload = "{\"values\":[{\"fieldId\":\"" + textFieldId + "\",\"value\":\""
                + "a".repeat(70_000) + "\"}]}";
        mvc.perform(put("/api/v1/tasks/{taskId}/custom-fields", taskId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hugePayload))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));

        // Archived task rejects value writes (409 TASK_ARCHIVED).
        jdbc.update("UPDATE tasks SET is_archived = true, archived_at = CURRENT_TIMESTAMP WHERE id = ?", taskId);
        mvc.perform(put("/api/v1/tasks/{taskId}/custom-fields", taskId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"values\":[{\"fieldId\":\"" + textFieldId + "\",\"value\":\"v1\"}]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_ARCHIVED"));

        // Archived board rejects field definition writes (409 BOARD_ARCHIVED).
        jdbc.update("UPDATE boards SET is_archived = true WHERE id = ?", boardId);
        mvc.perform(post("/api/v1/boards/{boardId}/custom-fields", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "AfterArchive", "fieldType", "TEXT"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOARD_ARCHIVED"));
    }

    private UUID createField(UUID actorId, UUID targetBoardId, Map<String, Object> body) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/boards/{boardId}/custom-fields", targetBoardId)
                        .header("Authorization", bearer(actorId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andReturn();
        return UUID.fromString(json.readTree(result.getResponse().getContentAsString()).get("id").asText());
    }

    private double customFieldMetric(String action, String outcome) {
        var counter = meters.find("devflow.board.custom_fields")
                .tag("action", action)
                .tag("outcome", outcome)
                .counter();
        return counter == null ? 0.0 : counter.count();
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, userId + "@devflow.test", 0);
    }

    private UUID insertUser() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, token_version, created_at, updated_at)
                VALUES (?, ?, 'hash', ?, 'ACTIVE', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, id + "@devflow.test", "User " + id.toString().substring(0, 6));
        return id;
    }

    private void insertWorkspace(UUID id, String name, UUID owner) {
        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, name, "ws-" + id, owner);
    }

    private void insertMember(UUID wsId, UUID userId, String role) {
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), wsId, userId, role);
    }

    private void insertBoard(UUID id, UUID wsId, String name, boolean archived) {
        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, wsId, name, archived);
    }

    private void insertColumn(UUID id, UUID bId, String name, int pos, String category) {
        jdbc.update("""
                INSERT INTO columns(id, board_id, name, position, status_category, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, bId, name, pos, category);
    }

    private void insertTask(UUID id, UUID colId, String title, int pos, boolean archived) {
        jdbc.update("""
                INSERT INTO tasks(id, column_id, title, position, priority, issue_type, is_archived, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'MEDIUM', 'TASK', ?, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, colId, title, pos, archived);
    }
}
