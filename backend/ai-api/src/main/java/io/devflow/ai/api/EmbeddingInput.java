package io.devflow.ai.api;

import java.util.UUID;

/** Sanitized, bounded symbol sequence. Never supply a log or message body. */
public record EmbeddingInput(UUID workspaceId, String signature) {
    @Override public String toString() { return "EmbeddingInput[redacted]"; }
}
