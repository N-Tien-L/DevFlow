package io.devflow.board.api;

import java.time.Instant;
import java.util.UUID;

/** Short-lived presigned download URL for a verified task attachment (T-067). */
public record TaskAttachmentDownloadResponse(
        UUID attachmentId,
        String downloadUrl,
        Instant expiresAt,
        String contentType,
        String filename,
        long byteSize) {
}
