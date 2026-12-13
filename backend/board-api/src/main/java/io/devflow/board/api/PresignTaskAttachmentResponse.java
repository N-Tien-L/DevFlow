package io.devflow.board.api;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Presigned upload reservation returned to clients for direct browser-to-storage PUT (T-067). */
public record PresignTaskAttachmentResponse(
        UUID attachmentId,
        String uploadUrl,
        Instant expiresAt,
        Map<String, String> requiredHeaders,
        String sanitizedFilename,
        String contentType,
        long byteSize) {

    public PresignTaskAttachmentResponse {
        requiredHeaders = requiredHeaders == null ? Map.of() : Map.copyOf(requiredHeaders);
    }
}
