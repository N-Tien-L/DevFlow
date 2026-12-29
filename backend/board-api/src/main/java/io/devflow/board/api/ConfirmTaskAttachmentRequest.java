package io.devflow.board.api;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/** Request payload to validate and finalize an uploaded task attachment (T-067). */
public record ConfirmTaskAttachmentRequest(
        @NotNull(message = "attachmentId is required")
        UUID attachmentId) {
}
