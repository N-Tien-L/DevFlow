package io.devflow.split.ws;

import io.devflow.split.contract.auth.CredentialKind;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import io.devflow.split.contract.route.RouteDecision;
import io.devflow.split.contract.route.RouteDecisionReason;
import io.devflow.split.contract.route.RouteTransport;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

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
public final class GatewayStompHandshakePolicy {

    public static final String CODE_ORIGIN_FORBIDDEN = "WS_ORIGIN_FORBIDDEN";
    public static final String CODE_STOMP_AUTH_REQUIRED = "STOMP_AUTH_REQUIRED";
    public static final String CODE_MCP_CLOSED = "MCP_ROUTE_CLOSED";

    private final Set<String> approvedOrigins;
    private final boolean mcpEnabled;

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
