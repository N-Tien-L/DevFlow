package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.board.internal.repository.TaskCommentReactionRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** H2 API integration tests for T-077 comment emoji reactions and board presence REST endpoints. */
@SpringBootTest(properties = {
        "devflow.board.rate-limit.capacity=10",
        "devflow.board.analytics.rate-limit.capacity=5",
        "devflow.board.tasks.max-request-bytes=512"
})
@AutoConfigureMockMvc
class TaskCommentReactionAndPresenceApiH2IntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private ObjectMapper json;
    @Autowired private MeterRegistry meters;
    @Autowired private TaskCommentReactionRepository reactionRepository;
    @Autowired private PlatformTransactionManager transactionManager;

    private UUID workspaceId;
    private UUID memberA;
    private UUID memberB;
    private UUID outsider;
    private UUID boardId;
    private UUID columnId;
    private UUID taskId;
    private UUID otherTaskId;

    @BeforeEach
    void setUp() {
        memberA = insertUser("Member A");
        memberB = insertUser("Member B");
        outsider = insertUser("Outsider");
        workspaceId = UUID.randomUUID();
        boardId = UUID.randomUUID();
        columnId = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, 'T077 Workspace', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, workspaceId, "t077-" + workspaceId, memberA);
        for (UUID user : List.of(memberA, memberB)) {
            jdbc.update("""
                    INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                    VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """, UUID.randomUUID(), workspaceId, user, user.equals(memberA) ? "OWNER" : "MEMBER");
        }
        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, 'UX Polish Board', false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, boardId, workspaceId);
        jdbc.update("""
                INSERT INTO columns(id, board_id, name, position, status_category, created_at, updated_at)
                VALUES (?, ?, 'To Do', 0, 'TODO', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, columnId, boardId);
        taskId = insertTask(0, "Task One");
        otherTaskId = insertTask(1, "Task Two");
    }

    @Test
    void togglesReactionsIdempotentlyBatchEnrichesCommentsAndPreservesAcrossEdits() throws Exception {
        UUID comment1 = createComment(taskId, memberA, "Great design!");
        UUID comment2 = createComment(taskId, memberB, "Second comment");

        String reactionsPath = "/api/v1/tasks/" + taskId + "/comments/" + comment1 + "/reactions";

        // Member A adds THUMBS_UP -> 201 Created.
        mvc.perform(post(reactionsPath)
                        .header("Authorization", bearer(memberA))
                        .contentType("application/json")
                        .content("{\"emoji\":\"THUMBS_UP\"}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store, private"))
                .andExpect(jsonPath("$.taskId").value(taskId.toString()))
                .andExpect(jsonPath("$.commentId").value(comment1.toString()))
                .andExpect(jsonPath("$.reactions[0].emoji").value("THUMBS_UP"))
                .andExpect(jsonPath("$.reactions[0].count").value(1))
                .andExpect(jsonPath("$.reactions[0].reactedByMe").value(true));

        // Idempotent re-add by Member A -> 200 OK, count stays 1.
        mvc.perform(post(reactionsPath)
                        .header("Authorization", bearer(memberA))
                        .contentType("application/json")
                        .content("{\"emoji\":\"THUMBS_UP\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reactions.length()").value(1))
                .andExpect(jsonPath("$.reactions[0].count").value(1));

        // Member B adds THUMBS_UP and ROCKET on comment1, HEART on comment2.
        mvc.perform(post(reactionsPath)
                        .header("Authorization", bearer(memberB))
                        .contentType("application/json")
                        .content("{\"emoji\":\"THUMBS_UP\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reactions[0].emoji").value("THUMBS_UP"))
                .andExpect(jsonPath("$.reactions[0].count").value(2))
                .andExpect(jsonPath("$.reactions[0].reactedByMe").value(true));

        mvc.perform(post(reactionsPath)
                        .header("Authorization", bearer(memberB))
                        .contentType("application/json")
                        .content("{\"emoji\":\"ROCKET\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reactions.length()").value(2))
                .andExpect(jsonPath("$.reactions[1].emoji").value("ROCKET"))
                .andExpect(jsonPath("$.reactions[1].count").value(1))
                .andExpect(jsonPath("$.reactions[1].reactedByMe").value(true));

        mvc.perform(post("/api/v1/tasks/{taskId}/comments/{commentId}/reactions", taskId, comment2)
                        .header("Authorization", bearer(memberB))
                        .contentType("application/json")
                        .content("{\"emoji\":\"HEART\"}"))
                .andExpect(status().isCreated());

        // GET /comments batch-loads reactions for both comments with viewer-specific reactedByMe flags.
        mvc.perform(get("/api/v1/tasks/{taskId}/comments", taskId)
                        .header("Authorization", bearer(memberA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].id").value(comment1.toString()))
                .andExpect(jsonPath("$.items[0].reactions.length()").value(2))
                .andExpect(jsonPath("$.items[0].reactions[0].emoji").value("THUMBS_UP"))
                .andExpect(jsonPath("$.items[0].reactions[0].count").value(2))
                .andExpect(jsonPath("$.items[0].reactions[0].reactedByMe").value(true))
                .andExpect(jsonPath("$.items[0].reactions[1].emoji").value("ROCKET"))
                .andExpect(jsonPath("$.items[0].reactions[1].count").value(1))
                .andExpect(jsonPath("$.items[0].reactions[1].reactedByMe").value(false))
                .andExpect(jsonPath("$.items[1].id").value(comment2.toString()))
                .andExpect(jsonPath("$.items[1].reactions[0].emoji").value("HEART"))
                .andExpect(jsonPath("$.items[1].reactions[0].reactedByMe").value(false));

        // Editing comment1 preserves its reactions in the PATCH response.
        mvc.perform(patch("/api/v1/tasks/{taskId}/comments/{commentId}", taskId, comment1)
                        .header("Authorization", bearer(memberA))
                        .header("If-Match", "\"comment-" + comment1 + "-v0\"")
                        .contentType("application/json")
                        .content("{\"content\":\"Great updated design!\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reactions.length()").value(2));

        // Member A removes THUMBS_UP -> count becomes 1, reactedByMe becomes false.
        mvc.perform(delete(reactionsPath + "/THUMBS_UP")
                        .header("Authorization", bearer(memberA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reactions[0].emoji").value("THUMBS_UP"))
                .andExpect(jsonPath("$.reactions[0].count").value(1))
                .andExpect(jsonPath("$.reactions[0].reactedByMe").value(false));

        // Idempotent re-DELETE succeeds cleanly without error.
        mvc.perform(delete(reactionsPath + "/THUMBS_UP")
                        .header("Authorization", bearer(memberA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reactions[0].count").value(1));

        // Deleting comment1 cleans up its reactions in H2 parity.
        mvc.perform(delete("/api/v1/tasks/{taskId}/comments/{commentId}", taskId, comment1)
                        .header("Authorization", bearer(memberA))
                        .header("If-Match", "\"comment-" + comment1 + "-v1\""))
                .andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_comment_reactions WHERE comment_id = ?", Long.class, comment1)).isZero();

        // Micrometer counter recorded.
        assertThat(meters.find("devflow.board.comment_reactions").counters()).isNotEmpty();
    }

    @Test
    void enforcesValidationAuthorizationArchiveConflictSizeLimitAndH2Deletes() throws Exception {
        UUID commentId = createComment(taskId, memberA, "Guardrails check");
        String path = "/api/v1/tasks/" + taskId + "/comments/" + commentId + "/reactions";

        // Unauthenticated -> 401.
        mvc.perform(post(path).contentType("application/json").content("{\"emoji\":\"HEART\"}"))
                .andExpect(status().isUnauthorized());

        // Outsider -> generic 404.
        mvc.perform(post(path)
                        .header("Authorization", bearer(outsider))
                        .contentType("application/json")
                        .content("{\"emoji\":\"HEART\"}"))
                .andExpect(status().isNotFound());

        // Foreign comment / task mismatch -> generic 404.
        mvc.perform(post("/api/v1/tasks/{taskId}/comments/{commentId}/reactions", otherTaskId, commentId)
                        .header("Authorization", bearer(memberA))
                        .contentType("application/json")
                        .content("{\"emoji\":\"HEART\"}"))
                .andExpect(status().isNotFound());

        // Invalid emoji token, numeric ordinal, unknown field, and bad DELETE path -> 400 RFC 7807 ProblemDetail.
        mvc.perform(post(path)
                        .header("Authorization", bearer(memberA))
                        .contentType("application/json")
                        .content("{\"emoji\":\"FIRE\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REACTION_EMOJI"));
        mvc.perform(post(path)
                        .header("Authorization", bearer(memberA))
                        .contentType("application/json")
                        .content("{\"emoji\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REACTION_EMOJI"));
        mvc.perform(post(path)
                        .header("Authorization", bearer(memberA))
                        .contentType("application/json")
                        .content("{\"emoji\":\"HEART\",\"extra\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNKNOWN_FIELDS"));
        mvc.perform(delete(path + "/thumbs_up")
                        .header("Authorization", bearer(memberA)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REACTION_EMOJI"));

        // Oversized body -> 413 PAYLOAD_TOO_LARGE from TaskRequestSizeLimitFilter.
        mvc.perform(post(path)
                        .header("Authorization", bearer(memberA))
                        .contentType("application/json")
                        .content("{\"emoji\":\"HEART\",\"pad\":\"" + "x".repeat(600) + "\"}"))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));

        // Archived task -> 409 TASK_ARCHIVED; archived board -> 409 BOARD_ARCHIVED.
        jdbc.update("UPDATE tasks SET is_archived = true WHERE id = ?", taskId);
        mvc.perform(post(path)
                        .header("Authorization", bearer(memberA))
                        .contentType("application/json")
                        .content("{\"emoji\":\"HEART\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_ARCHIVED"));
        jdbc.update("UPDATE tasks SET is_archived = false WHERE id = ?", taskId);

        jdbc.update("UPDATE boards SET is_archived = true WHERE id = ?", boardId);
        mvc.perform(post(path)
                        .header("Authorization", bearer(memberA))
                        .contentType("application/json")
                        .content("{\"emoji\":\"HEART\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOARD_ARCHIVED"));
        jdbc.update("UPDATE boards SET is_archived = false WHERE id = ?", boardId);

        // Add reactions and verify H2 cascade parity JPQL deleteByTaskId / deleteByBoardId queries execute cleanly.
        mvc.perform(post(path)
                        .header("Authorization", bearer(memberA))
                        .contentType("application/json")
                        .content("{\"emoji\":\"EYES\"}"))
                .andExpect(status().isCreated());
        UUID otherComment = createComment(otherTaskId, memberB, "Board delete comment");
        mvc.perform(post("/api/v1/tasks/{taskId}/comments/{commentId}/reactions", otherTaskId, otherComment)
                        .header("Authorization", bearer(memberB))
                        .contentType("application/json")
                        .content("{\"emoji\":\"LAUGH\"}"))
                .andExpect(status().isCreated());

        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> reactionRepository.deleteByTaskId(taskId));
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_comment_reactions WHERE comment_id = ?", Long.class, commentId)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_comment_reactions WHERE comment_id = ?", Long.class, otherComment))
                .isEqualTo(1L);

        tx.executeWithoutResult(status -> reactionRepository.deleteByBoardId(boardId));
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_comment_reactions WHERE comment_id = ?", Long.class, otherComment))
                .isZero();
    }

    @Test
    void enforcesRateLimitsOnReactionsAndPresenceEndpointAndHidesForeignBoardPresence() throws Exception {
        UUID rateUser = insertUser("Rate Limited User");
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, 'MEMBER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), workspaceId, rateUser);
        UUID commentId = createComment(taskId, memberA, "Rate test");
        String reactionPath = "/api/v1/tasks/" + taskId + "/comments/" + commentId + "/reactions";

        // Presence REST: unauthenticated 401, outsider generic 404, member 200.
        mvc.perform(get("/api/v1/boards/{boardId}/presence", boardId))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/boards/{boardId}/presence", boardId)
                        .header("Authorization", bearer(outsider)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/boards/{boardId}/presence", boardId)
                        .header("Authorization", bearer(rateUser)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store, private"))
                .andExpect(jsonPath("$.boardId").value(boardId.toString()))
                .andExpect(jsonPath("$.memberCount").value(0));

        // Exhaust analytics rate limiter (capacity=5) -> 429 + Retry-After.
        for (int i = 0; i < 4; i++) {
            mvc.perform(get("/api/v1/boards/{boardId}/presence", boardId)
                            .header("Authorization", bearer(rateUser)))
                    .andExpect(status().isOk());
        }
        mvc.perform(get("/api/v1/boards/{boardId}/presence", boardId)
                        .header("Authorization", bearer(rateUser)))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));

        // Exhaust mutation rate limiter (capacity=10) -> 429 + Retry-After.
        for (int i = 0; i < 10; i++) {
            mvc.perform(post(reactionPath)
                            .header("Authorization", bearer(rateUser))
                            .contentType("application/json")
                            .content("{\"emoji\":\"HOORAY\"}"))
                    .andExpect(status().is2xxSuccessful());
        }
        mvc.perform(post(reactionPath)
                        .header("Authorization", bearer(rateUser))
                        .contentType("application/json")
                        .content("{\"emoji\":\"HOORAY\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));
    }

    private UUID createComment(UUID targetTaskId, UUID authorId, String content) throws Exception {
        var res = mvc.perform(post("/api/v1/tasks/{taskId}/comments", targetTaskId)
                        .header("Authorization", bearer(authorId))
                        .contentType("application/json")
                        .content("{\"content\":\"" + content + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(json.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID insertUser(String fullName) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, created_at, updated_at)
                VALUES (?, ?, 'test-hash', ?, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, "user-" + id + "@devflow.test", fullName);
        return id;
    }

    private UUID insertTask(int position, String title) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO tasks(id, column_id, title, position, priority, version, is_archived,
                    task_number, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'MEDIUM', 0, false, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, columnId, title, position, position + 1);
        return id;
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, "user-" + userId + "@devflow.test");
    }
}
