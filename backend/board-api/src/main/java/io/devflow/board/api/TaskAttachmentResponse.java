package io.devflow.board.api;

import java.time.Instant;
import java.util.UUID;

/** Public metadata for one verified task attachment; internal object keys are never exposed (T-067). */
public record TaskAttachmentResponse(
        UUID id,
        UUID taskId,
        String filename,
        String contentType,
        long byteSize,
        UUID uploaderId,
        Instant createdAt,
        boolean image,
        UUID commentId) {
}
