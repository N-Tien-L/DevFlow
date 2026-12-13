package io.devflow.board.api;

import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;

/** Verifies per-actor rate limiting (429 + Retry-After) on T-069 sprint mutations and report endpoints. */
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(properties = {
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "spring.ai.model.image=none",
        "spring.ai.model.moderation=none",
        "spring.ai.model.audio.speech=none",
        "spring.ai.model.audio.transcription=none",
        "devflow.board.rate-limit.capacity=2",
        "devflow.board.rate-limit.refill-seconds=60",
        "devflow.board.analytics.rate-limit.capacity=2",
        "devflow.board.analytics.rate-limit.refill-seconds=60"
})
class BacklogAndSprintRateLimitH2IntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private JwtTokenProvider tokens;

    private UUID actorMutation;
    private UUID actorReport;
    private UUID workspaceId;
    private UUID boardId;

    @BeforeEach
    void setUp() {
        actorMutation = insertUser("rl-mut");
        actorReport = insertUser("rl-rep");
        workspaceId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, 'RL WS', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, workspaceId, "rl-" + workspaceId, actorMutation);
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, 'OWNER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), workspaceId, actorMutation);
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, 'MEMBER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), workspaceId, actorReport);

        boardId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, 'RL Board', false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, boardId, workspaceId);
    }

    @Test
    void throttlesSprintMutationsWith429AndRetryAfter() throws Exception {
        for (int i = 1; i <= 2; i++) {
            mockMvc.perform(post("/api/v1/boards/{boardId}/sprints", boardId)
                            .header("Authorization", bearer(actorMutation))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("name", "Sprint " + i))))
                    .andExpect(status().isCreated());
        }

        mockMvc.perform(post("/api/v1/boards/{boardId}/sprints", boardId)
                        .header("Authorization", bearer(actorMutation))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Sprint 3"))))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", notNullValue()))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));
    }

    @Test
    void throttlesAdvancedReportsWith429AndRetryAfter() throws Exception {
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/cycle-time", boardId)
                        .header("Authorization", bearer(actorReport)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/workload", boardId)
                        .header("Authorization", bearer(actorReport)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/burndown", boardId)
                        .header("Authorization", bearer(actorReport)))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", notNullValue()))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));
    }

    private UUID insertUser(String prefix) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, created_at, updated_at)
                VALUES (?, ?, 'hash', ?, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, prefix + "-" + id + "@devflow.test", prefix);
        return id;
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, userId + "@devflow.test", 0);
    }
}
