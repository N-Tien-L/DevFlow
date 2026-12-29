package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.micrometer.core.instrument.MeterRegistry;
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

/** Verifies BoardAnalyticsRateLimiter enforces 429 + Retry-After on GET /boards/{id}/schedule. */
@SpringBootTest(properties = {
        "devflow.board.analytics.rate-limit.capacity=2",
        "devflow.board.analytics.rate-limit.refill-seconds=60"
})
@AutoConfigureMockMvc
class BoardScheduleRateLimitH2IntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtTokenProvider tokenProvider;
    @Autowired private MeterRegistry meterRegistry;

    private UUID memberId;
    private UUID boardId;

    @BeforeEach
    void setUp() throws Exception {
        memberId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, created_at, updated_at)
                VALUES (?, ?, 'test-hash', 'Rate User', 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, memberId, "rate-" + memberId + "@devflow.test");
        UUID workspaceId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, 'Rate WS', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, workspaceId, "rate-ws-" + workspaceId, memberId);
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, 'OWNER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), workspaceId, memberId);

        MvcResult created = mockMvc.perform(post("/api/v1/boards")
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("workspaceId", workspaceId, "name", "Rate Board"))))
                .andExpect(status().isCreated())
                .andReturn();
        boardId = UUID.fromString(objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText());
    }

    @Test
    void enforcesAnalyticsRateLimitWithRetryAfterOnScheduleEndpoint() throws Exception {
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(get("/api/v1/boards/{boardId}/schedule", boardId)
                            .header("Authorization", bearer(memberId))
                            .param("from", "2026-12-01")
                            .param("to", "2026-12-31"))
                    .andExpect(status().isOk());
        }

        mockMvc.perform(get("/api/v1/boards/{boardId}/schedule", boardId)
                        .header("Authorization", bearer(memberId))
                        .param("from", "2026-12-01")
                        .param("to", "2026-12-31"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"))
                .andExpect(jsonPath("$.retryAfterSeconds").isNumber());

        assertThat(meterRegistry.find("devflow.board.schedule.requests").tag("outcome", "rate_limited").counter())
                .isNotNull();
        assertThat(meterRegistry.find("devflow.board.schedule.requests").tag("outcome", "rate_limited").counter().count())
                .isGreaterThanOrEqualTo(1.0);
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokenProvider.generateAccessToken(userId, userId + "@devflow.test");
    }
}
