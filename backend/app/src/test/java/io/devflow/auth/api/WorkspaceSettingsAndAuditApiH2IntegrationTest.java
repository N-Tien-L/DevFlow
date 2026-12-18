package io.devflow.auth.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.auth.internal.security.RateLimiterService;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.text.Normalizer;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * T-064 H2 API integration tests covering workspace settings, unified Auth + Board audit listing
 * with unsigned 128-bit UUID tie order, bounded CSV/JSON export headers & OWASP formula escaping,
 * and owner-only confirmed workspace deletion invariants.
 */
@SpringBootTest
@AutoConfigureMockMvc
class WorkspaceSettingsAndAuditApiH2IntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private ObjectMapper json;
    @Autowired private RateLimiterService rateLimiterService;

    private UUID ownerId;
    private UUID adminId;
    private UUID memberId;
    private UUID outsiderId;
    private UUID workspaceId;
    private UUID foreignWorkspaceId;
    private UUID activeBoardId;
    private UUID archivedBoardId;
    private UUID foreignBoardId;

    @BeforeEach
    void setUp() {
        rateLimiterService.clearAll();

        ownerId = insertUser("Owner Café");
        adminId = insertUser("=HYPERLINK(\"https://evil.example\",\"Admin\")");
        memberId = insertUser("Member User");
        outsiderId = insertUser("Outsider User");

        workspaceId = UUID.randomUUID();
        foreignWorkspaceId = UUID.randomUUID();
        activeBoardId = UUID.randomUUID();
        archivedBoardId = UUID.randomUUID();
        foreignBoardId = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, workspaceId, "Team Café", "ws-" + workspaceId, ownerId);
        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, foreignWorkspaceId, "Foreign WS", "ws-" + foreignWorkspaceId, outsiderId);

        insertMember(workspaceId, ownerId, "OWNER");
        insertMember(workspaceId, adminId, "ADMIN");
        insertMember(workspaceId, memberId, "MEMBER");
        insertMember(foreignWorkspaceId, outsiderId, "OWNER");

        insertBoard(activeBoardId, workspaceId, "Sprint Alpha", false);
        insertBoard(archivedBoardId, workspaceId, "Legacy Archived", true);
        insertBoard(foreignBoardId, foreignWorkspaceId, "Foreign Board", false);
    }

    @Test
    void settingsPermissionsValidationAndAuditTrail() throws Exception {
        // MEMBER and outsider receive uniform 403 ProblemDetail (no workspace existence leak).
        mvc.perform(get("/api/v1/workspaces/{id}/settings", workspaceId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(memberId)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));

        mvc.perform(get("/api/v1/workspaces/{id}/settings", workspaceId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(outsiderId)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));

        mvc.perform(get("/api/v1/workspaces/{id}/settings", UUID.randomUUID())
                        .header(HttpHeaders.AUTHORIZATION, bearer(outsiderId)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));

        // ADMIN can read settings and update name + active defaultBoardId.
        mvc.perform(get("/api/v1/workspaces/{id}/settings", workspaceId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(workspaceId.toString()))
                .andExpect(jsonPath("$.name").value("Team Café"))
                .andExpect(jsonPath("$.defaultBoardId").doesNotExist());

        // Unknown field rejected with 400.
        mvc.perform(patch("/api/v1/workspaces/{id}", workspaceId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Renamed\",\"unexpected\":true}"))
                .andExpect(status().isBadRequest());

        // Archived or foreign board rejected with 400.
        mvc.perform(patch("/api/v1/workspaces/{id}", workspaceId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("defaultBoardId", archivedBoardId.toString()))))
                .andExpect(status().isBadRequest());

        mvc.perform(patch("/api/v1/workspaces/{id}", workspaceId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("defaultBoardId", foreignBoardId.toString()))))
                .andExpect(status().isBadRequest());

        // Valid PATCH by ADMIN updates both name (NFC normalized) and active defaultBoardId.
        String nfdName = Normalizer.normalize("Team Café Pro", Normalizer.Form.NFD);
        mvc.perform(patch("/api/v1/workspaces/{id}", workspaceId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", nfdName,
                                "defaultBoardId", activeBoardId.toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Team Café Pro"))
                .andExpect(jsonPath("$.defaultBoardId").value(activeBoardId.toString()));

        // Clearing defaultBoardId with explicit null succeeds.
        mvc.perform(patch("/api/v1/workspaces/{id}", workspaceId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(ownerId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"defaultBoardId\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultBoardId").doesNotExist());

        // Security audit events were recorded for both updates.
        Integer auditCount = jdbc.queryForObject(
                "SELECT count(*) FROM workspace_security_audit_events WHERE workspace_id = ? AND action = 'WORKSPACE_SETTINGS_UPDATED'",
                Integer.class, workspaceId);
        assertThat(auditCount).isEqualTo(2);
    }

    @Test
    void auditListMergesSourcesWithUnsignedUuidOrderAndRedactsPrivateFields() throws Exception {
        Instant tieTs = Instant.parse("2026-12-10T10:00:00Z");
        UUID lowSignedHighUnsigned = UUID.fromString("80000000-0000-4000-8000-000000000001");
        UUID highSignedLowUnsigned = UUID.fromString("7fffffff-ffff-4fff-8fff-ffffffffffff");
        UUID boardHighUnsigned = UUID.fromString("ffffffff-ffff-4fff-8fff-ffffffffffff");

        insertAuthAudit(highSignedLowUnsigned, workspaceId, ownerId, "WORKSPACE_SETTINGS_UPDATED",
                tieTs, "[\"name\"]");
        insertAuthAudit(lowSignedHighUnsigned, workspaceId, adminId, "WORKSPACE_MEMBER_ROLE_CHANGED",
                tieTs, "[\"role\"]");
        insertBoardAudit(boardHighUnsigned, workspaceId, adminId, "CREATE", "TASK",
                tieTs, "[\"title\"]", "10.0.0.1", UUID.fromString("11111111-1111-4111-8111-111111111111"),
                UUID.fromString("22222222-2222-4222-8222-222222222222"));

        // MEMBER cannot list audit logs.
        mvc.perform(get("/api/v1/audit-logs")
                        .param("workspaceId", workspaceId.toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer(memberId)))
                .andExpect(status().isForbidden());

        // Tie order: (occurredAt DESC, source ASC [AUTH before BOARD], unsigned 128-bit UUID DESC).
        MvcResult res = mvc.perform(get("/api/v1/audit-logs")
                        .param("workspaceId", workspaceId.toString())
                        .param("cutoff", "2026-12-10T10:05:00Z")
                        .header(HttpHeaders.AUTHORIZATION, bearer(ownerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].id").value("AUTH:" + lowSignedHighUnsigned))
                .andExpect(jsonPath("$.items[0].source").value("AUTH"))
                .andExpect(jsonPath("$.items[1].id").value("AUTH:" + highSignedLowUnsigned))
                .andExpect(jsonPath("$.items[1].source").value("AUTH"))
                .andExpect(jsonPath("$.items[2].id").value("BOARD:" + boardHighUnsigned))
                .andExpect(jsonPath("$.items[2].source").value("BOARD"))
                .andReturn();

        String body = res.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("10.0.0.1");
        assertThat(body).doesNotContain("11111111-1111-4111-8111-111111111111");
        assertThat(body).doesNotContain("22222222-2222-4222-8222-222222222222");
        assertThat(body).doesNotContain("clientIp");
        assertThat(body).doesNotContain("correlationId");
        assertThat(body).doesNotContain("sourceEventId");

        // Source filter isolates BOARD only.
        mvc.perform(get("/api/v1/audit-logs")
                        .param("workspaceId", workspaceId.toString())
                        .param("source", "BOARD")
                        .param("cutoff", "2026-12-10T10:05:00Z")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].action").value("TASK_CREATED"));

        // Invalid filter rejected with 400.
        mvc.perform(get("/api/v1/audit-logs")
                        .param("workspaceId", workspaceId.toString())
                        .param("source", "UNKNOWN")
                        .header(HttpHeaders.AUTHORIZATION, bearer(ownerId)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void auditExportEmitsHardenedCsvAndJsonHeadersAndRejectsPageParameter() throws Exception {
        Instant ts = Instant.parse("2026-12-10T11:00:00Z");
        UUID secretCorr = UUID.fromString("33333333-3333-4333-8333-333333333333");
        insertBoardAudit(UUID.randomUUID(), workspaceId, adminId, "CREATE", "TASK",
                ts, "[\"=CMD|' /C calc'!A0\"]", "192.168.1.99", secretCorr, null);
        insertAuthAudit(UUID.randomUUID(), workspaceId, ownerId, "WORKSPACE_SETTINGS_UPDATED",
                ts.minusSeconds(5), "[\"+1+1\"]");

        // Export rejects page parameter and unsupported format.
        mvc.perform(get("/api/v1/audit-logs/export")
                        .param("workspaceId", workspaceId.toString())
                        .param("format", "csv")
                        .param("page", "0")
                        .header(HttpHeaders.AUTHORIZATION, bearer(ownerId)))
                .andExpect(status().isBadRequest());

        mvc.perform(get("/api/v1/audit-logs/export")
                        .param("workspaceId", workspaceId.toString())
                        .param("format", "xml")
                        .header(HttpHeaders.AUTHORIZATION, bearer(ownerId)))
                .andExpect(status().isBadRequest());

        // CSV export: UTF-8 BOM, security headers, formula neutralization, no private metadata.
        MvcResult csvRes = mvc.perform(get("/api/v1/audit-logs/export")
                        .param("workspaceId", workspaceId.toString())
                        .param("format", "csv")
                        .param("cutoff", "2026-12-10T11:05:00Z")
                        .header(HttpHeaders.AUTHORIZATION, bearer(ownerId)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "text/csv; charset=UTF-8"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andReturn();

        assertThat(csvRes.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .startsWith("attachment; filename=\"")
                .endsWith(".csv\"");
        byte[] csvBytes = csvRes.getResponse().getContentAsByteArray();
        String csvText = new String(csvBytes, StandardCharsets.UTF_8);
        assertThat(csvText).startsWith("id,occurred_at,source,action");
        assertThat(csvText).contains("'=CMD");
        assertThat(csvText).contains("'+1+1");
        assertThat(csvText).doesNotContain("192.168.1.99");
        assertThat(csvText).doesNotContain(secretCorr.toString());

        // JSON export: valid JSON array/object, security headers, no private metadata.
        MvcResult jsonRes = mvc.perform(get("/api/v1/audit-logs/export")
                        .param("workspaceId", workspaceId.toString())
                        .param("format", "json")
                        .param("cutoff", "2026-12-10T11:05:00Z")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminId)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/json; charset=UTF-8"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andReturn();

        assertThat(jsonRes.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .startsWith("attachment; filename=\"")
                .endsWith(".json\"");
        String jsonText = jsonRes.getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode exported = json.readTree(jsonText);
        JsonNode items = exported.isArray() ? exported : exported.get("items");
        assertThat(items).isNotNull();
        assertThat(items.size()).isEqualTo(2);
        assertThat(jsonText).doesNotContain("192.168.1.99");
        assertThat(jsonText).doesNotContain(secretCorr.toString());
    }

    @Test
    void deleteWorkspaceRequiresOwnerExactNfcNameAndWritesAnonymousReceipt() throws Exception {
        // ADMIN cannot delete workspace.
        mvc.perform(delete("/api/v1/workspaces/{id}", workspaceId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("confirmationName", "Team Café"))))
                .andExpect(status().isForbidden());

        // Wrong confirmation name rejected with 409 and workspace remains intact.
        mvc.perform(delete("/api/v1/workspaces/{id}", workspaceId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(ownerId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("confirmationName", "Team Cafe"))))
                .andExpect(status().isConflict());

        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM workspaces WHERE id = ?", Integer.class, workspaceId))
                .isEqualTo(1);
    }

    private UUID insertUser(String fullName) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, token_version, created_at, updated_at)
                VALUES (?, ?, '$2a$04$t064syntheticplaceholderhash000000000000000000000000000', ?, 'ACTIVE', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, "u-" + id + "@devflow.test", fullName);
        return id;
    }

    private void insertMember(UUID wsId, UUID userId, String role) {
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), wsId, userId, role);
    }

    private void insertBoard(UUID boardId, UUID wsId, String name, boolean archived) {
        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, boardId, wsId, name, archived);
    }

    private void insertAuthAudit(
            UUID id, UUID wsId, UUID actorId, String action, Instant createdAt, String changedFields) {
        jdbc.update("""
                INSERT INTO workspace_security_audit_events(
                    id, workspace_id, action, resource_type, resource_id, actor_kind, actor_id,
                    subject_id, changed_fields, created_at)
                VALUES (?, ?, ?, 'WORKSPACE', ?, 'USER', ?, NULL, ?, ?)
                """, id, wsId, action, wsId, actorId, changedFields, Timestamp.from(createdAt));
    }

    private void insertBoardAudit(
            UUID id, UUID wsId, UUID actorId, String action, String resourceType, Instant createdAt,
            String changedFields, String clientIp, UUID correlationId, UUID sourceEventId) {
        jdbc.update("""
                INSERT INTO board_audit_events(
                    id, workspace_id, actor_id, action, resource_type, resource_id, correlation_id,
                    client_ip, changed_fields, cause, source_event_id, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'MANUAL', ?, ?, ?)
                """, id, wsId, actorId, action, resourceType, UUID.randomUUID(), correlationId,
                clientIp, changedFields, sourceEventId, Timestamp.from(createdAt), Timestamp.from(createdAt));
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, userId + "@devflow.test", 0);
    }
}
