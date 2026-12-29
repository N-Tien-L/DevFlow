package io.devflow.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.llm.DeterministicChatModel;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.testsupport.SharedPostgresDatabase;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * T-060 D2/D3/D4/O5 through the real application (PostgreSQL 17 + Flyway): the suggested-fix and AI checklist
 * endpoints on the deterministic provider, with real {@code ci_pipelines}, {@code ci_failed_task_links} and
 * {@code ai_ci_summaries} rows, so task-link verification is exercised end to end.
 *
 * <p>Also locks the read-only promise (zero board or AI rows written by either endpoint), the O4 403/404 split, the
 * archived-task 409 on the checklist endpoint only, and that neither the response body nor the captured log leaks the
 * prompt, an API key or the stored CI summary text.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "spring.ai.model.image=none",
        "spring.ai.model.moderation=none",
        "spring.ai.model.audio.speech=none",
        "spring.ai.model.audio.transcription=none"
})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Suggested-fix and AI checklist REST endpoints (PostgreSQL 17, deterministic provider)")
class SuggestedFixApiIntegrationTest extends SharedPostgresDatabase {

    private static final String FIX_PATH = "/api/v1/ai/tasks/{taskId}/suggested-fix";
    private static final String CHECKLIST_PATH = "/api/v1/ai/tasks/{taskId}/checklist";
    private static final String SUMMARY_CANARY = "CI-SUMMARY-CANARY-4471";
    private static final String KEY_CANARY = "sk-live-CANARY-9021";
    private static final String SHA = "a".repeat(40);

    private static final Database POSTGRES = newDevflowDatabase();

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        // A key that must never appear in a response or a log line.
        registry.add("devflow.ai.openai.api-key", () -> KEY_CANARY);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private JwtTokenProvider tokenProvider;

    @Autowired
    private RateLimiterService rateLimiterService;

    @Autowired
    private MeterRegistry meterRegistry;

    private TestUser alice;
    private TestUser outsider;
    private Workspace workspace;
    private UUID task;

    @BeforeEach
    void setUp() {
        rateLimiterService.clearAll();
        alice = activeUser("alice");
        outsider = activeUser("outsider");
        workspace = workspace(alice, "AI fix workspace");
        task = task(column(workspace, "To do", 0, "TODO"), "Checkout button fails", alice.id(),
                workspace.boardId(), false, false);
    }

    // ------------------------------------------------------------------ 3.3 suggested fix

    @Test
    @DisplayName("an empty body returns a full remediation echoing workspaceId, taskId, pipelineId and the run ids")
    void emptyBodyReturnsTheNewestAttemptFix() throws Exception {
        Attempt attempt = summarizedAttempt(task, "9101", 2, "READY", SUMMARY_CANARY);

        String body = perform(FIX_PATH, task, alice, null, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.workspaceId").value(workspace.id().toString()))
                .andExpect(jsonPath("$.taskId").value(task.toString()))
                .andExpect(jsonPath("$.pipelineId").value(attempt.pipelineId().toString()))
                .andExpect(jsonPath("$.providerRunId").value("9101"))
                .andExpect(jsonPath("$.runAttempt").value(2))
                .andExpect(jsonPath("$.summary").isNotEmpty())
                .andExpect(jsonPath("$.steps").isArray())
                .andExpect(jsonPath("$.steps[0]").isNotEmpty())
                .andExpect(jsonPath("$.confidence").value("LOW"))
                .andExpect(jsonPath("$.caveats").isArray())
                .andReturn().getResponse().getContentAsString();
        // A diff is optional: the deterministic answer carries none, and the field is still present as null.
        assertThat(objectMapper.readTree(body).has("diff")).isTrue();
        assertThat(objectMapper.readTree(body).get("diff").isNull()).isTrue();
    }

    @Test
    @DisplayName("while the record of answers is off, both answers are as before and a report finds nothing")
    void withoutTheOutcomeFlagNothingIsRecorded() throws Exception {
        summarizedAttempt(task, "9103", 1, "READY", SUMMARY_CANARY);
        for (String path : List.of(FIX_PATH, CHECKLIST_PATH)) {
            String body = perform(path, task, alice, null, null).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(objectMapper.readTree(body).has("answerId")).isFalse();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_answer_outcomes", Integer.class)).isZero();
        mockMvc.perform(put("/api/v1/ai/workspaces/{workspaceId}/answers/{answerId}/outcome", workspace.id(),
                        UUID.randomUUID()).header(HttpHeaders.AUTHORIZATION, bearer(alice))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"outcome\":\"ACCEPTED\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("AI_ANSWER_NOT_FOUND"));
    }

    @Test
    @DisplayName("a {} body means the newest linked attempt, and a blank pipelineId means the same")
    void emptyJsonBodyAndBlankPipelineIdMeanTheNewestAttempt() throws Exception {
        Attempt attempt = summarizedAttempt(task, "9102", 1, "READY", SUMMARY_CANARY);

        perform(FIX_PATH, task, alice, "{}", "application/json")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pipelineId").value(attempt.pipelineId().toString()));
        perform(FIX_PATH, task, alice, "{\"pipelineId\":\"   \"}", "application/json")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pipelineId").value(attempt.pipelineId().toString()));
    }

    @Test
    @DisplayName("an explicit pipelineId resolves that exact linked attempt, by internal id and by provider run id")
    void explicitPipelineIdResolvesThatAttempt() throws Exception {
        Attempt older = summarizedAttempt(task, "9201", 2, "READY", SUMMARY_CANARY, Instant.parse("2026-12-01T09:00:00Z"));
        Attempt newer = summarizedAttempt(task, "9202", 1, "READY", SUMMARY_CANARY, Instant.parse("2026-12-02T09:00:00Z"));

        perform(FIX_PATH, task, alice, pipelineBody(older.pipelineId().toString()), "application/json")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pipelineId").value(older.pipelineId().toString()))
                .andExpect(jsonPath("$.providerRunId").value("9201"));
        perform(FIX_PATH, task, alice, pipelineBody("9201"), "application/json")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pipelineId").value(older.pipelineId().toString()));
        // Without an explicit id the newer run wins even at a lower attempt number.
        perform(FIX_PATH, task, alice, null, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pipelineId").value(newer.pipelineId().toString()));
    }

    @Test
    @DisplayName("O5: a pipelineId linked to another task in the same workspace is 404 CI_SUMMARY_NOT_FOUND, no model call")
    void pipelineIdOfAnotherTaskIsNotFound() throws Exception {
        UUID otherTask = task(column(workspace, "To do", 0, "TODO"), "Other failing card", alice.id(),
                workspace.boardId(), false, false);
        Attempt foreign = summarizedAttempt(otherTask, "9301", 1, "READY", SUMMARY_CANARY);
        double callsBefore = modelCalls();

        perform(FIX_PATH, task, alice, pipelineBody(foreign.pipelineId().toString()), "application/json")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CI_SUMMARY_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value("No linked CI failure is recorded for this task in this "
                        + "workspace. Failures recorded prior to V39 are not backfilled."));
        perform(FIX_PATH, task, alice, pipelineBody("9301"), "application/json")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CI_SUMMARY_NOT_FOUND"));

        assertThat(modelCalls()).isEqualTo(callsBefore);
    }

    @Test
    @DisplayName("a transient and a terminal missing summary are both 404 CI_SUMMARY_NOT_FOUND with distinct fixed text")
    void missingSummaryDistinguishesTransientFromTerminal() throws Exception {
        unsummarizedAttempt(task, "9401", 1, "FETCHING");
        double callsBefore = modelCalls();

        perform(FIX_PATH, task, alice, null, null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CI_SUMMARY_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value(
                        "The CI failure log for this attempt is still being processed. Please retry shortly."));
        assertThat(modelCalls()).isEqualTo(callsBefore);

        UUID terminalTask = task(column(workspace, "To do", 0, "TODO"), "Terminal card", alice.id(),
                workspace.boardId(), false, false);
        unsummarizedAttempt(terminalTask, "9402", 1, "PERMISSION_DENIED");

        perform(FIX_PATH, terminalTask, alice, null, null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CI_SUMMARY_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value("The CI failure log for this attempt ended in the terminal "
                        + "state PERMISSION_DENIED, so a summary will not appear for this attempt."));
        assertThat(modelCalls()).isEqualTo(callsBefore);
    }

    @Test
    @DisplayName("O4: an unknown task is 404 TASK_NOT_FOUND and a foreign-workspace task is 403 WORKSPACE_ACCESS_DENIED")
    void o4TaskAndWorkspaceScope() throws Exception {
        Workspace theirs = workspace(outsider, "Outsider workspace");
        UUID foreignTask = task(column(theirs, "To do", 0, "TODO"), "Their card", outsider.id(), theirs.boardId(),
                false, false);
        summarizedAttempt(foreignTask, "9501", 1, "READY", SUMMARY_CANARY);
        double callsBefore = modelCalls();

        perform(FIX_PATH, UUID.randomUUID(), alice, null, null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TASK_NOT_FOUND"));
        perform(FIX_PATH, foreignTask, alice, null, null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ACCESS_DENIED"));
        // The same behaviour on the checklist endpoint.
        perform(CHECKLIST_PATH, UUID.randomUUID(), alice, null, null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TASK_NOT_FOUND"));
        perform(CHECKLIST_PATH, foreignTask, alice, null, null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ACCESS_DENIED"));

        assertThat(modelCalls()).isEqualTo(callsBefore);
    }

    @Test
    @DisplayName("an archived task still gets a suggested fix; the checklist endpoint refuses it with 409")
    void archivedTaskBehaviourDiffersPerEndpoint() throws Exception {
        UUID archived = task(column(workspace, "To do", 0, "TODO"), "Archived card", alice.id(),
                workspace.boardId(), true, false);
        summarizedAttempt(archived, "9601", 1, "READY", SUMMARY_CANARY);
        double callsBefore = modelCalls();

        perform(FIX_PATH, archived, alice, null, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.taskId").value(archived.toString()));
        assertThat(modelCalls()).isGreaterThan(callsBefore);

        double callsBeforeChecklist = modelCalls();
        perform(CHECKLIST_PATH, archived, alice, null, null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_ARCHIVED"))
                .andExpect(jsonPath("$.detail").isNotEmpty());
        assertThat(modelCalls()).isEqualTo(callsBeforeChecklist);
    }

    @Test
    @DisplayName("an archived board is also refused by the checklist endpoint with 409 TASK_ARCHIVED")
    void archivedBoardRefusesChecklist() throws Exception {
        UUID archivedBoardTask = task(column(workspace, "To do", 0, "TODO"), "Archived board card", alice.id(),
                workspace.boardId(), false, true);

        perform(CHECKLIST_PATH, archivedBoardTask, alice, null, null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_ARCHIVED"));
    }

    @Test
    @DisplayName("the caller must be authenticated")
    void requiresAuthentication() throws Exception {
        perform(FIX_PATH, task, null, null, null).andExpect(status().isUnauthorized());
        perform(CHECKLIST_PATH, task, null, null, null).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("an over-cap pipelineId is a 400, never silently truncated")
    void overCapPipelineIdIsRejected() throws Exception {
        // The request record rejects the value in its constructor, so this is the documented 400 INVALID_REQUEST
        // (D4 lists both VALIDATION_FAILED and INVALID_REQUEST); what matters is that it is refused, not trimmed.
        perform(FIX_PATH, task, alice, pipelineBody("p".repeat(256)), "application/json")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.detail").isNotEmpty());
        perform(CHECKLIST_PATH, task, alice, pipelineBody("p".repeat(256)), "application/json")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        // A 255-character id is accepted by the contract, so the only failure left is the missing link (404).
        perform(FIX_PATH, task, alice, pipelineBody("p".repeat(255)), "application/json")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CI_SUMMARY_NOT_FOUND"));
    }

    @Test
    @DisplayName("an exhausted AI budget is 429 AI_RATE_LIMITED with Retry-After on both endpoints")
    void rateLimitedWithRetryAfter() throws Exception {
        TestUser busy = activeUser("busy");
        Workspace busyWorkspace = workspace(busy, "Busy workspace");
        // No linked CI failure, so every call is a 404 until the per-user budget (default 10) is exhausted.
        UUID busyTask = task(column(busyWorkspace, "To do", 0, "TODO"), "Busy card", busy.id(),
                busyWorkspace.boardId(), false, false);

        int notFound = 0;
        int status = 0;
        while (status != 429 && notFound < 20) {
            status = perform(FIX_PATH, busyTask, busy, null, null).andReturn().getResponse().getStatus();
            if (status == 404) {
                notFound++;
            }
        }
        assertThat(status).isEqualTo(429);
        assertThat(notFound).isPositive();

        perform(FIX_PATH, busyTask, busy, null, null)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.code").value("AI_RATE_LIMITED"))
                .andExpect(jsonPath("$.retryAfterSeconds").isNumber());
        perform(CHECKLIST_PATH, busyTask, busy, null, null)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.code").value("AI_RATE_LIMITED"));
        assertThat(meterRegistry.counter("devflow.ai.suggested_fix", "result", "rate_limited").count())
                .isGreaterThanOrEqualTo(1.0);
        assertThat(meterRegistry.counter("devflow.ai.checklist_proposal", "result", "rate_limited").count())
                .isGreaterThanOrEqualTo(1.0);
    }

    @Test
    @DisplayName("neither the body nor the captured log leaks the prompt, the API key or the CI summary text")
    void leaksNothing(CapturedOutput output) throws Exception {
        summarizedAttempt(task, "9801", 1, "READY", SUMMARY_CANARY);

        String fixBody = perform(FIX_PATH, task, alice, null, null).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String checklistBody = perform(CHECKLIST_PATH, task, alice, null, null).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        for (String body : List.of(fixBody, checklistBody)) {
            assertThat(body).doesNotContain(SUMMARY_CANARY)
                    .doesNotContain(KEY_CANARY)
                    .doesNotContain(DeterministicChatModel.RESPONSE_TEXT)
                    .doesNotContain("BEGIN CI FAILURE")
                    .doesNotContain("BEGIN TASK CONTEXT");
        }
        assertThat(output.getOut() + output.getErr())
                .doesNotContain(SUMMARY_CANARY)
                .doesNotContain(KEY_CANARY)
                .doesNotContain("BEGIN CI FAILURE")
                .doesNotContain("BEGIN TASK CONTEXT");
    }

    // ------------------------------------------------------------------ 4.2 checklist endpoint

    @Test
    @DisplayName("a checklist proposal returns 1-10 items and echoes workspaceId and taskId with no board write")
    void checklistProposalWritesNothing() throws Exception {
        summarizedAttempt(task, "9901", 1, "READY", SUMMARY_CANARY);
        int checklistRows = checklistRowCount(task);

        perform(CHECKLIST_PATH, task, alice, null, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.workspaceId").value(workspace.id().toString()))
                .andExpect(jsonPath("$.taskId").value(task.toString()))
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.items.length()").value(4))
                .andExpect(jsonPath("$.items[0]").value("Reproduce the reported behaviour in a failing test"));

        assertThat(checklistRowCount(task)).isEqualTo(checklistRows);
        assertThat(checklistRowCount(task)).isZero();
        assertThat(meterRegistry.counter("devflow.ai.checklist_proposal", "result", "success").count())
                .isGreaterThanOrEqualTo(1.0);
    }

    @Test
    @DisplayName("neither AI endpoint writes a task, comment or AI row")
    void aiEndpointsWriteNoRows() throws Exception {
        summarizedAttempt(task, "9911", 1, "READY", SUMMARY_CANARY);
        int tasks = jdbc.queryForObject("SELECT COUNT(*) FROM tasks", Integer.class);
        int comments = jdbc.queryForObject("SELECT COUNT(*) FROM task_comments", Integer.class);
        int checklists = jdbc.queryForObject("SELECT COUNT(*) FROM task_checklist_items", Integer.class);
        int summaries = jdbc.queryForObject("SELECT COUNT(*) FROM ai_ci_summaries", Integer.class);

        perform(FIX_PATH, task, alice, null, null).andExpect(status().isOk());
        perform(CHECKLIST_PATH, task, alice, "{}", "application/json").andExpect(status().isOk());

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tasks", Integer.class)).isEqualTo(tasks);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_comments", Integer.class)).isEqualTo(comments);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_checklist_items", Integer.class))
                .isEqualTo(checklists);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_ci_summaries", Integer.class))
                .isEqualTo(summaries);
    }

    @Test
    @DisplayName("confirmed proposal items persist through the Board endpoint, and the 51st item is 409")
    void proposalItemsPersistThroughTheBoardEndpointUpToTheCap() throws Exception {
        JsonNode proposal = objectMapper.readTree(perform(CHECKLIST_PATH, task, alice, null, null)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        JsonNode items = proposal.path("items");
        assertThat(items.size()).isBetween(1, 10);

        for (JsonNode item : items) {
            mockMvc.perform(post("/api/v1/tasks/{taskId}/checklist-items", task)
                            .header(HttpHeaders.AUTHORIZATION, bearer(alice))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("title", item.asText()))))
                    .andExpect(status().isCreated());
        }
        assertThat(checklistRowCount(task)).isEqualTo(items.size());

        // Fill to the 50-item cap, then the next confirmed item is rejected with 409 CHECKLIST_LIMIT_REACHED.
        for (int index = checklistRowCount(task); index < 50; index++) {
            insertChecklistItem(task, "Seed " + index, index);
        }
        mockMvc.perform(post("/api/v1/tasks/{taskId}/checklist-items", task)
                        .header(HttpHeaders.AUTHORIZATION, bearer(alice))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("title", "Item 51"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHECKLIST_LIMIT_REACHED"));
        assertThat(checklistRowCount(task)).isEqualTo(50);
    }

    // ------------------------------------------------------------------ helpers

    private record TestUser(UUID id, String email) {
    }

    private record Workspace(UUID id, UUID boardId) {
    }

    private record Attempt(UUID pipelineId, String providerRunId) {
    }

    private ResultActions perform(String path, UUID taskId, TestUser actor, String body, String contentType)
            throws Exception {
        var request = post(path, taskId);
        if (actor != null) {
            request.header(HttpHeaders.AUTHORIZATION, bearer(actor));
        }
        if (contentType != null) {
            request.contentType(MediaType.parseMediaType(contentType)).content(body == null ? "" : body);
        }
        return mockMvc.perform(request);
    }

    private String bearer(TestUser actor) {
        return "Bearer " + tokenProvider.generateAccessToken(actor.id(), actor.email());
    }

    private String pipelineBody(String pipelineId) throws Exception {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("pipelineId", pipelineId);
        return objectMapper.writeValueAsString(body);
    }

    private double modelCalls() {
        return meterRegistry.find("devflow.ai.requests").counters().stream().mapToDouble(c -> c.count()).sum();
    }

    private Attempt summarizedAttempt(UUID taskId, String providerRunId, int runAttempt, String logStatus,
            String summaryMarkdown) {
        return summarizedAttempt(taskId, providerRunId, runAttempt, logStatus, summaryMarkdown,
                Instant.parse("2026-12-01T09:00:00Z"));
    }

    private Attempt summarizedAttempt(UUID taskId, String providerRunId, int runAttempt, String logStatus,
            String summaryMarkdown, Instant finishedAt) {
        Attempt attempt = attempt(taskId, providerRunId, runAttempt, logStatus, finishedAt, true, summaryMarkdown);
        return attempt;
    }

    private Attempt unsummarizedAttempt(UUID taskId, String providerRunId, int runAttempt, String logStatus) {
        return attempt(taskId, providerRunId, runAttempt, logStatus, Instant.parse("2026-12-01T09:00:00Z"), false,
                null);
    }

    private Attempt attempt(UUID taskId, String providerRunId, int runAttempt, String logStatus, Instant finishedAt,
            boolean summarized, String summaryMarkdown) {
        UUID repositoryId = repository(workspace);
        UUID pipelineId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO ci_pipelines(id, repository_id, pipeline_id, run_attempt, commit_sha, branch, status,
                    provider_status, provider_conclusion, started_at, finished_at)
                VALUES (?, ?, ?, ?, ?, 'main', 'FAILED', 'completed', 'failure', ?, ?)
                """, pipelineId, repositoryId, providerRunId, runAttempt, SHA,
                Timestamp.from(finishedAt.minusSeconds(300)), Timestamp.from(finishedAt));
        insertAggregateFailure(pipelineId, logStatus);
        jdbc.update("INSERT INTO ci_failed_task_links(pipeline_id, task_id) VALUES (?, ?)", pipelineId, taskId);
        if (summarized) {
            jdbc.update("""
                    INSERT INTO ai_ci_summaries(pipeline_id, workspace_id, provider_run_id, run_attempt, repo,
                        commit_sha, summary_markdown, source)
                    VALUES (?, ?, ?, ?, 'org/api', ?, ?, 'LLM')
                    """, pipelineId.toString(), workspace.id(), providerRunId, runAttempt, SHA, summaryMarkdown);
        }
        return new Attempt(pipelineId, providerRunId);
    }

    /** V19 ck_ci_log_ready: a READY row must carry a complete, self-consistent log projection. */
    private void insertAggregateFailure(UUID pipelineId, String logStatus) {
        if (!"READY".equals(logStatus)) {
            jdbc.update("""
                    INSERT INTO ci_failures(pipeline_id, failure_key, stage_name, job_name, log_status)
                    VALUES (?, 'workflow-run', 'workflow', 'aggregate', ?)
                    """, pipelineId, logStatus);
            return;
        }
        UUID failureId = UUID.randomUUID();
        String snippet = "synthetic T-060 REST log for " + failureId;
        jdbc.update("""
                INSERT INTO ci_failures(id, pipeline_id, failure_key, stage_name, job_name, log_status, raw_log_snippet,
                    raw_log_reference, log_bytes, log_digest, log_event_id, log_ready_at, log_expires_at)
                VALUES (?, ?, 'workflow-run', 'workflow', 'aggregate', 'READY', ?, ?, octet_length(CAST(? AS text)), ?,
                    ?, clock_timestamp(), clock_timestamp() + interval '1 hour')
                """, failureId, pipelineId, snippet, "ci-log:" + failureId, snippet, "a".repeat(64),
                UUID.randomUUID());
    }

    private UUID repository(Workspace target) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO repositories(id, workspace_id, provider, remote_repo_id, name, repository_url,
                    webhook_secret_ref)
                VALUES (?, ?, 'GITHUB', ?, 'org/api', 'https://github.com/devflow-test/api', 'test:t060:rest')
                """, id, target.id(), id.toString());
        return id;
    }

    private Workspace workspace(TestUser owner, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces(id, name, slug, owner_id) VALUES (?, ?, ?, ?)",
                id, name, "ws-" + id, owner.id());
        jdbc.update("INSERT INTO workspace_members(id, workspace_id, user_id, role) VALUES (?, ?, ?, 'OWNER')",
                UUID.randomUUID(), id, owner.id());
        UUID boardId = UUID.randomUUID();
        jdbc.update("INSERT INTO boards(id, workspace_id, name) VALUES (?, ?, 'Board')", boardId, id);
        return new Workspace(id, boardId);
    }

    private UUID column(Workspace target, String name, int position, String category) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO columns(id, board_id, name, position, status_category) VALUES (?, ?, ?, ?, ?)",
                id, target.boardId(), name, position, category);
        return id;
    }

    private UUID task(UUID columnId, String title, UUID assigneeId, UUID boardId, boolean archived,
            boolean boardArchived) {
        UUID id = UUID.randomUUID();
        Integer position = jdbc.queryForObject("SELECT COUNT(*) FROM tasks WHERE column_id = ?", Integer.class,
                columnId);
        jdbc.update("""
                INSERT INTO tasks(id, column_id, title, position, assignee_id, is_archived, archived_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id, columnId, title, position, assigneeId, archived,
                archived ? Timestamp.from(Instant.parse("2026-12-01T09:00:00Z")) : null);
        if (boardArchived) {
            jdbc.update("UPDATE boards SET is_archived = true WHERE id = ?", boardId);
        }
        return id;
    }

    private void insertChecklistItem(UUID taskId, String title, int position) {
        jdbc.update("""
                INSERT INTO task_checklist_items(id, task_id, title, is_completed, position, created_by)
                VALUES (?, ?, ?, false, ?, ?)
                """, UUID.randomUUID(), taskId, title, position, alice.id());
    }

    private int checklistRowCount(UUID taskId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM task_checklist_items WHERE task_id = ?", Integer.class,
                taskId);
    }

    private TestUser activeUser(String label) {
        UUID id = UUID.randomUUID();
        String email = label + "-" + id + "@devflow.test";
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name, status, email_verified_at) "
                + "VALUES (?, ?, 'test-hash', ?, 'ACTIVE', now())", id, email, "T-060 " + label);
        return new TestUser(id, email);
    }
}
