package io.devflow.split.contract.route;

import java.util.List;

/**
 * The two MCP routes. They are not controller mappings, so they are not rows of {@link AppendixDRouteMatrix}, and
 * they take a personal access token instead of a session.
 */
public final class McpRoutes {

    public static final String STREAM = "/sse";
    public static final String MESSAGE = "/mcp/message";

    public static final List<RouteEntry> ENTRIES = List.of(
            new RouteEntry(ServiceOwner.AI, "GET", STREAM, RouteDisposition.REQUIRED),
            new RouteEntry(ServiceOwner.AI, "POST", MESSAGE, RouteDisposition.REQUIRED));

    private McpRoutes() {
    }

    /** Whether the path is one of these routes or below them, however it is spelled. */
    public static boolean owns(String rawPath) {
        return under(rawPath, STREAM) || under(rawPath, "/mcp");
    }

    private static boolean under(String rawPath, String prefix) {
        return rawPath.equals(prefix) || rawPath.startsWith(prefix + "/");
    }
}
