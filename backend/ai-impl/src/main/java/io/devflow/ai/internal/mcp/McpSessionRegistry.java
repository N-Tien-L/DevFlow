package io.devflow.ai.internal.mcp;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Which user opened each MCP session (T-035, design D2). In memory: sessions die with the JVM anyway.
 *
 * <ul>
 *   <li><b>Per user:</b> at most {@code maxPerUser} bindings; opening one more forgets that user's oldest, so a user
 *       can never push out anyone else's session.</li>
 *   <li><b>Overall:</b> at most {@code maxSessions}; when full, new streams are refused ({@link #hasCapacity()})
 *       instead of evicting other users.</li>
 *   <li><b>Idle:</b> a binding with no message for {@code idleTtl} is forgotten (a backstop for streams the container
 *       never reported closed, since the SDK sends no heartbeats). Its owner must reconnect.</li>
 * </ul>
 */
public class McpSessionRegistry {

    public static final String SESSIONS_GAUGE = "devflow.ai.mcp.sessions";

    /** {@code tokenId} is null where the caller's token is not known, as in the monolith. */
    private record Binding(UUID userId, UUID tokenId, Instant lastSeen) {}

    private final long maxSessions;
    private final int maxPerUser;
    private final Duration idleTtl;
    private final Clock clock;
    private final Map<String, Binding> bindings = new HashMap<>();
    private final Map<UUID, Deque<String>> sessionsByUser = new HashMap<>();

    public McpSessionRegistry(long maxSessions, int maxPerUser, Duration idleTtl, MeterRegistry meterRegistry) {
        this(maxSessions, maxPerUser, idleTtl, meterRegistry, Clock.systemUTC());
    }

    McpSessionRegistry(long maxSessions, int maxPerUser, Duration idleTtl, MeterRegistry meterRegistry,
            Clock clock) {
        this.maxSessions = maxSessions;
        this.maxPerUser = maxPerUser;
        this.idleTtl = idleTtl;
        this.clock = clock;
        Gauge.builder(SESSIONS_GAUGE, this, McpSessionRegistry::size)
                .description("Open MCP SSE sessions bound to a user")
                .register(meterRegistry);
    }

    /** Whether a new stream may be opened; drops idle bindings first. */
    public synchronized boolean hasCapacity() {
        if (bindings.size() >= maxSessions) {
            expireIdle();
        }
        return bindings.size() < maxSessions;
    }

    public void register(String sessionId, UUID userId) {
        register(sessionId, userId, null);
    }

    public synchronized void register(String sessionId, UUID userId, UUID tokenId) {
        Deque<String> own = sessionsByUser.computeIfAbsent(userId, ignored -> new ArrayDeque<>());
        while (own.size() >= maxPerUser) {
            bindings.remove(own.pollFirst());
        }
        own.addLast(sessionId);
        bindings.put(sessionId, new Binding(userId, tokenId, clock.instant()));
    }

    /** The session's owner, refreshing its idle timer; empty when unknown or idle for too long. */
    public synchronized Optional<UUID> ownerOf(String sessionId) {
        Binding binding = bindings.get(sessionId);
        if (binding == null) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        if (binding.lastSeen().plus(idleTtl).isBefore(now)) {
            remove(sessionId);
            return Optional.empty();
        }
        bindings.put(sessionId, new Binding(binding.userId(), binding.tokenId(), now));
        return Optional.of(binding.userId());
    }

    /** Whether this user opened the session with this token. A yes refreshes its idle timer. */
    public synchronized boolean isOwnedBy(String sessionId, UUID userId, UUID tokenId) {
        Binding binding = bindings.get(sessionId);
        return binding != null && binding.userId().equals(userId) && Objects.equals(binding.tokenId(), tokenId)
                && ownerOf(sessionId).isPresent();
    }

    /** Whether the session may still get messages. Unlike {@link #ownerOf}, asking does not refresh its idle timer. */
    public synchronized boolean isBound(String sessionId) {
        Binding binding = bindings.get(sessionId);
        return binding != null && !binding.lastSeen().plus(idleTtl).isBefore(clock.instant());
    }

    public synchronized void remove(String sessionId) {
        Binding binding = bindings.remove(sessionId);
        if (binding != null) {
            Deque<String> own = sessionsByUser.get(binding.userId());
            if (own != null) {
                own.remove(sessionId);
                if (own.isEmpty()) {
                    sessionsByUser.remove(binding.userId());
                }
            }
        }
    }

    public synchronized long size() {
        return bindings.size();
    }

    private void expireIdle() {
        Instant cutoff = clock.instant().minus(idleTtl);
        bindings.entrySet().stream()
                .filter(entry -> entry.getValue().lastSeen().isBefore(cutoff))
                .map(Map.Entry::getKey)
                .toList()
                .forEach(this::remove);
    }
}
