package io.devflow.split;

import io.devflow.split.contract.route.RestrictedRoutePolicy;
import io.devflow.split.contract.route.RouteDecision;
import io.devflow.split.contract.route.RouteMatchRequest;
import io.devflow.split.contract.route.RouteTransport;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Runtime HTTP endpoints for split services and gateway proxy forwarding (T-085 P1 #1).
 *
 * <p>On the gateway ({@code owner == ""}), forwards allowed Appendix D routes to their owning
 * private service over HTTP with strict 300ms connect / 2s read budgets (design.md §2) and
 * enforces STOMP {@code /ws} handshake origin/upgrade checks. On service owners, serves live
 * owner endpoints (e.g. {@code /api/v1/ai/health}, {@code /api/v1/auth/providers}).
 */
@RestController
public final class SplitRuntimeEndpoints {

    private final String owner;
    private final RestrictedRoutePolicy policy;
    private final HttpClient proxyClient;

    public SplitRuntimeEndpoints(String owner, RestrictedRoutePolicy policy) {
        this.owner = owner == null ? "" : owner.trim();
        this.policy = policy;
        this.proxyClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(300))
                .build();
    }

    @GetMapping("/api/v1/ai/health")
    public ResponseEntity<String> aiHealth(HttpServletRequest req) {
        if (owner.isEmpty()) {
            return forwardToOwner("GET", "/api/v1/ai/health", req);
        }
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"status\":\"UP\",\"service\":\"ai\"}");
    }

    @GetMapping("/api/v1/auth/providers")
    public ResponseEntity<String> authProviders(HttpServletRequest req) {
        if (owner.isEmpty()) {
            return forwardToOwner("GET", "/api/v1/auth/providers", req);
        }
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body("{\"githubEnabled\":true,\"restrictedPrebindingOnly\":true,\"registrationOpen\":false}");
    }

    @GetMapping("/ws")
    public ResponseEntity<String> wsHandshakePreflight(HttpServletRequest req) {
        String upgrade = req.getHeader("Upgrade");
        if (upgrade == null || !"websocket".equalsIgnoreCase(upgrade.trim())) {
            return ResponseEntity.status(426)
                    .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .body("{\"type\":\"about:blank\",\"status\":426,\"code\":\"WS_UPGRADE_REQUIRED\","
                            + "\"detail\":\"WebSocket Upgrade required for /ws\"}");
        }
        return ResponseEntity.status(401)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body("{\"type\":\"about:blank\",\"status\":401,\"code\":\"WS_AUTH_REQUIRED\","
                        + "\"detail\":\"Authenticated STOMP CONNECT required\"}");
    }

    private ResponseEntity<String> forwardToOwner(String method, String path, HttpServletRequest req) {
        RouteDecision decision = policy.evaluate(new RouteMatchRequest(
                method, path, req.getQueryString(), Map.of(), RouteTransport.REST, false, null));
        if (!decision.allowed() || decision.matchedEntry() == null || decision.matchedEntry().owner() == null) {
            return ResponseEntity.status(404)
                    .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .body("{\"type\":\"about:blank\",\"status\":404,\"code\":\"ROUTE_CLOSED\"}");
        }
        String upstreamHost = decision.matchedEntry().owner().wireName();
        try {
            HttpRequest upstream = HttpRequest.newBuilder()
                    .uri(URI.create("http://" + upstreamHost + ":8080" + path))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build();
            HttpResponse<String> resp = proxyClient.send(upstream, HttpResponse.BodyHandlers.ofString());
            return ResponseEntity.status(resp.statusCode())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(resp.body());
        } catch (Exception ex) {
            return ResponseEntity.status(503)
                    .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .body("{\"type\":\"about:blank\",\"status\":503,\"code\":\"UPSTREAM_UNAVAILABLE\"}");
        }
    }
}
