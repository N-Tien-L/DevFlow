package io.devflow.split.contract.route;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Immutable route entry matching one controller mapping from Appendix D.
 *
 * <p>Matching is exact by HTTP method and path segment count, preferring literal segments
 * over template variables (for example {@code /api/v1/tasks/me} before {@code /api/v1/tasks/{taskId}}
 * and {@code /api/v1/boards/health} before {@code /api/v1/boards/{boardId}}).
 */
public record RouteEntry(
        ServiceOwner owner,
        String method,
        String pathTemplate,
        RouteDisposition disposition
) {
    public RouteEntry {
        Objects.requireNonNull(owner, "owner must not be null");
        Objects.requireNonNull(disposition, "disposition must not be null");
        if (method == null || method.isBlank()) {
            throw new IllegalArgumentException("method must not be blank");
        }
        method = method.trim().toUpperCase(Locale.ROOT);
        if (pathTemplate == null || !pathTemplate.startsWith("/") || pathTemplate.contains("//")) {
            throw new IllegalArgumentException("Invalid pathTemplate: " + pathTemplate);
        }
    }

    public List<String> segments() {
        String trimmed = pathTemplate.length() > 1 && pathTemplate.endsWith("/")
                ? pathTemplate.substring(1, pathTemplate.length() - 1)
                : pathTemplate.substring(1);
        if (trimmed.isEmpty()) {
            return List.of();
        }
        return List.of(trimmed.split("/"));
    }

    public static boolean isVariableSegment(String segment) {
        return segment != null && segment.length() >= 3 && segment.startsWith("{") && segment.endsWith("}");
    }

    public int literalSegmentCount() {
        int count = 0;
        for (String segment : segments()) {
            if (!isVariableSegment(segment)) {
                count++;
            }
        }
        return count;
    }
}
