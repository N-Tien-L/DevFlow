package io.devflow.board.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** Verifies rate limiting (429 + Retry-After) across T-075 automation, template, and recurring endpoints. */
@SpringBootTest(properties = {
        "devflow.board.rate-limit.capacity=2",
        "devflow.board.rate-limit.refill-seconds=60"
})
@AutoConfigureMockMvc
class BoardAutomationRateLimitH2IntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private ObjectMapper json;

    private UUID ownerId;
    private UUID boardId;
    private UUID columnId;

    @BeforeEach
    void setUp() {
        ownerId = UUID.randomUUID();
        UUID wsId = UUID.randomUUID();
        boardId = UUID.randomUUID();
        columnId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, token_version, created_at, updated_at)
                VALUES (?, ?, 'hash', 'Owner', 'ACTIVE', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, ownerId, "rl-" + ownerId + "@devflow.test");
        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, 'RL WS', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, wsId, "rl-" + wsId, ownerId);
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, 'OWNER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), wsId, ownerId);
        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, 'RL Board', false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, boardId, wsId);
        jdbc.update("""
                INSERT INTO columns(id, board_id, name, position, status_category, created_at, updated_at)
                VALUES (?, ?, 'To Do', 0, 'TODO', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, columnId, boardId);
    }

    @Test
    void enforcesRateLimitWithRetryAfterOnAutomationTemplateAndRecurringMutations() throws Exception {
        String auth = "Bearer " + tokens.generateAccessToken(ownerId, "rl@devflow.test", 0);

        mvc.perform(post("/api/v1/boards/{boardId}/automation-rules", boardId)
                        .header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "Rule 1",
                                "triggerType", "TASK_CREATED",
                                "actionType", "SET_PRIORITY",
                                "actionConfig", Map.of("priority", "HIGH")))))
                .andExpect(status().isCreated());

        mvc.perform(post("/api/v1/boards/{boardId}/task-templates", boardId)
                        .header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Tpl 1\"}"))
                .andExpect(status().isCreated());

        // 3rd mutation hits shared BoardRateLimiter -> 429 + Retry-After
        mvc.perform(post("/api/v1/boards/{boardId}/recurring-tasks", boardId)
                        .header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "columnId", columnId,
                                "title", "Blocked Recurring",
                                "cadence", "DAILY",
                                "intervalValue", 1))))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));
    }
}
