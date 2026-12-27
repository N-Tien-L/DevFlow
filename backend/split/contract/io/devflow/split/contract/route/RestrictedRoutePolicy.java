package io.devflow.split.contract.route;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * Frozen default-deny routing policy SPI enforced at both the gateway (404 on absent/closed routes)
 * and every owning service (403/404 RFC 7807 ProblemDetail).
 */
public interface RestrictedRoutePolicy {

    /** Method-override headers that must always be rejected (never silently honored). */
    Set<String> FORBIDDEN_METHOD_OVERRIDE_HEADERS = Set.of(
            "X-HTTP-Method-Override",
            "X-Method-Override",
            "X-HTTP-Method"
    );

    /** Query parameter aliases that attempt HTTP verb tunneling and must be rejected. */
    Set<String> FORBIDDEN_METHOD_OVERRIDE_QUERY_PARAMS = Set.of("_method");

    /** Untrusted caller-supplied identity/decision headers that must be stripped or rejected. */
    Set<String> UNTRUSTED_IDENTITY_HEADERS = Set.of(
            "X-DevFlow-Actor-Id",
            "X-DevFlow-User-Id",
            "X-DevFlow-Workspace-Id",
            "X-DevFlow-Auth-Decision",
            "X-DevFlow-Actor-Assertion",
            "X-DevFlow-Caller-Service",
            "X-DevFlow-Assertion-Id",
            "X-DevFlow-Deadline-Epoch-Ms",
            "X-Forwarded-User",
            "X-Auth-User",
            "X-User-Id"
    );

    /** Evaluates an incoming request against the frozen Appendix D matrix and security rules. */
    RouteDecision evaluate(RouteMatchRequest request);

    /** Returns the full classified catalog backing this policy (194 entries for v1). */
    Set<RouteEntry> catalog();

    /**
     * Compares runtime controller mappings discovered on {@code owner} against the classified catalog
     * and returns descriptions of any unclassified routes (CI fails when non-empty).
     */
    List<String> findUnclassifiedMappings(ServiceOwner owner, Collection<RouteEntry> discoveredMappings);
}
