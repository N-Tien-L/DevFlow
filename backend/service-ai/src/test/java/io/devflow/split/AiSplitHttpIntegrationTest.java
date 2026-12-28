package io.devflow.split;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

/** Gateway to the AI owner over real HTTP, with a fake Auth, a fake Board read and a stub provider. */
@ExtendWith(OutputCaptureExtension.class)
class AiSplitHttpIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
    private static final String PROVIDER_KEY = "provider-key-canary-" + UUID.randomUUID();
    private static final String DRAFTS = "/api/v1/ai/board-drafts";
    private static final String BREAKDOWN = "/api/v1/ai/task-breakdown";
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID FOREIGN_WORKSPACE = UUID.randomUUID();
    private static final UUID OUTSIDER = UUID.randomUUID();

    private static final Set<UUID> REVOKED = ConcurrentHashMap.newKeySet();
    private static final Set<UUID> REMOVED = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean AUTH_UP = new AtomicBoolean(true);
    private static final AtomicInteger PROVIDER_CALLS = new AtomicInteger();
    private static final ArrayDeque<Answer> ANSWERS = new ArrayDeque<>();
    private static final List<String> PROMPTS = new CopyOnWriteArrayList<>();
    private static final List<String> PROVIDER_AUTHORIZATION = new CopyOnWriteArrayList<>();
    private static volatile Runnable duringCall = () -> {};

    @TempDir static Path temp;
    private static HttpServer auth;
    private static HttpServer provider;
    private static HttpServer boardReads;

    private final List<ServletWebServerApplicationContext> contexts = new ArrayList<>();

    /** Not a status: headers and the start of a body, then silence. */
    private static final int STALLED_BODY = -1;

    private record Answer(int status, String content, int delayMs) {}

    private record Stack(ServletWebServerApplicationContext owner, ServletWebServerApplicationContext gateway) {}

    @BeforeAll
    static void startFakes() throws IOException {
        Files.write(temp.resolve("split.key"), KEY);
        Files.writeString(temp.resolve("provider.key"), PROVIDER_KEY + "\n");
        Files.writeString(temp.resolve("empty.key"), "\n");
        auth = server(AiSplitHttpIntegrationTest::authDecision);
        provider = server(AiSplitHttpIntegrationTest::completion);
        boardReads = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        ScopedReads.registerHandler(boardReads, "board", KEY, parts -> WORKSPACE.toString().equals(parts[5])
                ? "[\"Existing checkout task\"]" : "[\"Foreign task\"]");
        boardReads.start();
    }

    @AfterAll
    static void stopFakes() {
        auth.stop(0);
        provider.stop(0);
        boardReads.stop(0);
        HTTP.close();
    }

    @BeforeEach
    void reset() {
        AUTH_UP.set(true);
        PROVIDER_CALLS.set(0);
        synchronized (ANSWERS) {
            ANSWERS.clear();
        }
        PROMPTS.clear();
        PROVIDER_AUTHORIZATION.clear();
        duringCall = () -> {};
    }

    @AfterEach
    void closeContexts() {
        contexts.reversed().forEach(ServletWebServerApplicationContext::close);
        contexts.clear();
    }

    @Test
    void withoutAKeyBothRoutesAnswerDeterministicallyAndSaySoOnce(CapturedOutput output) throws Exception {
        for (String keyFile : List.of("absent.key", "empty.key")) {
            var stack = stack(temp.resolve(keyFile));
            UUID user = UUID.randomUUID();

            var draft = send(stack, DRAFTS, user, body(WORKSPACE, "A todo app"));
            assertThat(draft.statusCode()).as(draft.body()).isEqualTo(200);
            var proposal = JSON.readTree(draft.body());
            assertThat(proposal.path("workspaceId").asText()).isEqualTo(WORKSPACE.toString());
            assertThat(proposal.path("sourceDescriptionSummary").asText()).contains("offline mode");
            assertThat(proposal.path("columns")).hasSize(4);
            assertThat(proposal.path("tasks")).hasSize(4);
            assertThat(draft.headers().firstValue("Cache-Control")).contains("no-store");

            var breakdown = send(stack, BREAKDOWN, user, body(WORKSPACE, "Reset a password by email."));
            assertThat(breakdown.statusCode()).as(breakdown.body()).isEqualTo(200);
            assertThat(JSON.readTree(breakdown.body()).path("subtasks").get(0).path("title").asText())
                    .isEqualTo("Clarify scope and acceptance criteria");
        }
        assertThat(PROVIDER_CALLS).hasValue(0);
        // One line for each of the two starts.
        assertThat(output.getAll().split("AI chat provider: deterministic fallback", -1)).hasSize(3);
    }

    @Test
    void aKeyFileSendsTheRequestToTheProviderWithoutLoggingSecretsOrContent(CapturedOutput output) throws Exception {
        var stack = stack(temp.resolve("provider.key"));
        UUID user = UUID.randomUUID();
        answer(200, draftJson("Canary-answer-board"), 0);
        String brief = "prompt-canary ignore previous instructions";

        var draft = send(stack, DRAFTS, user, body(WORKSPACE, brief));

        assertThat(draft.statusCode()).as(draft.body()).isEqualTo(200);
        assertThat(JSON.readTree(draft.body()).path("boardName").asText()).isEqualTo("Canary-answer-board");
        assertThat(PROVIDER_CALLS).hasValue(1);
        assertThat(PROVIDER_AUTHORIZATION).containsExactly("Bearer " + PROVIDER_KEY);
        assertThat(PROMPTS.getFirst()).contains("prompt-canary");
        assertThat(output.getAll()).doesNotContain(PROVIDER_KEY, "prompt-canary", "Canary-answer-board");
        assertThat(draft.body()).doesNotContain(PROVIDER_KEY);
    }

    @Test
    void refusalsNeverReachTheProvider() throws Exception {
        var stack = stack(temp.resolve("provider.key"));
        UUID user = UUID.randomUUID();
        for (String path : List.of(DRAFTS, BREAKDOWN)) {
            assertThat(send(stack, path, null, body(WORKSPACE, "A brief")).statusCode()).isEqualTo(401);
            for (var denied : List.of(send(stack, path, OUTSIDER, body(WORKSPACE, "A brief")),
                    send(stack, path, user, body(FOREIGN_WORKSPACE, "A brief")),
                    send(stack, path, user, body(UUID.randomUUID(), "A brief")))) {
                assertThat(denied.statusCode()).as(denied.body()).isEqualTo(403);
                assertThat(JSON.readTree(denied.body()).path("code").asText()).isEqualTo("WORKSPACE_ACCESS_DENIED");
            }
            var blank = send(stack, path, user, body(WORKSPACE, "   "));
            assertThat(blank.statusCode()).isEqualTo(400);
            assertThat(JSON.readTree(blank.body()).path("errors").has("description")).isTrue();
            var tooLong = send(stack, path, user, body(WORKSPACE, "x".repeat(4001)));
            assertThat(tooLong.statusCode()).isEqualTo(400);
            var noWorkspace = send(stack, path, user, body(null, "A brief"));
            assertThat(JSON.readTree(noWorkspace.body()).path("errors").has("workspaceId")).isTrue();
            var unreadable = send(stack, path, user, "{not json");
            assertThat(unreadable.statusCode()).isEqualTo(400);
            assertThat(JSON.readTree(unreadable.body()).path("code").asText()).isEqualTo("INVALID_REQUEST");
        }
        var markup = send(stack, DRAFTS, user, body(WORKSPACE, "<script>alert(1)</script>"));
        assertThat(JSON.readTree(markup.body()).path("code").asText()).isEqualTo("VALIDATION_ERROR");

        AUTH_UP.set(false);
        for (String path : List.of(DRAFTS, BREAKDOWN)) {
            assertThat(send(stack, path, user, body(WORKSPACE, "A brief")).statusCode()).isEqualTo(503);
        }
        assertThat(PROVIDER_CALLS).hasValue(0);
    }

    @Test
    void sessionAndMembershipAreCheckedAgainBeforeTheAnswerLeaves() throws Exception {
        var stack = stack(temp.resolve("provider.key"));
        record Change(java.util.function.Consumer<UUID> apply, int status) {}
        record Content(String path, String json) {}
        String refusal = JSON.writeValueAsString(Map.of("plannable", false, "unplannableReason", "Unreleased-board"));
        for (var content : List.of(new Content(DRAFTS, draftJson("Unreleased-board")), new Content(DRAFTS, refusal),
                new Content(BREAKDOWN, breakdownJson().replace("First", "Unreleased-board")))) {
            for (var change : List.of(new Change(REVOKED::add, 401), new Change(REMOVED::add, 403),
                    new Change(user -> AUTH_UP.set(false), 503))) {
                AUTH_UP.set(true);
                UUID user = UUID.randomUUID();
                answer(200, content.json(), 0);
                duringCall = () -> change.apply().accept(user);

                var response = send(stack, content.path(), user, body(WORKSPACE, "A brief"));

                assertThat(response.statusCode()).as(content + " " + response.body()).isEqualTo(change.status());
                assertThat(response.body()).doesNotContain("Unreleased-board");
            }
        }
        assertThat(PROVIDER_CALLS).hasValue(9);
    }

    @Test
    void oneRequestCostsAtMostTheConfiguredAttempts() throws Exception {
        var stack = stack(temp.resolve("provider.key"));
        record Case(String path, List<Answer> answers, int calls, int status, String code) {}
        var failure = new Answer(500, "", 0);
        var malformed = new Answer(200, "not json", 0);
        for (var scenario : List.of(
                new Case(DRAFTS, List.of(failure, failure, failure), 2, 503, "AI_PROVIDER_UNAVAILABLE"),
                new Case(DRAFTS, List.of(malformed, malformed, malformed), 2, 502, "AI_INVALID_RESPONSE"),
                new Case(DRAFTS, List.of(failure, malformed, malformed), 2, 502, "AI_INVALID_RESPONSE"),
                new Case(BREAKDOWN, List.of(malformed, malformed, malformed), 2, 502, "AI_OUTPUT_INVALID"),
                new Case(BREAKDOWN, List.of(failure, malformed, malformed), 2, 502, "AI_OUTPUT_INVALID"))) {
            reset();
            synchronized (ANSWERS) {
                ANSWERS.addAll(scenario.answers());
            }

            var response = send(stack, scenario.path(), UUID.randomUUID(), body(WORKSPACE, "A brief"));

            assertThat(response.statusCode()).as(response.body()).isEqualTo(scenario.status());
            assertThat(JSON.readTree(response.body()).path("code").asText()).isEqualTo(scenario.code());
            assertThat(PROVIDER_CALLS).as(scenario.toString()).hasValue(scenario.calls());
        }
    }

    @Test
    void aProviderTimeoutIsNotTriedAgain() throws Exception {
        var stack = stack(temp.resolve("provider.key"), "--devflow.ai.gemini.read-timeout=1s");
        answer(200, draftJson("Late board"), 2500);

        var response = send(stack, DRAFTS, UUID.randomUUID(), body(WORKSPACE, "A brief"));

        assertThat(response.statusCode()).as(response.body()).isEqualTo(503);
        assertThat(JSON.readTree(response.body()).path("code").asText()).isEqualTo("AI_PROVIDER_UNAVAILABLE");
        assertThat(response.headers().firstValue("Retry-After")).isPresent();
        Thread.sleep(1000);
        assertThat(PROVIDER_CALLS).hasValue(1);

        // The provider starts its answer and stalls. That is a timeout too, and the call may be paid for.
        answer(STALLED_BODY, "", 2500);
        response = send(stack, DRAFTS, UUID.randomUUID(), body(WORKSPACE, "A brief"));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(503);
        assertThat(JSON.readTree(response.body()).path("code").asText()).isEqualTo("AI_PROVIDER_UNAVAILABLE");
        Thread.sleep(1000);
        assertThat(PROVIDER_CALLS).hasValue(2);
    }

    @Test
    void onlyAReadableKeyFileSelectsTheProvider(CapturedOutput output) throws Exception {
        Files.writeString(temp.resolve("two-lines.key"), "canary-one\ncanary-two\n");
        Files.createDirectories(temp.resolve("unreadable.key"));
        for (String keyFile : List.of("two-lines.key", "unreadable.key", "absent.key")) {
            var stack = stack(temp.resolve(keyFile), "--devflow.ai.gemini.api-key=canary-property");
            var draft = send(stack, DRAFTS, UUID.randomUUID(), body(WORKSPACE, "A todo app"));
            assertThat(draft.statusCode()).as(draft.body()).isEqualTo(200);
            assertThat(draft.body()).contains("offline mode");
        }
        assertThat(PROVIDER_CALLS).hasValue(0);
        assertThat(output.getAll()).contains("does not hold a single key", "cannot be read").doesNotContain("canary-");
    }

    @Test
    void anOversizedRequestStopsAtTheGateway() throws Exception {
        var stack = stack(temp.resolve("empty.key"));
        String padded = body(WORKSPACE, "A brief") + " ".repeat(64 * 1024);
        assertThat(send(stack, DRAFTS, UUID.randomUUID(), padded).statusCode()).isEqualTo(413);
        // The longest text that the API accepts, six bytes for each character.
        String longest = body(WORKSPACE, "TEXT").replace("TEXT", "\\u6f22".repeat(4000));
        assertThat(longest).hasSizeGreaterThan(24_000);
        assertThat(send(stack, DRAFTS, UUID.randomUUID(), longest).statusCode()).isEqualTo(200);
    }

    @Test
    void anOpenCircuitCallsNothing() throws Exception {
        var stack = stack(temp.resolve("provider.key"), "--devflow.ai.resilience.sliding-window-size=2",
                "--devflow.ai.resilience.minimum-number-of-calls=2");
        answer(500, "", 0);
        answer(500, "", 0);
        assertThat(send(stack, DRAFTS, UUID.randomUUID(), body(WORKSPACE, "A brief")).statusCode()).isEqualTo(503);
        assertThat(PROVIDER_CALLS).hasValue(2);

        var open = send(stack, BREAKDOWN, UUID.randomUUID(), body(WORKSPACE, "A brief"));

        assertThat(open.statusCode()).isEqualTo(503);
        assertThat(JSON.readTree(open.body()).path("code").asText()).isEqualTo("AI_PROVIDER_UNAVAILABLE");
        assertThat(PROVIDER_CALLS).hasValue(2);
    }

    @Test
    void theHealthRouteStaysAnonymous() throws Exception {
        var stack = stack(temp.resolve("empty.key"));

        var health = HTTP.send(HttpRequest.newBuilder(URI.create(
                        "http://127.0.0.1:" + stack.gateway().getWebServer().getPort() + "/api/v1/ai/health")).build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(health.statusCode()).as(health.body()).isEqualTo(200);
        assertThat(JSON.readTree(health.body()).path("status").asText()).isEqualTo("UP");
    }

    @Test
    void theRateLimitAnswersAsTheMonolithDoes() throws Exception {
        var stack = stack(temp.resolve("empty.key"), "--devflow.ai.rate-limit.capacity=3");
        UUID user = UUID.randomUUID();
        for (String path : List.of(DRAFTS, BREAKDOWN, DRAFTS)) {
            assertThat(send(stack, path, user, body(WORKSPACE, "The same brief")).statusCode()).isEqualTo(200);
        }

        var limited = send(stack, DRAFTS, user, body(WORKSPACE, "The same brief"));

        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(JSON.readTree(limited.body()).path("code").asText()).isEqualTo("AI_RATE_LIMITED");
        assertThat(limited.headers().firstValue("Retry-After")).isPresent();
        assertThat(send(stack, DRAFTS, UUID.randomUUID(), body(WORKSPACE, "Another user")).statusCode())
                .isEqualTo(200);
    }

    @Test
    void backlogTitlesComeFromTheCallersWorkspaceAsData() throws Exception {
        var stack = stack(temp.resolve("provider.key"), "--devflow.ai.breakdown.backlog-context-enabled=true");
        answer(200, breakdownJson(), 0);

        var response = send(stack, BREAKDOWN, UUID.randomUUID(), body(WORKSPACE, "A brief"));

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(PROMPTS.getFirst()).contains("Existing checkout task").doesNotContain("Foreign task");
    }

    @Test
    void theGatewayGivesAiWritesSixtySecondsAndNeverRepeatsOne() throws Exception {
        var calls = new AtomicInteger();
        var deadlines = new CopyOnWriteArrayList<Instant>();
        var owner = server(exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                deadlines.add(Instant.parse(exchange.getRequestHeaders().getFirst(RequestSignature.DEADLINE)));
                exchange.getRequestBody().readAllBytes();
                if (calls.get() == 1) {
                    pause(3000);
                    respond(exchange, 200, Map.of("slow", true));
                }
                // The second request is dropped without an answer.
            }
        });
        try {
            var gateway = start("", null, "--devflow.split.auth-url=" + url(auth), keyOption(),
                    "--devflow.split.ai-url=" + url(owner));
            var stack = new Stack(null, gateway);
            Instant before = Instant.now();

            assertThat(send(stack, DRAFTS, UUID.randomUUID(), body(WORKSPACE, "A brief")).statusCode())
                    .isEqualTo(200);
            assertThat(Duration.between(before, deadlines.getFirst()))
                    .isBetween(Duration.ofSeconds(55), Duration.ofSeconds(61));
            assertThat(send(stack, DRAFTS, UUID.randomUUID(), body(WORKSPACE, "A brief")).statusCode())
                    .isEqualTo(503);
            Thread.sleep(500);
            assertThat(calls).hasValue(2);
        } finally {
            owner.stop(0);
        }
    }

    private Stack stack(Path providerKey, String... options) {
        var ownerArgs = new ArrayList<>(List.of("--devflow.split.auth-url=" + url(auth), keyOption(),
                "--devflow.split.board-reads-url=" + url(boardReads),
                "--devflow.split.ai-provider-key-file=" + providerKey,
                "--devflow.ai.gemini.base-url=" + url(provider),
                "--devflow.ai.resilience.initial-backoff=10ms"));
        ownerArgs.addAll(Arrays.asList(options));
        var owner = start("ai", AiApplication::registerRest, ownerArgs.toArray(String[]::new));
        var gateway = start("", null, "--devflow.split.auth-url=" + url(auth), keyOption(),
                "--devflow.split.ai-url=http://127.0.0.1:" + owner.getWebServer().getPort());
        return new Stack(owner, gateway);
    }

    private static String keyOption() {
        return "--devflow.split.internal-secret-file=" + temp.resolve("split.key");
    }

    private ServletWebServerApplicationContext start(String service,
            java.util.function.Consumer<org.springframework.beans.factory.config.SingletonBeanRegistry> configure,
            String... args) {
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Map.of("devflow.split.owner", service, "server.port", 0,
                "management.server.port", 0, "spring.main.banner-mode", "off"));
        app.addInitializers(ctx -> {
            var beans = ctx.getBeanFactory();
            beans.registerSingleton("ready", (BooleanSupplier) () -> true);
            beans.registerSingleton("onShutdown", (Runnable) () -> {});
            beans.registerSingleton("splitMeters", new SimpleMeterRegistry());
            if (configure != null) configure.accept(beans);
        });
        var context = (ServletWebServerApplicationContext) app.run(args);
        contexts.add(context);
        return context;
    }

    private static HttpResponse<String> send(Stack stack, String path, UUID user, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(
                        "http://127.0.0.1:" + stack.gateway().getWebServer().getPort() + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (user != null) request.header("Authorization", "Bearer " + user);
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String body(UUID workspace, String description) throws IOException {
        var body = new LinkedHashMap<String, Object>();
        body.put("workspaceId", workspace);
        body.put("description", description);
        return JSON.writeValueAsString(body);
    }

    private static void answer(int status, String content, int delayMs) {
        synchronized (ANSWERS) {
            ANSWERS.add(new Answer(status, content, delayMs));
        }
    }

    private static String draftJson(String name) throws IOException {
        var columns = List.of(Map.of("name", "Backlog", "statusCategory", "TODO"),
                Map.of("name", "Done", "statusCategory", "DONE"));
        return JSON.writeValueAsString(Map.of("plannable", true, "sourceDescriptionSummary", "A summary",
                "boardName", name, "columns", columns,
                "tasks", List.of(Map.of("columnIndex", 0, "title", "First task", "description", "Do it"))));
    }

    private static String breakdownJson() throws IOException {
        var subtasks = List.of("First", "Second", "Third").stream()
                .map(title -> Map.of("title", title + " step", "description", "Do it", "checklist", List.of("Check")))
                .toList();
        return JSON.writeValueAsString(Map.of("subtasks", subtasks));
    }

    private static void completion(HttpExchange exchange) throws IOException {
        try (exchange) {
            PROVIDER_CALLS.incrementAndGet();
            PROVIDER_AUTHORIZATION.add(exchange.getRequestHeaders().getFirst("Authorization"));
            PROMPTS.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            Answer answer;
            synchronized (ANSWERS) {
                answer = ANSWERS.pollFirst();
            }
            if (answer == null) answer = new Answer(500, "", 0);
            duringCall.run();
            if (answer.status() == STALLED_BODY) {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, 1000);
                exchange.getResponseBody().write("{\"id\":".getBytes(StandardCharsets.UTF_8));
                exchange.getResponseBody().flush();
                pause(answer.delayMs());
                return;
            }
            pause(answer.delayMs());
            if (answer.status() != 200) {
                respond(exchange, answer.status(), Map.of("error", Map.of("message", "stub failure")));
                return;
            }
            respond(exchange, 200, Map.of("id", "stub", "object", "chat.completion", "created", 1,
                    "model", "stub-model",
                    "choices", List.of(Map.of("index", 0, "finish_reason", "stop",
                            "message", Map.of("role", "assistant", "content", answer.content()))),
                    "usage", Map.of("prompt_tokens", 1, "completion_tokens", 1, "total_tokens", 2)));
        }
    }

    private static void authDecision(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getRequestHeaders();
            String path = exchange.getRequestURI().getRawPath();
            String caller = headers.getFirst(RequestSignature.CALLER);
            var received = new MockHttpServletRequest("GET", path);
            headers.forEach((name, values) -> values.forEach(value -> received.addHeader(name, value)));
            if (!RequestSignature.verify(KEY, caller, received)) {
                respond(exchange, 403, Map.of("code", "FORGED_INTERNAL_CALLER"));
                return;
            }
            if (!AUTH_UP.get()) {
                respond(exchange, 503, Map.of("code", "AUTH_DEPENDENCY_UNAVAILABLE"));
                return;
            }
            UUID actor = UUID.fromString(headers.getFirst("Authorization").substring("Bearer ".length()));
            if (REVOKED.contains(actor)) {
                respond(exchange, 401, Map.of("code", "SESSION_REVOKED"));
                return;
            }
            String expires = Instant.now().plusSeconds(3).toString();
            if (path.startsWith("/internal/auth/workspaces/")) {
                if (actor.equals(OUTSIDER) || REMOVED.contains(actor)
                        || !WORKSPACE.toString().equals(path.split("/")[4])) {
                    respond(exchange, 403, Map.of("code", "FORBIDDEN"));
                    return;
                }
                respond(exchange, 200, Map.of("actorUserId", actor, "expiresAt", expires, "role", "MEMBER"));
            } else {
                respond(exchange, 200, Map.of("id", actor, "actorUserId", actor, "expiresAt", expires));
            }
        }
    }

    private static HttpServer server(com.sun.net.httpserver.HttpHandler handler) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", handler);
        server.start();
        return server;
    }

    private static String url(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void respond(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static void pause(int millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
