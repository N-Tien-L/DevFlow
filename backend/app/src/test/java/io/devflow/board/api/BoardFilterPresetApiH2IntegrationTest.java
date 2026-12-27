package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * T-068 H2 API integration tests covering saved board filter presets:
 * private USER vs shared BOARD visibility, ADMIN/OWNER role enforcement, alias route,
 * sanitization, strict criteria validation, duplicate & 25-item caps, archived/foreign boards,
 * payload size limit, rate limiting, audit privacy, and Micrometer counters.
 */
@SpringBootTest(properties = {
        "devflow.board.rate-limit.capacity=100"
})
@AutoConfigureMockMvc
class BoardFilterPresetApiH2IntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private ObjectMapper json;
    @Autowired private MeterRegistry meters;

    private UUID workspaceId;
    private UUID ownerId;
    private UUID adminId;
    private UUID memberAId;
    private UUID memberBId;
    private UUID outsiderId;
    private UUID boardId;

    @BeforeEach
    void setUp() {
        ownerId = insertUser();
        adminId = insertUser();
        memberAId = insertUser();
        memberBId = insertUser();
        outsiderId = insertUser();
        workspaceId = UUID.randomUUID();
        boardId = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, 'Preset WS', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, workspaceId, "preset-" + workspaceId, ownerId);
        insertMember(workspaceId, ownerId, "OWNER");
        insertMember(workspaceId, adminId, "ADMIN");
        insertMember(workspaceId, memberAId, "MEMBER");
        insertMember(workspaceId, memberBId, "MEMBER");

        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, 'Preset Board', false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, boardId, workspaceId);
    }

    @Test
    void supportsUserAndBoardScopesPrivateVisibilityAliasRouteNameNormalizationAndDeletion() throws Exception {
        UUID labelId = UUID.randomUUID();
        double createSuccessBefore = presetMetric("create", "user", "success");
        double deleteSuccessBefore = presetMetric("delete", "user", "success");

        // Member A saves a USER preset whose name is kept as typed, apart from extra spaces.
        MvcResult userAResult = mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                        .header("Authorization", bearer(memberAId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "  My   <Urgent> & R&D  ",
                                "scope", "USER",
                                "criteria", Map.of(
                                        "text", "  checkout  ",
                                        "assigneeId", "unassigned",
                                        "priority", "URGENT",
                                        "labelIds", List.of(labelId.toString(), labelId.toString()),
                                        "due", "OVERDUE",
                                        "issueType", "BUG",
                                        "blockedOnly", true)))))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.name").value("My <Urgent> & R&D"))
                .andExpect(jsonPath("$.scope").value("USER"))
                .andExpect(jsonPath("$.ownerUserId").value(memberAId.toString()))
                .andExpect(jsonPath("$.criteria.text").value("checkout"))
                .andExpect(jsonPath("$.criteria.assigneeId").value("unassigned"))
                .andExpect(jsonPath("$.criteria.priority").value("URGENT"))
                .andExpect(jsonPath("$.criteria.labelIds.length()").value(1))
                .andExpect(jsonPath("$.criteria.labelIds[0]").value(labelId.toString()))
                .andExpect(jsonPath("$.criteria.due").value("OVERDUE"))
                .andExpect(jsonPath("$.criteria.issueType").value("BUG"))
                .andExpect(jsonPath("$.criteria.blockedOnly").value(true))
                .andReturn();
        UUID userAPresetId = UUID.fromString(json.readTree(userAResult.getResponse().getContentAsString()).get("id").asText());

        // Member B saves their own USER preset with the same name (allowed per-user).
        MvcResult userBResult = mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                        .header("Authorization", bearer(memberBId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "My <Urgent> & R&D",
                                "scope", "USER",
                                "criteria", Map.of("assigneeId", memberBId.toString())))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID userBPresetId = UUID.fromString(json.readTree(userBResult.getResponse().getContentAsString()).get("id").asText());

        // Admin saves a BOARD-scoped preset visible to everyone.
        MvcResult boardPresetResult = mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "Release Triage",
                                "scope", "BOARD",
                                "criteria", Map.of("priority", "HIGH", "due", "THIS_WEEK")))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.scope").value("BOARD"))
                .andReturn();
        UUID boardPresetId = UUID.fromString(json.readTree(boardPresetResult.getResponse().getContentAsString()).get("id").asText());

        // Member A sees BOARD preset + own USER preset (NOT Member B's USER preset), on both primary and alias route.
        for (String route : new String[]{"/api/v1/boards/{boardId}/filter-presets", "/api/v1/boards/{boardId}/filters"}) {
            MvcResult listResult = mvc.perform(get(route, boardId).header("Authorization", bearer(memberAId)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.boardId").value(boardId.toString()))
                    .andExpect(jsonPath("$.presets.length()").value(2))
                    .andReturn();
            JsonNode presets = json.readTree(listResult.getResponse().getContentAsString()).get("presets");
            List<String> ids = List.of(presets.get(0).get("id").asText(), presets.get(1).get("id").asText());
            assertThat(ids).containsExactly(boardPresetId.toString(), userAPresetId.toString());
            assertThat(ids).doesNotContain(userBPresetId.toString());
        }

        // Member A cannot delete Member B's private USER preset (anti-IDOR generic 404).
        mvc.perform(delete("/api/v1/boards/{boardId}/filter-presets/{presetId}", boardId, userBPresetId)
                        .header("Authorization", bearer(memberAId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));

        // Member A deletes own USER preset -> 204.
        mvc.perform(delete("/api/v1/boards/{boardId}/filter-presets/{presetId}", boardId, userAPresetId)
                        .header("Authorization", bearer(memberAId)))
                .andExpect(status().isNoContent());

        // Owner deletes BOARD preset -> 204.
        mvc.perform(delete("/api/v1/boards/{boardId}/filter-presets/{presetId}", boardId, boardPresetId)
                        .header("Authorization", bearer(ownerId)))
                .andExpect(status().isNoContent());

        assertThat(presetMetric("create", "user", "success")).isEqualTo(createSuccessBefore + 2.0);
        assertThat(presetMetric("delete", "user", "success")).isEqualTo(deleteSuccessBefore + 1.0);

        // Audit rows record field names only — never preset name or filter text.
        List<String> auditFields = jdbc.queryForList(
                "SELECT changed_fields FROM board_audit_events WHERE resource_id = ?", String.class, boardId);
        assertThat(auditFields).isNotEmpty();
        assertThat(auditFields).allSatisfy(fields -> {
            assertThat(fields).doesNotContain("My <Urgent> & R&D");
            assertThat(fields).doesNotContain("checkout");
            assertThat(fields).doesNotContain("Release Triage");
        });
    }

    @Test
    void enforcesRoleBoundariesValidationCapsArchivedBoardForeignWorkspaceAndPayloadLimit() throws Exception {
        // Regular member cannot create BOARD preset -> 403.
        mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                        .header("Authorization", bearer(memberAId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "Team View",
                                "scope", "BOARD",
                                "criteria", Map.of()))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FILTER_PRESET_FORBIDDEN"));

        // Admin creates BOARD preset; regular member cannot delete it -> 403.
        MvcResult createdBoard = mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                        .header("Authorization", bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "Team View",
                                "scope", "BOARD",
                                "criteria", Map.of()))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID boardPresetId = UUID.fromString(json.readTree(createdBoard.getResponse().getContentAsString()).get("id").asText());

        mvc.perform(delete("/api/v1/boards/{boardId}/filter-presets/{presetId}", boardId, boardPresetId)
                        .header("Authorization", bearer(memberAId)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FILTER_PRESET_FORBIDDEN"));

        // Duplicate BOARD preset name (case-insensitive) -> 409.
        mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                        .header("Authorization", bearer(ownerId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "team view",
                                "scope", "BOARD",
                                "criteria", Map.of()))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FILTER_PRESET_NAME_TAKEN"));

        // Invalid inputs -> 400.
        mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                        .header("Authorization", bearer(memberAId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\" \u200B \",\"scope\":\"USER\",\"criteria\":{}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FILTER_PRESET_NAME_REQUIRED"));

        mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                        .header("Authorization", bearer(memberAId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Bad\",\"scope\":\"USER\",\"criteria\":{\"unknown\":\"x\"}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_FILTER_CRITERIA"));

        mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                        .header("Authorization", bearer(memberAId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Bad\",\"scope\":\"USER\",\"criteria\":{\"assigneeId\":\"not-a-uuid\"}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_FILTER_CRITERIA"));

        List<String> tooManyLabels = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            tooManyLabels.add(UUID.randomUUID().toString());
        }
        mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                        .header("Authorization", bearer(memberAId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "Too Many Labels",
                                "scope", "USER",
                                "criteria", Map.of("labelIds", tooManyLabels)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_FILTER_CRITERIA"));

        // 25 USER presets cap -> 26th rejected with 409.
        for (int i = 1; i <= 25; i++) {
            mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                            .header("Authorization", bearer(memberAId))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of(
                                    "name", "Personal #" + i,
                                    "scope", "USER",
                                    "criteria", Map.of("priority", "MEDIUM")))))
                    .andExpect(status().isCreated());
        }
        mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                        .header("Authorization", bearer(memberAId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "Personal #26",
                                "scope", "USER",
                                "criteria", Map.of()))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FILTER_PRESET_LIMIT_REACHED"));

        // Foreign outsider receives generic 404 on GET, POST, DELETE.
        mvc.perform(get("/api/v1/boards/{boardId}/filter-presets", boardId)
                        .header("Authorization", bearer(outsiderId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                        .header("Authorization", bearer(outsiderId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Peek\",\"scope\":\"USER\",\"criteria\":{}}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(delete("/api/v1/boards/{boardId}/filter-presets/{presetId}", boardId, boardPresetId)
                        .header("Authorization", bearer(outsiderId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));

        // Oversized POST body rejected by TaskRequestSizeLimitFilter with 413.
        String hugePayload = "{\"name\":\"Big\",\"scope\":\"USER\",\"criteria\":{\"text\":\""
                + "a".repeat(70_000) + "\"}}";
        mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                        .header("Authorization", bearer(memberBId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hugePayload))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));

        // Archived board rejects POST and DELETE with 409 BOARD_ARCHIVED.
        jdbc.update("UPDATE boards SET is_archived = true WHERE id = ?", boardId);
        mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                        .header("Authorization", bearer(ownerId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"After Archive\",\"scope\":\"USER\",\"criteria\":{}}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOARD_ARCHIVED"));
        mvc.perform(delete("/api/v1/boards/{boardId}/filter-presets/{presetId}", boardId, boardPresetId)
                        .header("Authorization", bearer(ownerId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOARD_ARCHIVED"));
    }

    @Test
    void enforcesPerActorRateLimitWithRetryAfterHeader() throws Exception {
        UUID throttledUser = insertUser();
        insertMember(workspaceId, throttledUser, "MEMBER");
        String auth = bearer(throttledUser);

        boolean rateLimited = false;
        for (int i = 0; i < 110; i++) {
            MvcResult res = mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                            .header("Authorization", auth)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"Rate " + i + "\",\"scope\":\"USER\",\"criteria\":{}}"))
                    .andReturn();
            if (res.getResponse().getStatus() == 429) {
                assertThat(res.getResponse().getHeader("Retry-After")).isNotBlank();
                JsonNode body = json.readTree(res.getResponse().getContentAsString());
                assertThat(body.get("code").asText()).isEqualTo("RATE_LIMIT_EXCEEDED");
                rateLimited = true;
                break;
            }
        }
        assertThat(rateLimited).isTrue();
    }

    @Test
    void enforcesTwentyFivePresetCapOnBoardScopeIndependentlyOfUserScope() throws Exception {
        for (int i = 1; i <= 25; i++) {
            mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                            .header("Authorization", bearer(adminId))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of(
                                    "name", "Board Shared #" + i,
                                    "scope", "BOARD",
                                    "criteria", Map.of("priority", "HIGH")))))
                    .andExpect(status().isCreated());
        }

        // 26th BOARD preset rejected with 409 FILTER_PRESET_LIMIT_REACHED.
        mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                        .header("Authorization", bearer(ownerId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "Board Shared #26",
                                "scope", "BOARD",
                                "criteria", Map.of()))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FILTER_PRESET_LIMIT_REACHED"));

        // USER scope remains unaffected by the BOARD scope cap.
        mvc.perform(post("/api/v1/boards/{boardId}/filter-presets", boardId)
                        .header("Authorization", bearer(memberAId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "Still Allowed Personal",
                                "scope", "USER",
                                "criteria", Map.of()))))
                .andExpect(status().isCreated());
    }

    private double presetMetric(String action, String scope, String outcome) {
        var counter = meters.find("devflow.board.filter_presets")
                .tags("action", action, "scope", scope, "outcome", outcome)
                .counter();
        return counter == null ? 0.0 : counter.count();
    }

    private UUID insertUser() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, token_version, created_at, updated_at)
                VALUES (?, ?, 'hash', 'User', 'ACTIVE', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, "preset-" + id + "@devflow.test");
        return id;
    }

    private void insertMember(UUID wsId, UUID userId, String role) {
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), wsId, userId, role);
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, "preset-" + userId + "@devflow.test", 0);
    }
}
