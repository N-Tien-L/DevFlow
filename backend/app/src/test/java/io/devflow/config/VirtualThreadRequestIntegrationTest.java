package io.devflow.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import jakarta.servlet.Filter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * T-050 (design D1, spec "Request identity never leaks between requests" and "Concurrency health is observable"):
 * Tomcat handles requests on virtual threads, each request sees only its own identity and log context, and the
 * concurrency metrics are scraped while other actuator endpoints stay hidden.
 *
 * <p>{@link VirtualThreadRollbackIntegrationTest} runs the same tests with the flag off, where Tomcat reuses pooled
 * platform threads, which is where a leaked identity or log context would show.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
// Boot disables metrics export in tests unless asked; the scrape is part of what is tested here.
@AutoConfigureObservability(tracing = false)
@DisplayName("Requests on virtual threads: identity, log context and metrics (full app)")
class VirtualThreadRequestIntegrationTest {

    static final String PROBE_HEADER = "X-Test-Probe";

    @LocalServerPort
    private int port;

    @Autowired
    private JwtTokenProvider tokenProvider;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MdcSnapshots mdcSnapshots;

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @TestConfiguration
    static class Config {
        @RestController
        static class ThreadProbeController {
            @GetMapping("/api/v1/test-probe/thread")
            Map<String, Object> thread() {
                Thread current = Thread.currentThread();
                return Map.of("virtual", current.isVirtual(), "name", current.getName());
            }
        }

        @Bean
        MdcSnapshots mdcSnapshots() {
            return new MdcSnapshots();
        }

        /** Records each probed request's log context at the end of its filter chain, inside the correlation filter. */
        @Bean
        FilterRegistrationBean<Filter> mdcSnapshotFilter(MdcSnapshots snapshots) {
            Filter filter = (request, response, chain) -> {
                try {
                    chain.doFilter(request, response);
                } finally {
                    String probe = ((jakarta.servlet.http.HttpServletRequest) request).getHeader(PROBE_HEADER);
                    if (probe != null) {
                        Map<String, String> context = MDC.getCopyOfContextMap();
                        snapshots.byProbe.put(probe, context == null ? Map.of() : Map.copyOf(context));
                    }
                }
            };
            FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(filter);
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
            return registration;
        }
    }

    static class MdcSnapshots {
        final Map<String, Map<String, String>> byProbe = new ConcurrentHashMap<>();
    }

    /** Whether this context runs Tomcat on virtual threads; the rollback subclass turns the flag off. */
    boolean expectVirtualThreads() {
        return true;
    }

    @Test
    void requestHandlersRunOnTheConfiguredThreadKind() throws Exception {
        UUID user = insertUser();

        HttpResponse<String> response = get("/api/v1/test-probe/thread", token(user), null);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = json.readTree(response.body());
        assertThat(body.path("virtual").asBoolean()).as("handler thread %s", body.path("name").asText())
                .isEqualTo(expectVirtualThreads());
    }

    @Test
    void concurrentRequestsFromTwoUsersEachSeeTheirOwnIdentity() throws Exception {
        UUID alice = insertUser();
        UUID bob = insertUser();
        String aliceToken = token(alice);
        String bobToken = token(bob);

        List<CompletableFuture<Boolean>> calls = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            calls.add(meDescribes(alice, aliceToken));
            calls.add(meDescribes(bob, bobToken));
        }

        CompletableFuture.allOf(calls.toArray(CompletableFuture[]::new)).join();
        assertThat(calls).allSatisfy(call -> assertThat(call.join()).isTrue());
    }

    @Test
    void unauthenticatedRequestAfterAnAuthenticatedAiRequestKeepsItsOwnLogContext() throws Exception {
        UUID user = insertUser();
        UUID workspace = insertWorkspace(user);

        HttpResponse<String> ai = post("/api/v1/ai/task-breakdown", token(user),
                "{\"workspaceId\":\"" + workspace + "\",\"description\":\"Build a login page\"}", "ai");
        assertThat(ai.statusCode()).as(ai.body()).isEqualTo(200);
        Map<String, String> aiContext = snapshot("ai");
        assertThat(aiContext).containsEntry("userId", user.toString()).containsKey("correlationId");

        HttpResponse<String> anonymous = get("/api/v1/workspaces/" + workspace + "/boards", null, "anonymous");

        assertThat(anonymous.statusCode()).isEqualTo(401);
        Map<String, String> anonymousContext = snapshot("anonymous");
        assertThat(anonymousContext).doesNotContainKey("userId");
        assertThat(anonymousContext.get("correlationId")).isNotBlank().isNotEqualTo(aiContext.get("correlationId"));
    }

    @Test
    void concurrencyMetricsAreScrapedAndOtherActuatorEndpointsStayHidden() throws Exception {
        UUID user = insertUser();
        assertThat(get("/api/v1/test-probe/thread", token(user), null).statusCode()).isEqualTo(200);

        HttpResponse<String> scrape = get("/actuator/prometheus", null, null);

        assertThat(scrape.statusCode()).isEqualTo(200);
        assertThat(scrape.body()).contains(
                "jvm_threads_live_threads",
                "hikaricp_connections_active",
                "hikaricp_connections_idle",
                "hikaricp_connections_pending",
                "http_server_requests_seconds",
                "devflow_http_database_busy_total");
        for (String hidden : List.of("/actuator/threaddump", "/actuator/env")) {
            assertThat(get(hidden, token(user), null).statusCode()).as(hidden).isEqualTo(404);
            assertThat(get(hidden, null, null).statusCode()).as(hidden + " anonymous").isNotEqualTo(200);
        }
    }

    /**
     * The snapshot filter records the log context in its {@code finally}, after the response may already be on the
     * wire (a 401 is flushed by the entry point), so the client can see the response first. Wait briefly for it.
     */
    private Map<String, String> snapshot(String probe) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        Map<String, String> context = mdcSnapshots.byProbe.get(probe);
        while (context == null && System.nanoTime() < deadline) {
            Thread.sleep(10);
            context = mdcSnapshots.byProbe.get(probe);
        }
        return context;
    }

    private CompletableFuture<Boolean> meDescribes(UUID user, String token) {
        return http.sendAsync(request("/api/v1/auth/me", token, null).GET().build(),
                        HttpResponse.BodyHandlers.ofString())
                .thenApply(response -> {
                    try {
                        return response.statusCode() == 200
                                && user.toString().equals(json.readTree(response.body()).path("id").asText());
                    } catch (Exception e) {
                        return false;
                    }
                });
    }

    private HttpResponse<String> get(String path, String token, String probe) throws Exception {
        return http.send(request(path, token, probe).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String token, String body, String probe) throws Exception {
        return http.send(request(path, token, probe).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path, String token, String probe) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (probe != null) {
            builder.header(PROBE_HEADER, probe);
        }
        return builder;
    }

    private String token(UUID user) {
        return tokenProvider.generateAccessToken(user, email(user));
    }

    private UUID insertUser() {
        UUID id = UUID.randomUUID();
        // H2 schema comes from the JPA entities (test profile), so audit columns have no defaults.
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name, status, created_at, updated_at) "
                + "VALUES (?, ?, 'test-hash', 'Thread User', 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                id, email(id));
        return id;
    }

    private UUID insertWorkspace(UUID owner) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at) "
                + "VALUES (?, 'Thread workspace', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)", id, "vt-" + id, owner);
        jdbc.update("INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at) "
                + "VALUES (?, ?, ?, 'OWNER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)", UUID.randomUUID(), id, owner);
        return id;
    }

    private static String email(UUID id) {
        return "vt-" + id + "@devflow.test";
    }
}
