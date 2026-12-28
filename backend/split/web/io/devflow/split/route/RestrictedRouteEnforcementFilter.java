package io.devflow.split.route;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.split.contract.route.McpRoutes;
import io.devflow.split.contract.route.RestrictedRoutePolicy;
import io.devflow.split.contract.route.RouteDecision;
import io.devflow.split.contract.route.RouteDecisionReason;
import io.devflow.split.contract.route.RouteMatchRequest;
import io.devflow.split.contract.route.RouteTransport;
import io.devflow.split.contract.route.ServiceOwner;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Default-deny HTTP filter enforcing {@link RestrictedRoutePolicy} before any controller or handler runs.
 * Denials short-circuit with RFC 7807 {@code application/problem+json} and zero internal data leaks.
 */
public class RestrictedRouteEnforcementFilter extends OncePerRequestFilter {

    private static final String PROBLEM_TYPE_PREFIX = "https://devflow.io/problems/";
    private static final int DEFAULT_MANAGEMENT_PORT = 8081;
    private static final String UUID_PATTERN = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    private static final Pattern AUTH_DECISION_PATH = Pattern.compile("/internal/auth/(?:session|mcp-token|me/workspaces|workspaces/"
            + UUID_PATTERN + "/(?:access|members/" + UUID_PATTERN + "(?:," + UUID_PATTERN + "){0,99}"
            // The signed names handler validates the batch size before reading any records.
            + "|names/" + UUID_PATTERN + "(?:," + UUID_PATTERN + ")*+))");
    private static final Pattern AI_CHAT_PATH = Pattern.compile("/internal/ai/chat/" + UUID_PATTERN);

    private final RestrictedRoutePolicy policy;
    private final boolean directOwnerCall;
    private final ServiceOwner targetOwner;
    private final int managementPort;
    private final ObjectMapper objectMapper;
    private final OwnerProxy proxy;
    private final BiPredicate<Boolean, String> acceptsOrigin;
    private final McpTransport mcp;
    private final RestrictedRoutePolicy mcpPolicy = new DefaultRestrictedRoutePolicy(McpRoutes.ENTRIES, Set.of());

    public RestrictedRouteEnforcementFilter(RestrictedRoutePolicy policy) {
        this(policy, false, null, DEFAULT_MANAGEMENT_PORT, new ObjectMapper());
    }

    public RestrictedRouteEnforcementFilter(RestrictedRoutePolicy policy,
                                            boolean directOwnerCall,
                                            ServiceOwner targetOwner,
                                            int managementPort) {
        this(policy, directOwnerCall, targetOwner, managementPort, new ObjectMapper());
    }

    public RestrictedRouteEnforcementFilter(RestrictedRoutePolicy policy,
                                            boolean directOwnerCall,
                                            ServiceOwner targetOwner,
                                            int managementPort,
                                            ObjectMapper objectMapper) {
        this(policy, directOwnerCall, targetOwner, managementPort, objectMapper, null, null, null);
    }

    public RestrictedRouteEnforcementFilter(RestrictedRoutePolicy policy, boolean directOwnerCall,
                                            ServiceOwner targetOwner, int managementPort,
                                            OwnerProxy proxy, BiPredicate<Boolean, String> acceptsOrigin) {
        this(policy, directOwnerCall, targetOwner, managementPort, proxy, acceptsOrigin, null);
    }

    /** {@code mcp} serves the two MCP routes of the gateway. Without it the gateway does not have them. */
    public RestrictedRouteEnforcementFilter(RestrictedRoutePolicy policy, boolean directOwnerCall,
                                            ServiceOwner targetOwner, int managementPort,
                                            OwnerProxy proxy, BiPredicate<Boolean, String> acceptsOrigin,
                                            McpTransport mcp) {
        this(policy, directOwnerCall, targetOwner, managementPort, new ObjectMapper(), proxy, acceptsOrigin, mcp);
    }

    private RestrictedRouteEnforcementFilter(RestrictedRoutePolicy policy, boolean directOwnerCall,
                                             ServiceOwner targetOwner, int managementPort, ObjectMapper objectMapper,
                                             OwnerProxy proxy, BiPredicate<Boolean, String> acceptsOrigin,
                                             McpTransport mcp) {
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
        if (directOwnerCall && targetOwner == null) {
            throw new IllegalArgumentException("targetOwner is required when directOwnerCall is true");
        }
        this.directOwnerCall = directOwnerCall;
        this.targetOwner = targetOwner;
        this.managementPort = managementPort;
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.proxy = proxy;
        this.acceptsOrigin = acceptsOrigin;
        this.mcp = mcp;
<<<<<<< HEAD
    }

    private RequestTimings timings;

    /** Times every request that this filter sees. The management endpoints skip the filter and are not counted. */
    public RestrictedRouteEnforcementFilter timedBy(RequestTimings requestTimings) {
        this.timings = requestTimings;
        return this;
=======
>>>>>>> docs/T-085-parity-evidence
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (managementPort <= 0 || request.getLocalPort() != managementPort) {
            return false;
        }
        String method = request.getMethod();
        if (method == null || (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method))) {
            return false;
        }
        String rawPath = extractRawPath(request);
        return "/actuator/health".equals(rawPath)
                || "/actuator/health/liveness".equals(rawPath)
                || "/actuator/health/readiness".equals(rawPath)
                || "/actuator/metrics".equals(rawPath)
                || "/actuator/prometheus".equals(rawPath)
                || rawPath.matches("/actuator/metrics/devflow\\.split\\.[a-z.]+");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (timings == null) {
            enforce(request, response, filterChain);
            return;
        }
        timings.time(request, response, (req, res) -> enforce(request, response, filterChain));
    }

    private void enforce(HttpServletRequest request,
                         HttpServletResponse response,
                         FilterChain filterChain) throws ServletException, IOException {
        String method = request.getMethod();
        if (method == null || method.isBlank()) {
            writeProblemDetail(response, RouteDecision.deny(
                    403,
                    RouteDecision.CODE_AMBIGUOUS_REQUEST_PATH,
                    RouteDecisionReason.DENIED_AMBIGUOUS_ENCODING,
                    null));
            return;
        }

        String rawPath = extractRawPath(request);
        Map<String, String> headers = extractHeaders(request);

        if (!directOwnerCall && acceptsOrigin != null && "GET".equals(method) && "/ws".equals(rawPath)) {
            var origins = Collections.list(request.getHeaders("Origin"));
            if (origins.size() > 1 || !acceptsOrigin.test(!origins.isEmpty(), request.getHeader("Origin"))) {
                writeProblemDetail(response, RouteDecision.deny(
                        403, "WS_ORIGIN_DENIED", RouteDecisionReason.DENIED_CLOSED_ROUTE, null));
                return;
            }
            filterChain.doFilter(request, response);
            return;
        }

        if (directOwnerCall && (targetOwner == ServiceOwner.AUTH && "GET".equals(method)
                && AUTH_DECISION_PATH.matcher(rawPath).matches()
                || targetOwner == ServiceOwner.AI && "POST".equals(method)
                && AI_CHAT_PATH.matcher(rawPath).matches())) {
            // The handler accepts only a signed caller. The gateway denies this path as unclassified.
            filterChain.doFilter(request, response);
            return;
        }

        RouteMatchRequest matchRequest = new RouteMatchRequest(
                method,
                rawPath,
                request.getQueryString(),
                headers,
                RouteTransport.REST,
                directOwnerCall,
                targetOwner);

        boolean mcpRoute = McpRoutes.owns(rawPath) && (directOwnerCall ? targetOwner == ServiceOwner.AI : mcp != null);
        RouteDecision decision = (mcpRoute ? mcpPolicy : policy).evaluate(matchRequest);
<<<<<<< HEAD
        if (decision.matchedEntry() != null) {
            request.setAttribute(RequestTimings.ROUTE, decision.matchedEntry().pathTemplate());
        }
=======
>>>>>>> docs/T-085-parity-evidence
        if (!decision.allowed()) {
            writeProblemDetail(response, decision);
            return;
        }
        ServiceOwner owner = decision.matchedEntry().owner();
        if (!directOwnerCall && headers.keySet().stream()
                .anyMatch(name -> name.toLowerCase(Locale.ROOT).startsWith("x-split-"))) {
            writeProblemDetail(response, RouteDecision.deny(403, RouteDecision.CODE_FORGED_IDENTITY_HEADER,
                    RouteDecisionReason.DENIED_FORGED_INTERNAL_HEADER, null));
            return;
        }
        if (mcpRoute && !directOwnerCall) {
            mcp.handle(request, response);
            return;
        }
        if (!directOwnerCall && proxy != null && proxy.forwards(owner, rawPath)) {
            writeProxyResponse(response, proxy.forward(owner, rawPath, request));
            return;
        }
        filterChain.doFilter(request, response);
    }

    private void writeProxyResponse(HttpServletResponse response, ResponseEntity<?> upstream) throws IOException {
        response.setStatus(upstream.getStatusCode().value());
        upstream.getHeaders().forEach((name, values) -> values.forEach(value -> response.addHeader(name, value)));
        if (upstream.getBody() instanceof byte[] body) {
            response.getOutputStream().write(body);
        } else if (upstream.getBody() != null) {
            objectMapper.writeValue(response.getOutputStream(), upstream.getBody());
        }
    }

    private void writeProblemDetail(HttpServletResponse response, RouteDecision decision) throws IOException {
        String problemCode = decision.problemCode();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", PROBLEM_TYPE_PREFIX + problemCode.toLowerCase(Locale.ROOT).replace('_', '-'));
        body.put("title", titleFor(decision.reason()));
        body.put("status", decision.httpStatus());
        body.put("code", problemCode);
        body.put("detail", detailFor(decision.reason()));

        response.resetBuffer();
        response.setStatus(decision.httpStatus());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        objectMapper.writeValue(response.getOutputStream(), body);
        response.flushBuffer();
    }

    private static String extractRawPath(HttpServletRequest request) {
        String rawUri = request.getRequestURI();
        if (rawUri == null) {
            return "";
        }
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && rawUri.startsWith(contextPath)) {
            String stripped = rawUri.substring(contextPath.length());
            return stripped.isEmpty() ? "/" : stripped;
        }
        return rawUri;
    }

    private static Map<String, String> extractHeaders(HttpServletRequest request) {
        Map<String, String> headers = new LinkedHashMap<>();
        Enumeration<String> names = request.getHeaderNames();
        if (names == null) {
            return headers;
        }
        while (names.hasMoreElements()) {
            String name = names.nextElement();
            if (name == null) {
                continue;
            }
            Enumeration<String> values = request.getHeaders(name);
            if (values != null && values.hasMoreElements()) {
                headers.put(name, String.join(",", Collections.list(values)));
            } else {
                String single = request.getHeader(name);
                if (single != null) {
                    headers.put(name, single);
                }
            }
        }
        return headers;
    }

    private static String titleFor(RouteDecisionReason reason) {
        return switch (reason) {
            case DENIED_CLOSED_ROUTE, DENIED_OPTIONAL_CLOSED -> "Route closed";
            case DENIED_UNCLASSIFIED_ROUTE, DENIED_DIRECT_OWNER_MISMATCH -> "Route not found";
            case DENIED_AMBIGUOUS_ENCODING -> "Ambiguous request path";
            case DENIED_METHOD_OVERRIDE -> "Method override forbidden";
            case DENIED_FORGED_INTERNAL_HEADER -> "Forbidden identity header";
            case DENIED_WRONG_TRANSPORT_CREDENTIAL -> "Credential transport mismatch";
            default -> "Request denied";
        };
    }

    private static String detailFor(RouteDecisionReason reason) {
        return switch (reason) {
            case DENIED_CLOSED_ROUTE, DENIED_OPTIONAL_CLOSED ->
                    "The requested route is not enabled on this deployment.";
            case DENIED_UNCLASSIFIED_ROUTE, DENIED_DIRECT_OWNER_MISMATCH ->
                    "The requested route does not exist on this service.";
            case DENIED_AMBIGUOUS_ENCODING ->
                    "The request path contains disallowed or ambiguous encoding.";
            case DENIED_METHOD_OVERRIDE ->
                    "HTTP method override headers and query parameters are forbidden.";
            case DENIED_FORGED_INTERNAL_HEADER ->
                    "Untrusted internal identity headers are not accepted.";
            case DENIED_WRONG_TRANSPORT_CREDENTIAL ->
                    "The provided credential is not valid for this transport.";
            default -> "The request was denied by route policy.";
        };
    }

    /** The gateway's side of MCP. A stream does not fit {@link OwnerProxy}, which answers with a whole body. */
    @FunctionalInterface
    public interface McpTransport {
        void handle(HttpServletRequest request, HttpServletResponse response) throws IOException;
    }

    @FunctionalInterface
    public interface OwnerProxy {
        ResponseEntity<?> forward(ServiceOwner owner, String path, HttpServletRequest request);

        /** Required routes that this returns false for are answered by the gateway itself or not at all. */
        default boolean forwards(ServiceOwner owner, String path) {
            return owner != ServiceOwner.AI && owner != ServiceOwner.GITCI;
        }
    }
}
