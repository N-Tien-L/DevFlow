package io.devflow.ai.internal.summary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.TestAiApplication;
import io.devflow.ai.internal.support.TestActors;
import io.devflow.ai.internal.support.TestBoardDirectory;
import io.devflow.ai.internal.support.TestGitCiDirectory;
import io.devflow.ai.internal.support.TestMembershipDirectory;
import io.devflow.board.api.TaskCommentExcerpt;
import io.devflow.board.api.TaskCommentThread;
import io.devflow.board.api.TaskContext;
import io.devflow.common.event.DevFlowEvent;
import io.devflow.common.event.WorkspaceMembershipCheckRequestedEvent;
import io.devflow.gitci.api.TaskGitCiSummary;
import io.devflow.gitci.api.TaskGitCommitSummary;
import io.devflow.gitci.api.TaskGitPrSummary;
import io.devflow.gitci.api.TaskGitSummary;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes = TestAiApplication.class, properties = {
        "devflow.ai.rate-limit.capacity=3",
        "devflow.ai.rate-limit.period=1h"
})
@AutoConfigureMockMvc
@RecordApplicationEvents
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("POST /api/v1/ai/tasks/{taskId}/summary (deterministic fallback mode)")
class TaskSummaryApiIntegrationTest {

    private static final String COMMENT_CANARY = "SECRET-COMMENT-CANARY-7731";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TestMembershipDirectory membershipDirectory;

    @Autowired
    private TestBoardDirectory boardDirectory;

    @Autowired
    private TestGitCiDirectory gitCiDirectory;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private ApplicationEvents events;

    private UUID userId;
    private UUID workspaceId;
    private UUID boardId;
    private UUID taskId;

    @BeforeEach
    void setUp() {
        boardDirectory.clear();
        gitCiDirectory.clear();
        userId = UUID.randomUUID();
        workspaceId = UUID.randomUUID();
        boardId = UUID.randomUUID();
        taskId = UUID.randomUUID();
        membershipDirectory.addMember(userId, workspaceId);
        TestActors.signIn(userId);

        boardDirectory.setTaskContext(taskId, new TaskContext(workspaceId, boardId, userId, true));
        boardDirectory.setCommentThread(new TaskCommentThread(
                taskId, workspaceId, boardId, "Retry payment webhook", "Handle transient 502s",
                "IN_PROGRESS", true, 2, false,
                List.of(
                        new TaskCommentExcerpt(UUID.randomUUID(), "Bob", "Add jitter too " + COMMENT_CANARY,
                                Instant.parse("2026-12-01T11:00:00Z")),
                        new TaskCommentExcerpt(UUID.randomUUID(), "Alice", "Let us use exponential backoff",
                                Instant.parse("2026-12-01T10:00:00Z")))));
    }

    @AfterEach
    void tearDown() {
        TestActors.signOut();
    }

    @Test
    @DisplayName("accepts empty POST body without Content-Type, returns structured summary, zero writes, no PII/comment logged")
    void summarizesWithEmptyBodyAndRecordsCleanMetricsAndLogs(CapturedOutput output) throws Exception {
        double before = summaryRequests("success");

        mockMvc.perform(post("/api/v1/ai/tasks/{taskId}/summary", taskId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.workspaceId").value(workspaceId.toString()))
                .andExpect(jsonPath("$.taskId").value(taskId.toString()))
                .andExpect(jsonPath("$.overview").isNotEmpty())
                .andExpect(jsonPath("$.decisions").isArray())
                .andExpect(jsonPath("$.openQuestions").isArray())
                .andExpect(jsonPath("$.nextActions").isArray())
                .andExpect(jsonPath("$.includedCommentCount").value(2))
                .andExpect(jsonPath("$.totalCommentCount").value(2))
                .andExpect(jsonPath("$.truncated").value(false))
                .andExpect(jsonPath("$.selectionStrategy").value("ALL"))
                .andExpect(jsonPath("$.gitContextIncluded").value(false))
                .andExpect(jsonPath("$.gitContext").doesNotExist());

        assertThat(summaryRequests("success")).isEqualTo(before + 1);
        assertThat(meterRegistry.timer("devflow.ai.request.latency", "feature", "task_summary", "result", "success")
                .count()).isGreaterThanOrEqualTo(1);
        // Only read-only membership check event; zero board writes or task events.
        assertThat(events.stream(DevFlowEvent.class))
                .allMatch(WorkspaceMembershipCheckRequestedEvent.class::isInstance)
                .hasSize(1);
        assertThat(output).doesNotContain(COMMENT_CANARY, userId.toString());
    }

    @Test
    @DisplayName("accepts optional workspaceId JSON body and includes optional Git/CI context when present")
    void includesOptionalGitContextWhenPresent() throws Exception {
        Instant commitTime = Instant.parse("2026-12-01T12:00:00Z");
        gitCiDirectory.setTaskGitSummary(workspaceId, new TaskGitSummary(
                taskId,
                2,
                new TaskGitCommitSummary("1234567890abcdef", "1234567", "feat: add retry jitter", "https://ex/c",
                        commitTime, "org/devflow"),
                1,
                1,
                new TaskGitPrSummary(88, "Add retry jitter", "OPEN", "https://ex/pr/88", "feat/retry",
                        commitTime, "org/devflow"),
                new TaskGitCiSummary("PASSED", "success", 0, "5001", 1, "1234567890abcdef", "org/devflow",
                        "https://ex/run/5001", commitTime, false)));

        mockMvc.perform(post("/api/v1/ai/tasks/{taskId}/summary", taskId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("workspaceId", workspaceId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gitContextIncluded").value(true))
                .andExpect(jsonPath("$.gitContext.commitCount").value(2))
                .andExpect(jsonPath("$.gitContext.latestCommitShortSha").value("1234567"))
                .andExpect(jsonPath("$.gitContext.primaryPrNumber").value(88))
                .andExpect(jsonPath("$.gitContext.ciStatus").value("PASSED"));
    }

    @Test
    @DisplayName("anti-oracle: missing task, non-member, and workspace mismatch return identical 403 ProblemDetail without reads")
    void uniform403AcrossMissingNonMemberAndMismatch() throws Exception {
        UUID missingTask = UUID.randomUUID();
        UUID foreignWorkspace = UUID.randomUUID();
        UUID foreignTask = UUID.randomUUID();
        boardDirectory.setTaskContext(foreignTask, new TaskContext(foreignWorkspace, UUID.randomUUID(), null, true));

        String missingBody = mockMvc.perform(post("/api/v1/ai/tasks/{taskId}/summary", missingTask))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ACCESS_DENIED"))
                .andReturn().getResponse().getContentAsString();

        String nonMemberBody = mockMvc.perform(post("/api/v1/ai/tasks/{taskId}/summary", foreignTask))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ACCESS_DENIED"))
                .andReturn().getResponse().getContentAsString();

        // Caller IS a member of workspaceId, but supplies workspaceId for a task in foreignWorkspace.
        String mismatchBody = mockMvc.perform(post("/api/v1/ai/tasks/{taskId}/summary", foreignTask)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("workspaceId", workspaceId))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ACCESS_DENIED"))
                .andReturn().getResponse().getContentAsString();

        JsonNode m1 = objectMapper.readTree(missingBody);
        JsonNode m2 = objectMapper.readTree(nonMemberBody);
        JsonNode m3 = objectMapper.readTree(mismatchBody);
        assertThat(m1.path("status").asInt()).isEqualTo(m2.path("status").asInt()).isEqualTo(m3.path("status").asInt());
        assertThat(m1.path("code").asText()).isEqualTo(m2.path("code").asText()).isEqualTo(m3.path("code").asText());
        assertThat(m1.path("detail").asText()).isEqualTo(m2.path("detail").asText()).isEqualTo(m3.path("detail").asText());

        assertThat(boardDirectory.commentThreadReads()).isZero();
        assertThat(gitCiDirectory.summaryReads()).isZero();
    }

    @Test
    @DisplayName("archived task returns 409 TASK_ARCHIVED to member, 403 to non-member, and 401 when unauthenticated")
    void archivedAndAuthResponses() throws Exception {
        boardDirectory.setTaskContext(taskId, new TaskContext(workspaceId, boardId, userId, false));

        mockMvc.perform(post("/api/v1/ai/tasks/{taskId}/summary", taskId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_ARCHIVED"));
        assertThat(boardDirectory.commentThreadReads()).isZero();

        UUID outsider = UUID.randomUUID();
        TestActors.signIn(outsider);
        mockMvc.perform(post("/api/v1/ai/tasks/{taskId}/summary", taskId))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ACCESS_DENIED"));

        TestActors.signOut();
        mockMvc.perform(post("/api/v1/ai/tasks/{taskId}/summary", taskId))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
    }

    @Test
    @DisplayName("returns 400 AI_SUMMARY_NO_INPUT when card has 0 comments and no Git context")
    void rejectsNoInputCard() throws Exception {
        boardDirectory.setCommentThread(new TaskCommentThread(
                taskId, workspaceId, boardId, "Empty card", "", "TODO", true, 0, false, List.of()));

        mockMvc.perform(post("/api/v1/ai/tasks/{taskId}/summary", taskId))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("AI_SUMMARY_NO_INPUT"));
    }

    @Test
    @DisplayName("shares per-user AiRateLimiter bucket across AI features and returns 429 with Retry-After")
    void sharesRateLimiterAcrossAiFeatures() throws Exception {
        // Consume 2 tokens via task summary and 1 token via board draft (capacity=3).
        mockMvc.perform(post("/api/v1/ai/tasks/{taskId}/summary", taskId)).andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/ai/tasks/{taskId}/summary", taskId)).andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/ai/board-drafts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "workspaceId", workspaceId, "description", "Todo app"))))
                .andExpect(status().isOk());

        // 4th request across features hits 429 with Retry-After.
        mockMvc.perform(post("/api/v1/ai/tasks/{taskId}/summary", taskId))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.code").value("AI_RATE_LIMITED"));

        assertThat(meterRegistry.counter("devflow.ai.rate_limited", "feature", "task_summary").count())
                .isGreaterThanOrEqualTo(1);
    }

    private double summaryRequests(String result) {
        return meterRegistry.counter("devflow.ai.requests", "feature", "task_summary", "result", result).count();
    }
}
