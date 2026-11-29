package io.devflow.ai.internal.mcp;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * Which user opened each MCP session (T-035, design D2). Bounded in size and idle time so abandoned streams the
 * container never reported closed cannot grow it without limit; an evicted session fails closed (its owner's
 * messages are rejected and the client reconnects). In memory: sessions die with the JVM anyway.
 */
public class McpSessionRegistry {

    public static final String SESSIONS_GAUGE = "devflow.ai.mcp.sessions";

    private final Cache<String, UUID> owners;

    public McpSessionRegistry(long maxSessions, Duration idleTtl, MeterRegistry meterRegistry) {
        this.owners = Caffeine.newBuilder()
                .maximumSize(maxSessions)
                .expireAfterAccess(idleTtl)
                .build();
        Gauge.builder(SESSIONS_GAUGE, owners, Cache::estimatedSize)
                .description("Open MCP SSE sessions bound to a user")
                .register(meterRegistry);
    }

    public void register(String sessionId, UUID userId) {
        owners.put(sessionId, userId);
    }

    public Optional<UUID> ownerOf(String sessionId) {
        return Optional.ofNullable(owners.getIfPresent(sessionId));
    }

    public void remove(String sessionId) {
        owners.invalidate(sessionId);
    }

    public long size() {
        owners.cleanUp();
        return owners.estimatedSize();
    }
}
