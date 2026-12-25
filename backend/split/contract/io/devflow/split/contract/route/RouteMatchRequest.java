package io.devflow.split.contract.route;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Normalized incoming HTTP/transport request evaluated against {@link RestrictedRoutePolicy}. */
public record RouteMatchRequest(
        String method,
        String rawPath,
        String queryString,
        Map<String, String> headers,
        RouteTransport transport,
        boolean directOwnerCall,
        ServiceOwner targetOwner
) {
    public RouteMatchRequest {
        if (method == null || method.isBlank()) {
            throw new IllegalArgumentException("method must not be blank");
        }
        method = method.trim().toUpperCase(Locale.ROOT);
        Objects.requireNonNull(rawPath, "rawPath must not be null");
        queryString = queryString == null ? "" : queryString;
        transport = transport == null ? RouteTransport.REST : transport;
        Map<String, String> copy = new LinkedHashMap<>();
        if (headers != null) {
            headers.forEach((k, v) -> {
                if (k != null && v != null) {
                    copy.put(k, v);
                }
            });
        }
        headers = Collections.unmodifiableMap(copy);
        if (directOwnerCall && targetOwner == null) {
            throw new IllegalArgumentException("targetOwner is required when directOwnerCall is true");
        }
    }

    public static RouteMatchRequest gatewayRest(String method, String rawPath) {
        return new RouteMatchRequest(method, rawPath, "", Map.of(), RouteTransport.REST, false, null);
    }

    public static RouteMatchRequest gatewayRest(String method, String rawPath, String queryString,
                                                Map<String, String> headers) {
        return new RouteMatchRequest(method, rawPath, queryString, headers, RouteTransport.REST, false, null);
    }

    public static RouteMatchRequest directToOwner(ServiceOwner owner, String method, String rawPath,
                                                  Map<String, String> headers) {
        return new RouteMatchRequest(method, rawPath, "", headers, RouteTransport.REST, true, owner);
    }
}
