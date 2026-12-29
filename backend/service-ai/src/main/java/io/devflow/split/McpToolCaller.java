package io.devflow.split;

import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.mcp.McpCaller;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.core.context.SecurityContextHolder;

/** The identity of one MCP request as the gateway signed it. {@code deadline} is when its answer must be ready. */
record McpToolCaller(UUID userId, UUID tokenId, Set<String> scopes, Instant deadline) implements McpCaller {
    /** The only scope there is. It covers every tool. */
    static final String SCOPE = "mcp";

    static McpToolCaller current() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof McpToolCaller caller) {
            return caller;
        }
        throw AiApiException.authenticationRequired();
    }
}
