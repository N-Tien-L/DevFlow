package io.devflow.split.contract.route;

import java.util.Objects;

/**
 * Deterministic policy decision produced by {@link RestrictedRoutePolicy}.
 *
 * <p>Unknown and closed routes never fall back to the SPA index page and return RFC 7807 ProblemDetail codes.
 */
public record RouteDecision(
        boolean allowed,
        int httpStatus,
        String problemCode,
        RouteDecisionReason reason,
        RouteEntry matchedEntry,
        boolean allowSpaFallback
) {
    public static final String CODE_ROUTE_CLOSED = "ROUTE_CLOSED";
    public static final String CODE_ROUTE_NOT_FOUND = "ROUTE_NOT_FOUND";
    public static final String CODE_AMBIGUOUS_REQUEST_PATH = "AMBIGUOUS_REQUEST_PATH";
    public static final String CODE_METHOD_OVERRIDE_FORBIDDEN = "METHOD_OVERRIDE_FORBIDDEN";
    public static final String CODE_FORGED_IDENTITY_HEADER = "FORGED_IDENTITY_HEADER";
    public static final String CODE_CREDENTIAL_TRANSPORT_MISMATCH = "CREDENTIAL_TRANSPORT_MISMATCH";

    public RouteDecision {
        Objects.requireNonNull(reason, "reason must not be null");
        if (allowed && allowSpaFallback) {
            throw new IllegalArgumentException("Allowed API routes must not request SPA fallback");
        }
        if (!allowed && allowSpaFallback) {
            throw new IllegalArgumentException("Denied/unknown routes must never fall back to SPA");
        }
        if (!allowed && (problemCode == null || problemCode.isBlank())) {
            throw new IllegalArgumentException("Denied route decision requires a stable RFC 7807 problemCode");
        }
    }

    public static RouteDecision allow(RouteEntry entry, RouteDecisionReason reason) {
        Objects.requireNonNull(entry, "entry must not be null");
        return new RouteDecision(true, 200, null, reason, entry, false);
    }

    public static RouteDecision deny(int httpStatus, String problemCode, RouteDecisionReason reason,
                                     RouteEntry matchedEntry) {
        if (httpStatus < 400 || httpStatus > 599) {
            throw new IllegalArgumentException("Denied decision must use 4xx/5xx status: " + httpStatus);
        }
        return new RouteDecision(false, httpStatus, problemCode, reason, matchedEntry, false);
    }
}
