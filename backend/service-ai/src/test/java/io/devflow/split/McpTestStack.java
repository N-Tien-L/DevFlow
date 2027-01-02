package io.devflow.split;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;

/** The real gateway proxy and the real AI owner over HTTP, with fake Auth, Board and GitCI and a stub provider. */
final class McpTestStack implements AutoCloseable {
    static final ObjectMapper JSON = new ObjectMapper();
    static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    /** One access token as Auth knows it. */
    static final class Token {
        final UUID id = UUID.randomUUID();
        final UUID user;
        final String raw = "dfp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12)
                + (UUID.randomUUID() + "" + UUID.randomUUID()).replace("-", "").substring(0, 43);
        volatile boolean live = true;
        volatile String scope = "mcp";

        Token(UUID user) {
            this.user = user;
        }
    }

    final byte[] key = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
    final Map<String, Token> tokens = new ConcurrentHashMap<>();
    /** Workspace to its members, in the order of creation. */
    final Map<UUID, List<UUID>> members = java.util.Collections.synchronizedMap(new LinkedHashMap<>());
    final Map<UUID, String> workspaceNames = new ConcurrentHashMap<>();
    final Map<UUID, List<Map<String, Object>>> tasks = new ConcurrentHashMap<>();
    /** What Board says the number of tasks is, when it is more than the list holds. */
    final Map<UUID, Integer> totals = new ConcurrentHashMap<>();
    final Map<UUID, Map<String, Object>> attempts = new ConcurrentHashMap<>();
    /** By pipeline. */
    final Map<UUID, String> evidence = new ConcurrentHashMap<>();
    final Map<UUID, String> names = new ConcurrentHashMap<>();
    final List<String> authCalls = new CopyOnWriteArrayList<>();
    final List<String> reads = new CopyOnWriteArrayList<>();
    final List<String> prompts = new CopyOnWriteArrayList<>();
    final AtomicInteger providerCalls = new AtomicInteger();
    volatile boolean authUp = true;
    /** Auth still answers the gateway, but no question of AI. */
    volatile boolean membershipUp = true;
    volatile boolean boardUp = true;
    volatile boolean gitciUp = true;
    volatile int authDelayMs;
    volatile Integer authStatus;
    volatile String providerAnswer = "";
    /** How many of the next provider calls end with an error that may be tried again. */
    final AtomicInteger providerFailures = new AtomicInteger();
    volatile Runnable duringCall = () -> {};
    volatile Runnable duringTaskGit = () -> {};

    private final Path temp;
    private final HttpServer auth = server();
    private final HttpServer board = server();
    private final HttpServer gitci = server();
    private final HttpServer provider = server();
    private final List<AutoCloseable> closing = new ArrayList<>();
    ServletWebServerApplicationContext ai;
    ServletWebServerApplicationContext gateway;

    McpTestStack(Path temp) throws IOException {
        this.temp = temp;
        Files.write(temp.resolve("split.key"), key);
        Files.writeString(temp.resolve("provider.key"), "stub-provider-key\n");
        auth.createContext("/", this::authDecision);
        ScopedReads.registerHandler(auth, "auth", key, this::authRead);
        ScopedReads.registerHandler(board, "board", key, this::boardRead);
        provider.createContext("/", this::completion);
        ScopedReads.registerHandler(gitci, "gitci", key, this::gitRead);
        for (var server : List.of(auth, board, provider, gitci)) server.start();
    }

    /** {@code options} starting with {@code ai:} or {@code gateway:} go to that process only. */
    McpTestStack start(DataSource data, boolean withProvider, String... options) {
        startAi(data, withProvider, options);
        startGateway(options);
        return this;
    }

    void startAi(DataSource data, boolean withProvider, String... options) {
        var args = new ArrayList<>(List.of(keyOption(), "--devflow.split.auth-url=" + url(auth),
                "--devflow.split.auth-reads-url=" + url(auth), "--devflow.split.board-reads-url=" + url(board),
                "--devflow.split.gitci-reads-url=" + url(gitci),
                "--devflow.split.ai-provider-key-file=" + temp.resolve(withProvider ? "provider.key" : "absent.key"),
                "--devflow.ai.gemini.base-url=" + url(provider), "--devflow.ai.resilience.initial-backoff=10ms"));
        args.addAll(own("ai:", options));
        ai = context("ai", beans -> {
            if (data != null) beans.registerSingleton("aiDataSource", data);
            AiApplication.registerRest(beans);
        }, args);
    }

    void startGateway(String... options) {
        var args = new ArrayList<>(List.of(keyOption(), "--devflow.split.auth-url=" + url(auth),
                "--devflow.split.auth-reads-url=" + url(auth), "--devflow.split.ai-url=" + url(ai)));
        args.addAll(own("gateway:", options));
        gateway = context("", beans -> { }, args);
    }

    private static List<String> own(String prefix, String... options) {
        return Arrays.stream(options).filter(option -> option.startsWith(prefix))
                .map(option -> "--" + option.substring(prefix.length())).toList();
    }

    String keyOption() {
        return "--devflow.split.internal-secret-file=" + temp.resolve("split.key");
    }

    private ServletWebServerApplicationContext context(String owner, Consumer<SingletonBeanRegistry> configure,
            List<String> args) {
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Map.of("devflow.split.owner", owner, "server.port", 0,
                "management.server.port", 0, "spring.main.banner-mode", "off", "server.shutdown", "graceful",
                "spring.lifecycle.timeout-per-shutdown-phase", "15s"));
        app.addInitializers(ctx -> {
            var beans = ctx.getBeanFactory();
            beans.registerSingleton("ready", (BooleanSupplier) () -> true);
            beans.registerSingleton("onShutdown", (Runnable) () -> { });
            beans.registerSingleton("splitMeters", new SimpleMeterRegistry());
            configure.accept(beans);
        });
        var context = (ServletWebServerApplicationContext) app.run(args.toArray(String[]::new));
        closing.add(context);
        return context;
    }

    @Override
    public void close() throws Exception {
        for (var context : closing.reversed()) context.close();
        for (var server : List.of(auth, board, provider, gitci)) server.stop(0);
    }

    // --- Fixtures ---

    Token token(UUID user) {
        var token = new Token(user);
        tokens.put(token.raw, token);
        return token;
    }

    UUID workspace(String name, UUID... users) {
        UUID id = UUID.randomUUID();
        workspaceNames.put(id, name);
        members.put(id, new CopyOnWriteArrayList<>(users));
        tasks.put(id, new CopyOnWriteArrayList<>());
        return id;
    }

    UUID task(UUID workspace, String title, String status, String due, UUID... assignees) {
        UUID id = UUID.randomUUID();
        var task = new LinkedHashMap<String, Object>();
        task.put("id", id);
        task.put("title", title);
        task.put("status", status);
        task.put("dueDate", due);
        task.put("assigneeIds", List.of(assignees));
        tasks.get(workspace).add(task);
        return id;
    }

    double aiMeter(String name, String... tags) {
        var counter = ai.getBean(io.micrometer.core.instrument.MeterRegistry.class).find(name).tags(tags).counter();
        return counter == null ? 0 : counter.count();
    }

    double gauge(ServletWebServerApplicationContext context, String name) {
        var gauge = context.getBean(io.micrometer.core.instrument.MeterRegistry.class).find(name).gauge();
        return gauge == null ? -1 : gauge.value();
    }

    // --- Clients ---

    HttpResponse<String> open(String authorization) throws Exception {
        return open("/sse", authorization);
    }

    /** For refusals only: a stream that opens would never end. */
    HttpResponse<String> open(String path, String authorization) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url(gateway) + path)).timeout(Duration.ofSeconds(8));
        if (authorization != null) request.header("Authorization", authorization);
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> post(String path, String authorization, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url(gateway) + path)).timeout(Duration.ofSeconds(70))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        if (authorization != null) request.header("Authorization", authorization);
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    Client connect(Token token) throws Exception {
        var client = new Client(token);
        client.initialize();
        return client;
    }

    Client stream(Token token) throws Exception {
        return new Client(token);
    }

    record Event(String name, String data) {}

    /** A small MCP client: one stream, messages by POST, answers from the stream. */
    final class Client implements AutoCloseable {
        private static final Event END = new Event("end", null);
        final Token token;
        final String messagePath;
        final HttpResponse<InputStream> response;
        final AtomicInteger heartbeats = new AtomicInteger();
        private final BlockingQueue<Event> events = new LinkedBlockingQueue<>();
        private final AtomicInteger ids = new AtomicInteger(1);
        private volatile boolean ended;
        private volatile boolean failed;

        private Client(Token token) throws Exception {
            this.token = token;
            response = HTTP.sendAsync(HttpRequest.newBuilder(URI.create(url(gateway) + "/sse"))
                            .header("Accept", "text/event-stream").header("Authorization", "Bearer " + token.raw).build(),
                    HttpResponse.BodyHandlers.ofInputStream()).get(5, TimeUnit.SECONDS);
            if (response.statusCode() != 200) {
                throw new IllegalStateException("stream refused with " + response.statusCode());
            }
            Thread.ofVirtual().start(this::read);
            var endpoint = next(Duration.ofSeconds(5));
            if (endpoint == null || !"endpoint".equals(endpoint.name())) {
                throw new IllegalStateException("no endpoint event: " + endpoint);
            }
            messagePath = endpoint.data();
        }

        String sessionId() {
            return messagePath.substring(messagePath.indexOf('=') + 1);
        }

        private void read() {
            try (var lines = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                String name = "message";
                var data = new StringBuilder();
                for (String line; (line = lines.readLine()) != null; ) {
                    if (line.startsWith(":")) heartbeats.incrementAndGet();
                    else if (line.startsWith("event:")) name = line.substring(6).strip();
                    else if (line.startsWith("data:")) data.append(line.substring(5).strip());
                    else if (line.isEmpty() && !data.isEmpty()) {
                        events.add(new Event(name, data.toString()));
                        data.setLength(0);
                        name = "message";
                    }
                }
            } catch (IOException broken) {
                failed = true;
            }
            ended = true;
            events.add(END);
        }

        /** Null when nothing arrives in time. */
        Event next(Duration wait) throws InterruptedException {
            return events.poll(wait.toMillis(), TimeUnit.MILLISECONDS);
        }

        boolean ended() {
            return ended;
        }

        /** Whether the connection broke instead of ending. */
        boolean failed() {
            return failed;
        }

        boolean endsWithin(Duration wait) throws InterruptedException {
            long deadline = System.nanoTime() + wait.toNanos();
            while (!ended && System.nanoTime() < deadline) Thread.sleep(20);
            return ended;
        }

        void initialize() throws Exception {
            request("initialize", Map.of("protocolVersion", "2024-11-05", "capabilities", Map.of(),
                    "clientInfo", Map.of("name", "split-test", "version", "1")));
            var ready = send(Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));
            if (ready.statusCode() != 200) throw new IllegalStateException("initialized: " + ready.statusCode());
        }

        HttpResponse<String> send(Object message) throws Exception {
            return post(token, JSON.writeValueAsString(message));
        }

        HttpResponse<String> post(Token token, String message) throws Exception {
            return McpTestStack.this.post(messagePath, "Bearer " + token.raw, message);
        }

        JsonNode request(String method, Map<String, ?> params) throws Exception {
            int id = ids.getAndIncrement();
            var sent = send(Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params));
            if (sent.statusCode() != 200) {
                throw new IllegalStateException(method + " refused with " + sent.statusCode() + " " + sent.body());
            }
            for (Event event; (event = next(Duration.ofSeconds(10))) != null && event != END; ) {
                var answer = JSON.readTree(event.data());
                if (answer.path("id").asInt(-1) == id) return answer;
            }
            throw new IllegalStateException("no answer to " + method);
        }

        /** The text of the tool result, whether it is an answer or an error. */
        String call(String tool, Map<String, ?> arguments) throws Exception {
            var answer = request("tools/call", Map.of("name", tool, "arguments", arguments));
            return (answer.path("result").path("isError").asBoolean() ? "ERROR " : "")
                    + answer.path("result").path("content").path(0).path("text").asText();
        }

        @Override
        public void close() throws IOException {
            response.body().close();
        }
    }

    // --- Fakes ---

    private void authDecision(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getRequestHeaders();
            String path = exchange.getRequestURI().getRawPath();
            authCalls.add(path);
            var received = new MockHttpServletRequest("GET", path);
            headers.forEach((name, values) -> values.forEach(value -> received.addHeader(name, value)));
            if (!RequestSignature.verify(key, "gateway", received)
                    || headers.getFirst(RequestSignature.CLIENT_ADDRESS) == null) {
                respond(exchange, 403, Map.of("code", "FORGED_INTERNAL_CALLER"));
                return;
            }
            pause(authDelayMs);
            if (!authUp) {
                respond(exchange, 503, Map.of("code", "AUTH_DEPENDENCY_UNAVAILABLE"));
                return;
            }
            if (authStatus != null) {
                exchange.getResponseHeaders().set("Retry-After", "17");
                respond(exchange, authStatus, Map.of("code", "RATE_LIMIT_EXCEEDED"));
                return;
            }
            String bearer = headers.getFirst("Authorization");
            var token = bearer == null ? null : tokens.get(bearer.substring(7));
            if (!"/internal/auth/mcp-token".equals(path) || token == null || !token.live) {
                respond(exchange, 401, Map.of("code", "AUTH_UNAUTHORIZED"));
                return;
            }
            respond(exchange, 200, Map.of("actorUserId", token.user, "tokenId", token.id,
                    "scopes", List.of(token.scope), "expiresAt", Instant.now().plusSeconds(2).toString()));
        }
    }

    private String authRead(String[] path) {
        if (!authUp || !membershipUp && !"gateway".equals(path[2])) throw new IllegalStateException("Auth is down");
        reads.add("auth/" + String.join("/", Arrays.copyOfRange(path, 4, path.length)));
        UUID first = UUID.fromString(path[5]);
        UUID second = UUID.fromString(path[6]);
        return switch (path[4]) {
            case "member" -> Boolean.toString(members.getOrDefault(first, List.of()).contains(second));
            case "mcp-token" -> Boolean.toString(live(first, second));
            case "mcp-workspaces" -> {
                if (!live(first, second)) yield "null";
                var own = new ArrayList<Map<String, Object>>();
                members.forEach((id, users) -> {
                    if (users.contains(second)) own.add(Map.of("id", id, "name", workspaceNames.get(id)));
                });
                yield json(own);
            }
            case "member-names" -> {
                UUID workspace = UUID.fromString(path[7]);
                if (!live(first, second) || !members.getOrDefault(workspace, List.of()).contains(second)) yield "null";
                var found = new LinkedHashMap<String, String>();
                for (String id : path[8].split(",")) found.put(id, names.get(UUID.fromString(id)));
                yield json(found);
            }
            default -> throw new IllegalArgumentException(path[4]);
        };
    }

    private boolean live(UUID token, UUID user) {
        return tokens.values().stream().anyMatch(t -> t.id.equals(token) && t.user.equals(user) && t.live);
    }

    private String boardRead(String[] path) {
        if (!boardUp) throw new IllegalStateException("Board is down");
        reads.add("board/" + String.join("/", Arrays.copyOfRange(path, 4, path.length)));
        var list = tasks.getOrDefault(UUID.fromString(path[5]), List.of());
        var one = path.length < 7 ? null : list.stream()
                .filter(task -> path[6].equals(task.get("id").toString())).findFirst().orElse(null);
        switch (path[4]) {
            case "ai-facts" -> {
                return facts(UUID.fromString(path[5]), list);
            }
            case "ai-task" -> {
                return json(one);
            }
            case "ai-thread" -> {
                return one == null ? "null" : json(Map.of("boardId", UUID.randomUUID(), "title", one.get("title"),
                        "description", one.getOrDefault("description", ""), "status", one.get("status"),
                        "active", true, "total", 1, "comments", List.of(Map.of("id", UUID.randomUUID(), "authorId",
                                UUID.randomUUID(), "content", "CANARY-COMMENT", "createdAt", "2026-12-01T09:00:00Z"))));
            }
            case "ai-checklist-items" -> {
                return one == null ? "[]" : json(one.getOrDefault("checklist", List.of()));
            }
            case "ai-tasks" -> { }
            default -> throw new IllegalArgumentException(path[4]);
        }
        return json(Map.of("total", totals.getOrDefault(UUID.fromString(path[5]), list.size()), "tasks", list));
    }

    /** The same tasks as Board gives them to the project panel. */
    private String facts(UUID workspace, List<Map<String, Object>> list) {
        UUID board = UUID.randomUUID();
        var facts = list.stream().map(task -> {
            var fact = new LinkedHashMap<String, Object>();
            for (String field : List.of("id", "key", "title", "status", "assigneeIds", "dueAt", "priority")) {
                fact.put(field, task.get(field));
            }
            fact.put("boardId", board);
            fact.put("labels", List.of());
            fact.put("blockers", List.of());
            return fact;
        }).toList();
        return json(Map.of("totalTasks", totals.getOrDefault(workspace, list.size()), "boards",
                List.of(Map.of("id", board, "name", "Board")), "sprints", List.of(), "tasks", facts, "changes", List.of()));
    }

    private String gitRead(String[] path) {
        if (!gitciUp) throw new IllegalStateException("GitCI is down");
        reads.add("gitci/" + String.join("/", Arrays.copyOfRange(path, 4, path.length)));
        if ("project-git".equals(path[4])) return json(Map.of("complete", true, "tasks", List.of()));
        if ("task-git".equals(path[4])) {
            duringTaskGit.run();
            return json(Map.of("workspaceId", path[5], "items", List.of(Map.of("taskId", path[6], "commitCount", 1,
                    "prCount", 1, "openPrCount", 1, "primaryPr", Map.of("prNumber", 12, "title", "Mail", "status",
                            "OPEN", "sourceBranch", "feature/mail", "repositoryName", "org/api")))));
        }
        if ("failure-evidence".equals(path[4])) return evidence.getOrDefault(UUID.fromString(path[6]), "null");
        if (!"task-attempt".equals(path[4])) throw new IllegalArgumentException(path[4]);
        var attempt = attempts.get(UUID.fromString(path[6]));
        if (attempt == null || !path[5].equals(attempt.get("workspace").toString())) return "null";
        var answer = new LinkedHashMap<>(attempt);
        answer.remove("workspace");
        return json(answer);
    }

    private void completion(HttpExchange exchange) throws IOException {
        try (exchange) {
            providerCalls.incrementAndGet();
            prompts.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            duringCall.run();
            if (providerFailures.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
                respond(exchange, 500, Map.of("error", Map.of("message", "stub failure")));
                return;
            }
            respond(exchange, 200, Map.of("id", "stub", "object", "chat.completion", "created", 1,
                    "model", "stub-model",
                    "choices", List.of(Map.of("index", 0, "finish_reason", "stop",
                            "message", Map.of("role", "assistant", "content", providerAnswer))),
                    "usage", Map.of("prompt_tokens", 1, "completion_tokens", 1, "total_tokens", 2)));
        }
    }

    static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static HttpServer server() throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 64);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        return server;
    }

    private static String url(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    static String url(ServletWebServerApplicationContext context) {
        return "http://127.0.0.1:" + context.getWebServer().getPort();
    }

    private static void respond(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    static void pause(int millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
