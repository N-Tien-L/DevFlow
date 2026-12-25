package io.devflow.split.contract.route;

/** Transport plane selecting the credential contract before token inspection (design.md §5). */
public enum RouteTransport {
    REST,
    STOMP,
    MCP,
    WEBHOOK,
    INTERNAL
}
