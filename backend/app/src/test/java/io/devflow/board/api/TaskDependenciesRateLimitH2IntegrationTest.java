package io.devflow.board.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.auth.internal.security.JwtTokenProvider;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** Verifies per-actor mutation rate limiting (429 + Retry-After) on link and estimation endpoints. */
@SpringBootTest(properties = {"devflow.board.rate-limit.capacity=2"})
@AutoConfigureMockMvc
class TaskDependenciesRateLimitH2IntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider tokenProvider;

    private UUID actorId;
    private UUID taskA;
    private UUID taskB;
    private UUID taskC;

    @BeforeEach
    void setUp() {
        actorId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID boardId = UUID.randomUUID();
        UUID columnId = UUID.randomUUID();
        taskA = UUID.randomUUID();
        taskB = UUID.randomUUID();
        taskC = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, created_at, updated_at)
                VALUES (?, ?, 'hash', 'Rate Test', 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, actorId, "rate-" + actorId + "@devflow.test");
        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, 'Rate WS', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, workspaceId, "rate-" + workspaceId, actorId);
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, 'OWNER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), workspaceId, actorId);
        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, 'Rate Board', false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, boardId, workspaceId);
        jdbc.update("""
                INSERT INTO columns(id, board_id, name, position, status_category, created_at, updated_at)
                VALUES (?, ?, 'To Do', 0, 'TODO', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, columnId, boardId);
        insertTask(taskA, columnId, "A", 0);
        insertTask(taskB, columnId, "B", 1);
        insertTask(taskC, columnId, "C", 2);
    }

    @Test
    void enforcesPerActorRateLimitWithRetryAfterOnLinksAndEstimationPatch() throws Exception {
        String auth = "Bearer " + tokenProvider.generateAccessToken(actorId, actorId + "@devflow.test");
        String etag = mockMvc.perform(get("/api/v1/tasks/{taskId}", taskA).header("Authorization", auth))
                .andExpect(status().isOk())
                .andReturn().getResponse().getHeader("ETag");

        // Token 1: link create succeeds.
        mockMvc.perform(post("/api/v1/tasks/{taskId}/links", taskA)
                        .header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"direction\":\"BLOCKS\",\"targetTaskId\":\"" + taskB + "\"}"))
                .andExpect(status().isCreated());

        // Token 2: estimation patch succeeds.
        String nextEtag = mockMvc.perform(patch("/api/v1/tasks/{taskId}", taskA)
                        .header("Authorization", auth)
                        .header("If-Match", etag)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"issueType\":\"BUG\",\"storyPoints\":3}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getHeader("ETag");

        // Token 3: link create hits 429 with Retry-After.
        mockMvc.perform(post("/api/v1/tasks/{taskId}/links", taskA)
                        .header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"direction\":\"BLOCKS\",\"targetTaskId\":\"" + taskC + "\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));

        // Estimation patch also hits 429 with Retry-After.
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", taskA)
                        .header("Authorization", auth)
                        .header("If-Match", nextEtag)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"storyPoints\":5}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));
    }

    private void insertTask(UUID id, UUID columnId, String title, int position) {
        jdbc.update("""
                INSERT INTO tasks(id, column_id, title, position, priority, is_archived, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'MEDIUM', false, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, columnId, title, position);
    }
}
