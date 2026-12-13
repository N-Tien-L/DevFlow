package io.devflow.board.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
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

/** Verifies rate limiting (429 + Retry-After) on custom field definition & value mutations (T-076). */
@SpringBootTest(properties = {
        "devflow.board.rate-limit.capacity=2"
})
@AutoConfigureMockMvc
class BoardCustomFieldsRateLimitH2IntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private ObjectMapper json;

    private UUID adminId;
    private UUID boardId;
    private UUID taskId;

    @BeforeEach
    void setUp() {
        adminId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        boardId = UUID.randomUUID();
        UUID columnId = UUID.randomUUID();
        taskId = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, token_version, created_at, updated_at)
                VALUES (?, ?, 'hash', 'Rate Admin', 'ACTIVE', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, adminId, adminId + "@devflow.test");
        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, 'Rate WS', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, workspaceId, "rate-" + workspaceId, adminId);
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, 'ADMIN', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), workspaceId, adminId);
        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, 'Rate Board', false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, boardId, workspaceId);
        jdbc.update("""
                INSERT INTO columns(id, board_id, name, position, status_category, created_at, updated_at)
                VALUES (?, ?, 'To Do', 0, 'TODO', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, columnId, boardId);
        jdbc.update("""
                INSERT INTO tasks(id, column_id, title, position, priority, issue_type, is_archived, version, created_at, updated_at)
                VALUES (?, ?, 'Rate Task', 0, 'MEDIUM', 'TASK', false, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, taskId, columnId);
    }

    @Test
    void returns429WithRetryAfterWhenCustomFieldMutationBudgetIsExhausted() throws Exception {
        String auth = "Bearer " + tokens.generateAccessToken(adminId, adminId + "@devflow.test", 0);

        MvcResult created = mvc.perform(post("/api/v1/boards/{boardId}/custom-fields", boardId)
                        .header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Env", "fieldType", "TEXT"))))
                .andExpect(status().isCreated())
                .andReturn();
        String fieldId = json.readTree(created.getResponse().getContentAsString()).get("id").asText();

        mvc.perform(put("/api/v1/tasks/{taskId}/custom-fields", taskId)
                        .header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"values\":[{\"fieldId\":\"" + fieldId + "\",\"value\":\"Prod\"}]}"))
                .andExpect(status().isOk());

        mvc.perform(put("/api/v1/tasks/{taskId}/custom-fields", taskId)
                        .header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"values\":[{\"fieldId\":\"" + fieldId + "\",\"value\":\"Staging\"}]}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));
    }
}
