package io.devflow.split;

import io.devflow.split.contract.auth.AuthDecisionRequest;
import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.auth.CredentialKind;
import io.devflow.split.contract.auth.InternalAuthDecisionService;
import io.devflow.split.contract.auth.InternalCallerOperation;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import io.devflow.split.contract.board.BoardActionOutcome;
import io.devflow.split.contract.route.RouteTransport;
import io.devflow.split.contract.route.ServiceOwner;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.ToIntFunction;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public final class SplitRuntimeEndpoints {
    private static final Duration PROXY_BUDGET = Duration.ofMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS);
    private static final String AUTH_ME_PATH = "/api/v1/auth/me";
    private static final String AUTH_UNAVAILABLE = AuthDecisionResponse.CODE_DEPENDENCY_UNAVAILABLE;
    private static final String HEADER_INTERNAL_CALLER = "X-Split-Caller";
    private static final String HEADER_INTERNAL_TS = "X-Split-Ts";
    private static final String HEADER_INTERNAL_SIG = "X-Split-Sig";
    private static final List<String> REQUEST_HEADERS = List.of(HttpHeaders.AUTHORIZATION,
            HttpHeaders.CONTENT_TYPE, HttpHeaders.ACCEPT, SplitAuthHeaders.HEADER_CORRELATION_ID, "X-Correlation-Id");
    private static final List<String> RESPONSE_HEADERS = List.of(HttpHeaders.CONTENT_TYPE,
            HttpHeaders.CACHE_CONTROL, HttpHeaders.LOCATION, HttpHeaders.WWW_AUTHENTICATE, HttpHeaders.RETRY_AFTER,
            HttpHeaders.SET_COOKIE, SplitAuthHeaders.HEADER_CORRELATION_ID, "X-Correlation-Id");

    private final String owner;
    private final InternalAuthDecisionService auth;
    private final BoardReader board;
    private final BoardWriter boardWriter;
    private final GatewayRealtime realtime;
    private final URI authUrl;
    private final URI boardUrl;
    private final byte[] internalHmacKey;
    private final HttpClient proxyClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(SplitAuthHeaders.INTERNAL_CONNECT_TIMEOUT_MS))
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    public SplitRuntimeEndpoints(String owner, InternalAuthDecisionService auth, BoardReader board,
                                 GatewayRealtime realtime, String authUrl, String boardUrl) {
        this(owner, auth, board, null, realtime, authUrl, boardUrl);
    }

    public SplitRuntimeEndpoints(String owner, InternalAuthDecisionService auth, BoardReader board,
                                 BoardWriter boardWriter, GatewayRealtime realtime, String authUrl, String boardUrl) {
        this.owner = owner == null ? "" : owner;
        this.auth = auth;
        this.board = board;
        this.boardWriter = boardWriter;
        this.realtime = realtime;
        this.authUrl = URI.create(authUrl);
        this.boardUrl = URI.create(boardUrl);
        this.internalHmacKey = loadInternalHmacKey();
    }

    @GetMapping("/api/v1/ai/health")
    public ResponseEntity<?> aiHealth(HttpServletRequest request) {
        if (owner.isEmpty()) {
            return forwardToOwner(ServiceOwner.AI, "/api/v1/ai/health", request);
        }
        return ResponseEntity.ok(Map.of("status", "UP", "service", "ai"));
    }

    @GetMapping("/api/v1/auth/providers")
    public ResponseEntity<?> authProviders() {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(
                Map.of("githubEnabled", true, "restrictedPrebindingOnly", true, "registrationOpen", false));
    }

    @GetMapping(AUTH_ME_PATH)
    public ResponseEntity<?> authMe(HttpServletRequest request) {
        return authenticate(request, null);
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/settings")
    public ResponseEntity<?> workspaceSettings(@PathVariable UUID workspaceId, HttpServletRequest request) {
        return authenticate(request, workspaceId);
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/boards")
    public ResponseEntity<?> workspaceBoards(@PathVariable UUID workspaceId, HttpServletRequest request) {
        if (board == null) {
            return problem(503, "BOARD_DEPENDENCY_UNAVAILABLE");
        }
        ResponseEntity<?> denied = verifyBoardWorkspaceAccess(workspaceId, request);
        if (denied != null) {
            return denied;
        }
        Optional<List<BoardItem>> boards = board.list(workspaceId);
        return boards.isPresent()
                ? ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(boards.get())
                : problem(503, "BOARD_DEPENDENCY_UNAVAILABLE");
    }

    @PostMapping("/api/v1/columns/{columnId}/tasks")
    public ResponseEntity<?> createTask(
            @PathVariable UUID columnId,
            @RequestBody CreateTaskPayload body,
            HttpServletRequest request) {
        if (boardWriter == null) {
            return problem(503, "BOARD_DEPENDENCY_UNAVAILABLE");
        }
        if (body == null || body.workspaceId() == null || body.boardId() == null
                || body.title() == null || body.title().isBlank()) {
            return problem(400, "VALIDATION_FAILED");
        }
        ResponseEntity<?> denied = verifyBoardWorkspaceAccess(body.workspaceId(), request);
        if (denied != null) {
            return denied;
        }
        UUID verifiedActorId = extractVerifiedActorId(body.workspaceId(), request);
        List<UUID> assignees = body.assigneeIds() == null ? List.of() : body.assigneeIds();
        BoardActionOutcome outcome = boardWriter.createTask(
                body.workspaceId(), body.boardId(), columnId, body.title().trim(), assignees, verifiedActorId);
        if (!outcome.succeeded()) {
            return problem(outcome.httpStatus(), outcome.problemCode() == null ? "BOARD_ERROR" : outcome.problemCode());
        }
        return ResponseEntity.status(201)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(Map.of("id", outcome.resourceId(), "version", outcome.version()));
    }

    @PatchMapping("/api/v1/tasks/{taskId}/move")
    public ResponseEntity<?> moveTask(
            @PathVariable UUID taskId,
            @RequestBody MoveTaskPayload body,
            HttpServletRequest request) {
        if (boardWriter == null) {
            return problem(503, "BOARD_DEPENDENCY_UNAVAILABLE");
        }
        if (body == null || body.workspaceId() == null || body.targetColumnId() == null || body.expectedVersion() < 1) {
            return problem(400, "VALIDATION_FAILED");
        }
        ResponseEntity<?> denied = verifyBoardWorkspaceAccess(body.workspaceId(), request);
        if (denied != null) {
            return denied;
        }
        BoardActionOutcome outcome = boardWriter.moveTask(
                body.workspaceId(), taskId, body.targetColumnId(), body.expectedVersion());
        if (!outcome.succeeded()) {
            return problem(outcome.httpStatus(), outcome.problemCode() == null ? "BOARD_ERROR" : outcome.problemCode());
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(Map.of("id", outcome.resourceId(), "version", outcome.version()));
    }

    @GetMapping("/ws")
    public void websocket(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (realtime == null) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        String correlation = correlationId(request);
        realtime.upgrade(request, response, authorization ->
                readFromAuth("gateway", AUTH_ME_PATH, authorization, correlation).getStatusCode().value());
    }

    public ResponseEntity<?> forwardToOwner(ServiceOwner target, String path, HttpServletRequest incoming) {
        // Gateway pre-verifies JWT session before forwarding any request to Board (P1 #1)
        if (owner.isEmpty() && target == ServiceOwner.BOARD) {
            String authz = bearerHeader(incoming);
            if (authz == null || !authz.regionMatches(true, 0, "Bearer ", 0, 7)
                    || authz.substring(7).isBlank() || authz.substring(7).strip().startsWith("dfp_")) {
                return problem(401, AuthDecisionResponse.CODE_UNAUTHORIZED);
            }
            ResponseEntity<?> precheck = readFromAuth("gateway", AUTH_ME_PATH, authz, correlationId(incoming));
            if (precheck.getStatusCode().value() != 200) {
                return precheck.getStatusCode().is4xxClientError()
                        ? precheck : problem(503, AUTH_UNAVAILABLE);
            }
        }

        URI origin = switch (target) {
            case AUTH -> authUrl;
            case BOARD -> boardUrl;
            case AI -> URI.create("http://ai:8080");
            default -> throw new IllegalArgumentException("Unsupported proxy owner");
        };
        String query = incoming.getQueryString();
        String pathAndQuery = path + (query == null ? "" : "?" + query);
        try {
            var request = newUpstream(origin, pathAndQuery);
            for (String name : REQUEST_HEADERS) {
                var values = incoming.getHeaders(name);
                while (values.hasMoreElements()) {
                    request.header(name, values.nextElement());
                }
            }
            signInternalCaller(request, owner.isEmpty() ? "gateway" : owner, incoming.getMethod(), path);
            var stream = incoming.getInputStream();
            var body = incoming.getContentLengthLong() > 0 || incoming.getHeader("Transfer-Encoding") != null
                    ? HttpRequest.BodyPublishers.ofInputStream(() -> stream) : HttpRequest.BodyPublishers.noBody();
            return send(request.method(incoming.getMethod(), body).build());
        } catch (IllegalArgumentException | IOException malformed) {
            return problem(400, "INVALID_PROXY_REQUEST");
        }
    }

    private ResponseEntity<?> verifyBoardWorkspaceAccess(UUID workspaceId, HttpServletRequest request) {
        if (internalHmacKey != null && !verifyInternalCallerSignature(request, "gateway")) {
            return problem(403, "FORGED_INTERNAL_CALLER");
        }
        String path = "/api/v1/workspaces/" + workspaceId + "/settings";
        ResponseEntity<?> decision = readFromAuth("board", path, bearerHeader(request), correlationId(request));
        if (decision.getStatusCode().value() != 200) {
            return decision.getStatusCode().is4xxClientError()
                    ? decision : problem(503, AUTH_UNAVAILABLE);
        }
        return null;
    }

    private ResponseEntity<?> authenticate(HttpServletRequest request, UUID workspaceId) {
        if (auth == null) {
            return problem(503, AUTH_UNAVAILABLE);
        }
        String verifiedCaller = resolveVerifiedCaller(request, workspaceId != null ? "board" : "gateway");
        if (verifiedCaller == null) {
            return problem(403, "FORGED_INTERNAL_CALLER");
        }
        String authorization = bearerHeader(request);
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)
                || authorization.substring(7).isBlank()) {
            return problem(401, AuthDecisionResponse.CODE_UNAUTHORIZED);
        }

        Instant now = Instant.now();
        boolean workspaceCheck = workspaceId != null;
        AuthDecisionResponse decision = auth.evaluate(new AuthDecisionRequest(
                verifiedCaller,
                workspaceCheck ? InternalCallerOperation.AUTH_CHECK_WORKSPACE_MEMBERSHIP
                        : InternalCallerOperation.AUTH_VERIFY_SESSION,
                RouteTransport.REST, CredentialKind.ACCESS_JWT, authorization.substring(7).strip(), workspaceId,
                correlationId(request), UUID.randomUUID(), now, now.plus(PROXY_BUDGET), false));
        if (!decision.isAllowedAndFresh(Instant.now())) {
            return decision.httpStatus() == 200
                    ? problem(401, AuthDecisionResponse.CODE_UNAUTHORIZED)
                    : problem(decision.httpStatus(), decision.problemCode());
        }
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(workspaceCheck
                ? Map.of("id", decision.workspaceId(), "actorUserId", decision.actorUserId())
                : Map.of("id", decision.actorUserId()));
    }

    private ResponseEntity<?> readFromAuth(String caller, String path, String authorization, String correlation) {
        if (authorization == null) {
            return problem(401, AuthDecisionResponse.CODE_UNAUTHORIZED);
        }
        try {
            var builder = newUpstream(authUrl, path)
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .header(SplitAuthHeaders.HEADER_CORRELATION_ID, correlation);
            signInternalCaller(builder, caller, "GET", path);
            return send(builder.GET().build());
        } catch (IllegalArgumentException malformed) {
            return problem(401, AuthDecisionResponse.CODE_UNAUTHORIZED);
        }
    }

    private void signInternalCaller(HttpRequest.Builder builder, String caller, String method, String path) {
        if (internalHmacKey == null) {
            return;
        }
        String ts = Long.toString(Instant.now().getEpochSecond());
        String sig = hmac(internalHmacKey, caller + "|" + method + "|" + path + "|" + ts);
        builder.header(HEADER_INTERNAL_CALLER, caller)
                .header(HEADER_INTERNAL_TS, ts)
                .header(HEADER_INTERNAL_SIG, sig);
    }

    private String resolveVerifiedCaller(HttpServletRequest request, String fallbackCaller) {
        if (internalHmacKey == null) {
            return fallbackCaller;
        }
        String caller = request.getHeader(HEADER_INTERNAL_CALLER);
        if (caller == null || caller.isBlank()) {
            return null;
        }
        return verifyInternalCallerSignature(request, caller) ? caller : null;
    }

    private boolean verifyInternalCallerSignature(HttpServletRequest request, String expectedCaller) {
        if (internalHmacKey == null) {
            return true;
        }
        String caller = request.getHeader(HEADER_INTERNAL_CALLER);
        String tsRaw = request.getHeader(HEADER_INTERNAL_TS);
        String sig = request.getHeader(HEADER_INTERNAL_SIG);
        if (caller == null || !caller.equals(expectedCaller) || tsRaw == null || sig == null) {
            return false;
        }
        try {
            long ts = Long.parseLong(tsRaw);
            long now = Instant.now().getEpochSecond();
            if (Math.abs(now - ts) > 60) {
                return false;
            }
            String expected = hmac(internalHmacKey, caller + "|" + request.getMethod() + "|" + request.getRequestURI() + "|" + tsRaw);
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), sig.getBytes(StandardCharsets.UTF_8));
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static byte[] loadInternalHmacKey() {
        String path = System.getenv("SPLIT_INTERNAL_SECRET_FILE");
        if (path == null || path.isBlank()) {
            return null;
        }
        try {
            String raw = Files.readString(Path.of(path)).strip();
            return raw.isEmpty() ? null : raw.getBytes(StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot read SPLIT_INTERNAL_SECRET_FILE: " + path, ex);
        }
    }

    private static String hmac(byte[] key, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("HMAC signing failed", ex);
        }
    }

    private HttpRequest.Builder newUpstream(URI origin, String pathAndQuery) {
        return HttpRequest.newBuilder(URI.create(origin.toString() + pathAndQuery)).timeout(PROXY_BUDGET);
    }

    private ResponseEntity<?> send(HttpRequest request) {
        var exchange = proxyClient.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        try {
            var upstream = exchange.get(PROXY_BUDGET.toMillis(), TimeUnit.MILLISECONDS);
            var downstream = ResponseEntity.status(upstream.statusCode());
            for (String name : RESPONSE_HEADERS) {
                upstream.headers().allValues(name).forEach(value -> downstream.header(name, value));
            }
            return downstream.body(upstream.body());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            exchange.cancel(true);
        } catch (TimeoutException timedOut) {
            exchange.cancel(true);
        } catch (ExecutionException unavailable) {
            return problem(503, "UPSTREAM_UNAVAILABLE");
        }
        return problem(503, "UPSTREAM_UNAVAILABLE");
    }

    private static String bearerHeader(HttpServletRequest request) {
        var values = request.getHeaders(HttpHeaders.AUTHORIZATION);
        if (!values.hasMoreElements()) {
            return null;
        }
        String authorization = values.nextElement();
        return values.hasMoreElements() ? null : authorization;
    }

    private static String correlationId(HttpServletRequest request) {
        String correlation = request.getHeader(SplitAuthHeaders.HEADER_CORRELATION_ID);
        if (correlation == null || correlation.isBlank()) {
            correlation = request.getHeader("X-Correlation-Id");
        }
        return correlation == null || correlation.isBlank() ? UUID.randomUUID().toString() : correlation;
    }

    private static ResponseEntity<Map<String, Object>> problem(int status, String code) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(Map.of("type", "about:blank", "status", status, "code", code));
    }

    private UUID extractVerifiedActorId(UUID workspaceId, HttpServletRequest request) {
        String path = "/api/v1/workspaces/" + workspaceId + "/settings";
        ResponseEntity<?> decision = readFromAuth("board", path, bearerHeader(request), correlationId(request));
        if (decision.getStatusCode().value() == 200 && decision.getBody() instanceof byte[] bytes) {
            try {
                String raw = new com.fasterxml.jackson.databind.ObjectMapper()
                        .readTree(bytes).path("actorUserId").asText(null);
                return raw == null ? null : UUID.fromString(raw);
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    public record CreateTaskPayload(UUID workspaceId, UUID boardId, String title, List<UUID> assigneeIds) {}

    public record MoveTaskPayload(UUID workspaceId, UUID targetColumnId, long expectedVersion) {}

    @FunctionalInterface
    public interface BoardReader {
        Optional<List<BoardItem>> list(UUID workspaceId);
    }

    public interface BoardWriter {
        BoardActionOutcome createTask(
                UUID workspaceId, UUID boardId, UUID columnId, String title, List<UUID> assigneeIds, UUID verifiedActorId);

        BoardActionOutcome moveTask(UUID workspaceId, UUID taskId, UUID targetColumnId, long expectedVersion);
    }

    public record BoardItem(UUID id, UUID workspaceId, String name, String description,
                            boolean archived, Instant createdAt, Instant updatedAt) {}

    public interface GatewayRealtime {
        boolean acceptsOrigin(boolean present, String origin);

        void upgrade(HttpServletRequest request, HttpServletResponse response,
                     ToIntFunction<String> verifySession) throws IOException;
    }
}
