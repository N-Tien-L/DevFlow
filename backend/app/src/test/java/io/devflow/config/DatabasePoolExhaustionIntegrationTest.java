package io.devflow.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-050 (design D3, D4, D5): with every pooled connection held, no endpoint answers 500 or 401. Endpoints whose
 * module has no 503 code of its own get 503 {@code DATABASE_BUSY}; modules that already report the outage keep their
 * code; authentication that needs the database answers 503 {@code AUTHENTICATION_UNAVAILABLE}.
 *
 * <p>The pool has one connection and a 500 ms timeout; the test holds that connection. Flyway migrates over its own
 * connection, and frequent pollers are pushed out to an hour so they cannot take the pooled one during the test.
 */
@Testcontainers
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@DisplayName("Database pool exhaustion surfaces as 503, never 500 or 401 (PostgreSQL)")
class DatabasePoolExhaustionIntegrationTest {

    private static final UUID REPOSITORY = UUID.fromString("7d7e2a64-5f43-4b8f-9b2e-2c4d1d3b9a10");
    private static final String WEBHOOK_KEY = "pool-exhaustion-webhook-key-0123456789abcdef";

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17-alpine");

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DB::getJdbcUrl);
        registry.add("spring.datasource.username", DB::getUsername);
        registry.add("spring.datasource.password", DB::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "1");
        registry.add("spring.datasource.hikari.connection-timeout", () -> "500");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> "true");
        // Flyway takes two connections at once; give it its own so only the application pool is size 1.
        registry.add("spring.flyway.url", DB::getJdbcUrl);
        registry.add("spring.flyway.user", DB::getUsername);
        registry.add("spring.flyway.password", DB::getPassword);
        registry.add("devflow.gitci.ci.publish-poll-ms", () -> "3600000");
        registry.add("devflow.gitci.ci.fetch-poll-ms", () -> "3600000");
        registry.add("devflow.gitci.ci.retention-poll-ms", () -> "3600000");
        registry.add("devflow.gitci.outbox.poll-interval-ms", () -> "3600000");
        registry.add("devflow.board.account-cleanup.retry-delay", () -> "PT1H");
        registry.add("devflow.gitci.github-webhook.enabled", () -> "true");
        String binding = "devflow.gitci.github-webhook.bindings[" + REPOSITORY + "].";
        registry.add(binding + "reference", () -> "test:pool-exhaustion");
        registry.add(binding + "current", () -> WEBHOOK_KEY);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JwtTokenProvider tokenProvider;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private UUID memberId;
    private UUID coldUserId;
    private UUID workspaceId;
    private String memberToken;
    private Connection held;

    @BeforeEach
    void seedAndWarmUp() throws Exception {
        memberId = UUID.randomUUID();
        coldUserId = UUID.randomUUID();
        workspaceId = UUID.randomUUID();
        insertUser(memberId);
        insertUser(coldUserId);
        jdbc.update("INSERT INTO workspaces(id, name, slug, owner_id) VALUES (?, 'Pool test', ?, ?)",
                workspaceId, "pool-test-" + workspaceId, memberId);
        jdbc.update("INSERT INTO workspace_members(id, workspace_id, user_id, role) VALUES (?, ?, ?, 'OWNER')",
                UUID.randomUUID(), workspaceId, memberId);
        jdbc.update("INSERT INTO repositories(id, workspace_id, provider, remote_repo_id, name, repository_url, "
                        + "webhook_secret_ref) VALUES (?, ?, 'GITHUB', '4242', 'fixture', "
                        + "'https://github.com/test/pool', 'test:pool-exhaustion') ON CONFLICT (id) DO NOTHING",
                REPOSITORY, workspaceId);

        memberToken = tokenProvider.generateAccessToken(memberId, email(memberId));
        // Warm the member's revocation cache while the pool is free; only the cold-JWT case must miss it.
        assertThat(boardList(memberToken).statusCode()).isEqualTo(200);
    }

    @AfterEach
    void release() throws Exception {
        if (held != null && !held.isClosed()) {
            held.close();
        }
    }

    @Test
    void everyEndpointAnswers503WithItsCodeWhileThePoolIsExhausted() throws Exception {
        held = dataSource.getConnection();

        assertDatabaseBusy(boardList(memberToken));
        assertDatabaseBusy(get("/api/v1/notifications", memberToken));

        assertProblem(post("/api/v1/ai/task-breakdown", memberToken,
                "{\"workspaceId\":\"" + workspaceId + "\",\"description\":\"Build a login page\"}"),
                "MEMBERSHIP_CHECK_UNAVAILABLE");
        assertProblem(webhook(), "WEBHOOK_UNAVAILABLE");

        String coldToken = tokenProvider.generateAccessToken(coldUserId, email(coldUserId));
        HttpResponse<String> coldJwt = boardList(coldToken);
        assertProblem(coldJwt, "AUTHENTICATION_UNAVAILABLE");
        assertThat(coldJwt.headers().firstValue("Retry-After")).contains("30");

        HttpResponse<String> pat = get("/sse", "dfp_0123456789ab" + "A".repeat(43));
        assertProblem(pat, "AUTHENTICATION_UNAVAILABLE");
        assertThat(pat.headers().firstValue("Retry-After")).contains("30");
    }

    @Test
    void tokenRefreshAnswers503InsteadOfRejectingTheSession() throws Exception {
        // The SPA ends the session on a 4xx from /auth/refresh and keeps it on a 5xx (AuthProvider.refreshSession).
        String refreshToken = tokenProvider.generateRefreshToken(memberId, email(memberId));
        UUID id = tokenProvider.getTokenIdFromToken(refreshToken);
        jdbc.update("INSERT INTO refresh_tokens(id, family_id, user_id, expires_at) VALUES (?, ?, ?, now() + interval '1 day')",
                id, id, memberId);
        held = dataSource.getConnection();

        HttpRequest refresh = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/v1/auth/refresh"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"refreshToken\":\"" + refreshToken + "\"}"))
                .build();
        assertDatabaseBusy(http.send(refresh, HttpResponse.BodyHandlers.ofString()));
        HttpRequest login = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/login"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(java.util.Map.of(
                        "email", email(memberId), "password", "PoolPassword1!")))).build();
        assertDatabaseBusy(http.send(login, HttpResponse.BodyHandlers.ofString()));
        held.close();
        assertThat(jdbc.queryForObject("SELECT used_at IS NULL FROM refresh_tokens WHERE id = ?", Boolean.class, id))
                .isTrue();
        assertThat(http.send(refresh, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
    }

    @Test
    void aConnectionReleasedWithinTheTimeoutLetsTheRequestSucceed() throws Exception {
        held = dataSource.getConnection();
        Connection connection = held;
        CompletableFuture<Void> releaser = CompletableFuture.runAsync(() -> {
            try {
                Thread.sleep(150);
                connection.close();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        long started = System.nanoTime();
        HttpResponse<String> response = boardList(memberToken);
        long waitedMs = Duration.ofNanos(System.nanoTime() - started).toMillis();

        releaser.get(5, TimeUnit.SECONDS);
        assertThat(response.statusCode()).isEqualTo(200);
        // It really waited for the held connection (released after 150 ms), within the 500 ms timeout.
        assertThat(waitedMs).isGreaterThanOrEqualTo(100L);
    }

    private void assertDatabaseBusy(HttpResponse<String> response) throws Exception {
        JsonNode body = assertProblem(response, "DATABASE_BUSY");
        assertThat(response.headers().firstValue("Retry-After")).isPresent();
        assertThat(body.path("retryAfterSeconds").isIntegralNumber()).isTrue();
        assertThat(body.path("retryAfterSeconds").asLong())
                .isEqualTo(Long.parseLong(response.headers().firstValue("Retry-After").orElseThrow()));
        assertThat(body.path("correlationId").asText()).isNotBlank();
        assertThat(body.path("instance").asText()).startsWith("/api/v1/");
    }

    /** 503 problem+json with the given code and no SQL, pool name or exception class. */
    private JsonNode assertProblem(HttpResponse<String> response, String code) throws Exception {
        assertThat(response.statusCode()).as(response.uri() + " " + response.body()).isEqualTo(503);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/problem+json"));
        assertThat(response.body()).doesNotContain("Hikari", "SQL", "Exception", "jdbc", "select", "connection");
        JsonNode body = json.readTree(response.body());
        assertThat(body.path("status").asInt()).isEqualTo(503);
        assertThat(body.path("code").asText()).isEqualTo(code);
        return body;
    }

    private HttpResponse<String> boardList(String token) throws Exception {
        return get("/api/v1/workspaces/" + workspaceId + "/boards", token);
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        return http.send(request(path, token).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String token, String body) throws Exception {
        return http.send(request(path, token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> webhook() throws Exception {
        String body = "{\"zen\":\"Keep it logically awesome.\",\"hook_id\":1,\"repository\":{\"id\":4242}}";
        HttpRequest request = HttpRequest.newBuilder(URI.create(
                        "http://localhost:" + port + "/api/v1/gitci/webhook/github?repositoryId=" + REPOSITORY))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("X-Hub-Signature-256", "sha256=" + "0".repeat(64))
                .header("X-GitHub-Delivery", "pool-" + UUID.randomUUID())
                .header("X-GitHub-Event", "ping")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path, String token) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token);
    }

    private void insertUser(UUID id) {
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name, status) VALUES (?, ?, 'test-hash', ?, "
                + "'ACTIVE')", id, email(id), "Pool User");
    }

    private static String email(UUID id) {
        return "pool-" + id + "@devflow.test";
    }
}
