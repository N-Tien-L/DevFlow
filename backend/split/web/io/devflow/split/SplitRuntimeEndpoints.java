package io.devflow.split;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.split.contract.auth.AuthDecisionRequest;
import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.auth.CredentialKind;
import io.devflow.split.contract.auth.InternalAuthDecisionService;
import io.devflow.split.contract.auth.InternalCallerOperation;
import io.devflow.split.contract.auth.SplitAuthHeaders;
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
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public final class SplitRuntimeEndpoints implements RestrictedRouteEnforcementFilter.OwnerProxy {
    private static final Duration PROXY_BUDGET = Duration.ofMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS);
    /** GitHub calls, password hashing and recovery codes do not fit the budget of an internal read. */
    static final String AUDIT_EXPORT_PATH = "/api/v1/audit-logs/export";
    private static final Duration SLOW_BUDGET = Duration.ofSeconds(10);
    /** A model answer takes two provider attempts of 20 s and the access checks; the edge waits 65 s. */
    private static final Duration AI_BUDGET = Duration.ofSeconds(60);
    /** An AI request holds its share of the body memory for up to a minute, and no AI text is longer than 4000 characters. */
    private static final int MAX_AI_BODY_BYTES = 64 * 1024;
    static final String AUTH_SESSION_PATH = "/internal/auth/session";
    static final String AUTH_WORKSPACES_PATH = "/internal/auth/me/workspaces";
    private static final String AI_HEALTH_PATH = "/api/v1/ai/health";
    static final String AI_CHAT_PATH = "/internal/ai/chat/";
    /** Longest chat answer: the checks, two provider attempts of 20 s and up to 4000 characters in small chunks. */
    public static final Duration CHAT_BUDGET = Duration.ofMinutes(2);
    private static final String WEBHOOK_PATH = "/api/v1/gitci/webhook/github";
    private static final String FORGED_CALLER = "FORGED_INTERNAL_CALLER";
    private static final String AUTH_UNAVAILABLE = AuthDecisionResponse.CODE_DEPENDENCY_UNAVAILABLE;
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Time the owner leaves for its answer to reach the gateway before the gateway gives up. */
    private static final Duration ANSWER_MARGIN = Duration.ofMillis(100);
    private static final List<String> REQUEST_HEADERS = List.of(HttpHeaders.AUTHORIZATION,
            HttpHeaders.CONTENT_TYPE, HttpHeaders.ACCEPT, SplitAuthHeaders.HEADER_CORRELATION_ID, "X-Correlation-Id",
            HttpHeaders.IF_MATCH, "Idempotency-Key");
    /** GitHub has no session. GitCI needs only these, and trusts nothing but the signature over the body. */
    private static final List<String> WEBHOOK_REQUEST_HEADERS = List.of(HttpHeaders.CONTENT_TYPE,
            "X-GitHub-Event", "X-GitHub-Delivery", "X-Hub-Signature-256");
    /** Stays below the edge's 8 s for this path and the 10 s that GitHub waits. */
    private static final Duration WEBHOOK_BUDGET = Duration.ofSeconds(7);
    /** Anonymous bodies may fill only a part of the memory that signed-in requests share. */
    private static final Semaphore WEBHOOK_ROOM = new Semaphore(16);
    /** Browser session cookies and client details belong to Auth only. */
    private static final List<String> AUTH_REQUEST_HEADERS = List.of(
            HttpHeaders.COOKIE, HttpHeaders.USER_AGENT, HttpHeaders.ORIGIN);
    private static final List<String> RESPONSE_HEADERS = List.of(HttpHeaders.CONTENT_TYPE,
            HttpHeaders.CACHE_CONTROL, HttpHeaders.ETAG, HttpHeaders.LOCATION, HttpHeaders.WWW_AUTHENTICATE, HttpHeaders.RETRY_AFTER,
            "Referrer-Policy", SplitAuthHeaders.HEADER_CORRELATION_ID, "X-Correlation-Id");

    private final String owner;
    private final InternalAuthDecisionService auth;
    private final MembershipReads memberships;
    private final GatewayRealtime realtime;
    private final URI authUrl;
    private final URI boardUrl;
    private final URI notificationUrl;
    private final URI gitciUrl;
    private final URI aiUrl;
    private final byte[] internalHmacKey;
    private final HttpClient proxyClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(SplitAuthHeaders.INTERNAL_CONNECT_TIMEOUT_MS))
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    public SplitRuntimeEndpoints(String owner, InternalAuthDecisionService auth, GatewayRealtime realtime,
                                 String authUrl, String boardUrl) {
        this(owner, auth, null, realtime, authUrl, boardUrl, "http://notification:8080",
                "http://gitci:8080",
                loadInternalHmacKey());
    }

    SplitRuntimeEndpoints(String owner, InternalAuthDecisionService auth, MembershipReads memberships,
                          GatewayRealtime realtime, String authUrl, String boardUrl, String notificationUrl, String gitciUrl, byte[] internalHmacKey) {
        this(owner, auth, memberships, realtime, authUrl, boardUrl, notificationUrl, gitciUrl, "http://ai:8080",
                internalHmacKey);
    }

    SplitRuntimeEndpoints(String owner, InternalAuthDecisionService auth, MembershipReads memberships,
                          GatewayRealtime realtime, String authUrl, String boardUrl, String notificationUrl,
                          String gitciUrl, String aiUrl, byte[] internalHmacKey) {
        this.owner = owner == null ? "" : owner;
        this.auth = auth;
        this.memberships = memberships;
        this.realtime = realtime;
        this.authUrl = URI.create(authUrl);
        this.boardUrl = URI.create(boardUrl);
        this.notificationUrl = URI.create(notificationUrl);
        this.gitciUrl = URI.create(gitciUrl);
        this.aiUrl = URI.create(aiUrl);
        this.internalHmacKey = internalHmacKey;
    }

    @GetMapping("/api/v1/ai/health")
    public ResponseEntity<?> aiHealth(HttpServletRequest request) {
        if (owner.isEmpty()) {
            return forward(ServiceOwner.AI, "/api/v1/ai/health", request);
        }
        return ResponseEntity.ok(Map.of("status", "UP", "service", "ai"));
    }

    /** Private answer to another service or the gateway. Never reachable through the gateway. */
    ResponseEntity<?> decide(HttpServletRequest request, UUID workspaceId) {
        return evaluatePrivately(request, workspaceId, workspaceId == null
                ? InternalCallerOperation.AUTH_VERIFY_SESSION : InternalCallerOperation.AUTH_CHECK_WRITE_ACCESS,
                decision -> {
                    var body = answer(decision);
                    if (workspaceId != null) {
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

    ResponseEntity<?> memberNames(HttpServletRequest request, UUID workspaceId, List<UUID> userIds) {
        String caller = resolveVerifiedCaller(request, null);
        if (!"board".equals(caller) && !"ai".equals(caller)) {
            return problem(403, FORGED_CALLER);
        }
        if (userIds.isEmpty() || userIds.size() > SplitAuthHeaders.MAX_BATCH_IDS
                || userIds.stream().anyMatch(Objects::isNull)) {
            return problem(400, "INVALID_MEMBER_IDS");
        }
        return evaluatePrivately(request, workspaceId, InternalCallerOperation.AUTH_FIND_USERS_BATCH, decision -> {
            var names = memberships.memberNames(decision.actorUserId(), workspaceId, userIds);
            if (!decision.isAllowedAndFresh(Instant.now())) return problem(503, AUTH_UNAVAILABLE);
            if (names.isEmpty()) return problem(403, AuthDecisionResponse.CODE_FORBIDDEN);
            var answers = new LinkedHashMap<String, String>();
            userIds.forEach(id -> {
                String name = names.get().get(id);
                // What AI reads goes on to a model, so a name that looks like an address is left out.
                answers.put(id.toString(), "ai".equals(caller) && name != null && name.contains("@") ? null : name);
            });
            var body = answer(decision);
            body.put("names", answers);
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

    @GetMapping("/ws")
    public void websocket(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (realtime == null) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        String correlation = correlationId(request);
        String clientAddress = request.getRemoteAddr();
        realtime.upgrade(request, response, new RealtimeAccess() {
            @Override
            public RealtimeSession verifySession(String authorization, Instant deadline) {
                return readRealtimeSession(authorization, correlation, deadline);
            }

            @Override
            public RealtimeBoard readBoard(String authorization, UUID boardId, Instant deadline) {
                return readRealtimeBoard(authorization, correlation, clientAddress, boardId, deadline);
            }

            @Override
            public CompletableFuture<HttpResponse<Void>> streamChat(String authorization, UUID streamId, byte[] question,
                                                                    Runnable heard) {
                return openChatStream(authorization, correlation, clientAddress, streamId, question, heard);
            }
        });
    }

    private CompletableFuture<HttpResponse<Void>> openChatStream(String authorization, String correlation,
            String clientAddress, UUID streamId, byte[] question, Runnable heard) {
        if (internalHmacKey == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("No key for private calls"));
        }
        String path = AI_CHAT_PATH + streamId;
        try {
            // The timeout covers the answer's headers only. The caller watches the signs of life after them.
            var request = newUpstream(aiUrl, path).timeout(SLOW_BUDGET)
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .header(SplitAuthHeaders.HEADER_CORRELATION_ID, correlation);
            signInternalCaller(request, "gateway", "POST", path, Instant.now().plus(CHAT_BUDGET), clientAddress, question);
            return proxyClient.sendAsync(request.POST(HttpRequest.BodyPublishers.ofByteArray(question)).build(),
                    HttpResponse.BodyHandlers.ofByteArrayConsumer(part -> heard.run()));
        } catch (IllegalArgumentException malformed) {
            return CompletableFuture.failedFuture(malformed);
        }
    }

    private RealtimeSession readRealtimeSession(String authorization, String correlation, Instant deadline) {
        var result = readFromAuth("gateway", AUTH_SESSION_PATH, authorization, correlation, remaining(deadline));
        int status = result.getStatusCode().value();
        if (status == 401 || status == 403) {
            return RealtimeSession.denied(status);
        }
        if (status != 200 || !(result.getBody() instanceof byte[] bytes)) {
            return RealtimeSession.denied(503);
        }
        try {
            var body = JSON.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(bytes);
            if (body != null && body.isObject()) {
                UUID user = RealtimeTarget.exactUuid(body.path("actorUserId").textValue());
                Instant decisionExpiry = Instant.parse(body.path("expiresAt").asText());
                Instant validUntil = decisionExpiry.isBefore(deadline) ? decisionExpiry : deadline;
                if (user != null && Instant.now().isBefore(validUntil)) {
                    return new RealtimeSession(200, user, validUntil);
                }
            }
        } catch (IOException | java.time.DateTimeException malformed) {
            // A 200 without a current, complete decision cannot authorize a socket.
        }
        return RealtimeSession.denied(503);
    }

    private RealtimeBoard readRealtimeBoard(String authorization, String correlation, String clientAddress, UUID boardId,
                                  Instant deadline) {
        String path = "/api/v1/boards/" + boardId;
        Instant ownerDeadline = deadline.minus(ANSWER_MARGIN);
        Duration budget = remaining(ownerDeadline);
        if (internalHmacKey == null || budget.toMillis() <= 0) {
            return RealtimeBoard.denied(503);
        }
        try {
            var request = newUpstream(boardUrl, path).timeout(budget)
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .header(SplitAuthHeaders.HEADER_CORRELATION_ID, correlation);
            signInternalCaller(request, "gateway", "GET", path, ownerDeadline, clientAddress, new byte[0]);
            var answer = send(request.GET().build(), budget, false, false);
            if (!Instant.now().isBefore(ownerDeadline)) {
                return RealtimeBoard.denied(503);
            }
            int status = answer.getStatusCode().value();
            return status == 200 && answer.getBody() instanceof byte[] bytes
                    ? new RealtimeBoard(200, RealtimeTarget.exactUuid(JSON.readTree(bytes).path("workspaceId").textValue()))
                    : RealtimeBoard.denied(status);
        } catch (IOException | IllegalArgumentException malformed) {
            return RealtimeBoard.denied(503);
        }
    }

    @Override
    public ResponseEntity<?> forward(ServiceOwner target, String path, HttpServletRequest incoming) {
        if (!WEBHOOK_PATH.equals(path)) {
            return forward(target, path, incoming, false);
        }
        if (internalHmacKey == null || !WEBHOOK_ROOM.tryAcquire()) {
            return problem(503, "WEBHOOK_UNAVAILABLE");
        }
        try {
            return forward(target, path, incoming, true);
        } finally {
            WEBHOOK_ROOM.release();
        }
    }

    private ResponseEntity<?> forward(ServiceOwner target, String path, HttpServletRequest incoming, boolean webhook) {
        // One budget covers the precheck, the call and the owner's own work.
        Instant deadline = Instant.now().plus(webhook ? WEBHOOK_BUDGET : budget(target, incoming.getMethod(), path));
        if (!webhook && owner.isEmpty() && (target == ServiceOwner.BOARD || target == ServiceOwner.NOTIFICATION
                || target == ServiceOwner.GITCI || target == ServiceOwner.AI && !AI_HEALTH_PATH.equals(path))) {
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
            case AI -> aiUrl;
            case NOTIFICATION -> notificationUrl;
            case GITCI -> gitciUrl;
        };
        String pathAndQuery = RequestSignature.target(path, incoming.getQueryString());
        try (var buffered = target == ServiceOwner.AI
                ? RequestSignature.readBody(incoming, MAX_AI_BODY_BYTES) : RequestSignature.readBody(incoming)) {
            if (buffered.status() != 200) {
                return problem(buffered.status(), buffered.code());
            }
            byte[] body = buffered.bytes();
            var request = newUpstream(origin, pathAndQuery);
            copyHeaders(webhook ? WEBHOOK_REQUEST_HEADERS : REQUEST_HEADERS, incoming, request);
            if (webhook) {
                request.header(SplitAuthHeaders.HEADER_CORRELATION_ID, UUID.randomUUID().toString());
            }
            if (target == ServiceOwner.AUTH) {
                copyHeaders(AUTH_REQUEST_HEADERS, incoming, request);
            }
            Duration budget = remaining(deadline);
            if (budget.compareTo(ANSWER_MARGIN) <= 0) {
                return problem(503, "UPSTREAM_UNAVAILABLE");
            }
            signInternalCaller(request, owner.isEmpty() ? "gateway" : owner, incoming.getMethod(), pathAndQuery,
                    deadline.minus(ANSWER_MARGIN), incoming.getRemoteAddr(), body);
            var publisher = body.length == 0 ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(body);
            // Only Auth owns browser cookies.
            return send(request.method(incoming.getMethod(), publisher).timeout(budget).build(), budget,
                    target == ServiceOwner.AUTH, true);
        } catch (IllegalArgumentException | IOException malformed) {
            return problem(400, "INVALID_PROXY_REQUEST");
        }
    }

    @Override
    public boolean forwards(ServiceOwner target, String path) {
        return true;
    }

    private static Duration budget(ServiceOwner target, String method, String path) {
        boolean write = !"GET".equals(method);
        // A board export renders a whole document; stays under the edge's 15 s proxy timeout.
        if (target == ServiceOwner.BOARD && !write && path.startsWith("/api/v1/boards/") && path.contains("/export/")) {
            return Duration.ofSeconds(12);
        }
        if (target == ServiceOwner.AI && write) {
            return AI_BUDGET;
        }
        // A chat webhook looks up a name of somebody else's, and its test waits for somebody else's server.
        if (target == ServiceOwner.NOTIFICATION && write && path.startsWith("/api/v1/workspaces/")) {
            return SLOW_BUDGET;
        }
        // Up to 10,000 Board rows in signed pages, and Auth's own.
        if (target == ServiceOwner.AUTH && !write && AUDIT_EXPORT_PATH.equals(path)) {
            return SLOW_BUDGET;
        }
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
            signInternalCaller(builder, caller, "GET", path, null, null, new byte[0]);
            return send(builder.GET().build(), budget, false, false);
        } catch (IllegalArgumentException malformed) {
            return problem(401, AuthDecisionResponse.CODE_UNAUTHORIZED);
        }
    }

    /**
     * Proves that the gateway sent this request and that its deadline is open. Public routes such as sign-in
     * stop here. {@code expiresAt} is the earlier of both deadlines.
     */
    OwnerDecision verifyGateway(HttpServletRequest request, Instant deadline) {
        String client = clientAddress(request);
        if (internalHmacKey == null || !verifyInternalCallerSignature(request, "gateway")
                || client == null || client.isBlank()) {
            return OwnerDecision.denied(403, FORGED_CALLER);
        }
        Instant callerDeadline;
        try {
            callerDeadline = Instant.parse(String.valueOf(RequestSignature.single(request, RequestSignature.DEADLINE)));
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
        return RequestSignature.single(request, RequestSignature.CLIENT_ADDRESS);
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
                    String role = item.path("role").asText(null);
                    if (!isKnownWorkspaceRole(role)) {
                        return new OwnerWorkspaces(OwnerDecision.unavailable(), List.of());
                    }
                    items.add(new MembershipReads.WorkspaceItem(
                            UUID.fromString(item.path("id").asText()), item.path("name").asText(), role));
                }
            } catch (IllegalArgumentException malformed) {
                return new OwnerWorkspaces(OwnerDecision.unavailable(), List.of());
            }
        }
        return new OwnerWorkspaces(answer.decision(), List.copyOf(items));
    }

    static boolean isKnownWorkspaceRole(String role) {
        return "OWNER".equals(role) || "ADMIN".equals(role) || "MEMBER".equals(role);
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

    /** Every requested ID must have a string display name or an explicit null for an ineligible user. */
    OwnerMemberNames readMemberNames(HttpServletRequest request, UUID workspaceId, List<UUID> userIds, Instant deadline) {
        if (userIds.isEmpty() || userIds.size() > SplitAuthHeaders.MAX_BATCH_IDS) {
            throw new IllegalArgumentException("Ask for 1 to " + SplitAuthHeaders.MAX_BATCH_IDS + " users");
        }
        var answer = readAuth(request, "/internal/auth/workspaces/" + workspaceId + "/names/"
                + userIds.stream().map(UUID::toString).collect(Collectors.joining(",")), deadline);
        if (answer.decision().status() != 200) {
            return new OwnerMemberNames(answer.decision(), Map.of());
        }
        var answers = answer.body().path("names");
        if (!answers.isObject() || answers.size() != userIds.size()) {
            return new OwnerMemberNames(OwnerDecision.unavailable(), Map.of());
        }
        var names = new HashMap<UUID, String>();
        for (UUID id : userIds) {
            JsonNode value = answers.path(id.toString());
            if (value.isTextual()) {
                names.put(id, value.textValue());
            } else if (!value.isNull()) {
                return new OwnerMemberNames(OwnerDecision.unavailable(), Map.of());
            }
        }
        return new OwnerMemberNames(answer.decision(), Map.copyOf(names));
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

    record OwnerMemberNames(OwnerDecision decision, Map<UUID, String> names) {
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

    private void signInternalCaller(HttpRequest.Builder builder, String caller, String method, String target,
                                    Instant deadline, String clientAddress, byte[] body) {
        if (internalHmacKey != null) {
            var headers = builder.copy().build().headers();
            RequestSignature.sign(internalHmacKey, caller, method, target, deadline, clientAddress,
                    headers::allValues, body).forEach(builder::header);
        }
    }

    private String resolveVerifiedCaller(HttpServletRequest request, String fallbackCaller) {
        if (internalHmacKey == null) {
            return fallbackCaller;
        }
        String caller = request.getHeader(RequestSignature.CALLER);
        if (caller == null || caller.isBlank()) {
            return null;
        }
        return verifyInternalCallerSignature(request, caller) ? caller : null;
    }

    private boolean verifyInternalCallerSignature(HttpServletRequest request, String expectedCaller) {
        return internalHmacKey == null || RequestSignature.verify(internalHmacKey, expectedCaller, request);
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

    private ResponseEntity<?> send(HttpRequest request, Duration budget, boolean cookies, boolean downloads) {
        return send(request, budget, cookies, downloads, HttpResponse.BodyHandlers.ofByteArray());
    }

    private ResponseEntity<?> send(HttpRequest request, Duration budget, boolean cookies, boolean downloads,
                                   HttpResponse.BodyHandler<byte[]> responseBody) {
        var exchange = proxyClient.sendAsync(request, responseBody);
        try {
            var upstream = exchange.get(budget.toMillis(), TimeUnit.MILLISECONDS);
            var downstream = ResponseEntity.status(upstream.statusCode());
            for (String name : RESPONSE_HEADERS) {
                upstream.headers().allValues(name).forEach(value -> downstream.header(name, value));
            }
            if (cookies) {
                upstream.headers().allValues(HttpHeaders.SET_COOKIE)
                        .forEach(value -> downstream.header(HttpHeaders.SET_COOKIE, value));
            }
            if (downloads) {
                String disposition = safeContentDisposition(upstream.headers().allValues(HttpHeaders.CONTENT_DISPOSITION));
                if (disposition != null) downstream.header(HttpHeaders.CONTENT_DISPOSITION, disposition);
                upstream.headers().firstValue("X-Content-Type-Options")
                        .ifPresent(value -> downstream.header("X-Content-Type-Options", value));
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

    private static String safeContentDisposition(List<String> values) {
        if (values.size() != 1) return null;
        String value = values.getFirst();
        if (value.length() > 1024 || value.chars().anyMatch(c -> c < 0x20 || c > 0x7e)) return null;
        try {
            var disposition = ContentDisposition.parse(value);
            if (!disposition.isAttachment() && !disposition.isInline()) return null;
            String filename = disposition.getFilename();
            if (filename == null) return disposition.getType();
            if (filename.isBlank() || ".".equals(filename) || "..".equals(filename)
                    || filename.codePoints().anyMatch(c -> Character.isISOControl(c) || c == '/' || c == '\\')) {
                return null;
            }
            var header = ContentDisposition.builder(disposition.getType());
            return (StandardCharsets.US_ASCII.newEncoder().canEncode(filename)
                    ? header.filename(filename) : header.filename(filename, StandardCharsets.UTF_8)).build().toString();
        } catch (IllegalArgumentException | IndexOutOfBoundsException malformed) {
            // Spring reads past the end of a value with one unclosed quote.
            return null;
        }
    }

    private static String bearerHeader(HttpServletRequest request) {
        return RequestSignature.single(request, HttpHeaders.AUTHORIZATION);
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

    public interface GatewayRealtime {
        boolean acceptsOrigin(boolean present, String origin);

        void upgrade(HttpServletRequest request, HttpServletResponse response,
                     ToIntFunction<String> verifySession) throws IOException;

        default void upgrade(HttpServletRequest request, HttpServletResponse response,
                             RealtimeAccess access) throws IOException {
            upgrade(request, response, authorization -> access.verifySession(authorization,
                    Instant.now().plus(PROXY_BUDGET)).status());
        }
    }

    public interface RealtimeAccess {
        RealtimeSession verifySession(String authorization, Instant deadline);

        RealtimeBoard readBoard(String authorization, UUID boardId, Instant deadline);

        /**
         * Asks AI for one chat answer. The call stays open while AI works and {@code heard} runs at every sign of life.
         * The frames of the answer arrive through the relay under {@code streamId}. Cancel the result to stop AI.
         */
        default CompletableFuture<HttpResponse<Void>> streamChat(String authorization, UUID streamId, byte[] question,
                                                                 Runnable heard) {
            return CompletableFuture.failedFuture(new UnsupportedOperationException());
        }
    }

    /** {@code workspaceId} comes from Board's own answer. It is null when that answer did not name one. */
    public record RealtimeBoard(int status, UUID workspaceId) {
        public static RealtimeBoard denied(int status) {
            return new RealtimeBoard(status, null);
        }
    }

    public record RealtimeSession(int status, UUID userId, Instant validUntil) {
        static RealtimeSession denied(int status) {
            return new RealtimeSession(status, null, null);
        }
    }
}
