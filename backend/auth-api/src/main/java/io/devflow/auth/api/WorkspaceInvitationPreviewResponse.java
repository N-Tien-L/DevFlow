package io.devflow.auth.api;

import java.time.Instant;

/**
 * Non-PII read-only preview returned by {@code GET /api/v1/auth/invitations/preview?token=...}.
 * Never exposes the invited email, inviter email, workspace slug, or internal UUIDs.
 */
public record WorkspaceInvitationPreviewResponse(
        String workspaceName,
        String role,
        String inviterName,
        Instant expiresAt
) {
}
