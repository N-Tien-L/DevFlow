package io.devflow.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.taskhelp.TaskSummaryStore;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskCommentExcerpt;
import io.devflow.board.api.TaskCommentThread;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskGitSummary;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-073 Task 6.1 on real PostgreSQL 17 + Flyway ({@code ddl-auto=validate}): the {@code SET LOCAL statement_timeout}
 * Git/CI summary path, Board's newest-first comment thread with Auth display names, and the atomic, idempotent
 * reviewed-draft save under concurrent identical retries.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "devflow.ai.rate-limit.capacity=100",
        "devflow.ai.project-ask.enabled=true",
        "devflow.ai.planning.enabled=true",
        "devflow.ai.task-help.enabled=true",
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "spring.ai.model.image=none",
        "spring.ai.model.moderation=none",
        "spring.ai.model.audio.speech=none",
        "spring.ai.model.audio.transcription=none"
})
@AutoConfigureMockMvc
@Testcontainers
@DisplayName("AI task summary and board draft save (PostgreSQL 17, Flyway, deterministic provider)")
class AiSummaryAndBoardDraftPostgresIntegrationTest {

    private static final String SUMMARY_PATH = "/api/v1/ai/tasks/{taskId}/summary";
    private static final String SAVE_PATH = "/api/v1/workspaces/{workspaceId}/boards/from-draft";
    private static final String SHA = "d".repeat(40);

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_t073_ai")
            .withUsername("devflow")
            .withPassword("devflow_t073");

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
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
    private BoardApi boardApi;
    @Autowired
    private GitCiApi gitCiApi;
    @Autowired
    private TaskSummaryStore summaries;

    private TestUser alice;
    private TestUser bob;
    private TestUser outsider;
    private UUID workspaceId;
    private UUID boardId;
    private UUID columnId;

    @BeforeEach
    void setUp() {
        alice = activeUser("Alice Author");
        bob = activeUser("Bob Reviewer");
        outsider = activeUser("Olivia Outsider");
        workspaceId = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces(id, name, slug, owner_id) VALUES (?, ?, ?, ?)",
                workspaceId, "PG AI workspace", "ws-" + workspaceId, alice.id());
        jdbc.update("INSERT INTO workspace_members(id, workspace_id, user_id, role) VALUES (?, ?, ?, 'OWNER')",
                UUID.randomUUID(), workspaceId, alice.id());
        jdbc.update("INSERT INTO workspace_members(id, workspace_id, user_id, role) VALUES (?, ?, ?, 'MEMBER')",
                UUID.randomUUID(), workspaceId, bob.id());
        boardId = UUID.randomUUID();
        jdbc.update("INSERT INTO boards(id, workspace_id, name) VALUES (?, ?, 'Delivery')", boardId, workspaceId);
        columnId = UUID.randomUUID();
        jdbc.update("INSERT INTO columns(id, board_id, name, position, status_category) "
                + "VALUES (?, ?, 'To do', 0, 'TODO')", columnId, boardId);
    }

    @Test
    @DisplayName("summary reads linked Git/CI rows through the real SET LOCAL statement_timeout path")
    void summaryUsesRealStatementTimeoutPathWithLinkedGitCiRows() throws Exception {
        UUID taskId = insertTask("Stabilise checkout");
        insertComment(taskId, alice.id(), "Retry with backoff.", Instant.parse("2026-12-01T10:00:00Z"));
        linkGitAndCi(taskId);

        // The Git/CI API opens a read-only transaction and issues SET LOCAL statement_timeout = '3s' on PG17;
        // a failure there would surface as an empty/failed lookup, so the typed summary below proves it works.
        List<TaskGitSummary> items = gitCiApi.findTaskGitSummaries(workspaceId, List.of(taskId)).items();
        assertThat(items).hasSize(1);
        assertThat(items.get(0).commitCount()).isEqualTo(1);
        assertThat(items.get(0).prCount()).isEqualTo(1);
        assertThat(items.get(0).ci()).isNotNull();
        assertThat(items.get(0).ci().status()).isEqualTo("FAILED");

        Map<String, Integer> before = boardCounts();
        String body = mockMvc.perform(post(SUMMARY_PATH, taskId).header(HttpHeaders.AUTHORIZATION, bearer(bob)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.workspaceId").value(workspaceId.toString()))
                .andExpect(jsonPath("$.taskId").value(taskId.toString()))
                .andExpect(jsonPath("$.includedCommentCount").value(1))
                .andExpect(jsonPath("$.totalCommentCount").value(1))
                .andExpect(jsonPath("$.gitContextIncluded").value(true))
                .andReturn().getResponse().getContentAsString();
        JsonNode git = objectMapper.readTree(body).get("gitContext");
        assertThat(git.get("commitCount").asInt()).isEqualTo(1);
        assertThat(git.get("latestCommitShortSha").asText()).isEqualTo(SHA.substring(0, 7));
        assertThat(git.get("primaryPrNumber").asInt()).isEqualTo(7);
        assertThat(git.get("primaryPrStatus").asText()).isEqualTo("OPEN");
        assertThat(git.get("ciStatus").asText()).isEqualTo("FAILED");
        assertThat(boardCounts()).as("summary is read-only").isEqualTo(before);

        mockMvc.perform(post(SUMMARY_PATH, taskId).header(HttpHeaders.AUTHORIZATION, bearer(outsider)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ACCESS_DENIED"));
    }

    @Test
    @DisplayName("project questions read the board, Git and CI of the workspace, and only for its members")
    void projectQuestionsAreAnsweredInTheMonolith() throws Exception {
        UUID taskId = insertTask("Stabilise checkout");
        linkGitAndCi(taskId);

        mockMvc.perform(get("/api/v1/ai/project-home").param("workspaceId", workspaceId.toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer(bob)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ciFailing").value(1))
                .andExpect(jsonPath("$.unassigned").value(1));

        String question = objectMapper.writeValueAsString(Map.of("workspaceId", workspaceId,
                "question", "Việc nào CI đang lỗi?", "language", "vi", "timeZone", "Asia/Ho_Chi_Minh"));
        mockMvc.perform(post("/api/v1/ai/project-questions").header(HttpHeaders.AUTHORIZATION, bearer(bob))
                        .contentType(MediaType.APPLICATION_JSON).content(question))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("LIST"))
                .andExpect(jsonPath("$.ai.state").value("NOT_USED"))
                .andExpect(jsonPath("$.list.total").value(1))
                .andExpect(jsonPath("$.list.tasks[0].id").value(taskId.toString()))
                .andExpect(jsonPath("$.list.tasks[0].prNumber").value(7));
        mockMvc.perform(post("/api/v1/ai/project-questions").header(HttpHeaders.AUTHORIZATION, bearer(outsider))
                        .contentType(MediaType.APPLICATION_JSON).content(question))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ACCESS_DENIED"));
    }

    @Test
    @DisplayName("planning names the similar task first, then plans, and only for members")
    void workIsPlannedInTheMonolith() throws Exception {
        UUID taskId = insertTask("Thanh toán VNPay");
        Map<String, Integer> before = boardCounts();

        plan(bob, "Làm giúp mình chức năng thanh toán VNPay", false).andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("SIMILAR"))
                .andExpect(jsonPath("$.similar[0].id").value(taskId.toString()))
                .andExpect(jsonPath("$.similar[0].boardName").value("Delivery"));
        plan(bob, "Làm giúp mình chức năng thanh toán VNPay", true).andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("TASKS"))
                .andExpect(jsonPath("$.tasks.length()").value(2));
        plan(outsider, "Thanh toán VNPay", false).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ACCESS_DENIED"));
        assertThat(boardCounts()).as("planning is read-only").isEqualTo(before);
    }

    private ResultActions plan(TestUser user, String request, boolean ignoreSimilar)
            throws Exception {
        return mockMvc.perform(post("/api/v1/ai/plans").header(HttpHeaders.AUTHORIZATION, bearer(user))
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                        "workspaceId", workspaceId, "boardId", boardId, "request", request,
                        "ignoreSimilar", ignoreSimilar, "language", "vi"))));
    }

    @Test
    @DisplayName("task help: blockers from facts, one summary for all members, gone with the task and the workspace")
    void taskHelpWorksInTheMonolith() throws Exception {
        UUID taskId = insertTask("Stabilise checkout");
        UUID blocker = insertTask("Payment gateway");
        jdbc.update("UPDATE tasks SET description = 'The cart is empty' WHERE id = ?", taskId);
        jdbc.update("INSERT INTO task_links(board_id, blocker_task_id, blocked_task_id) VALUES (?, ?, ?)", boardId,
                blocker, taskId);
        linkGitAndCi(taskId);

        mockMvc.perform(get("/api/v1/ai/tasks/{taskId}/blockers", taskId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(bob)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blockedBy[0].id").value(blocker.toString()))
                .andExpect(jsonPath("$.ciFailed").value(true))
                .andExpect(jsonPath("$.openPr.number").value(7))
                .andExpect(jsonPath("$.unassigned").value(true));

        savedSummary(alice, taskId, false).andExpect(jsonPath("$.state").value("NONE"));
        String made = savedSummary(alice, taskId, true).andExpect(jsonPath("$.state").value("READY"))
                .andReturn().getResponse().getContentAsString();
        assertThat(savedSummary(bob, taskId, false).andReturn().getResponse().getContentAsString()).isEqualTo(made);
        assertThat(savedSummary(bob, taskId, true).andReturn().getResponse().getContentAsString()).isEqualTo(made);
        insertComment(taskId, alice.id(), "Only on Safari.", Instant.parse("2026-12-01T10:00:00Z"));
        savedSummary(bob, taskId, false).andExpect(jsonPath("$.stale").value(true));
        savedSummary(bob, taskId, true).andExpect(jsonPath("$.stale").value(false));
        for (String path : List.of("blockers", "saved-summary?language=vi")) {
            mockMvc.perform(get("/api/v1/ai/tasks/" + taskId + "/" + path)
                            .header(HttpHeaders.AUTHORIZATION, bearer(outsider)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("WORKSPACE_ACCESS_DENIED"));
        }

        UUID running = summaries.claim(workspaceId, blocker, "vi", "a").orElseThrow();
        for (UUID deleted : List.of(taskId, blocker)) {
            mockMvc.perform(delete("/api/v1/tasks/{taskId}", deleted).header(HttpHeaders.AUTHORIZATION, bearer(alice)))
                    .andExpect(status().is2xxSuccessful());
        }
        assertThat(summaries.save(workspaceId, blocker, "vi", running, "a", "{}")).isFalse();
        assertThatThrownBy(() -> summaries.claim(workspaceId, blocker, "vi", "a")).isInstanceOf(AiApiException.class);
        assertThat(storedSummaries()).isZero();
    }

    @Test
    @DisplayName("nothing is stored for a deleted task or workspace, also when the deletion did not see the claim")
    void lateSummariesAreNotStored() {
        UUID unseen = insertTask("Deleted at the same moment");
        UUID kept = insertTask("Kept");
        UUID late = summaries.claim(workspaceId, unseen, "vi", "a").orElseThrow();
        jdbc.update("DELETE FROM tasks WHERE id = ?", unseen);
        assertThat(summaries.save(workspaceId, unseen, "vi", late, "a", "{}")).isFalse();
        assertThat(storedSummaries()).isZero();

        UUID running = summaries.claim(workspaceId, kept, "vi", "a").orElseThrow();
        jdbc.update("DELETE FROM workspaces WHERE id = ?", workspaceId);
        assertThat(summaries.save(workspaceId, kept, "vi", running, "a", "{}")).isFalse();
        assertThat(storedSummaries()).isZero();
    }

    private int storedSummaries() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM ai_task_summaries WHERE workspace_id = ?", Integer.class,
                workspaceId);
    }

    private ResultActions savedSummary(TestUser reader, UUID taskId, boolean make) throws Exception {
        String path = "/api/v1/ai/tasks/" + taskId + "/saved-summary";
        var request = make
                ? post(path).contentType(MediaType.APPLICATION_JSON).content("{\"language\":\"vi\"}")
                : get(path).param("language", "vi");
        return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("comment thread is newest first with id as tie-breaker and carries Auth display names")
    void commentThreadOrderingAndDisplayNames() throws Exception {
        UUID taskId = insertTask("Ordering");
        Instant sameInstant = Instant.parse("2026-12-01T10:00:00Z");
        UUID older = insertComment(taskId, alice.id(), "oldest", Instant.parse("2026-12-01T09:00:00Z"));
        UUID tieA = insertComment(taskId, bob.id(), "tie a", sameInstant);
        UUID tieB = insertComment(taskId, alice.id(), "tie b", sameInstant);
        UUID newest = insertComment(taskId, bob.id(), "newest", Instant.parse("2026-12-01T11:00:00Z"));

        TaskCommentThread thread = boardApi.findTaskCommentThread(workspaceId, taskId, 10).orElseThrow();
        assertThat(thread.totalCommentCount()).isEqualTo(4);
        assertThat(thread.truncated()).isFalse();
        // PostgreSQL orders uuid as unsigned bytes, i.e. like the lowercase hex text, not like UUID.compareTo.
        List<UUID> expectedTie = List.of(tieA, tieB).stream()
                .sorted(Comparator.comparing((UUID id) -> id.toString()).reversed()).toList();
        List<UUID> expected = new ArrayList<>();
        expected.add(newest);
        expected.addAll(expectedTie);
        expected.add(older);
        assertThat(thread.comments()).extracting(TaskCommentExcerpt::id).containsExactlyElementsOf(expected);
        assertThat(thread.comments()).extracting(TaskCommentExcerpt::authorDisplayName)
                .allMatch(name -> name.equals("Alice Author") || name.equals("Bob Reviewer"));
        assertThat(thread.comments().get(0).authorDisplayName()).isEqualTo("Bob Reviewer");
        assertThat(thread.comments().get(3).authorDisplayName()).isEqualTo("Alice Author");

        TaskCommentThread bounded = boardApi.findTaskCommentThread(workspaceId, taskId, 2).orElseThrow();
        assertThat(bounded.truncated()).isTrue();
        assertThat(bounded.totalCommentCount()).isEqualTo(4);
        assertThat(bounded.comments()).extracting(TaskCommentExcerpt::id).containsExactly(newest, expectedTie.get(0));

        mockMvc.perform(post(SUMMARY_PATH, taskId).header(HttpHeaders.AUTHORIZATION, bearer(alice)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.includedCommentCount").value(4))
                .andExpect(jsonPath("$.totalCommentCount").value(4))
                .andExpect(jsonPath("$.gitContextIncluded").value(false))
                .andExpect(jsonPath("$.gitContext").doesNotExist());
    }

    @Test
    @DisplayName("from-draft is atomic on PG17: concurrent identical retries create one board, a changed payload is 409")
    void concurrentIdenticalSavesCreateAtMostOneBoard() throws Exception {
        Map<String, Object> body = draftBody("Concurrent draft board");
        String key = UUID.randomUUID().toString();
        int attempts = 6;
        ExecutorService pool = Executors.newFixedThreadPool(attempts);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<MvcResult>> futures = new ArrayList<>();
            for (int i = 0; i < attempts; i++) {
                Callable<MvcResult> call = () -> {
                    start.await();
                    return saveRaw(alice, key, body);
                };
                futures.add(pool.submit(call));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            Map<String, Integer> boardIds = new LinkedHashMap<>();
            for (Future<MvcResult> future : futures) {
                MvcResult result = future.get(60, TimeUnit.SECONDS);
                int code = result.getResponse().getStatus();
                statuses.add(code);
                if (code == 200 || code == 201) {
                    boardIds.merge(objectMapper.readTree(result.getResponse().getContentAsString())
                            .get("id").asText(), 1, Integer::sum);
                }
            }
            assertThat(statuses).filteredOn(code -> code == 201).hasSize(1);
            assertThat(statuses).filteredOn(code -> code != 200 && code != 201 && code != 409).isEmpty();
            assertThat(boardIds).hasSize(1);
        } finally {
            pool.shutdownNow();
        }

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM boards WHERE workspace_id = ? AND name = ?",
                Integer.class, workspaceId, body.get("name"))).isEqualTo(1);
        UUID boardId = jdbc.queryForObject("SELECT id FROM boards WHERE workspace_id = ? AND name = ?",
                UUID.class, workspaceId, body.get("name"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM columns WHERE board_id = ?", Integer.class, boardId))
                .isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tasks t JOIN columns c ON c.id = t.column_id "
                + "WHERE c.board_id = ?", Integer.class, boardId)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_status_transitions WHERE board_id = ? "
                + "AND from_category IS NULL", Integer.class, boardId)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM board_draft_save_receipts WHERE workspace_id = ? "
                + "AND idempotency_key = ?", Integer.class, workspaceId, UUID.fromString(key))).isEqualTo(1);

        // A sequential replay is a plain 200 for the same board, and a changed payload under the same key is 409.
        MvcResult replay = saveRaw(alice, key, body);
        assertThat(replay.getResponse().getStatus()).isEqualTo(200);
        assertThat(objectMapper.readTree(replay.getResponse().getContentAsString()).get("id").asText())
                .isEqualTo(boardId.toString());
        Map<String, Object> changed = new LinkedHashMap<>(body);
        changed.put("name", "Concurrent draft board (changed)");
        MvcResult conflict = saveRaw(alice, key, changed);
        assertThat(conflict.getResponse().getStatus()).isEqualTo(409);
        assertThat(objectMapper.readTree(conflict.getResponse().getContentAsString()).get("code").asText())
                .isEqualTo("IDEMPOTENCY_KEY_CONFLICT");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM boards WHERE workspace_id = ? AND name LIKE ?",
                Integer.class, workspaceId, "Concurrent draft board%")).isEqualTo(1);
    }

    @Test
    @DisplayName("an invalid draft leaves no board, column, task, transition or receipt behind")
    void invalidDraftRollsBackAtomically() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>(draftBody("Broken draft board"));
        body.put("tasks", List.of(Map.of("columnIndex", 9, "title", "Points past the columns", "description", "x")));
        String key = UUID.randomUUID().toString();
        int boardsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM boards", Integer.class);
        int receiptsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM board_draft_save_receipts", Integer.class);

        MvcResult result = saveRaw(alice, key, body);
        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM boards", Integer.class)).isEqualTo(boardsBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM board_draft_save_receipts", Integer.class))
                .isEqualTo(receiptsBefore);
    }

    private MvcResult saveRaw(TestUser actor, String key, Map<String, Object> body) throws Exception {
        return mockMvc.perform(post(SAVE_PATH, workspaceId).contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(actor))
                        .header("Idempotency-Key", key)
                        .content(objectMapper.writeValueAsString(body)))
                .andReturn();
    }

    private Map<String, Object> draftBody(String name) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("columns", List.of(
                Map.of("name", "Backlog", "statusCategory", "TODO"),
                Map.of("name", "Doing", "statusCategory", "IN_PROGRESS"),
                Map.of("name", "Done", "statusCategory", "DONE")));
        body.put("tasks", List.of(
                Map.of("columnIndex", 0, "title", "Scope the work", "description", "Write the brief"),
                Map.of("columnIndex", 1, "title", "Build the thing", "description", "Implement"),
                Map.of("columnIndex", 0, "title", "Plan the release", "description", "Dates")));
        return body;
    }

    private UUID insertTask(String title) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO tasks(id, column_id, title, position) VALUES (?, ?, ?, ?)", id, columnId, title,
                jdbc.queryForObject("SELECT COUNT(*) FROM tasks WHERE column_id = ?", Integer.class, columnId));
        return id;
    }

    private UUID insertComment(UUID taskId, UUID authorId, String content, Instant createdAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO task_comments(id, task_id, author_id, content, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, ?)", id, taskId, authorId, content, Timestamp.from(createdAt),
                Timestamp.from(createdAt));
        return id;
    }

    private void linkGitAndCi(UUID taskId) {
        UUID repositoryId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO repositories(id, workspace_id, provider, remote_repo_id, name, repository_url,
                    webhook_secret_ref)
                VALUES (?, ?, 'GITHUB', ?, 'org/api', 'https://github.com/devflow-test/api', 'test:t073:pg')
                """, repositoryId, workspaceId, repositoryId.toString());
        Timestamp committedAt = Timestamp.from(Instant.parse("2026-12-01T09:00:00Z"));
        UUID commitId = UUID.randomUUID();
        jdbc.update("INSERT INTO git_commits(id, repository_id, sha, message, committed_at) VALUES (?, ?, ?, ?, ?)",
                commitId, repositoryId, SHA, "Stabilise checkout", committedAt);
        jdbc.update("INSERT INTO git_commit_task_links(commit_id, task_id, source_kind) VALUES (?, ?, 'MESSAGE')",
                commitId, taskId);
        UUID pullRequestId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO pull_requests(id, repository_id, pr_number, title, source_branch, target_branch, status,
                    pr_url, head_sha, provider_updated_at)
                VALUES (?, ?, 7, 'Stabilise checkout', 'fix/checkout', 'main', 'OPEN',
                    'https://github.com/devflow-test/api/pull/7', ?, ?)
                """, pullRequestId, repositoryId, SHA, committedAt);
        jdbc.update("INSERT INTO git_pull_request_task_links(pull_request_id, task_id, source_kind) "
                + "VALUES (?, ?, 'TITLE')", pullRequestId, taskId);
        jdbc.update("""
                INSERT INTO ci_pipelines(id, repository_id, pipeline_id, run_attempt, commit_sha, branch, status,
                    provider_conclusion, started_at, finished_at)
                VALUES (?, ?, '8001', 1, ?, 'main', 'FAILED', 'failure', ?, ?)
                """, UUID.randomUUID(), repositoryId, SHA,
                Timestamp.from(committedAt.toInstant().plusSeconds(60)),
                Timestamp.from(committedAt.toInstant().plusSeconds(300)));
    }

    private Map<String, Integer> boardCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String table : List.of("boards", "columns", "tasks", "task_comments", "task_status_transitions")) {
            counts.put(table, jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE true", Integer.class));
        }
        return counts;
    }

    private String bearer(TestUser actor) {
        return "Bearer " + tokenProvider.generateAccessToken(actor.id(), actor.email());
    }

    private TestUser activeUser(String fullName) {
        UUID id = UUID.randomUUID();
        String email = fullName.split(" ")[0].toLowerCase() + "-" + id + "@devflow.test";
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name, status, email_verified_at) "
                + "VALUES (?, ?, 'test-hash', ?, 'ACTIVE', now())", id, email, fullName);
        return new TestUser(id, email);
    }

    private record TestUser(UUID id, String email) {
    }
}
