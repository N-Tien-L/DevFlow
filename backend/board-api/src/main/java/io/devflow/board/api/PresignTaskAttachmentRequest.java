package io.devflow.board.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/** Request payload to reserve an attachment slot and obtain a short-lived presigned PUT URL (T-067). */
public record PresignTaskAttachmentRequest(
        @NotBlank(message = "filename is required")
        @Size(max = 255, message = "filename must be at most 255 characters")
        String filename,
        @NotBlank(message = "contentType is required")
        @Size(max = 127, message = "contentType must be at most 127 characters")
        String contentType,
        @NotNull(message = "byteSize is required")
        @Positive(message = "byteSize must be positive")
        Long byteSize) {
}
