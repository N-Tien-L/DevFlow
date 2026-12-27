package io.devflow.split.ws;

import io.devflow.split.SplitRuntimeEndpoints.GatewayRealtime;
import io.devflow.split.contract.auth.CredentialKind;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import io.devflow.split.contract.route.RouteDecision;
import io.devflow.split.contract.route.RouteDecisionReason;
import io.devflow.split.contract.route.RouteTransport;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.websocket.CloseReason;
import jakarta.websocket.DeploymentException;
import jakarta.websocket.Endpoint;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.Session;
import jakarta.websocket.server.ServerContainer;
import jakarta.websocket.server.ServerEndpointConfig;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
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
public final class GatewayStompHandshakePolicy implements GatewayRealtime {

    public static final String CODE_ORIGIN_FORBIDDEN = "WS_ORIGIN_DENIED";
    public static final String CODE_STOMP_AUTH_REQUIRED = "STOMP_AUTH_REQUIRED";
    public static final String CODE_MCP_CLOSED = "MCP_ROUTE_CLOSED";

    private final Set<String> approvedOrigins;
    private final boolean mcpEnabled;

    @Autowired
    public GatewayStompHandshakePolicy(Environment environment) {
        this(Arrays.stream(environment.getProperty("DEVFLOW_ALLOWED_ORIGINS",
                "https://app.devflow.local,http://localhost:5173").split(",")).collect(Collectors.toSet()), false);
    }

    public GatewayStompHandshakePolicy(Set<String> approvedOrigins, boolean mcpEnabled) {
        Objects.requireNonNull(approvedOrigins, "approvedOrigins must not be null");
        this.approvedOrigins = approvedOrigins.stream()
                .filter(o -> o != null && !o.isBlank())
                .map(o -> o.trim().toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
        this.mcpEnabled = mcpEnabled;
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

    @Override
    public void upgrade(HttpServletRequest request, HttpServletResponse response,
                        ToIntFunction<String> verifySession) throws IOException {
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
        var endpoint = ServerEndpointConfig.Builder.create(StompConnection.class, "/ws")
                .subprotocols(List.of("v12.stomp"))
                .configurator(new ServerEndpointConfig.Configurator() {
                    @Override
                    public boolean checkOrigin(String origin) {
                        return acceptsOrigin(origin != null, origin);
                    }

                    @Override
                    public <T> T getEndpointInstance(Class<T> endpointClass) {
                        return endpointClass.cast(new StompConnection(GatewayStompHandshakePolicy.this, verifySession));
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

    TransportCredentialDecision authenticateConnect(String authorization, ToIntFunction<String> verifySession) {
        var credential = evaluateTransportCredential(RouteTransport.STOMP, "/ws", authorization);
        if (!credential.allowed()) {
            return credential;
        }
        return switch (verifySession.applyAsInt(authorization)) {
            case 200 -> credential;
            case 401 -> TransportCredentialDecision.deny(401, CODE_STOMP_AUTH_REQUIRED,
                    RouteDecisionReason.DENIED_WRONG_TRANSPORT_CREDENTIAL);
            case 403 -> TransportCredentialDecision.deny(403, "STOMP_AUTH_FORBIDDEN",
                    RouteDecisionReason.DENIED_WRONG_TRANSPORT_CREDENTIAL);
            default -> TransportCredentialDecision.deny(503, "STOMP_AUTH_UNAVAILABLE",
                    RouteDecisionReason.DENIED_WRONG_TRANSPORT_CREDENTIAL);
        };
    }

    public static final class StompConnection extends Endpoint {
        private final GatewayStompHandshakePolicy policy;
        private final ToIntFunction<String> verifySession;
        private boolean connected;

        StompConnection(GatewayStompHandshakePolicy policy, ToIntFunction<String> verifySession) {
            this.policy = policy;
            this.verifySession = verifySession;
        }

        @Override
        public void onOpen(Session session, EndpointConfig config) {
            session.setMaxTextMessageBufferSize(8192);
            session.setMaxIdleTimeout(10_000);
            session.addMessageHandler(String.class, frame -> handle(session, frame));
        }

        private void handle(Session session, String frame) {
            try {
                String message = frame.stripLeading().replace("\r\n", "\n");
                if (message.isEmpty()) {
                    return;
                }
                int headerEnd = message.indexOf("\n\n");
                int terminator = message.indexOf('\0');
                if (headerEnd < 0 || headerEnd + 2 != terminator || terminator != message.length() - 1) {
                    reject(session, 400, "STOMP_INVALID_FRAME");
                    return;
                }
                String[] headers = message.substring(0, headerEnd).split("\n");
                if (connected && "DISCONNECT".equals(headers[0])) {
                    session.close();
                    return;
                }
                if (connected || !("CONNECT".equals(headers[0]) || "STOMP".equals(headers[0]))) {
                    reject(session, 403, "STOMP_COMMAND_DENIED");
                    return;
                }
                String authorization = null;
                boolean supportsVersion = false;
                for (int i = 1; i < headers.length; i++) {
                    String header = headers[i];
                    int colon = header.indexOf(':');
                    if (colon < 1) {
                        reject(session, 400, "STOMP_INVALID_FRAME");
                        return;
                    }
                    String name = header.substring(0, colon);
                    if ("Authorization".equalsIgnoreCase(name)) {
                        if (authorization != null) {
                            reject(session, 401, CODE_STOMP_AUTH_REQUIRED);
                            return;
                        }
                        authorization = header.substring(colon + 1);
                    } else if ("accept-version".equals(name)) {
                        supportsVersion = List.of(header.substring(colon + 1).split(",")).contains("1.2");
                    }
                }
                var decision = policy.authenticateConnect(authorization, verifySession);
                if (!decision.allowed()) {
                    reject(session, decision.httpStatus(), decision.problemCode());
                    return;
                }
                if (!supportsVersion) {
                    reject(session, 400, "STOMP_VERSION_REQUIRED");
                    return;
                }
                connected = true;
                session.setMaxIdleTimeout(60_000);
                session.getBasicRemote().sendText("CONNECTED\nversion:1.2\nheart-beat:0,0\n\n\0");
            } catch (IOException disconnected) {
                onError(session, disconnected);
            }
        }

        private static void reject(Session session, int status, String code) throws IOException {
            try {
                session.getBasicRemote().sendText("ERROR\nmessage:" + code + "\nstatus:" + status + "\n\n\0");
            } finally {
                session.close(new CloseReason(CloseReason.CloseCodes.VIOLATED_POLICY, code));
            }
        }

        @Override
        public void onError(Session session, Throwable failure) {
            try {
                session.close(new CloseReason(CloseReason.CloseCodes.UNEXPECTED_CONDITION, "STOMP_CONNECTION_CLOSED"));
            } catch (IOException ignored) {
                // The transport is already unavailable.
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
