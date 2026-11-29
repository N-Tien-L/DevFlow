package io.devflow.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.devflow.ai.api.ProjectQueryRequest;
import io.devflow.ai.internal.mcp.McpSessionRegistry;
import io.devflow.ai.internal.mcp.McpToolErrors;
import io.devflow.ai.internal.security.AiActorProvider;
import io.devflow.ai.support.McpSseClient;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.auth.internal.security.RateLimiterService;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-035: the MCP server through the real SSE transport ({@code GET /sse}, {@code POST /mcp/message}) on a real
 * HTTP port, PostgreSQL 17 with the Flyway schema, and personal access tokens (T-038). {@link ProbeTools#whoami}
 * is a test-only tool that reports the identity the tool thread sees.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "spring.ai.model.image=none",
        "spring.ai.model.moderation=none",
        "spring.ai.model.audio.speech=none",
        "spring.ai.model.audio.transcription=none"
})
@Testcontainers
@DisplayName("MCP server: identity, session binding and tools over the real SSE transport")
class McpServerIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow")
            .withUsername("devflow")
            .withPassword("devflow");

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    /** Test-only MCP tool surface. */
    @TestConfiguration
    static class ProbeToolsConfig {

        @Bean
        ProbeTools probeTools(AiActorProvider actorProvider, McpToolErrors errors) {
            return new ProbeTools(actorProvider, errors);
        }

        @Bean
        ToolCallbackProvider probeToolCallbacks(ProbeTools tools) {
            return MethodToolCallbackProvider.builder().toolObjects(tools).build();
        }
    }

    static class ProbeTools {

        private final AiActorProvider actorProvider;
        private final McpToolErrors errors;

        ProbeTools(AiActorProvider actorProvider, McpToolErrors errors) {
            this.actorProvider = actorProvider;
            this.errors = errors;
        }

        @Tool(description = "Test only: the user id the tool thread runs as")
        public String whoami() {
            return errors.call("whoami", () -> actorProvider.requireUserId().toString());
        }
    }

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private JwtTokenProvider tokenProvider;

    @Autowired
    private RateLimiterService rateLimiterService;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private McpSessionRegistry sessionRegistry;

    private TestUser alice;

    @BeforeEach
    void setUp() {
        rateLimiterService.clearAll();
        alice = activeUser("alice");
    }

    // --- Caller identity (D1) ---

    @Test
    void toolRunsAsThePatOwner() throws Exception {
        String token = newToken(alice);
        double successes = toolCalls("whoami", "success");

        try (McpSseClient client = McpSseClient.connect(baseUrl(), token)) {
            JsonNode response = client.callTool("whoami", Map.of());

            assertThat(McpSseClient.isError(response)).as(response.toString()).isFalse();
            assertThat(McpSseClient.text(response)).contains(alice.id().toString());
        }
        assertThat(toolCalls("whoami", "success")).isEqualTo(successes + 1);
    }

    // --- Session binding (D2) ---

    @Test
    void anotherUsersTokenCannotDriveTheSession() throws Exception {
        TestUser bob = activeUser("bob");
        String bobToken = newToken(bob);

        try (McpSseClient aliceSession = McpSseClient.connect(baseUrl(), newToken(alice))) {
            Map<String, Object> call = Map.of("jsonrpc", "2.0", "id", 99, "method", "tools/call",
                    "params", Map.of("name", "whoami", "arguments", Map.of()));

            HttpResponse<String> hijack = aliceSession.postForResponse(bobToken, aliceSession.messagePath(), call);
            String unknownId = UUID.randomUUID().toString();
            HttpResponse<String> unknown = aliceSession.postForResponse(bobToken,
                    "/mcp/message?sessionId=" + unknownId, call);

            HttpResponse<String> encoded = aliceSession.postForResponse(bobToken,
                    "/mcp/%6Dessage?sessionId=" + aliceSession.sessionId(), call);

            assertThat(hijack.statusCode()).isEqualTo(404);
            assertThat(encoded.statusCode()).as("percent-encoded path").isEqualTo(404);
            assertThat(hijack.statusCode()).isEqualTo(unknown.statusCode());
            assertThat(hijack.body().replace(aliceSession.sessionId(), "<id>"))
                    .isEqualTo(unknown.body().replace(unknownId, "<id>"));
            assertThat(aliceSession.nextEvent(Duration.ofSeconds(1)))
                    .as("no tool ran and nothing was streamed to the session owner").isNull();

            JsonNode own = aliceSession.callTool("whoami", Map.of());
            assertThat(McpSseClient.text(own)).contains(alice.id().toString());
        }
    }

    @Test
    void ownerMessagesAreProcessed() throws Exception {
        try (McpSseClient session = McpSseClient.connect(baseUrl(), newToken(alice))) {
            JsonNode tools = session.request("tools/list", Map.of());

            assertThat(tools.path("result").path("tools").findValuesAsText("name")).contains("whoami");
        }
    }

    @Test
    void endpointEventArrivesImmediatelyAndTheSessionIsBoundToItsOpener() throws Exception {
        String token = newToken(alice);

        long started = System.nanoTime();
        try (McpSseClient session = McpSseClient.open(baseUrl(), token)) {
            Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

            assertThat(session.streamStatus()).isEqualTo(200);
            assertThat(session.messagePath()).startsWith("/mcp/message?sessionId=");
            assertThat(elapsed).isLessThan(Duration.ofSeconds(3));
            assertThat(sessionRegistry.ownerOf(session.sessionId())).contains(alice.id());
            assertThat(meterRegistry.get(McpSessionRegistry.SESSIONS_GAUGE).gauge().value()).isPositive();
        }
    }

    // --- queryProject ---

    @Test
    void queryProjectAnswersMembersFromTheirBoard() throws Exception {
        Workspace project = workspace(alice, "Q&A project");
        UUID todo = column(project, "To do", 0, "TODO");
        UUID done = column(project, "Done", 1, "DONE");
        task(todo, "Write release notes", alice.id(), null);
        task(done, "Set up repository", alice.id(), null);

        try (McpSseClient session = McpSseClient.connect(baseUrl(), newToken(alice))) {
            JsonNode response = session.callTool("queryProject",
                    Map.of("projectId", project.id().toString(), "question", "How many tasks are left?"));

            assertThat(McpSseClient.isError(response)).as(response.toString()).isFalse();
            assertThat(McpSseClient.text(response)).contains("1 of 2 tasks are not done yet");
        }
    }

    @Test
    void queryProjectRefusesNonMembers() throws Exception {
        TestUser outsider = activeUser("outsider");
        Workspace project = workspace(alice, "Private project");

        try (McpSseClient session = McpSseClient.connect(baseUrl(), newToken(outsider))) {
            JsonNode response = session.callTool("queryProject",
                    Map.of("projectId", project.id().toString(), "question", "How many tasks are left?"));

            assertThat(McpSseClient.isError(response)).isTrue();
            assertThat(McpSseClient.text(response)).isEqualTo("FORBIDDEN: You do not have access to this workspace.");
        }
    }

    @Test
    void queryProjectRejectsInvalidInputWithoutCallingTheModel() throws Exception {
        Workspace project = workspace(alice, "Validated project");
        double modelCalls = modelCalls();

        try (McpSseClient session = McpSseClient.connect(baseUrl(), newToken(alice))) {
            JsonNode notUuid = session.callTool("queryProject",
                    Map.of("projectId", "not-a-uuid", "question", "How many tasks are left?"));
            JsonNode tooLong = session.callTool("queryProject", Map.of("projectId", project.id().toString(),
                    "question", "x".repeat(ProjectQueryRequest.MAX_QUESTION_LENGTH + 1)));
            JsonNode blank = session.callTool("queryProject",
                    Map.of("projectId", project.id().toString(), "question", "   "));

            for (JsonNode response : List.of(notUuid, tooLong, blank)) {
                assertThat(McpSseClient.isError(response)).isTrue();
                assertThat(McpSseClient.text(response)).as(response.toString()).startsWith("INVALID_INPUT: ");
            }
            assertThat(McpSseClient.text(notUuid)).isEqualTo("INVALID_INPUT: projectId must be a UUID.");
        }
        assertThat(modelCalls()).isEqualTo(modelCalls);
    }

    @Test
    void queryProjectIsRateLimitedPerUser() throws Exception {
        TestUser busy = activeUser("busy");
        Workspace project = workspace(busy, "Busy project");
        Map<String, String> question = Map.of("projectId", project.id().toString(), "question", "How many tasks?");

        try (McpSseClient session = McpSseClient.connect(baseUrl(), newToken(busy))) {
            JsonNode last = null;
            for (int i = 0; i < 11 && (last == null || !McpSseClient.isError(last)); i++) {
                last = session.callTool("queryProject", question);
            }

            assertThat(McpSseClient.isError(last)).isTrue();
            assertThat(McpSseClient.text(last))
                    .matches("RATE_LIMITED: Too many AI requests\\. Retry after \\d+ seconds\\.");
        }
    }

    // --- lookupCiFailure ---

    @Test
    void lookupCiFailureServesOnlyTheCallersWorkspace() throws Exception {
        TestUser outsider = activeUser("ci-outsider");
        Workspace mine = workspace(alice, "CI project");
        Workspace theirs = workspace(outsider, "Other CI project");
        String run = "run-" + UUID.randomUUID();
        String foreignRun = "run-" + UUID.randomUUID();
        jdbc.update("INSERT INTO ai_ci_summaries(pipeline_id, workspace_id, repo, commit_sha, summary_markdown) "
                + "VALUES (?, ?, 'org/api', 'abc123', ?)",
                run, mine.id(), "- Test failed\n- In LoginTest\n- Fix the mock");
        jdbc.update("INSERT INTO ai_ci_summaries(pipeline_id, workspace_id, summary_markdown) VALUES (?, ?, '- x')",
                foreignRun, theirs.id());
        String githubRunId = String.valueOf(System.nanoTime());
        jdbc.update("INSERT INTO ai_ci_summaries(pipeline_id, workspace_id, provider_run_id, run_attempt, repo, "
                + "summary_markdown) VALUES (?, ?, ?, 3, 'org/api', '- Flaky test retried')",
                UUID.randomUUID().toString(), mine.id(), githubRunId);

        try (McpSseClient session = McpSseClient.connect(baseUrl(), newToken(alice))) {
            JsonNode found = session.callTool("lookupCiFailure",
                    Map.of("workspaceId", mine.id().toString(), "pipelineId", run));
            JsonNode foreign = session.callTool("lookupCiFailure",
                    Map.of("workspaceId", mine.id().toString(), "pipelineId", foreignRun));
            JsonNode notMember = session.callTool("lookupCiFailure",
                    Map.of("workspaceId", theirs.id().toString(), "pipelineId", foreignRun));

            assertThat(McpSseClient.isError(found)).as(found.toString()).isFalse();
            assertThat(McpSseClient.text(found)).startsWith("CI failure summary for pipeline " + run)
                    .contains("org/api").contains("- In LoginTest");
            assertThat(McpSseClient.text(foreign)).startsWith("NOT_FOUND: ");
            assertThat(McpSseClient.text(notMember)).startsWith("FORBIDDEN: ");

            JsonNode byGithubRunId = session.callTool("lookupCiFailure",
                    Map.of("workspaceId", mine.id().toString(), "pipelineId", githubRunId));
            assertThat(McpSseClient.text(byGithubRunId))
                    .startsWith("CI failure summary for run " + githubRunId + " (attempt 3)")
                    .contains("- Flaky test retried");
        }
    }

    // --- getMyTasks ---

    @Test
    void getMyTasksListsOnlyThePatOwnersOpenTasks() throws Exception {
        TestUser bob = activeUser("tasks-bob");
        Workspace shared = workspace(alice, "Shared board", bob);
        Workspace bobs = workspace(bob, "Bob only");
        Workspace deleted = workspace(alice, "Deleted later");
        UUID todo = column(shared, "To do", 0, "TODO");
        UUID done = column(shared, "Done", 1, "DONE");
        task(todo, "Alice: write docs", alice.id(), Instant.parse("2026-12-05T00:00:00Z"));
        task(todo, "Alice: no due date", alice.id(), null);
        task(done, "Alice: finished", alice.id(), Instant.parse("2026-12-01T00:00:00Z"));
        task(todo, "Bob: shared task", bob.id(), Instant.parse("2026-12-02T00:00:00Z"));
        task(column(bobs, "To do", 0, "TODO"), "Bob: private", bob.id(), null);
        task(column(deleted, "To do", 0, "TODO"), "Alice: gone", alice.id(), null);
        jdbc.update("DELETE FROM workspaces WHERE id = ?", deleted.id());

        try (McpSseClient session = McpSseClient.connect(baseUrl(), newToken(alice))) {
            JsonNode all = session.callTool("getMyTasks", Map.of());
            JsonNode scoped = session.callTool("getMyTasks", Map.of("workspaceId", shared.id().toString()));
            JsonNode foreign = session.callTool("getMyTasks", Map.of("workspaceId", bobs.id().toString()));

            assertThat(McpSseClient.isError(all)).as(all.toString()).isFalse();
            String listing = McpSseClient.text(all);
            assertThat(listing).startsWith("2 open tasks assigned to you")
                    .contains("[TODO] Alice: write docs | due 2026-12-05 | workspace Shared board")
                    .doesNotContain("finished").doesNotContain("Bob").doesNotContain("gone");
            assertThat(listing.indexOf("write docs")).isLessThan(listing.indexOf("no due date"));
            assertThat(McpSseClient.text(scoped)).isEqualTo(listing);
            assertThat(McpSseClient.text(foreign)).startsWith("FORBIDDEN: ");
        }
    }

    // --- Helpers ---

    private record Workspace(UUID id, UUID boardId) {}

    private double modelCalls() {
        return meterRegistry.find("devflow.ai.requests").counters().stream().mapToDouble(c -> c.count()).sum();
    }

    private Workspace workspace(TestUser owner, String name, TestUser... members) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces(id, name, slug, owner_id) VALUES (?, ?, ?, ?)",
                id, name, "ws-" + id, owner.id());
        jdbc.update("INSERT INTO workspace_members(id, workspace_id, user_id, role) VALUES (?, ?, ?, 'OWNER')",
                UUID.randomUUID(), id, owner.id());
        for (TestUser member : members) {
            jdbc.update("INSERT INTO workspace_members(id, workspace_id, user_id, role) VALUES (?, ?, ?, 'MEMBER')",
                    UUID.randomUUID(), id, member.id());
        }
        UUID boardId = UUID.randomUUID();
        jdbc.update("INSERT INTO boards(id, workspace_id, name) VALUES (?, ?, 'Board')", boardId, id);
        return new Workspace(id, boardId);
    }

    private UUID column(Workspace workspace, String name, int position, String category) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO columns(id, board_id, name, position, status_category) VALUES (?, ?, ?, ?, ?)",
                id, workspace.boardId(), name, position, category);
        return id;
    }

    private UUID task(UUID columnId, String title, UUID assigneeId, Instant dueDate) {
        UUID id = UUID.randomUUID();
        Integer position = jdbc.queryForObject("SELECT COUNT(*) FROM tasks WHERE column_id = ?", Integer.class,
                columnId);
        jdbc.update("INSERT INTO tasks(id, column_id, title, position, assignee_id, due_date) VALUES (?, ?, ?, ?, ?, ?)",
                id, columnId, title, position, assigneeId, dueDate == null ? null : Timestamp.from(dueDate));
        return id;
    }

    private double toolCalls(String tool, String outcome) {
        var counter = meterRegistry.find(McpToolErrors.CALLS).tags("tool", tool, "outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }


    private record TestUser(UUID id, String email) {}

    private String baseUrl() {
        return "http://localhost:" + port;
    }

    private TestUser activeUser(String label) {
        UUID id = UUID.randomUUID();
        String email = label + "-" + id + "@devflow.test";
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name, status, email_verified_at) "
                + "VALUES (?, ?, 'test-hash', ?, 'ACTIVE', now())", id, email, "T-035 " + label);
        return new TestUser(id, email);
    }

    private String newToken(TestUser owner) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(tokenProvider.generateAccessToken(owner.id(), owner.email()));
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<JsonNode> created = rest.exchange("/api/v1/auth/tokens", HttpMethod.POST,
                new HttpEntity<>(Map.of("name", "MCP test"), headers), JsonNode.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return created.getBody().get("token").asText();
    }
}
