package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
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
 * T-076 H2 API integration tests covering hardened CSV & PDF board exports: headers, UTF-8 BOM,
 * OWASP formula-injection neutralization, custom fields, archived toggle, valid OpenPDF output with
 * Vietnamese diacritics, foreign board 404, invalid days 400, rate-limit 429 + Retry-After, and
 * Micrometer counters.
 */
@SpringBootTest(properties = {
        "devflow.board.rate-limit.capacity=50",
        "devflow.board.analytics.rate-limit.capacity=4"
})
@AutoConfigureMockMvc
class BoardExportApiH2IntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private ObjectMapper json;
    @Autowired private MeterRegistry meters;

    private UUID workspaceId;
    private UUID adminId;
    private UUID memberId;
    private UUID outsiderId;
    private UUID boardId;
    private UUID todoColId;
    private UUID doneColId;
    private UUID activeTaskId;
    private UUID archivedTaskId;

    @BeforeEach
    void setUp() {
        adminId = insertUser("Lê Viết Xuân");
        memberId = insertUser("Tiến Lâm");
        outsiderId = insertUser("Outsider User");
        workspaceId = UUID.randomUUID();
        boardId = UUID.randomUUID();
        todoColId = UUID.randomUUID();
        doneColId = UUID.randomUUID();
        activeTaskId = UUID.randomUUID();
        archivedTaskId = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, 'Export WS', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, workspaceId, "export-" + workspaceId, adminId);
        insertMember(workspaceId, adminId, "ADMIN");
        insertMember(workspaceId, memberId, "MEMBER");

        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, 'Kế hoạch Đợt 1', false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, boardId, workspaceId);
        jdbc.update("""
                INSERT INTO columns(id, board_id, name, position, status_category, created_at, updated_at)
                VALUES (?, ?, 'Cần làm', 0, 'TODO', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
                       (?, ?, 'Hoàn thành', 1, 'DONE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, todoColId, boardId, doneColId, boardId);
        jdbc.update("""
                INSERT INTO tasks(id, column_id, title, position, priority, issue_type, story_points, assignee_id, is_archived, version, created_at, updated_at)
                VALUES (?, ?, '=HYPERLINK("https://evil.com","Click")', 0, 'URGENT', 'BUG', 5, ?, false, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
                       (?, ?, 'Archived Secret Task', 0, 'LOW', 'TASK', 1, ?, true, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, activeTaskId, todoColId, adminId, archivedTaskId, doneColId, memberId);
    }

    @Test
    void exportsFormulaSafeCsvAndSanitizedPdfWithCustomFieldsAndMetrics() throws Exception {
        UUID envField = createField(adminId, Map.of("name", "Environment", "fieldType", "TEXT"));
        UUID deltaField = createField(adminId, Map.of("name", "Delta", "fieldType", "NUMBER"));
        UUID sevField = createField(adminId, Map.of(
                "name", "Severity", "fieldType", "SELECT", "options", List.of("+1+1", "@SUM(A1)")));
        UUID dateField = createField(adminId, Map.of("name", "Target Date", "fieldType", "DATE"));

        String valuesJson = """
                {
                  "values": [
                    {"fieldId": "%s", "value": "Prod, \\"AP\\"\\nLine 2"},
                    {"fieldId": "%s", "value": -2},
                    {"fieldId": "%s", "value": "+1+1"},
                    {"fieldId": "%s", "value": "2026-12-31"}
                  ]
                }
                """.formatted(envField, deltaField, sevField, dateField);
        mvc.perform(put("/api/v1/tasks/{taskId}/custom-fields", activeTaskId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(valuesJson))
                .andExpect(status().isOk());

        // Insert a pre-1582 ISO date directly on the archived task to verify both W1 (excluded when
        // includeArchived=false) and W2 (JDBC 4.2 LocalDate reads pre-1582 dates without Julian shift).
        jdbc.update("""
                INSERT INTO task_custom_field_values(id, task_id, field_id, date_value, updated_at)
                VALUES (?, ?, ?, DATE '1200-03-15', CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), archivedTaskId, dateField);

        double csvBefore = exportMetric("csv", "success");
        double pdfBefore = exportMetric("pdf", "success");

        // 1. Export CSV (active tasks only by default).
        MvcResult csvResult = mvc.perform(get("/api/v1/boards/{boardId}/export/csv", boardId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "text/csv;charset=UTF-8"))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"board-ke-hoach-dot-1.csv\""))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andReturn();

        byte[] csvBytes = csvResult.getResponse().getContentAsByteArray();
        assertThat(csvBytes[0]).isEqualTo((byte) 0xEF);
        assertThat(csvBytes[1]).isEqualTo((byte) 0xBB);
        assertThat(csvBytes[2]).isEqualTo((byte) 0xBF);
        String csvText = new String(csvBytes, 3, csvBytes.length - 3, StandardCharsets.UTF_8);

        assertThat(csvText).contains("Board Progress Summary");
        assertThat(csvText).contains("Kế hoạch Đợt 1");
        assertThat(csvText).contains("Lê Viết Xuân");
        assertThat(csvText).contains("\"'=HYPERLINK(\"\"https://evil.com\"\",\"\"Click\"\")\"");
        assertThat(csvText).contains("\"Prod, \"\"AP\"\"\nLine 2\"");
        assertThat(csvText).contains("'-2");
        assertThat(csvText).contains("'+1+1");
        assertThat(csvText).contains("2026-12-31");
        assertThat(csvText).doesNotContain("Archived Secret Task");
        assertThat(csvText).doesNotContain("1200-03-15");

        // 2. Export CSV with includeArchived=true includes archived task and its pre-1582 date verbatim.
        MvcResult archivedCsvResult = mvc.perform(
                        get("/api/v1/boards/{boardId}/export/csv?includeArchived=true", boardId)
                                .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andReturn();
        String archivedCsvText = new String(
                archivedCsvResult.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(archivedCsvText).contains("Archived Secret Task");
        assertThat(archivedCsvText).contains("1200-03-15");

        // 3. Export PDF returns valid %PDF- document containing Vietnamese board name, metrics & custom fields.
        MvcResult pdfResult = mvc.perform(get("/api/v1/boards/{boardId}/export/pdf", boardId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PDF_VALUE))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"board-ke-hoach-dot-1.pdf\""))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andReturn();

        byte[] pdfBytes = pdfResult.getResponse().getContentAsByteArray();
        assertThat(new String(pdfBytes, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        try (PdfReader reader = new PdfReader(pdfBytes)) {
            assertThat(reader.getNumberOfPages()).isGreaterThanOrEqualTo(1);
            String extracted = new PdfTextExtractor(reader).getTextFromPage(1);
            assertThat(extracted).contains("Kế hoạch Đợt 1");
            assertThat(extracted).contains("Progress Summary");
            assertThat(extracted).contains("Lê Viết Xuân");
            assertThat(extracted).contains("Environment");
            assertThat(extracted).contains("2026-12-31");
            assertThat(extracted).doesNotContain("Archived Secret Task");
        }

        assertThat(exportMetric("csv", "success")).isEqualTo(csvBefore + 2.0);
        assertThat(exportMetric("pdf", "success")).isEqualTo(pdfBefore + 1.0);
    }

    @Test
    void enforcesForeignBoard404InvalidDays400AndRateLimit429WithRetryAfter() throws Exception {
        // Non-member receives generic 404 on both CSV and PDF.
        mvc.perform(get("/api/v1/boards/{boardId}/export/csv", boardId)
                        .header("Authorization", bearer(outsiderId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(get("/api/v1/boards/{boardId}/export/pdf", boardId)
                        .header("Authorization", bearer(outsiderId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));

        // Invalid days parameter outside 7..90 rejected with 400 INVALID_WINDOW_DAYS.
        mvc.perform(get("/api/v1/boards/{boardId}/export/pdf?days=3", boardId)
                        .header("Authorization", bearer(adminId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_WINDOW_DAYS"));
        mvc.perform(get("/api/v1/boards/{boardId}/export/csv?days=95", boardId)
                        .header("Authorization", bearer(adminId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_WINDOW_DAYS"));

        // Rate limit capacity=4 for this test class: exhaust adminId's 2 remaining tokens then expect 429 + Retry-After.
        mvc.perform(get("/api/v1/boards/{boardId}/export/csv", boardId)
                        .header("Authorization", bearer(adminId)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/boards/{boardId}/export/pdf", boardId)
                        .header("Authorization", bearer(adminId)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/boards/{boardId}/export/csv", boardId)
                        .header("Authorization", bearer(adminId)))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));
    }

    private UUID createField(UUID actorId, Map<String, Object> body) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/boards/{boardId}/custom-fields", boardId)
                        .header("Authorization", bearer(actorId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(json.readTree(result.getResponse().getContentAsString()).get("id").asText());
    }

    private double exportMetric(String format, String outcome) {
        var counter = meters.find("devflow.board.exports")
                .tag("format", format)
                .tag("outcome", outcome)
                .counter();
        return counter == null ? 0.0 : counter.count();
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, userId + "@devflow.test", 0);
    }

    private UUID insertUser(String fullName) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, token_version, created_at, updated_at)
                VALUES (?, ?, 'hash', ?, 'ACTIVE', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, id + "@devflow.test", fullName);
        return id;
    }

    private void insertMember(UUID wsId, UUID userId, String role) {
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), wsId, userId, role);
    }
}
