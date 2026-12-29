package io.devflow.split;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import io.devflow.split.contract.route.McpRoutes;
import io.devflow.split.route.RestrictedRouteEnforcementFilter;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.springframework.boot.web.context.WebServerGracefulShutdownLifecycle;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

/**
 * MCP at the gateway: Auth checks the personal access token of every request, and AI gets a signed identity in its
 * place. The token is dropped after that check; an open stream is checked again by the token's ID.
 *
 * <p>A stream holds no server thread, only a virtual one that copies from AI to the client. AI sends a heartbeat every
 * few seconds, so a client that went away fails the next write and a silent AI is noticed as well.
 */
final class GatewayMcp implements RestrictedRouteEnforcementFilter.McpTransport, SmartLifecycle {
    static final String SCOPE = "mcp";
    private static final Pattern BEARER = Pattern.compile("Bearer (dfp_[0-9a-f]{12}[A-Za-z0-9_-]{43})");
    private static final String SESSION_PARAMETER = "sessionId=";
    private static final String AUTH_CHECK = "/internal/auth/mcp-token";
    private static final Duration AUTH_BUDGET = Duration.ofMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS);
    private static final Duration OPEN_BUDGET = Duration.ofSeconds(5);
    /** Time AI leaves for its answer to arrive here. */
    private static final Duration ANSWER_MARGIN = Duration.ofMillis(200);
    private static final int MAX_MESSAGE_BYTES = 64 * 1024;
    private static final int CHUNK_BYTES = 8 * 1024;
    private static final int CHECKS_AT_ONCE = 32;
    private static final String BUSY = "{\"message\":\"Too many open MCP sessions, retry later\"}";
    private static final String SESSION_MISSING = "{\"message\":\"Session ID missing in message endpoint\"}";
    private static final String SESSION_NOT_FOUND = "{\"message\":\"Session not found\"}";
    private static final String INVALID_MESSAGE = "{\"message\":\"Invalid message format\"}";

    private final URI authUrl;
    private final URI aiUrl;
    private final byte[] key;
    private final ScopedReads reads;
    private final ObjectMapper mapper;
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofMillis(SplitAuthHeaders.INTERNAL_CONNECT_TIMEOUT_MS)).build();

    private final int maxStreamsPerUser;
    private final int maxMessagesPerUser;
    private final Duration messageBudget;
    private final Duration recheck;
    private final Duration authGrace;
    private final Duration silence;
    private final Semaphore room;
    private final Semaphore messageRoom;
    private final Semaphore checkRoom = new Semaphore(CHECKS_AT_ONCE);

    private final Set<Stream> streams = ConcurrentHashMap.newKeySet();
    /** Guarded by itself. The oldest stream of a user comes first. */
    private final Map<UUID, Deque<Stream>> streamsByUser = new HashMap<>();
    private final Map<UUID, Integer> messagesByUser = new ConcurrentHashMap<>();
    private final Set<Token> checking = ConcurrentHashMap.newKeySet();
    private final Counter refused;
    private final Counter messages;
    private volatile ScheduledExecutorService clock;
    private volatile ExecutorService checks;
    private volatile boolean running;

    GatewayMcp(Environment env, ObjectMapper mapper, MeterRegistry meters) {
        this.mapper = mapper;
        authUrl = URI.create(env.getProperty("devflow.split.auth-url", "http://auth:8080"));
        aiUrl = URI.create(env.getProperty("devflow.split.ai-url", "http://ai:8080"));
        key = SplitRuntimeEndpoints.loadInternalHmacKey(env.getProperty("devflow.split.internal-secret-file",
                System.getenv("SPLIT_INTERNAL_SECRET_FILE")));
        String readsUrl = env.getProperty("devflow.split.auth-reads-url", "http://auth:8083");
        reads = key == null ? null : new ScopedReads("gateway", key, owner -> readsUrl);
        room = new Semaphore(setting(env, "max-streams", 256));
        maxStreamsPerUser = setting(env, "max-streams-per-user", 20);
        messageRoom = new Semaphore(setting(env, "max-messages", 32));
        maxMessagesPerUser = setting(env, "max-messages-per-user", 8);
        messageBudget = setting(env, "message-budget", Duration.ofSeconds(60));
        recheck = setting(env, "recheck", Duration.ofSeconds(5));
        authGrace = setting(env, "auth-grace", Duration.ofSeconds(30));
        silence = setting(env, "silence", Duration.ofSeconds(45));
        Gauge.builder("devflow.split.mcp.streams", streams, Set::size).register(meters);
        refused = meters.counter("devflow.split.mcp.refused");
        messages = meters.counter("devflow.split.mcp.messages");
    }

    private static int setting(Environment env, String name, int standard) {
        return env.getProperty("devflow.split.mcp." + name, Integer.class, standard);
    }

    private static Duration setting(Environment env, String name, Duration standard) {
        return env.getProperty("devflow.split.mcp." + name, Duration.class, standard);
    }

    /** What an open stream remembers of its token. */
    private record Token(UUID id, UUID user) {}

    /** {@code token} is null unless the status is 200. */
    private record Check(Token token, int status, String retryAfter) {
        static Check refused(int status) {
            return new Check(null, status, null);
        }
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var check = check(request);
        if (check.status() != 200) {
            refuse(request, response, check);
        } else if (McpRoutes.STREAM.equals(request.getRequestURI())) {
            open(request, response, check.token());
        } else {
            message(request, response, check.token());
        }
    }

    // --- Sign-in ---

    private Check check(HttpServletRequest request) {
        String authorization = RequestSignature.single(request, HttpHeaders.AUTHORIZATION);
        if (authorization == null || !BEARER.matcher(authorization).matches()) {
            return Check.refused(401);
        }
        if (key == null) {
            return Check.refused(503);
        }
        Instant deadline = Instant.now().plus(AUTH_BUDGET);
        var call = HttpRequest.newBuilder(URI.create(authUrl + AUTH_CHECK)).timeout(AUTH_BUDGET)
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .header(SplitAuthHeaders.HEADER_CORRELATION_ID, UUID.randomUUID().toString());
        sign(call, "GET", AUTH_CHECK, deadline, request, new byte[0]);
        var answer = send(call.GET().build(), HttpResponse.BodyHandlers.ofByteArray(), AUTH_BUDGET);
        if (answer == null || !Instant.now().isBefore(deadline)) {
            return Check.refused(503);
        }
        return switch (answer.statusCode()) {
            case 200 -> accepted(answer.body());
            case 401 -> Check.refused(401);
            case 429 -> new Check(null, 429, answer.headers().firstValue(HttpHeaders.RETRY_AFTER)
                    .filter(seconds -> seconds.matches("[0-9]{1,6}")).orElse("60"));
            default -> Check.refused(503);
        };
    }

    /** Only a complete and current decision counts. */
    private Check accepted(byte[] body) {
        try {
            JsonNode decision = mapper.readTree(body);
            UUID user = RealtimeTarget.exactUuid(decision.path("actorUserId").textValue());
            UUID id = RealtimeTarget.exactUuid(decision.path("tokenId").textValue());
            if (user == null || id == null || !decision.path("scopes").isArray()
                    || !Instant.now().isBefore(Instant.parse(decision.path("expiresAt").asText()))) {
                return Check.refused(503);
            }
            for (JsonNode scope : decision.path("scopes")) {
                if (SCOPE.equals(scope.textValue())) {
                    return new Check(new Token(id, user), 200, null);
                }
            }
            return Check.refused(403);
        } catch (IOException | java.time.DateTimeException malformed) {
            return Check.refused(503);
        }
    }

    // --- The stream ---

    private void open(HttpServletRequest request, HttpServletResponse response, Token token) throws IOException {
        if (!running || !room.tryAcquire()) {
            busy(response);
            return;
        }
        HttpResponse<InputStream> upstream = null;
        boolean started = false;
        try {
            var call = toAi("GET", McpRoutes.STREAM, token, request, Instant.now().plus(OPEN_BUDGET), new byte[0])
                    .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE).GET();
            upstream = send(call.build(), HttpResponse.BodyHandlers.ofInputStream(), OPEN_BUDGET);
            if (upstream == null || upstream.statusCode() != 200) {
                refused.increment();
                problem(request, response, 503, "UPSTREAM_UNAVAILABLE", "MCP is temporarily unavailable. Please retry.",
                        "30");
                return;
            }
            response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE + ";charset=UTF-8");
            response.setHeader("X-Accel-Buffering", "no");
            var async = request.startAsync();
            async.setTimeout(0); // The lifetime is AI's to end, and a dead client fails the next heartbeat.
            var stream = new Stream(token, upstream.body(), async);
            started = true; // From here on the stream gives its place back itself.
            stream.start();
        } finally {
            if (!started) {
                if (upstream != null) {
                    upstream.body().close();
                }
                room.release();
            }
        }
    }

    private final class Stream {
        private final Token token;
        private final InputStream upstream;
        private final AsyncContext async;
        private final AtomicBoolean finished = new AtomicBoolean();
        private volatile long lastByte = System.nanoTime();
        private volatile long lastLive = lastByte;

        Stream(Token token, InputStream upstream, AsyncContext async) {
            this.token = token;
            this.upstream = upstream;
            this.async = async;
        }

        void start() {
            streams.add(this);
            var replaced = new ArrayList<Stream>();
            synchronized (streamsByUser) {
                var own = streamsByUser.computeIfAbsent(token.user(), user -> new ArrayDeque<>());
                while (own.size() >= maxStreamsPerUser) {
                    replaced.add(own.pollFirst());
                }
                own.addLast(this);
            }
            replaced.forEach(Stream::end);
            Thread.ofVirtual().name("mcp-stream").start(this::copy);
            if (!running) {
                end(); // The gateway began to stop in between.
            }
        }

        private void copy() {
            byte[] chunk = new byte[CHUNK_BYTES];
            try {
                var out = async.getResponse().getOutputStream();
                for (int length; (length = upstream.read(chunk)) >= 0; ) {
                    lastByte = System.nanoTime();
                    out.write(chunk, 0, length);
                    out.flush();
                }
            } catch (IOException | RuntimeException ended) {
                // The client went away, AI went away or end() closed the source. All of them end the stream.
            } finally {
                finish();
            }
        }

        /** Stops the copy, which then ends the response. */
        void end() {
            try {
                upstream.close();
            } catch (IOException alreadyClosed) {
                // Nothing is left to stop.
            }
        }

        private void finish() {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            end();
            synchronized (streamsByUser) {
                var own = streamsByUser.get(token.user());
                if (own != null) {
                    own.remove(this);
                    if (own.isEmpty()) {
                        streamsByUser.remove(token.user());
                    }
                }
            }
            try {
                async.complete();
            } catch (IllegalStateException alreadyComplete) {
                // The container was faster.
            }
            room.release();
            streams.remove(this);
        }
    }

    // --- Checking open streams again ---

    private void checkStreams() {
        long now = System.nanoTime();
        var byToken = new HashMap<Token, List<Stream>>();
        for (Stream stream : streams) {
            if (now - stream.lastByte > silence.toNanos() || now - stream.lastLive > authGrace.toNanos()) {
                stream.end();
            } else {
                byToken.computeIfAbsent(stream.token, token -> new ArrayList<>()).add(stream);
            }
        }
        byToken.forEach((token, open) -> {
            if (checking.add(token)) {
                checks.execute(() -> checkAgain(token, open));
            }
        });
    }

    /** A "no" ends the token's streams at once. Without an answer they end when the last "yes" is too old. */
    private void checkAgain(Token token, List<Stream> open) {
        try {
            checkRoom.acquire();
            try {
                long asked = System.nanoTime();
                if ("true".equals(reads.get("auth", "mcp-token/" + token.id() + "/" + token.user()))) {
                    open.forEach(stream -> stream.lastLive = asked);
                } else {
                    open.forEach(Stream::end);
                }
            } finally {
                checkRoom.release();
            }
        } catch (InterruptedException stopping) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException unavailable) {
            // Auth did not answer, so the last "yes" keeps its age.
        } finally {
            checking.remove(token);
        }
    }

    // --- Messages ---

    private void message(HttpServletRequest request, HttpServletResponse response, Token token) throws IOException {
        Instant deadline = Instant.now().plus(messageBudget);
        String session = sessionId(request.getQueryString());
        if (session.isEmpty()) {
            plain(response, 400, SESSION_MISSING);
            return;
        }
        if (RealtimeTarget.exactUuid(session) == null) {
            plain(response, 404, SESSION_NOT_FOUND);
            return;
        }
        if (messagesByUser.merge(token.user(), 1, Integer::sum) > maxMessagesPerUser) {
            leave(token);
            refused.increment();
            problem(request, response, 429, "RATE_LIMIT_EXCEEDED", "Too many MCP calls at once. Please wait for one.", "1");
            return;
        }
        try (var body = RequestSignature.readBody(request, MAX_MESSAGE_BYTES)) {
            if (body.status() != 200) {
                problem(request, response, body.status(), body.code(), "The message was not accepted.", null);
            } else if (!messageRoom.tryAcquire()) {
                busy(response);
            } else {
                try {
                    forward(request, response, token, session, body.bytes(), deadline);
                } finally {
                    messageRoom.release();
                }
            }
        } finally {
            leave(token);
        }
    }

    private void leave(Token token) {
        messagesByUser.computeIfPresent(token.user(), (user, count) -> count == 1 ? null : count - 1);
    }

    /** AI's answer is known by its status alone. Its text could hold parts of the message. */
    private void forward(HttpServletRequest request, HttpServletResponse response, Token token, String session,
            byte[] body, Instant deadline) throws IOException {
        messages.increment();
        String target = McpRoutes.MESSAGE + "?" + SESSION_PARAMETER + session;
        var call = toAi("POST", target, token, request, deadline.minus(ANSWER_MARGIN), body)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        var budget = Duration.between(Instant.now(), deadline);
        var answer = budget.isPositive()
                ? send(call.build(), HttpResponse.BodyHandlers.discarding(), budget) : null;
        switch (answer == null ? 503 : answer.statusCode()) {
            case 200, 202 -> response.setStatus(200);
            case 400 -> plain(response, 400, INVALID_MESSAGE);
            case 404 -> plain(response, 404, SESSION_NOT_FOUND);
            default -> problem(request, response, 503, "UPSTREAM_UNAVAILABLE",
                    "MCP is temporarily unavailable. Please retry.", "5");
        }
    }

    /** Empty when there is none. Two of them are not a session ID. */
    private static String sessionId(String query) {
        var values = new ArrayList<String>();
        for (String parameter : query == null ? new String[0] : query.split("&")) {
            if (parameter.startsWith(SESSION_PARAMETER)) {
                values.add(parameter.substring(SESSION_PARAMETER.length()));
            }
        }
        return values.size() > 1 ? "ambiguous" : values.isEmpty() ? "" : values.getFirst();
    }

    // --- Calls ---

    private HttpRequest.Builder toAi(String method, String target, Token token, HttpServletRequest request,
            Instant deadline, byte[] body) {
        var call = HttpRequest.newBuilder(URI.create(aiUrl + target))
                .header(SplitAuthHeaders.HEADER_CORRELATION_ID, UUID.randomUUID().toString())
                .header(RequestSignature.ACTOR, token.user().toString())
                .header(RequestSignature.TOKEN_ID, token.id().toString())
                .header(RequestSignature.SCOPES, SCOPE);
        if (body.length > 0) {
            call.header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        }
        sign(call, method, target, deadline, request, body);
        return call;
    }

    private void sign(HttpRequest.Builder call, String method, String target, Instant deadline,
            HttpServletRequest request, byte[] body) {
        var headers = call.copy().build().headers();
        RequestSignature.sign(key, "gateway", method, target, deadline, request.getRemoteAddr(), headers::allValues, body)
                .forEach(call::header);
    }

    /** Null when there is no answer in time. */
    private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> body, Duration budget) {
        var exchange = client.sendAsync(request, body);
        try {
            return exchange.get(budget.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException unavailable) {
            // The caller answers 503.
        }
        exchange.cancel(true);
        // An answer that arrives just now must not keep its connection.
        exchange.thenAccept(late -> {
            if (late.body() instanceof InputStream open) {
                try {
                    open.close();
                } catch (IOException alreadyClosed) {
                    // Nothing is left to close.
                }
            }
        });
        return null;
    }

    // --- Refusals ---

    private void refuse(HttpServletRequest request, HttpServletResponse response, Check check) throws IOException {
        refused.increment();
        switch (check.status()) {
            case 401 -> {
                response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"");
                problem(request, response, 401, "INVALID_ACCESS_TOKEN", "Invalid, expired or revoked access token", null);
            }
            case 403 -> problem(request, response, 403, "INSUFFICIENT_SCOPE", "This access token cannot use MCP.", null);
            case 429 -> problem(request, response, 429, "RATE_LIMIT_EXCEEDED", "Too many requests. Please try again later.",
                    check.retryAfter());
            default -> problem(request, response, 503, "AUTHENTICATION_UNAVAILABLE",
                    "Authentication is temporarily unavailable. Please retry.", "30");
        }
    }

    private void busy(HttpServletResponse response) throws IOException {
        refused.increment();
        response.setHeader(HttpHeaders.RETRY_AFTER, "60");
        plain(response, 503, BUSY);
    }

    private static void plain(HttpServletResponse response, int status, String body) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
    }

    private void problem(HttpServletRequest request, HttpServletResponse response, int status, String code,
            String detail, String retryAfter) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        var body = new LinkedHashMap<String, Object>();
        body.put("type", "about:blank");
        body.put("title", HttpStatus.valueOf(status).getReasonPhrase());
        body.put("status", status);
        body.put("detail", detail);
        body.put("instance", request.getRequestURI());
        body.put("code", code);
        if (retryAfter != null) {
            response.setHeader(HttpHeaders.RETRY_AFTER, retryAfter);
            body.put("retryAfterSeconds", Long.parseLong(retryAfter));
        }
        mapper.writeValue(response.getOutputStream(), body);
    }

    // --- Lifecycle ---

    @Override
    public void start() {
        checks = Executors.newVirtualThreadPerTaskExecutor();
        clock = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("mcp-streams").factory());
        clock.scheduleWithFixedDelay(this::checkStreams, recheck.toMillis(), recheck.toMillis(), TimeUnit.MILLISECONDS);
        running = true;
    }

    /** Runs before the web server waits for open requests, which a stream would hold up until the time limit. */
    @Override
    public void stop() {
        running = false;
        clock.shutdownNow();
        checks.shutdownNow();
        streams.forEach(Stream::end);
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!streams.isEmpty() && System.nanoTime() < deadline) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return WebServerGracefulShutdownLifecycle.SMART_LIFECYCLE_PHASE + 1;
    }
}
