package io.devflow.split;

import io.devflow.split.contract.auth.AuthDecisionRequest;
import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.auth.CredentialKind;
import io.devflow.split.contract.auth.InternalAuthDecisionService;
import io.devflow.split.contract.auth.InternalCallerOperation;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import io.devflow.split.contract.route.RouteTransport;
import io.devflow.split.contract.route.ServiceOwner;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.ToIntFunction;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public final class SplitRuntimeEndpoints {
    private static final Duration PROXY_BUDGET = Duration.ofMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS);
    private static final String AUTH_ME_PATH = "/api/v1/auth/me";
    private static final String AUTH_UNAVAILABLE = AuthDecisionResponse.CODE_DEPENDENCY_UNAVAILABLE;
    private static final List<String> REQUEST_HEADERS = List.of(HttpHeaders.AUTHORIZATION,
            HttpHeaders.CONTENT_TYPE, HttpHeaders.ACCEPT, SplitAuthHeaders.HEADER_CORRELATION_ID, "X-Correlation-Id");
    private static final List<String> RESPONSE_HEADERS = List.of(HttpHeaders.CONTENT_TYPE,
            HttpHeaders.CACHE_CONTROL, HttpHeaders.LOCATION, HttpHeaders.WWW_AUTHENTICATE, HttpHeaders.RETRY_AFTER,
            HttpHeaders.SET_COOKIE, SplitAuthHeaders.HEADER_CORRELATION_ID, "X-Correlation-Id");

    private final String owner;
    private final InternalAuthDecisionService auth;
    private final BoardReader board;
    private final GatewayRealtime realtime;
    private final URI authUrl;
    private final URI boardUrl;
    private final HttpClient proxyClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(SplitAuthHeaders.INTERNAL_CONNECT_TIMEOUT_MS))
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    public SplitRuntimeEndpoints(String owner, InternalAuthDecisionService auth, BoardReader board,
                                 GatewayRealtime realtime, String authUrl, String boardUrl) {
        this.owner = owner;
        this.auth = auth;
        this.board = board;
        this.realtime = realtime;
        this.authUrl = URI.create(authUrl);
        this.boardUrl = URI.create(boardUrl);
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
        String path = "/api/v1/workspaces/" + workspaceId + "/settings";
        ResponseEntity<?> decision = readFromAuth(path, bearerHeader(request), correlationId(request));
        if (decision.getStatusCode().value() != 200) {
            return decision.getStatusCode().is4xxClientError()
                    ? decision : problem(503, AUTH_UNAVAILABLE);
        }
        Optional<List<BoardItem>> boards = board.list(workspaceId);
        return boards.isPresent()
                ? ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(boards.get())
                : problem(503, "BOARD_DEPENDENCY_UNAVAILABLE");
    }

    @GetMapping("/ws")
    public void websocket(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (realtime == null) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        String correlation = correlationId(request);
        realtime.upgrade(request, response, authorization ->
                readFromAuth(AUTH_ME_PATH, authorization, correlation).getStatusCode().value());
    }

    public ResponseEntity<?> forwardToOwner(ServiceOwner target, String path, HttpServletRequest incoming) {
        URI origin = switch (target) {
            case AUTH -> authUrl;
            case BOARD -> boardUrl;
            case AI -> URI.create("http://ai:8080");
            default -> throw new IllegalArgumentException("Unsupported proxy owner");
        };
        String query = incoming.getQueryString();
        try {
            var request = newUpstream(origin, path + (query == null ? "" : "?" + query));
            for (String name : REQUEST_HEADERS) {
                var values = incoming.getHeaders(name);
                while (values.hasMoreElements()) {
                    request.header(name, values.nextElement());
                }
            }
            var stream = incoming.getInputStream();
            var body = incoming.getContentLengthLong() > 0 || incoming.getHeader("Transfer-Encoding") != null
                    ? HttpRequest.BodyPublishers.ofInputStream(() -> stream) : HttpRequest.BodyPublishers.noBody();
            return send(request.method(incoming.getMethod(), body).build());
        } catch (IllegalArgumentException | IOException malformed) {
            return problem(400, "INVALID_PROXY_REQUEST");
        }
    }

    private ResponseEntity<?> authenticate(HttpServletRequest request, UUID workspaceId) {
        if (auth == null) {
            return problem(503, AUTH_UNAVAILABLE);
        }
        String authorization = bearerHeader(request);
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)
                || authorization.substring(7).isBlank()) {
            return problem(401, AuthDecisionResponse.CODE_UNAUTHORIZED);
        }

        // Caller and operation are selected locally. An HTTP caller cannot supply an actor or a decision.
        Instant now = Instant.now();
        boolean workspaceCheck = workspaceId != null;
        AuthDecisionResponse decision = auth.evaluate(new AuthDecisionRequest(
                workspaceCheck ? "board" : "gateway",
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
                ? Map.of("id", decision.workspaceId()) : Map.of("id", decision.actorUserId()));
    }

    private ResponseEntity<?> readFromAuth(String path, String authorization, String correlation) {
        if (authorization == null) {
            return problem(401, AuthDecisionResponse.CODE_UNAUTHORIZED);
        }
        try {
            return send(newUpstream(authUrl, path).header(HttpHeaders.AUTHORIZATION, authorization)
                    .header(SplitAuthHeaders.HEADER_CORRELATION_ID, correlation).GET().build());
        } catch (IllegalArgumentException malformed) {
            return problem(401, AuthDecisionResponse.CODE_UNAUTHORIZED);
        }
    }

    private HttpRequest.Builder newUpstream(URI origin, String pathAndQuery) {
        return HttpRequest.newBuilder(URI.create(origin.toString() + pathAndQuery)).timeout(PROXY_BUDGET);
    }

    private ResponseEntity<?> send(HttpRequest request) {
        var exchange = proxyClient.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        try {
            // Bound body transfer too. The JDK request timeout alone can end at response headers.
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

    @FunctionalInterface
    public interface BoardReader {
        Optional<List<BoardItem>> list(UUID workspaceId);
    }

    public record BoardItem(UUID id, UUID workspaceId, String name, String description,
                            boolean archived, Instant createdAt, Instant updatedAt) {}

    public interface GatewayRealtime {
        boolean acceptsOrigin(boolean present, String origin);

        void upgrade(HttpServletRequest request, HttpServletResponse response,
                     ToIntFunction<String> verifySession) throws IOException;
    }
}
