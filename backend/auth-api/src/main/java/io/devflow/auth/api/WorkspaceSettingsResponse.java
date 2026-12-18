package io.devflow.auth.api;

import java.util.UUID;

/**
 * Workspace administrative settings response ({@code GET /api/v1/workspaces/{id}/settings} and
 * {@code PATCH /api/v1/workspaces/{id}}). {@code defaultBoardId} is effective: {@code null} if unset,
 * missing, foreign, or archived.
 */
public record WorkspaceSettingsResponse(
        UUID id,
        String name,
        String slug,
        UUID defaultBoardId
) {}
