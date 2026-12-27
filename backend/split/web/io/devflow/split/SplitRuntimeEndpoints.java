package io.devflow.split;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.split.contract.auth.AuthDecisionRequest;
import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.auth.CredentialKind;
import io.devflow.split.contract.auth.InternalAuthDecisionService;
import io.devflow.split.contract.auth.InternalCallerOperation;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import io.devflow.split.contract.board.BoardActionOutcome;
import io.devflow.split.contract.route.RouteTransport;
import io.devflow.split.contract.route.ServiceOwner;
import io.devflow.split.route.RestrictedRouteEnforcementFilter;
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
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public final class SplitRuntimeEndpoints implements RestrictedRouteEnforcementFilter.OwnerProxy {
    private static final Duration PROXY_BUDGET = Duration.ofMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS);
    /** GitHub calls, password hashing and recovery codes do not fit the budget of an internal read. */
    private static final Duration SLOW_BUDGET = Duration.ofSeconds(10);
    static final String AUTH_SESSION_PATH = "/internal/auth/session";
    static final String AUTH_WORKSPACES_PATH = "/internal/auth/me/workspaces";
    private static final String WEBHOOK_PATH = "/api/v1/gitci/webhook/github";
    private static final String FORGED_CALLER = "FORGED_INTERNAL_CALLER";
    private static final String AUTH_UNAVAILABLE = AuthDecisionResponse.CODE_DEPENDENCY_UNAVAILABLE;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String HEADER_INTERNAL_CALLER = "X-Split-Caller";
    private static final String HEADER_INTERNAL_TS = "X-Split-Ts";
    private static final String HEADER_INTERNAL_SIG = "X-Split-Sig";
    private static final String HEADER_INTERNAL_DEADLINE = "X-Split-Deadline";
    private static final String HEADER_INTERNAL_CLIENT_IP = "X-Split-Client-Ip";
    /** Time the owner leaves for its answer to reach the gateway before the gateway gives up. */
    private static final Duration ANSWER_MARGIN = Duration.ofMillis(100);
    private static final List<String> REQUEST_HEADERS = List.of(HttpHeaders.AUTHORIZATION,
            HttpHeaders.CONTENT_TYPE, HttpHeaders.ACCEPT, SplitAuthHeaders.HEADER_CORRELATION_ID, "X-Correlation-Id",
            HttpHeaders.IF_MATCH, "Idempotency-Key");
    /** Browser session cookies and client details belong to Auth only. */
    private static final List<String> AUTH_REQUEST_HEADERS = List.of(
            HttpHeaders.COOKIE, HttpHeaders.USER_AGENT, HttpHeaders.ORIGIN);
    private static final List<String> RESPONSE_HEADERS = List.of(HttpHeaders.CONTENT_TYPE,
            HttpHeaders.CACHE_CONTROL, HttpHeaders.ETAG, HttpHeaders.LOCATION, HttpHeaders.WWW_AUTHENTICATE, HttpHeaders.RETRY_AFTER,
            HttpHeaders.SET_COOKIE, "Referrer-Policy", SplitAuthHeaders.HEADER_CORRELATION_ID, "X-Correlation-Id");

    private final String owner;
    private final InternalAuthDecisionService auth;
    private final MembershipReads memberships;
    private final BoardReader board;
    private final BoardWriter boardWriter;
    private final GatewayRealtime realtime;
    private final URI authUrl;
    private final URI boardUrl;
    private final URI notificationUrl;
    private final URI gitciUrl;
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
        this(owner, auth, null, board, boardWriter, realtime, authUrl, boardUrl, "http://notification:8080",
                "http://gitci:8080",
                loadInternalHmacKey());
    }

    SplitRuntimeEndpoints(String owner, InternalAuthDecisionService auth, MembershipReads memberships, BoardReader board,
                          BoardWriter boardWriter, GatewayRealtime realtime, String authUrl, String boardUrl,
                          String notificationUrl, String gitciUrl, byte[] internalHmacKey) {
        this.owner = owner == null ? "" : owner;
        this.auth = auth;
        this.memberships = memberships;
        this.board = board;
        this.boardWriter = boardWriter;
        this.realtime = realtime;
        this.authUrl = URI.create(authUrl);
        this.boardUrl = URI.create(boardUrl);
        this.notificationUrl = URI.create(notificationUrl);
        this.gitciUrl = URI.create(gitciUrl);
        this.internalHmacKey = internalHmacKey;
    }

    @GetMapping("/api/v1/ai/health")
    public ResponseEntity<?> aiHealth(HttpServletRequest request) {
        if (owner.isEmpty()) {
            return forward(ServiceOwner.AI, "/api/v1/ai/health", request);
        }
        return ResponseEntity.ok(Map.of("status", "UP", "service", "ai"));
    }

    ResponseEntity<?> authProviders() {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(
                Map.of("githubEnabled", true, "restrictedPrebindingOnly", true, "registrationOpen", false));
    }

    ResponseEntity<?> authMe(HttpServletRequest request) {
        return evaluate(request, null, InternalCallerOperation.AUTH_VERIFY_SESSION,
                decision -> ResponseEntity.ok(Map.of("id", decision.actorUserId())));
    }

    /** Private answer to another service or the gateway. Never reachable through the gateway. */
    ResponseEntity<?> decide(HttpServletRequest request, UUID workspaceId) {
        return evaluatePrivately(request, workspaceId, workspaceId == null
                ? InternalCallerOperation.AUTH_VERIFY_SESSION : InternalCallerOperation.AUTH_CHECK_WRITE_ACCESS,
                decision -> {
                    var body = answer(decision);
                    if (workspaceId != null && memberships != null) {
                        var role = memberships.role(decision.actorUserId(), workspaceId);
                        if (role.isEmpty()) {
                            return problem(403, AuthDecisionResponse.CODE_FORBIDDEN);
                        }
                        body.put("role", role.get());
                    }
                    return ResponseEntity.ok(body);
                });
    }

    ResponseEntity<?> listActorWorkspaces(HttpServletRequest request) {
        return evaluatePrivately(request, null, InternalCallerOperation.AUTH_LIST_WORKSPACES_FOR_USER, decision -> {
            var body = answer(decision);
            body.put("workspaces", memberships.workspaces(decision.actorUserId()));
            return ResponseEntity.ok(body);
        });
    }

    /** The actor must belong to the workspace, so an outsider cannot probe its members. */
    ResponseEntity<?> checkMembership(HttpServletRequest request, UUID workspaceId, List<UUID> userIds) {
        if (!"board".equals(resolveVerifiedCaller(request, "gateway"))) {
            return problem(403, FORGED_CALLER);
        }
        return evaluatePrivately(request, workspaceId, InternalCallerOperation.AUTH_CHECK_WRITE_ACCESS, decision -> {
            var members = memberships.members(workspaceId, userIds);
            var answers = new LinkedHashMap<String, Boolean>();
            userIds.forEach(id -> answers.put(id.toString(), members.contains(id)));
            var body = answer(decision);
            body.put("members", answers);
            return ResponseEntity.ok(body);
        });
    }

    private ResponseEntity<?> evaluatePrivately(HttpServletRequest request, UUID workspaceId,
            InternalCallerOperation operation, Function<AuthDecisionResponse, ResponseEntity<?>> answer) {
        if (internalHmacKey == null) {
            return problem(403, FORGED_CALLER);
        }
        return evaluate(request, workspaceId, operation, decision -> {
            try {
                return answer.apply(decision);
            } catch (RuntimeException unavailable) {
                return problem(503, AUTH_UNAVAILABLE);
            }
        });
    }

    private static Map<String, Object> answer(AuthDecisionResponse decision) {
        var body = new LinkedHashMap<String, Object>();
        body.put("actorUserId", decision.actorUserId());
        body.put("expiresAt", decision.expiresAt().toString());
        return body;
    }

    ResponseEntity<?> workspaceBoards(UUID workspaceId, HttpServletRequest request) {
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

    ResponseEntity<?> createTask(
            UUID columnId,
            CreateTaskPayload body,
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

    ResponseEntity<?> moveTask(
            UUID taskId,
            MoveTaskPayload body,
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
                readFromAuth("gateway", AUTH_SESSION_PATH, authorization, correlation).getStatusCode().value());
    }

    @Override
    public ResponseEntity<?> forward(ServiceOwner target, String path, HttpServletRequest incoming) {
        // One budget covers the precheck, the call and the owner's own work.
        Instant deadline = Instant.now().plus(budget(target, incoming.getMethod(), path));
        if (owner.isEmpty() && (target == ServiceOwner.BOARD || target == ServiceOwner.NOTIFICATION
                || target == ServiceOwner.GITCI)) {
            String authz = accessJwtHeader(incoming);
            if (authz == null) {
                return problem(401, AuthDecisionResponse.CODE_UNAUTHORIZED);
            }
            if (target != ServiceOwner.BOARD && internalHmacKey == null) {
                return problem(503, AUTH_UNAVAILABLE);
            }
            ResponseEntity<?> precheck = readFromAuth("gateway", AUTH_SESSION_PATH, authz, correlationId(incoming),
                    min(PROXY_BUDGET, remaining(deadline)));
            if (precheck.getStatusCode().value() != 200) {
                return precheck.getStatusCode().is4xxClientError()
                        ? precheck : problem(503, AUTH_UNAVAILABLE);
            }
        }

        URI origin = switch (target) {
            case AUTH -> authUrl;
            case BOARD -> boardUrl;
            case AI -> URI.create("http://ai:8080");
            case NOTIFICATION -> notificationUrl;
            case GITCI -> gitciUrl;
        };
        String query = incoming.getQueryString();
        String pathAndQuery = path + (query == null ? "" : "?" + query);
        try {
            var request = newUpstream(origin, pathAndQuery);
            copyHeaders(REQUEST_HEADERS, incoming, request);
            if (target == ServiceOwner.AUTH) {
                copyHeaders(AUTH_REQUEST_HEADERS, incoming, request);
            }
            Duration budget = remaining(deadline);
            if (budget.compareTo(ANSWER_MARGIN) <= 0) {
                return problem(503, "UPSTREAM_UNAVAILABLE");
            }
            signInternalCaller(request, owner.isEmpty() ? "gateway" : owner, incoming.getMethod(), path,
                    deadline.minus(ANSWER_MARGIN), incoming.getRemoteAddr());
            var stream = incoming.getInputStream();
            var body = incoming.getContentLengthLong() > 0 || incoming.getHeader("Transfer-Encoding") != null
                    ? HttpRequest.BodyPublishers.ofInputStream(() -> stream) : HttpRequest.BodyPublishers.noBody();
            return send(request.method(incoming.getMethod(), body).timeout(budget).build(), budget);
        } catch (IllegalArgumentException | IOException malformed) {
            return problem(400, "INVALID_PROXY_REQUEST");
        }
    }

    /** The public webhook stays closed until its signed edge path is verified (T-085 8.6). */
    @Override
    public boolean forwards(ServiceOwner target, String path) {
        return target != ServiceOwner.AI && !WEBHOOK_PATH.equals(path);
    }

    private static Duration budget(ServiceOwner target, String method, String path) {
        boolean write = !"GET".equals(method);
        return target == ServiceOwner.AUTH && (write || path.startsWith("/api/v1/auth/oauth/"))
                || target == ServiceOwner.GITCI && write ? SLOW_BUDGET : PROXY_BUDGET;
    }

    private static void copyHeaders(List<String> names, HttpServletRequest from, HttpRequest.Builder to) {
        for (String name : names) {
            var values = from.getHeaders(name);
            while (values.hasMoreElements()) {
                to.header(name, values.nextElement());
            }
        }
    }

    private ResponseEntity<?> verifyBoardWorkspaceAccess(UUID workspaceId, HttpServletRequest request) {
        if (internalHmacKey != null && !verifyInternalCallerSignature(request, "gateway")) {
            return problem(403, FORGED_CALLER);
        }
        String path = accessPath(workspaceId);
        ResponseEntity<?> decision = readFromAuth("board", path, bearerHeader(request), correlationId(request));
        if (decision.getStatusCode().value() != 200) {
            return decision.getStatusCode().is4xxClientError()
                    ? decision : problem(503, AUTH_UNAVAILABLE);
        }
        return null;
    }

    static String accessPath(UUID workspaceId) {
        return "/internal/auth/workspaces/" + workspaceId + "/access";
    }

    private ResponseEntity<?> evaluate(HttpServletRequest request, UUID workspaceId, InternalCallerOperation operation,
                                       Function<AuthDecisionResponse, ResponseEntity<?>> answer) {
        if (auth == null) {
            return problem(503, AUTH_UNAVAILABLE);
        }
        String caller = resolveVerifiedCaller(request, "gateway");
        if (caller == null) {
            return problem(403, FORGED_CALLER);
        }
        String authorization = accessJwtHeader(request);
        if (authorization == null) {
            return problem(401, AuthDecisionResponse.CODE_UNAUTHORIZED);
        }
        Instant now = Instant.now();
        UUID assertionId = UUID.randomUUID();
        AuthDecisionResponse decision = auth.evaluate(new AuthDecisionRequest(caller, operation,
                RouteTransport.REST, CredentialKind.ACCESS_JWT, authorization.substring(7).strip(), workspaceId,
                correlationId(request), assertionId, now, now.plus(PROXY_BUDGET), false));
        if (decision == null) {
            return problem(503, AUTH_UNAVAILABLE);
        }
        if (!decision.isAllowedAndFresh(Instant.now())) {
            return decision.httpStatus() == 200
                    ? problem(401, AuthDecisionResponse.CODE_UNAUTHORIZED)
                    : problem(decision.httpStatus(), decision.problemCode());
        }
        if (!caller.equals(decision.boundCallerService()) || !assertionId.equals(decision.boundAssertionId())
                || !Objects.equals(workspaceId, decision.workspaceId())) {
            return problem(503, AUTH_UNAVAILABLE);
        }
        var response = answer.apply(decision);
        return ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders())
                .headers(headers -> headers.setCacheControl("no-store")).body(response.getBody());
    }

    private ResponseEntity<?> readFromAuth(String caller, String path, String authorization, String correlation) {
        return readFromAuth(caller, path, authorization, correlation, PROXY_BUDGET);
    }

    private ResponseEntity<?> readFromAuth(String caller, String path, String authorization, String correlation,
                                           Duration budget) {
        if (authorization == null) {
            return problem(401, AuthDecisionResponse.CODE_UNAUTHORIZED);
        }
        if (budget.isNegative() || budget.isZero()) {
            return problem(503, AUTH_UNAVAILABLE);
        }
        try {
            var builder = newUpstream(authUrl, path).timeout(budget)
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .header(SplitAuthHeaders.HEADER_CORRELATION_ID, correlation);
            signInternalCaller(builder, caller, "GET", path, null, null);
            return send(builder.GET().build(), budget);
        } catch (IllegalArgumentException malformed) {
            return problem(401, AuthDecisionResponse.CODE_UNAUTHORIZED);
        }
    }

    /**
     * Proves that the gateway sent this request and that its deadline is open. Public routes such as sign-in
     * stop here. {@code expiresAt} is the earlier of both deadlines.
     */
    OwnerDecision verifyGateway(HttpServletRequest request, Instant deadline) {
        if (internalHmacKey == null || !verifyInternalCallerSignature(request, "gateway")) {
            return OwnerDecision.denied(403, FORGED_CALLER);
        }
        Instant callerDeadline;
        try {
            callerDeadline = Instant.parse(String.valueOf(singleHeader(request, HEADER_INTERNAL_DEADLINE)));
        } catch (java.time.DateTimeException missing) {
            return OwnerDecision.denied(403, FORGED_CALLER);
        }
        Instant earliest = callerDeadline.isBefore(deadline) ? callerDeadline : deadline;
        return Instant.now().isBefore(earliest) ? new OwnerDecision(null, earliest, null, 200, null)
                : OwnerDecision.unavailable();
    }

    /** {@link #verifyGateway} plus a live check of the caller's session with Auth. */
    OwnerDecision verifySession(HttpServletRequest request, Instant deadline) {
        OwnerDecision gateway = verifyGateway(request, deadline);
        return gateway.status() == 200
                ? readDecision(request, AUTH_SESSION_PATH, gateway.expiresAt()) : gateway;
    }

    /** Fresh membership decision for one workspace. Call it before opening a transaction. */
    OwnerDecision checkWorkspaceAccess(HttpServletRequest request, UUID workspaceId, Instant deadline) {
        return readDecision(request, accessPath(workspaceId), deadline);
    }

    /** The client address the gateway saw. Trust it only after {@link #verifyGateway}. */
    static String clientAddress(HttpServletRequest request) {
        return singleHeader(request, HEADER_INTERNAL_CLIENT_IP);
    }

    /** Workspaces of the current session's user, for reads that span them. */
    OwnerWorkspaces listWorkspaces(HttpServletRequest request, Instant deadline) {
        var answer = readAuth(request, AUTH_WORKSPACES_PATH, deadline);
        var items = new ArrayList<MembershipReads.WorkspaceItem>();
        if (answer.decision().status() == 200) {
            try {
                if (!answer.body().path("workspaces").isArray()) {
                    return new OwnerWorkspaces(OwnerDecision.unavailable(), List.of());
                }
                for (JsonNode item : answer.body().path("workspaces")) {
                    items.add(new MembershipReads.WorkspaceItem(
                            UUID.fromString(item.path("id").asText()), item.path("name").asText()));
                }
            } catch (IllegalArgumentException malformed) {
                return new OwnerWorkspaces(OwnerDecision.unavailable(), List.of());
            }
        }
        return new OwnerWorkspaces(answer.decision(), List.copyOf(items));
    }

    /** Which of up to 100 users are active members. Every requested user must be answered. */
    OwnerMembers checkMembers(HttpServletRequest request, UUID workspaceId, List<UUID> userIds, Instant deadline) {
        var ids = userIds.stream().distinct().toList();
        if (ids.isEmpty() || ids.size() > SplitAuthHeaders.MAX_BATCH_IDS) {
            throw new IllegalArgumentException("Ask for 1 to " + SplitAuthHeaders.MAX_BATCH_IDS + " users");
        }
        var answer = readAuth(request, "/internal/auth/workspaces/" + workspaceId + "/members/"
                + ids.stream().map(UUID::toString).collect(Collectors.joining(",")), deadline);
        if (answer.decision().status() != 200) {
            return new OwnerMembers(answer.decision(), Map.of());
        }
        var answers = answer.body().path("members");
        var members = new HashMap<UUID, Boolean>();
        ids.stream().filter(id -> answers.path(id.toString()).isBoolean())
                .forEach(id -> members.put(id, answers.path(id.toString()).booleanValue()));
        return members.size() == ids.size() && answers.size() == ids.size()
                ? new OwnerMembers(answer.decision(), Map.copyOf(members))
                : new OwnerMembers(OwnerDecision.unavailable(), Map.of());
    }

    private OwnerDecision readDecision(HttpServletRequest request, String path, Instant deadline) {
        return readAuth(request, path, deadline).decision();
    }

    private AuthAnswer readAuth(HttpServletRequest request, String path, Instant deadline) {
        String authorization = accessJwtHeader(request);
        if (authorization == null) {
            return AuthAnswer.of(OwnerDecision.denied(401, AuthDecisionResponse.CODE_UNAUTHORIZED));
        }
        Duration budget = Duration.between(Instant.now(), deadline);
        if (budget.isNegative() || budget.isZero()) {
            return AuthAnswer.of(OwnerDecision.unavailable());
        }
        ResponseEntity<?> response = readFromAuth(owner, path, authorization, correlationId(request),
                min(PROXY_BUDGET, budget));
        int status = response.getStatusCode().value();
        if (response.getBody() instanceof byte[] bytes) {
            try {
                JsonNode body = JSON.readTree(bytes);
                if (body == null || !body.isObject()) {
                    return AuthAnswer.of(OwnerDecision.unavailable());
                }
                if (status == 401 || status == 403) {
                    return AuthAnswer.of(OwnerDecision.denied(status, body.path("code").asText(status == 401
                            ? AuthDecisionResponse.CODE_UNAUTHORIZED : AuthDecisionResponse.CODE_FORBIDDEN)));
                }
                if (status == 200) {
                    var actor = UUID.fromString(body.path("actorUserId").asText());
                    var expires = Instant.parse(body.path("expiresAt").asText());
                    if (Instant.now().isBefore(expires) && Instant.now().isBefore(deadline)) {
                        return new AuthAnswer(new OwnerDecision(actor, expires.isBefore(deadline) ? expires : deadline,
                                body.path("role").asText(null), 200, null), body);
                    }
                }
            } catch (IOException | IllegalArgumentException | java.time.DateTimeException malformed) {
                return AuthAnswer.of(OwnerDecision.unavailable());
            }
        }
        return AuthAnswer.of(OwnerDecision.unavailable());
    }

    private record AuthAnswer(OwnerDecision decision, JsonNode body) {
        static AuthAnswer of(OwnerDecision decision) {
            return new AuthAnswer(decision, null);
        }
    }

    record OwnerWorkspaces(OwnerDecision decision, List<MembershipReads.WorkspaceItem> items) {
    }

    record OwnerMembers(OwnerDecision decision, Map<UUID, Boolean> members) {
    }

    /** {@code role} is set only by a workspace check. */
    record OwnerDecision(UUID actorUserId, Instant expiresAt, String role, int status, String code) {
        static OwnerDecision denied(int status, String code) {
            return new OwnerDecision(null, null, null, status, code);
        }

        static OwnerDecision unavailable() {
            return denied(503, AUTH_UNAVAILABLE);
        }
    }

    private static Duration remaining(Instant deadline) {
        return Duration.between(Instant.now(), deadline);
    }

    private static Duration min(Duration first, Duration second) {
        return first.compareTo(second) < 0 ? first : second;
    }

    private void signInternalCaller(HttpRequest.Builder builder, String caller, String method, String path,
                                    Instant deadline, String clientAddress) {
        if (internalHmacKey == null) {
            return;
        }
        String ts = Long.toString(Instant.now().getEpochSecond());
        String signed = caller + "|" + method + "|" + path + "|" + ts;
        if (deadline != null) {
            signed += "|" + deadline;
            builder.header(HEADER_INTERNAL_DEADLINE, deadline.toString());
        }
        if (clientAddress != null) {
            signed += "|" + clientAddress;
            builder.header(HEADER_INTERNAL_CLIENT_IP, clientAddress);
        }
        String sig = hmac(internalHmacKey, signed);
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
        String caller = singleHeader(request, HEADER_INTERNAL_CALLER);
        String tsRaw = singleHeader(request, HEADER_INTERNAL_TS);
        String sig = singleHeader(request, HEADER_INTERNAL_SIG);
        if (caller == null || !caller.equals(expectedCaller) || tsRaw == null || sig == null) {
            return false;
        }
        try {
            long ts = Long.parseLong(tsRaw);
            long now = Instant.now().getEpochSecond();
            if (ts < now - 60 || ts > now + 60) {
                return false;
            }
            String signed = caller + "|" + request.getMethod() + "|" + request.getRequestURI() + "|" + tsRaw;
            if (request.getHeader(HEADER_INTERNAL_DEADLINE) != null) {
                signed += "|" + singleHeader(request, HEADER_INTERNAL_DEADLINE);
            }
            if (request.getHeader(HEADER_INTERNAL_CLIENT_IP) != null) {
                signed += "|" + singleHeader(request, HEADER_INTERNAL_CLIENT_IP);
            }
            String expected = hmac(internalHmacKey, signed);
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), sig.getBytes(StandardCharsets.UTF_8));
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    static byte[] loadInternalHmacKey() {
        return loadInternalHmacKey(System.getenv("SPLIT_INTERNAL_SECRET_FILE"));
    }

    static byte[] loadInternalHmacKey(String path) {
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

    static String hmac(byte[] key, String message) {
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

    private ResponseEntity<?> send(HttpRequest request, Duration budget) {
        var exchange = proxyClient.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        try {
            var upstream = exchange.get(budget.toMillis(), TimeUnit.MILLISECONDS);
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
        return singleHeader(request, HttpHeaders.AUTHORIZATION);
    }

    private static String singleHeader(HttpServletRequest request, String name) {
        var values = request.getHeaders(name);
        if (!values.hasMoreElements()) {
            return null;
        }
        String authorization = values.nextElement();
        return values.hasMoreElements() ? null : authorization;
    }

    private static String accessJwtHeader(HttpServletRequest request) {
        String authz = bearerHeader(request);
        if (authz == null || !authz.regionMatches(true, 0, "Bearer ", 0, 7)
                || authz.substring(7).isBlank() || authz.substring(7).strip().startsWith("dfp_")) {
            return null;
        }
        return authz;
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
        String path = accessPath(workspaceId);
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
