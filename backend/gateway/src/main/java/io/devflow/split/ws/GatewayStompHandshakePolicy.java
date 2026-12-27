package io.devflow.split.ws;

import io.devflow.split.GatewayPresence;
import io.devflow.split.GatewayRelayReceiver;
import io.devflow.split.SplitRuntimeEndpoints.GatewayRealtime;
import io.devflow.split.SplitRuntimeEndpoints.RealtimeAccess;
import io.devflow.split.SplitRuntimeEndpoints.RealtimeBoard;
import io.devflow.split.SplitRuntimeEndpoints.RealtimeSession;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.devflow.split.contract.auth.CredentialKind;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import io.devflow.split.contract.route.RouteDecision;
import io.devflow.split.contract.route.RouteDecisionReason;
import io.devflow.split.contract.route.RouteTransport;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.websocket.DeploymentException;
import jakarta.websocket.server.ServerContainer;
import jakarta.websocket.server.ServerEndpointConfig;
import java.io.IOException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Gateway WSS handshake Origin policy and transport-credential gate (design.md §5, tasks.md 5.4).
 *
 * <ul>
 *   <li>Handshake accepts absent {@code Origin} (native Expo/mobile clients), rejects {@code null},
 *       empty/blank, and unapproved browser origins with HTTP 403.</li>
 *   <li>STOMP {@code CONNECT} requires an access JWT; missing credentials or PATs ({@code dfp_})
 *       are denied without fallback.</li>
 *   <li>REST rejects PATs; isolated enabled-profile MCP ({@code /sse}, {@code /mcp/**}) requires
 *       a {@code dfp_} PAT alone and rejects JWTs.</li>
 * </ul>
 */
@Component
@Import({GatewayRelayReceiver.class, GatewayPresence.class})
public final class GatewayStompHandshakePolicy implements GatewayRealtime {

    public static final String CODE_ORIGIN_FORBIDDEN = "WS_ORIGIN_DENIED";
    public static final String CODE_STOMP_AUTH_REQUIRED = "STOMP_AUTH_REQUIRED";
    public static final String CODE_MCP_CLOSED = "MCP_ROUTE_CLOSED";

    private final Set<String> approvedOrigins;
    private final boolean mcpEnabled;
    private final StompSessions sessions;

    @Autowired
    GatewayStompHandshakePolicy(Environment environment, StompSessions sessions) {
        this(Arrays.stream(environment.getProperty("DEVFLOW_ALLOWED_ORIGINS",
                "https://app.devflow.local,http://localhost:5173").split(",")).collect(Collectors.toSet()), false, sessions);
    }

    public GatewayStompHandshakePolicy(Environment environment) {
        this(environment, standaloneSessions());
    }

    public GatewayStompHandshakePolicy(Set<String> approvedOrigins, boolean mcpEnabled) {
        this(approvedOrigins, mcpEnabled, standaloneSessions());
    }

    private GatewayStompHandshakePolicy(Set<String> approvedOrigins, boolean mcpEnabled, StompSessions sessions) {
        Objects.requireNonNull(approvedOrigins, "approvedOrigins must not be null");
        this.approvedOrigins = approvedOrigins.stream()
                .filter(o -> o != null && !o.isBlank())
                .map(o -> o.trim().toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
        this.mcpEnabled = mcpEnabled;
        this.sessions = sessions;
    }

    private static StompSessions standaloneSessions() {
        return new StompSessions(new SimpleMeterRegistry(), StompSessions.HEARTBEAT_MILLIS);
    }

    /**
     * Evaluates the HTTP Upgrade handshake {@code Origin} header on {@code /ws}.
     *
     * @param originHeaderPresent whether the HTTP request included an {@code Origin} header at all
     * @param originHeaderValue   raw header value when present
     */
    public HandshakeDecision evaluateHandshakeOrigin(boolean originHeaderPresent, String originHeaderValue) {
        if (!originHeaderPresent) {
            return HandshakeDecision.allow();
        }
        if (originHeaderValue == null) {
            return HandshakeDecision.deny(403, CODE_ORIGIN_FORBIDDEN);
        }
        String trimmed = originHeaderValue.trim();
        if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed)) {
            return HandshakeDecision.deny(403, CODE_ORIGIN_FORBIDDEN);
        }
        if (!approvedOrigins.contains(trimmed.toLowerCase(Locale.ROOT))) {
            return HandshakeDecision.deny(403, CODE_ORIGIN_FORBIDDEN);
        }
        return HandshakeDecision.allow();
    }

    @Override
    public boolean acceptsOrigin(boolean present, String origin) {
        return evaluateHandshakeOrigin(present, origin).allowed();
    }

    /** Compatibility entry point for integrations that verify a JWT but only return its status. */
    @Override
    public void upgrade(HttpServletRequest request, HttpServletResponse response,
                        ToIntFunction<String> verifySession) throws IOException {
        upgrade(request, response, new RealtimeAccess() {
            @Override
            public RealtimeSession verifySession(String authorization, Instant deadline) {
                int status = verifySession.applyAsInt(authorization);
                UUID actor = status == 200 ? StompConnection.verifiedSubject(authorization.substring(7)) : null;
                return new RealtimeSession(status, actor, deadline);
            }

            @Override
            public RealtimeBoard readBoard(String authorization, UUID boardId, Instant deadline) {
                return RealtimeBoard.denied(503);
            }
        });
    }

    @Override
    public void upgrade(HttpServletRequest request, HttpServletResponse response,
                        RealtimeAccess access) throws IOException {
        if (!"websocket".equalsIgnoreCase(request.getHeader("Upgrade"))) {
            response.setStatus(426);
            response.setHeader("Upgrade", "websocket");
            response.setContentType("application/problem+json");
            response.getWriter().write("{\"type\":\"about:blank\",\"status\":426,\"code\":\"WS_UPGRADE_REQUIRED\"}");
            return;
        }
        var container = request.getServletContext().getAttribute(ServerContainer.class.getName());
        if (!(container instanceof ServerContainer server)) {
            response.sendError(503);
            return;
        }
        // The trusted-proxy valve has already replaced this address. Headers are never read here.
        String clientAddress = request.getRemoteAddr();
        var endpoint = ServerEndpointConfig.Builder.create(StompConnection.class, "/ws")
                .subprotocols(List.of("v12.stomp"))
                .configurator(new ServerEndpointConfig.Configurator() {
                    @Override
                    public boolean checkOrigin(String origin) {
                        return acceptsOrigin(origin != null, origin);
                    }

                    @Override
                    public <T> T getEndpointInstance(Class<T> endpointClass) {
                        return endpointClass.cast(new StompConnection(GatewayStompHandshakePolicy.this, sessions,
                                access, clientAddress));
                    }
                }).build();
        try {
            server.upgradeHttpToWebSocket(request, response, endpoint, Map.of());
        } catch (DeploymentException failure) {
            if (!response.isCommitted()) {
                response.sendError(503);
            }
        }
    }

    /**
     * Selects and enforces credential-to-transport isolation BEFORE inspecting token signatures:
     * REST and STOMP require {@link CredentialKind#ACCESS_JWT} (rejecting {@code dfp_} PATs and
     * missing credentials); MCP requires {@link CredentialKind#PERSONAL_ACCESS_TOKEN} (rejecting
     * JWTs) and stays closed unless {@code mcpEnabled} is true.
     */
    public TransportCredentialDecision evaluateTransportCredential(
            RouteTransport transport,
            String rawPath,
            String rawAuthorizationHeader
    ) {
        Objects.requireNonNull(transport, "transport must not be null");

        if (transport == RouteTransport.MCP) {
            if (!mcpEnabled || !isMcpPath(rawPath)) {
                return TransportCredentialDecision.deny(
                        404, CODE_MCP_CLOSED, RouteDecisionReason.DENIED_OPTIONAL_CLOSED);
            }
        }

        String token = extractBearerToken(rawAuthorizationHeader);
        if (token == null || token.isBlank()) {
            String code = transport == RouteTransport.STOMP
                    ? CODE_STOMP_AUTH_REQUIRED
                    : "AUTH_CREDENTIALS_REQUIRED";
            return TransportCredentialDecision.deny(
                    401, code, RouteDecisionReason.DENIED_WRONG_TRANSPORT_CREDENTIAL);
        }

        boolean isPat = token.startsWith(SplitAuthHeaders.PAT_PREFIX);
        return switch (transport) {
            case REST, STOMP -> isPat
                    ? TransportCredentialDecision.deny(
                            401,
                            RouteDecision.CODE_CREDENTIAL_TRANSPORT_MISMATCH,
                            RouteDecisionReason.DENIED_WRONG_TRANSPORT_CREDENTIAL)
                    : TransportCredentialDecision.allow(CredentialKind.ACCESS_JWT);
            case MCP -> isPat
                    ? TransportCredentialDecision.allow(CredentialKind.PERSONAL_ACCESS_TOKEN)
                    : TransportCredentialDecision.deny(
                            401,
                            RouteDecision.CODE_CREDENTIAL_TRANSPORT_MISMATCH,
                            RouteDecisionReason.DENIED_WRONG_TRANSPORT_CREDENTIAL);
            case WEBHOOK, INTERNAL -> TransportCredentialDecision.deny(
                    403,
                    RouteDecision.CODE_CREDENTIAL_TRANSPORT_MISMATCH,
                    RouteDecisionReason.DENIED_WRONG_TRANSPORT_CREDENTIAL);
        };
    }

    private static boolean isMcpPath(String rawPath) {
        if (rawPath == null) {
            return false;
        }
        return "/sse".equals(rawPath) || rawPath.startsWith("/sse/") || rawPath.startsWith("/mcp/");
    }

    private static String extractBearerToken(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        String trimmed = header.trim();
        if (trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return trimmed.substring(7).trim();
        }
        return null;
    }

    public record HandshakeDecision(boolean allowed, int httpStatus, String problemCode) {
        public static HandshakeDecision allow() {
            return new HandshakeDecision(true, 101, null);
        }

        public static HandshakeDecision deny(int status, String code) {
            return new HandshakeDecision(false, status, code);
        }
    }

    public record TransportCredentialDecision(
            boolean allowed,
            int httpStatus,
            String problemCode,
            RouteDecisionReason reason,
            CredentialKind expectedCredentialKind
    ) {
        public static TransportCredentialDecision allow(CredentialKind kind) {
            return new TransportCredentialDecision(true, 200, null, RouteDecisionReason.ALLOWED_REQUIRED, kind);
        }

        public static TransportCredentialDecision deny(int status, String code, RouteDecisionReason reason) {
            return new TransportCredentialDecision(false, status, code, reason, null);
        }
    }
}
