package io.devflow.split.route;

import io.devflow.split.contract.route.AppendixDRouteMatrix;
import io.devflow.split.contract.route.RestrictedRoutePolicy;
import io.devflow.split.contract.route.RouteDecision;
import io.devflow.split.contract.route.RouteDecisionReason;
import io.devflow.split.contract.route.RouteDisposition;
import io.devflow.split.contract.route.RouteEntry;
import io.devflow.split.contract.route.RouteMatchRequest;
import io.devflow.split.contract.route.ServiceOwner;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Default fail-closed {@link RestrictedRoutePolicy} enforcing the frozen 194-row Appendix D matrix
 * with strict security check ordering, literal-over-variable precedence, and zero SPA fallback.
 */
public final class DefaultRestrictedRoutePolicy implements RestrictedRoutePolicy {

    private static final Set<String> LOWER_UNTRUSTED_IDENTITY_HEADERS = UNTRUSTED_IDENTITY_HEADERS.stream()
            .map(h -> h.toLowerCase(Locale.ROOT))
            .collect(Collectors.toUnmodifiableSet());

    private static final Set<String> LOWER_METHOD_OVERRIDE_HEADERS = FORBIDDEN_METHOD_OVERRIDE_HEADERS.stream()
            .map(h -> h.toLowerCase(Locale.ROOT))
            .collect(Collectors.toUnmodifiableSet());

    private static final Set<String> LOWER_METHOD_OVERRIDE_QUERY_PARAMS =
            FORBIDDEN_METHOD_OVERRIDE_QUERY_PARAMS.stream()
                    .map(p -> p.toLowerCase(Locale.ROOT))
                    .collect(Collectors.toUnmodifiableSet());

    private static final List<String> FORBIDDEN_ENCODED_TOKENS = List.of(
            "%2f", "%2e", "%00", "%5c", "%3b", "%25");

    private static final Comparator<RouteEntry> SPECIFICITY_ORDER = Comparator
            .comparingInt(RouteEntry::literalSegmentCount).reversed()
            .thenComparing(DefaultRestrictedRoutePolicy::literalMask, Comparator.reverseOrder())
            .thenComparing(RouteEntry::pathTemplate);

    private final Set<RouteEntry> catalog;
    private final Set<RouteKey> enabledOptionalRoutes;
    private final Map<Integer, List<RouteEntry>> entriesBySegmentCount;
    private final Map<ServiceOwner, Set<RouteKey>> classifiedKeysByOwner;

    public DefaultRestrictedRoutePolicy() {
        this(AppendixDRouteMatrix.ENTRIES, Set.of());
    }

    public DefaultRestrictedRoutePolicy(Collection<RouteEntry> catalogEntries,
                                        Set<RouteEntry> enabledOptionalRoutes) {
        Objects.requireNonNull(catalogEntries, "catalogEntries must not be null");
        Objects.requireNonNull(enabledOptionalRoutes, "enabledOptionalRoutes must not be null");
        this.catalog = Set.copyOf(catalogEntries);
        this.enabledOptionalRoutes = enabledOptionalRoutes.stream()
                .map(RouteKey::from)
                .collect(Collectors.toUnmodifiableSet());

        Map<Integer, List<RouteEntry>> byLength = new HashMap<>();
        Map<ServiceOwner, Set<RouteKey>> byOwner = new HashMap<>();
        for (RouteEntry entry : this.catalog) {
            byLength.computeIfAbsent(entry.segments().size(), ignored -> new ArrayList<>())
                    .add(entry);
            byOwner.computeIfAbsent(entry.owner(), ignored -> new HashSet<>())
                    .add(RouteKey.from(entry));
        }

        Map<Integer, List<RouteEntry>> immutableByLength = new HashMap<>();
        byLength.forEach((len, list) -> {
            list.sort(SPECIFICITY_ORDER);
            immutableByLength.put(len, List.copyOf(list));
        });
        this.entriesBySegmentCount = Map.copyOf(immutableByLength);

        Map<ServiceOwner, Set<RouteKey>> immutableByOwner = new HashMap<>();
        byOwner.forEach((owner, keys) -> immutableByOwner.put(owner, Set.copyOf(keys)));
        this.classifiedKeysByOwner = Map.copyOf(immutableByOwner);
    }

    @Override
    public RouteDecision evaluate(RouteMatchRequest request) {
        Objects.requireNonNull(request, "request must not be null");

        if (hasForbiddenHeader(request.headers(), LOWER_UNTRUSTED_IDENTITY_HEADERS)) {
            return RouteDecision.deny(
                    403,
                    RouteDecision.CODE_FORGED_IDENTITY_HEADER,
                    RouteDecisionReason.DENIED_FORGED_INTERNAL_HEADER,
                    null);
        }

        if (hasForbiddenHeader(request.headers(), LOWER_METHOD_OVERRIDE_HEADERS)
                || hasForbiddenMethodOverrideQueryParam(request.queryString())) {
            return RouteDecision.deny(
                    403,
                    RouteDecision.CODE_METHOD_OVERRIDE_FORBIDDEN,
                    RouteDecisionReason.DENIED_METHOD_OVERRIDE,
                    null);
        }

        String rawPath = request.rawPath();
        if (isAmbiguousPath(rawPath)) {
            return RouteDecision.deny(
                    403,
                    RouteDecision.CODE_AMBIGUOUS_REQUEST_PATH,
                    RouteDecisionReason.DENIED_AMBIGUOUS_ENCODING,
                    null);
        }

        RouteEntry matched = matchRoute(request.method(), splitPathSegments(rawPath));
        if (matched == null) {
            return RouteDecision.deny(
                    404,
                    RouteDecision.CODE_ROUTE_NOT_FOUND,
                    RouteDecisionReason.DENIED_UNCLASSIFIED_ROUTE,
                    null);
        }

        if (request.directOwnerCall() && matched.owner() != request.targetOwner()) {
            return RouteDecision.deny(
                    404,
                    RouteDecision.CODE_ROUTE_NOT_FOUND,
                    RouteDecisionReason.DENIED_DIRECT_OWNER_MISMATCH,
                    matched);
        }

        int closedStatus = request.directOwnerCall() ? 403 : 404;
        return switch (matched.disposition()) {
            case CLOSED -> RouteDecision.deny(
                    closedStatus,
                    RouteDecision.CODE_ROUTE_CLOSED,
                    RouteDecisionReason.DENIED_CLOSED_ROUTE,
                    matched);
            case OPTIONAL -> enabledOptionalRoutes.contains(RouteKey.from(matched))
                    ? RouteDecision.allow(matched, RouteDecisionReason.ALLOWED_OPTIONAL_ENABLED)
                    : RouteDecision.deny(
                            closedStatus,
                            RouteDecision.CODE_ROUTE_CLOSED,
                            RouteDecisionReason.DENIED_OPTIONAL_CLOSED,
                            matched);
            case REQUIRED -> RouteDecision.allow(matched, RouteDecisionReason.ALLOWED_REQUIRED);
        };
    }

    @Override
    public Set<RouteEntry> catalog() {
        return catalog;
    }

    @Override
    public List<String> findUnclassifiedMappings(ServiceOwner owner,
                                                 Collection<RouteEntry> discoveredMappings) {
        Objects.requireNonNull(owner, "owner must not be null");
        Objects.requireNonNull(discoveredMappings, "discoveredMappings must not be null");
        Set<RouteKey> classified = classifiedKeysByOwner.getOrDefault(owner, Set.of());
        List<String> unclassified = new ArrayList<>();
        for (RouteEntry mapping : discoveredMappings) {
            if (mapping == null) {
                unclassified.add("Null mapping discovered on " + owner.wireName());
                continue;
            }
            if (mapping.owner() != owner || !classified.contains(RouteKey.from(mapping))) {
                unclassified.add("Unclassified mapping on " + owner.wireName() + ": "
                        + mapping.method() + " " + mapping.pathTemplate());
            }
        }
        return List.copyOf(unclassified);
    }

    /**
     * Resolves the highest-specificity path template across all HTTP methods first so a literal
     * route (e.g. {@code GET /api/v1/tasks/me}) prevents a different verb (e.g. {@code DELETE})
     * from falling through to a variable sibling ({@code DELETE /api/v1/tasks/{taskId}}).
     */
    private RouteEntry matchRoute(String method, List<String> requestSegments) {
        List<RouteEntry> candidates = entriesBySegmentCount.get(requestSegments.size());
        if (candidates == null) {
            return null;
        }
        int bestLiteralCount = -1;
        long bestLiteralMask = -1L;
        for (RouteEntry candidate : candidates) {
            if (!segmentsMatch(candidate.segments(), requestSegments)) {
                continue;
            }
            int litCount = candidate.literalSegmentCount();
            long litMask = literalMask(candidate);
            if (bestLiteralCount < 0) {
                bestLiteralCount = litCount;
                bestLiteralMask = litMask;
            } else if (litCount < bestLiteralCount
                    || (litCount == bestLiteralCount && litMask < bestLiteralMask)) {
                break;
            }
            if (candidate.method().equals(method)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean segmentsMatch(List<String> templateSegments, List<String> requestSegments) {
        if (templateSegments.size() != requestSegments.size()) {
            return false;
        }
        for (int i = 0; i < templateSegments.size(); i++) {
            String templateSeg = templateSegments.get(i);
            String requestSeg = requestSegments.get(i);
            if (requestSeg.isEmpty()) {
                return false;
            }
            if (!RouteEntry.isVariableSegment(templateSeg) && !templateSeg.equals(requestSeg)) {
                return false;
            }
        }
        return true;
    }

    private static List<String> splitPathSegments(String rawPath) {
        if ("/".equals(rawPath)) {
            return List.of();
        }
        return List.of(rawPath.substring(1).split("/", -1));
    }

    private static boolean hasForbiddenHeader(Map<String, String> headers, Set<String> forbiddenLower) {
        for (String name : headers.keySet()) {
            if (name != null && forbiddenLower.contains(name.trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasForbiddenMethodOverrideQueryParam(String queryString) {
        if (queryString == null || queryString.isEmpty()) {
            return false;
        }
        String query = queryString.startsWith("?") ? queryString.substring(1) : queryString;
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String rawKey = eq >= 0 ? pair.substring(0, eq) : pair;
            String lowerRaw = rawKey.toLowerCase(Locale.ROOT);
            if (LOWER_METHOD_OVERRIDE_QUERY_PARAMS.contains(lowerRaw)) {
                return true;
            }
            try {
                String decodedKey = URLDecoder.decode(rawKey, StandardCharsets.UTF_8)
                        .toLowerCase(Locale.ROOT);
                if (LOWER_METHOD_OVERRIDE_QUERY_PARAMS.contains(decodedKey)) {
                    return true;
                }
            } catch (IllegalArgumentException ignored) {
                // Malformed escape sequence in query key cannot match a valid override param.
            }
        }
        return false;
    }

    private static boolean isAmbiguousPath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty() || !rawPath.startsWith("/")) {
            return true;
        }
        if (rawPath.length() > 1 && rawPath.endsWith("/")) {
            return true;
        }
        for (int i = 0; i < rawPath.length(); i++) {
            char c = rawPath.charAt(i);
            if (c <= 0x1F || c == 0x7F || c == '\\' || c == ';' || c == '?' || c == '#') {
                return true;
            }
        }
        if (rawPath.contains("//") || rawPath.contains("..")
                || rawPath.contains("/./") || rawPath.endsWith("/.")) {
            return true;
        }
        String lower = rawPath.toLowerCase(Locale.ROOT);
        for (String token : FORBIDDEN_ENCODED_TOKENS) {
            if (lower.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private static long literalMask(RouteEntry entry) {
        long mask = 0L;
        List<String> segments = entry.segments();
        for (int i = 0; i < segments.size() && i < Long.SIZE; i++) {
            mask <<= 1;
            if (!RouteEntry.isVariableSegment(segments.get(i))) {
                mask |= 1L;
            }
        }
        return mask;
    }

    private record RouteKey(ServiceOwner owner, String method, String pathTemplate) {
        static RouteKey from(RouteEntry entry) {
            return new RouteKey(entry.owner(), entry.method(), entry.pathTemplate());
        }
    }
}
