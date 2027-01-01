package io.devflow.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskCommentExcerpt;
import io.devflow.board.api.TaskCommentThread;
import java.lang.reflect.Field;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * T-073 Task 6.1 cross-module application tests on the full web stack (H2, deterministic chat model): a real Board
 * thread plus linked Git/CI rows feed {@code POST /api/v1/ai/tasks/{taskId}/summary}, the anti-oracle and archived
 * policies hold end to end, and an AI board draft round-trips through Board's idempotent atomic save.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "devflow.ai.rate-limit.capacity=100",
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "spring.ai.model.image=none",
        "spring.ai.model.moderation=none",
        "spring.ai.model.audio.speech=none",
        "spring.ai.model.audio.transcription=none"
})
@AutoConfigureMockMvc
@DisplayName("AI task summary and board draft REST flows (full app, H2, deterministic provider)")
class AiSummaryAndBoardDraftApiIntegrationTest {

    private static final String SUMMARY_PATH = "/api/v1/ai/tasks/{taskId}/summary";
    private static final String DRAFT_PATH = "/api/v1/ai/board-drafts";
    private static final String SAVE_PATH = "/api/v1/workspaces/{workspaceId}/boards/from-draft";
    private static final String SHA = "c".repeat(40);
    private static final java.util.concurrent.atomic.AtomicInteger TASK_NUMBERS =
            new java.util.concurrent.atomic.AtomicInteger(5000);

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
    private ApplicationContext context;

    private TestUser alice;
    private TestUser bob;
    private TestUser outsider;
    private UUID workspaceId;
    private UUID otherWorkspaceId;

    @BeforeAll
    static void initialiseGitCiTables(@Autowired JdbcTemplate jdbc) {
        // The Git/CI module is plain JDBC, so ddl-auto=create does not build its tables under H2.
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS repositories (
                    id UUID PRIMARY KEY, workspace_id UUID NOT NULL, name VARCHAR(255) NOT NULL,
                    repository_url VARCHAR(2048) NOT NULL)
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS git_commits (
                    id UUID PRIMARY KEY, repository_id UUID NOT NULL, sha VARCHAR(64) NOT NULL,
                    message TEXT NOT NULL, committed_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL)
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS git_commit_task_links (
                    commit_id UUID NOT NULL, task_id UUID NOT NULL, source_kind VARCHAR(16) NOT NULL)
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS pull_requests (
                    id UUID PRIMARY KEY, repository_id UUID NOT NULL, pr_number INT NOT NULL,
                    title VARCHAR(255) NOT NULL, source_branch VARCHAR(255) NOT NULL, status VARCHAR(50) NOT NULL,
                    head_sha VARCHAR(64), head_sha_updated_at TIMESTAMP WITH TIME ZONE,
                    provider_updated_at TIMESTAMP WITH TIME ZONE,
                    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL,
                    updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL)
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS git_pull_request_task_links (
                    pull_request_id UUID NOT NULL, task_id UUID NOT NULL, source_kind VARCHAR(16) NOT NULL)
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS ci_pipelines (
                    id UUID PRIMARY KEY, repository_id UUID NOT NULL, pipeline_id VARCHAR(100) NOT NULL,
                    run_attempt INT DEFAULT 1 NOT NULL, commit_sha VARCHAR(64) NOT NULL, status VARCHAR(50) NOT NULL,
                    provider_conclusion VARCHAR(50), started_at TIMESTAMP WITH TIME ZONE,
                    finished_at TIMESTAMP WITH TIME ZONE, provider_updated_at TIMESTAMP WITH TIME ZONE,
                    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL)
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS ci_failures (
                    id UUID PRIMARY KEY, pipeline_id UUID NOT NULL, failure_key VARCHAR(200) NOT NULL,
                    cluster_id UUID, normalized_hash VARCHAR(64), log_status VARCHAR(32),
                    log_expires_at TIMESTAMP WITH TIME ZONE, raw_log_snippet TEXT)
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS ci_failure_cluster_jobs (
                    failure_id UUID PRIMARY KEY, status VARCHAR(32) NOT NULL)
                """);
    }

    @BeforeEach
    void setUp() {
        alice = activeUser("Alice Author");
        bob = activeUser("Bob Reviewer");
        outsider = activeUser("Olivia Outsider");
        workspaceId = workspace(alice, "AI summary workspace");
        addMember(workspaceId, bob.id());
        otherWorkspaceId = workspace(alice, "Second workspace");
    }

    // ------------------------------------------------------------------ (a) summary happy path

    @Test
    @DisplayName("(a) a member gets a typed summary with Git context, zero board writes and zero GitCI read quota use")
    void summarizesLinkedThreadWithoutWritesOrGitCiQuota() throws Exception {
        UUID boardId = createBoard(alice, workspaceId, "Delivery");
        UUID columnId = createColumn(alice, boardId, "To do", "TODO");
        UUID taskId = createTask(alice, columnId, "Fix flaky checkout");
        addComment(alice, taskId, "Let us retry with exponential backoff.");
        addComment(bob, taskId, "Add jitter so retries do not synchronise.");
        addComment(alice, taskId, "Agreed, shipping both.");
        linkGitAndCi(workspaceId, taskId);

        // Author display names come from Auth through Board's read-only thread projection, newest first.
        TaskCommentThread thread = boardApi.findTaskCommentThread(workspaceId, taskId, 50).orElseThrow();
        assertThat(thread.comments()).extracting(TaskCommentExcerpt::authorDisplayName)
                .containsExactlyInAnyOrder("Alice Author", "Bob Reviewer", "Alice Author");
        assertThat(thread.comments()).extracting(TaskCommentExcerpt::createdAt).isSortedAccordingTo(
                java.util.Comparator.reverseOrder());

        Map<String, Integer> before = boardCounts();
        long quotaRequestsBefore = gitCiReadRequests();
        int quotaBucketsBefore = gitCiReadBuckets().size();

        String body = mockMvc.perform(summaryRequest(taskId, alice, null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.workspaceId").value(workspaceId.toString()))
                .andExpect(jsonPath("$.taskId").value(taskId.toString()))
                .andExpect(jsonPath("$.overview").isNotEmpty())
                .andExpect(jsonPath("$.decisions").isArray())
                .andExpect(jsonPath("$.openQuestions").isArray())
                .andExpect(jsonPath("$.nextActions").isArray())
                .andExpect(jsonPath("$.includedCommentCount").value(3))
                .andExpect(jsonPath("$.totalCommentCount").value(3))
                .andExpect(jsonPath("$.truncated").value(false))
                .andExpect(jsonPath("$.selectionStrategy").value("ALL"))
                .andExpect(jsonPath("$.gitContextIncluded").value(true))
                .andReturn().getResponse().getContentAsString();

        JsonNode git = objectMapper.readTree(body).get("gitContext");
        assertThat(git.isObject()).isTrue();
        assertThat(git.get("commitCount").asInt()).isEqualTo(1);
        assertThat(git.get("latestCommitShortSha").asText()).isEqualTo(SHA.substring(0, 7));
        assertThat(git.get("latestCommitMessagePreview").asText()).contains("Fix flaky checkout");
        assertThat(git.get("prCount").asInt()).isEqualTo(1);
        assertThat(git.get("openPrCount").asInt()).isEqualTo(1);
        assertThat(git.get("primaryPrNumber").asInt()).isEqualTo(42);
        assertThat(git.get("primaryPrTitle").asText()).isEqualTo("Retry checkout with jitter");
        assertThat(git.get("primaryPrStatus").asText()).isEqualTo("OPEN");
        assertThat(git.get("ciStatus").asText()).isEqualTo("FAILED");
        assertThat(git.get("ciStaleForLatestCommit").asBoolean()).isFalse();

        // Read-only: nothing written to Board, and the summary never touched the HTTP GitCI read quota.
        assertThat(boardCounts()).isEqualTo(before);
        assertThat(gitCiReadRequests()).isEqualTo(quotaRequestsBefore);
        assertThat(gitCiReadBuckets()).hasSize(quotaBucketsBefore).doesNotContainKey(alice.id());

        // Control: the real HTTP GitCI read endpoint does consume exactly one unit of that quota.
        mockMvc.perform(get("/api/v1/gitci/workspaces/{ws}/task-summaries", workspaceId)
                        .param("taskIds", taskId.toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer(alice)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].commitCount").value(1));
        assertThat(gitCiReadRequests()).isEqualTo(quotaRequestsBefore + 1);
        assertThat(gitCiReadBuckets()).containsKey(alice.id());
    }

    // ------------------------------------------------------------------ (b) anti-oracle and archived policy

    @Test
    @DisplayName("(b) outsiders, unknown tasks and mismatched workspaceId all get the same 403 WORKSPACE_ACCESS_DENIED")
    void deniesUniformlyWithoutLeakingTaskExistence() throws Exception {
        UUID taskId = seededTask(alice, workspaceId);

        expectDenied(summaryRequest(taskId, outsider, null));
        expectDenied(summaryRequest(taskId, outsider, Map.of("workspaceId", workspaceId)));
        expectDenied(summaryRequest(taskId, outsider, Map.of("workspaceId", UUID.randomUUID())));
        // A member asking about a task id that does not exist is indistinguishable from an outsider.
        expectDenied(summaryRequest(UUID.randomUUID(), alice, null));
        expectDenied(summaryRequest(UUID.randomUUID(), alice, Map.of("workspaceId", workspaceId)));
        // A member of two workspaces naming the wrong one for the task, and a workspace they do not belong to.
        expectDenied(summaryRequest(taskId, alice, Map.of("workspaceId", otherWorkspaceId)));
        expectDenied(summaryRequest(taskId, bob, Map.of("workspaceId", otherWorkspaceId)));
    }

    @Test
    @DisplayName("(b) archived task or archived board is 409 TASK_ARCHIVED for members and still 403 for outsiders")
    void rejectsArchivedTasksAfterAuthorizationOnly() throws Exception {
        UUID archivedTask = seededTask(alice, workspaceId);
        jdbc.update("UPDATE tasks SET is_archived = TRUE, archived_at = CURRENT_TIMESTAMP WHERE id = ?",
                archivedTask);

        mockMvc.perform(summaryRequest(archivedTask, alice, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_ARCHIVED"));
        mockMvc.perform(summaryRequest(archivedTask, bob, Map.of("workspaceId", workspaceId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_ARCHIVED"));
        expectDenied(summaryRequest(archivedTask, outsider, null));
        expectDenied(summaryRequest(archivedTask, outsider, Map.of("workspaceId", workspaceId)));

        UUID archivedBoardTask = seededTask(alice, workspaceId);
        UUID boardId = jdbc.queryForObject("SELECT c.board_id FROM tasks t JOIN columns c ON c.id = t.column_id "
                + "WHERE t.id = ?", UUID.class, archivedBoardTask);
        jdbc.update("UPDATE boards SET is_archived = TRUE WHERE id = ?", boardId);

        mockMvc.perform(summaryRequest(archivedBoardTask, alice, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_ARCHIVED"));
        expectDenied(summaryRequest(archivedBoardTask, outsider, null));
    }

    // ------------------------------------------------------------------ (c) draft -> edit -> idempotent save

    @Test
    @DisplayName("(c) a generated draft, edited by the user, saves atomically once and replays idempotently")
    void draftEditAndIdempotentSave() throws Exception {
        Map<String, Object> generateBody = new LinkedHashMap<>();
        generateBody.put("workspaceId", workspaceId);
        generateBody.put("description", "Build a customer feedback portal with SSO, CSV export and weekly digests.");
        Map<String, Integer> beforeGeneration = boardCounts();
        String draftJson = mockMvc.perform(post(DRAFT_PATH).contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(alice))
                        .content(objectMapper.writeValueAsString(generateBody)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.workspaceId").value(workspaceId.toString()))
                .andExpect(jsonPath("$.columns").isArray())
                .andExpect(jsonPath("$.tasks").isArray())
                .andReturn().getResponse().getContentAsString();
        assertThat(boardCounts()).as("generation never persists").isEqualTo(beforeGeneration);

        // The user edits the generated payload before saving.
        JsonNode draft = objectMapper.readTree(draftJson);
        Map<String, Object> saveBody = new LinkedHashMap<>();
        saveBody.put("name", "Edited " + draft.get("boardName").asText());
        List<Map<String, Object>> columns = new ArrayList<>();
        for (JsonNode column : draft.get("columns")) {
            columns.add(Map.of("name", column.get("name").asText(),
                    "statusCategory", column.get("statusCategory").asText()));
        }
        saveBody.put("columns", columns);
        List<Map<String, Object>> tasks = new ArrayList<>();
        for (JsonNode task : draft.get("tasks")) {
            tasks.add(Map.of("columnIndex", task.get("columnIndex").asInt(),
                    "title", task.get("title").asText(),
                    "description", task.get("description").asText()));
        }
        tasks.add(Map.of("columnIndex", 0, "title", "Hand-written extra task", "description", "Added in review"));
        saveBody.put("tasks", tasks);

        String key = UUID.randomUUID().toString();
        String created = saveDraft(alice, workspaceId, key, saveBody)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value(saveBody.get("name")))
                .andExpect(jsonPath("$.workspaceId").value(workspaceId.toString()))
                .andExpect(jsonPath("$.columns.length()").value(columns.size()))
                .andReturn().getResponse().getContentAsString();
        UUID boardId = UUID.fromString(objectMapper.readTree(created).get("id").asText());

        // Board, ordered columns with categories, ordered tasks, initial transitions and backlog ranks exist.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM boards WHERE id = ? AND workspace_id = ?",
                Integer.class, boardId, workspaceId)).isEqualTo(1);
        List<Map<String, Object>> columnRows = jdbc.queryForList(
                "SELECT name, position, status_category FROM columns WHERE board_id = ? ORDER BY position", boardId);
        assertThat(columnRows).hasSize(columns.size());
        for (int i = 0; i < columns.size(); i++) {
            assertThat(columnRows.get(i).get("name")).isEqualTo(columns.get(i).get("name"));
            assertThat(((Number) columnRows.get(i).get("position")).intValue()).isEqualTo(i);
            assertThat(columnRows.get(i).get("status_category")).isEqualTo(columns.get(i).get("statusCategory"));
        }
        List<Map<String, Object>> taskRows = jdbc.queryForList("""
                SELECT t.title, t.position, t.backlog_rank, c.position AS column_position
                FROM tasks t JOIN columns c ON c.id = t.column_id
                WHERE c.board_id = ? ORDER BY c.position, t.position
                """, boardId);
        assertThat(taskRows).hasSize(tasks.size());
        assertThat(taskRows).extracting(row -> row.get("title")).containsExactlyInAnyOrderElementsOf(
                tasks.stream().map(task -> task.get("title")).toList());
        assertThat(taskRows).allSatisfy(row -> assertThat((String) row.get("backlog_rank")).isNotBlank());
        assertThat(taskRows.stream().map(row -> (String) row.get("backlog_rank")).distinct().count())
                .as("each task gets its own backlog rank").isEqualTo(tasks.size());
        assertThat(taskRows.get(taskRows.size() - 1).get("title")).isIn(
                tasks.stream().map(task -> task.get("title")).toList());
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM task_status_transitions tr
                WHERE tr.board_id = ? AND tr.from_category IS NULL
                """, Integer.class, boardId)).isEqualTo(tasks.size());

        // Replay: same key and payload returns the same board with 200 and creates nothing new.
        int boardsBeforeReplay = boardCounts().get("boards");
        saveDraft(alice, workspaceId, key, saveBody)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(boardId.toString()));
        assertThat(boardCounts().get("boards")).isEqualTo(boardsBeforeReplay);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM boards WHERE workspace_id = ? AND name = ?",
                Integer.class, workspaceId, saveBody.get("name"))).isEqualTo(1);

        // Same key, different payload: conflict, and still no extra board.
        Map<String, Object> changed = new LinkedHashMap<>(saveBody);
        changed.put("name", saveBody.get("name") + " v2");
        saveDraft(alice, workspaceId, key, changed)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_CONFLICT"));
        assertThat(boardCounts().get("boards")).isEqualTo(boardsBeforeReplay);
    }

    @Test
    @DisplayName("(c) an outsider can neither generate a draft nor save one into the workspace")
    void outsiderCannotGenerateOrSaveDrafts() throws Exception {
        Map<String, Object> generateBody = Map.of("workspaceId", workspaceId,
                "description", "Build a customer feedback portal.");
        mockMvc.perform(post(DRAFT_PATH).contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(outsider))
                        .content(objectMapper.writeValueAsString(generateBody)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ACCESS_DENIED"));

        Map<String, Object> saveBody = Map.of("name", "Sneaky board",
                "columns", List.of(Map.of("name", "A", "statusCategory", "TODO"),
                        Map.of("name", "B", "statusCategory", "DONE")),
                "tasks", List.of(Map.of("columnIndex", 0, "title", "T", "description", "d")));
        int boards = boardCounts().get("boards");
        saveDraft(outsider, workspaceId, UUID.randomUUID().toString(), saveBody)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ACCESS_DENIED"));
        assertThat(boardCounts().get("boards")).isEqualTo(boards);
    }

    @Test
    @DisplayName("(c) a saved draft keeps task priority and checklist, replays, and conflicts on another checklist")
    void draftSavePersistsPriorityAndChecklist() throws Exception {
        String key = UUID.randomUUID().toString();
        List<Map<String, Object>> tasks = List.of(
                taskItem(0, "Build API", "REST", "HIGH", List.of("Step one", "Step two")),
                taskItem(0, "Write docs", "Guide", null, null));
        Map<String, Object> saveBody = draftSaveBody("Rich Draft Board", tasks);

        String created = saveDraft(alice, workspaceId, key, saveBody)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID boardId = UUID.fromString(objectMapper.readTree(created).get("id").asText());

        UUID apiTaskId = jdbc.queryForObject(
                "SELECT t.id FROM tasks t JOIN columns c ON c.id = t.column_id WHERE c.board_id = ? AND t.title = ?",
                UUID.class, boardId, "Build API");
        UUID docsTaskId = jdbc.queryForObject(
                "SELECT t.id FROM tasks t JOIN columns c ON c.id = t.column_id WHERE c.board_id = ? AND t.title = ?",
                UUID.class, boardId, "Write docs");
        assertThat(jdbc.queryForObject("SELECT priority FROM tasks WHERE id = ?", String.class, apiTaskId))
                .isEqualTo("HIGH");
        assertThat(jdbc.queryForObject("SELECT priority FROM tasks WHERE id = ?", String.class, docsTaskId))
                .isEqualTo("MEDIUM");
        List<Map<String, Object>> checklistRows = jdbc.queryForList(
                "SELECT title, position, created_by FROM task_checklist_items WHERE task_id = ? ORDER BY position",
                apiTaskId);
        assertThat(checklistRows).extracting(row -> row.get("title")).containsExactly("Step one", "Step two");
        assertThat(checklistRows).extracting(row -> ((Number) row.get("position")).intValue())
                .containsExactly(0, 1);
        assertThat(checklistRows).allSatisfy(row -> assertThat(row.get("created_by")).isEqualTo(alice.id()));
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_checklist_items WHERE task_id = ?", Integer.class, docsTaskId)).isZero();

        int boardsBeforeReplay = boardCounts().get("boards");
        saveDraft(alice, workspaceId, key, saveBody)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(boardId.toString()));
        assertThat(boardCounts().get("boards")).isEqualTo(boardsBeforeReplay);

        Map<String, Object> changedChecklist = draftSaveBody("Rich Draft Board", List.of(
                taskItem(0, "Build API", "REST", "HIGH", List.of("Step one")),
                taskItem(0, "Write docs", "Guide", null, null)));
        saveDraft(alice, workspaceId, key, changedChecklist)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_CONFLICT"));
        assertThat(boardCounts().get("boards")).isEqualTo(boardsBeforeReplay);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_checklist_items WHERE task_id = ?", Integer.class, apiTaskId))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("(c) an invalid checklist item is refused with 400 and creates nothing")
    void invalidChecklistItemCreatesNothing() throws Exception {
        Map<String, Integer> before = boardCounts();
        int checklistBefore = jdbc.queryForObject("SELECT COUNT(*) FROM task_checklist_items", Integer.class);

        Map<String, Object> invisibleItem = draftSaveBody("Broken Draft Board", List.of(
                taskItem(0, "Task one", "Desc", "LOW", List.of("ok", "  \u00A0\u200B "))));
        saveDraft(alice, workspaceId, UUID.randomUUID().toString(), invisibleItem)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertThat(boardCounts()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_checklist_items", Integer.class))
                .isEqualTo(checklistBefore);

        Map<String, Object> tooLongItem = draftSaveBody("Broken Draft Board", List.of(
                taskItem(0, "Task one", "Desc", "LOW", List.of("x".repeat(201)))));
        saveDraft(alice, workspaceId, UUID.randomUUID().toString(), tooLongItem)
                .andExpect(status().isBadRequest());
        assertThat(boardCounts()).isEqualTo(before);

        Map<String, Object> tooManyItems = draftSaveBody("Broken Draft Board", List.of(
                taskItem(0, "Task one", "Desc", "LOW", List.of("1", "2", "3", "4", "5", "6"))));
        saveDraft(alice, workspaceId, UUID.randomUUID().toString(), tooManyItems)
                .andExpect(status().isBadRequest());
        assertThat(boardCounts()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_checklist_items", Integer.class))
                .isEqualTo(checklistBefore);
    }

    @Test
    @DisplayName("(c) an older client without priority and checklist still saves the board")
    void olderClientWithoutNewFieldsStillSaves() throws Exception {
        Map<String, Object> legacyBody = draftSaveBody("Legacy Draft Board", List.of(
                taskItem(0, "Legacy task", "Old payload", null, null)));
        String created = saveDraft(alice, workspaceId, UUID.randomUUID().toString(), legacyBody)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID boardId = UUID.fromString(objectMapper.readTree(created).get("id").asText());
        UUID taskId = jdbc.queryForObject(
                "SELECT t.id FROM tasks t JOIN columns c ON c.id = t.column_id WHERE c.board_id = ?",
                UUID.class, boardId);
        assertThat(jdbc.queryForObject("SELECT priority FROM tasks WHERE id = ?", String.class, taskId))
                .isEqualTo("MEDIUM");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_checklist_items WHERE task_id = ?", Integer.class, taskId)).isZero();
    }

    // ------------------------------------------------------------------ (d) T-060 contracts

    @Test
    @DisplayName("(d) the T-060 suggested-fix endpoint on the same app still enforces workspace access")
    void suggestedFixContractStillMountedAndGuarded() throws Exception {
        UUID taskId = seededTask(alice, workspaceId);
        MvcResult result = mockMvc.perform(post("/api/v1/ai/tasks/{taskId}/suggested-fix", taskId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(outsider)))
                .andReturn();
        assertThat(result.getResponse().getStatus()).isIn(403, 404);
    }

    // ------------------------------------------------------------------ helpers

    private void expectDenied(MockHttpServletRequestBuilder request) throws Exception {
        mockMvc.perform(request)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ACCESS_DENIED"));
    }

    private MockHttpServletRequestBuilder summaryRequest(UUID taskId, TestUser actor, Map<String, ?> body)
            throws Exception {
        MockHttpServletRequestBuilder request = post(SUMMARY_PATH, taskId)
                .header(HttpHeaders.AUTHORIZATION, bearer(actor));
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        return request;
    }

    private Map<String, Object> draftSaveBody(String name, List<Map<String, Object>> tasks) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("columns", List.of(
                Map.of("name", "To do", "statusCategory", "TODO"),
                Map.of("name", "Done", "statusCategory", "DONE")));
        body.put("tasks", tasks);
        return body;
    }

    private static Map<String, Object> taskItem(int columnIndex, String title, String description, String priority,
            List<String> checklist) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("columnIndex", columnIndex);
        task.put("title", title);
        task.put("description", description);
        if (priority != null) {
            task.put("priority", priority);
        }
        if (checklist != null) {
            task.put("checklist", checklist);
        }
        return task;
    }

    private ResultActions saveDraft(TestUser actor, UUID workspace, String key, Map<String, Object> body)
            throws Exception {
        return mockMvc.perform(post(SAVE_PATH, workspace).contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, bearer(actor))
                .header("Idempotency-Key", key)
                .content(objectMapper.writeValueAsString(body)));
    }

    private UUID seededTask(TestUser actor, UUID workspace) throws Exception {
        UUID boardId = createBoard(actor, workspace, "Board " + UUID.randomUUID());
        UUID columnId = createColumn(actor, boardId, "To do", "TODO");
        UUID taskId = createTask(actor, columnId, "Seeded task");
        addComment(actor, taskId, "A first comment so the summary has input.");
        return taskId;
    }

    private UUID createBoard(TestUser actor, UUID workspace, String name) throws Exception {
        return idOf(mockMvc.perform(post("/api/v1/boards").contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, bearer(actor))
                .content(objectMapper.writeValueAsString(Map.of("workspaceId", workspace, "name", name))))
                .andExpect(status().isCreated()));
    }

    private UUID createColumn(TestUser actor, UUID boardId, String name, String category) throws Exception {
        return idOf(mockMvc.perform(post("/api/v1/boards/{boardId}/columns", boardId)
                .contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, bearer(actor))
                .content(objectMapper.writeValueAsString(Map.of("name", name, "statusCategory", category))))
                .andExpect(status().isCreated()));
    }

    private UUID createTask(TestUser actor, UUID columnId, String title) throws Exception {
        UUID taskId = idOf(mockMvc.perform(post("/api/v1/columns/{columnId}/tasks", columnId)
                .contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, bearer(actor))
                .content(objectMapper.writeValueAsString(Map.of("title", title, "description", "Created in test"))))
                .andExpect(status().isCreated()));
        // The task-number trigger exists only in the PostgreSQL migrations; H2 needs the key assigned by hand.
        jdbc.update("UPDATE tasks SET task_number = ? WHERE id = ?", TASK_NUMBERS.incrementAndGet(), taskId);
        return taskId;
    }

    private void addComment(TestUser actor, UUID taskId, String content) throws Exception {
        mockMvc.perform(post("/api/v1/tasks/{taskId}/comments", taskId).contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(actor))
                        .content(objectMapper.writeValueAsString(Map.of("content", content))))
                .andExpect(status().isCreated());
        // Keep createdAt strictly increasing so the newest-first ordering assertion is deterministic.
        jdbc.update("UPDATE task_comments SET created_at = DATEADD('SECOND', ?, created_at) "
                + "WHERE task_id = ? AND content = ?", jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_comments WHERE task_id = ?", Integer.class, taskId), taskId, content);
    }

    private UUID idOf(ResultActions actions) throws Exception {
        return UUID.fromString(objectMapper.readTree(
                actions.andReturn().getResponse().getContentAsString()).get("id").asText());
    }

    private void linkGitAndCi(UUID workspace, UUID taskId) {
        UUID repositoryId = UUID.randomUUID();
        jdbc.update("INSERT INTO repositories(id, workspace_id, name, repository_url) VALUES (?, ?, 'org/api', ?)",
                repositoryId, workspace, "https://github.com/devflow-test/api");
        Timestamp committedAt = Timestamp.from(Instant.parse("2026-12-01T09:00:00Z"));
        UUID commitId = UUID.randomUUID();
        jdbc.update("INSERT INTO git_commits(id, repository_id, sha, message, committed_at) VALUES (?, ?, ?, ?, ?)",
                commitId, repositoryId, SHA, "Fix flaky checkout retries", committedAt);
        jdbc.update("INSERT INTO git_commit_task_links(commit_id, task_id, source_kind) VALUES (?, ?, 'MESSAGE')",
                commitId, taskId);
        UUID pullRequestId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO pull_requests(id, repository_id, pr_number, title, source_branch, status, head_sha,
                    provider_updated_at)
                VALUES (?, ?, 42, 'Retry checkout with jitter', 'fix/checkout', 'OPEN', ?, ?)
                """, pullRequestId, repositoryId, SHA, committedAt);
        jdbc.update("INSERT INTO git_pull_request_task_links(pull_request_id, task_id, source_kind) "
                + "VALUES (?, ?, 'TITLE')", pullRequestId, taskId);
        jdbc.update("""
                INSERT INTO ci_pipelines(id, repository_id, pipeline_id, run_attempt, commit_sha, status,
                    provider_conclusion, started_at, finished_at)
                VALUES (?, ?, '7001', 1, ?, 'FAILED', 'failure', ?, ?)
                """, UUID.randomUUID(), repositoryId, SHA, Timestamp.from(committedAt.toInstant().plusSeconds(60)),
                Timestamp.from(committedAt.toInstant().plusSeconds(300)));
    }

    private Map<String, Integer> boardCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String table : List.of("boards", "columns", "tasks", "task_comments", "task_status_transitions")) {
            counts.put(table, jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class));
        }
        return counts;
    }

    private Object gitCiReadRateLimiter() throws Exception {
        return context.getBean(Class.forName("io.devflow.gitci.internal.GitCiReadRateLimiter"));
    }

    private long gitCiReadRequests() throws Exception {
        Object limiter = gitCiReadRateLimiter();
        Field field = limiter.getClass().getDeclaredField("requests");
        field.setAccessible(true);
        return ((AtomicLong) field.get(limiter)).get();
    }

    @SuppressWarnings("unchecked")
    private Map<UUID, Object> gitCiReadBuckets() throws Exception {
        Object limiter = gitCiReadRateLimiter();
        Field field = limiter.getClass().getDeclaredField("buckets");
        field.setAccessible(true);
        return (Map<UUID, Object>) field.get(limiter);
    }

    private String bearer(TestUser actor) {
        return "Bearer " + tokenProvider.generateAccessToken(actor.id(), actor.email());
    }

    private UUID workspace(TestUser owner, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)", id, name, "ws-" + id, owner.id());
        jdbc.update("INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at) "
                + "VALUES (?, ?, ?, 'OWNER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                UUID.randomUUID(), id, owner.id());
        return id;
    }

    private void addMember(UUID workspace, UUID userId) {
        jdbc.update("INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at) "
                + "VALUES (?, ?, ?, 'MEMBER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                UUID.randomUUID(), workspace, userId);
    }

    private TestUser activeUser(String fullName) {
        UUID id = UUID.randomUUID();
        String email = fullName.split(" ")[0].toLowerCase() + "-" + id + "@devflow.test";
        // H2 schema comes from the JPA entities, so audit columns have no defaults.
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name, status, email_verified_at, created_at, "
                + "updated_at) VALUES (?, ?, 'test-hash', ?, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, "
                + "CURRENT_TIMESTAMP)", id, email, fullName);
        return new TestUser(id, email);
    }

    private record TestUser(UUID id, String email) {
    }
}
