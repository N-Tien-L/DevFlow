package io.devflow.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.devflow.ai.internal.mcp.McpSessionRegistry;
import io.devflow.ai.internal.mcp.McpToolErrors;
import io.devflow.ai.internal.security.AiActorProvider;
import io.devflow.ai.support.McpSseClient;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.auth.internal.security.RateLimiterService;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpResponse;
import java.time.Duration;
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

            assertThat(hijack.statusCode()).isEqualTo(404);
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

    // --- Helpers ---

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
