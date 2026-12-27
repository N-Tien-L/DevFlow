package io.devflow.split;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One presence subscription as the gateway verified it. The identifiers are the gateway's own, never values that
 * the client sent. {@code expiresAt} is the end of the session token.
 */
public record RealtimeViewer(boolean present, UUID workspaceId, UUID userId, UUID connectionId, UUID subscriptionId,
                             Instant expiresAt) {
    private static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES);

    public RealtimeViewer {
        Objects.requireNonNull(workspaceId);
        Objects.requireNonNull(userId);
        Objects.requireNonNull(connectionId);
        Objects.requireNonNull(subscriptionId);
        Objects.requireNonNull(expiresAt);
    }

    /** Returns null for unknown, missing or malformed fields. */
    static RealtimeViewer parse(String message) {
        try {
            return JSON.readValue(message, RealtimeViewer.class);
        } catch (IOException | IllegalArgumentException malformed) {
            return null;
        }
    }
}
