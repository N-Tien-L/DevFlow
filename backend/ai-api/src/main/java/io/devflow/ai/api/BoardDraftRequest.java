package io.devflow.ai.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/** Request payload for {@code POST /api/v1/ai/board-drafts}. */
public record BoardDraftRequest(
        @NotNull(message = "workspaceId is required.") UUID workspaceId,
        @NotBlank(message = "description is required.")
        @Size(max = BoardDraftRequest.MAX_DESCRIPTION_LENGTH,
                message = "description must not exceed 4000 characters.") String description) {

    public static final int MAX_DESCRIPTION_LENGTH = TaskBreakdownRequest.MAX_DESCRIPTION_LENGTH;
}
