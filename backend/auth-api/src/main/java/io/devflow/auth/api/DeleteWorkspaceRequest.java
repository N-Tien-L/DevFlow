package io.devflow.auth.api;

import jakarta.validation.constraints.NotBlank;

/**
 * Request body for {@code DELETE /api/v1/workspaces/{id}} (T-064). {@code confirmationName} is compared under
 * exact case-sensitive Unicode NFC equality against the stored workspace name (no whitespace trimming).
 */
public record DeleteWorkspaceRequest(
        @NotBlank(message = "confirmationName is required.") String confirmationName
) {}
