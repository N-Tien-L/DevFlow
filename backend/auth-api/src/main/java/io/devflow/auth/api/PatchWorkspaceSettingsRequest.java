package io.devflow.auth.api;

import java.util.UUID;

/**
 * Partial update payload for {@code PATCH /api/v1/workspaces/{id}} (T-064).
 *
 * <p>Uses explicit presence flags so omitted fields are preserved (even if an omitted {@code defaultBoardId}
 * has since been archived or deleted) while explicit {@code "defaultBoardId": null} clears the stored default.
 * Unknown JSON fields are rejected at deserialization by the Auth controller.
 */
public final class PatchWorkspaceSettingsRequest {

    private String name;
    private boolean hasName;
    private UUID defaultBoardId;
    private boolean hasDefaultBoardId;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
        this.hasName = true;
    }

    public boolean hasName() {
        return hasName;
    }

    public UUID getDefaultBoardId() {
        return defaultBoardId;
    }

    public void setDefaultBoardId(UUID defaultBoardId) {
        this.defaultBoardId = defaultBoardId;
        this.hasDefaultBoardId = true;
    }

    public boolean hasDefaultBoardId() {
        return hasDefaultBoardId;
    }
}
