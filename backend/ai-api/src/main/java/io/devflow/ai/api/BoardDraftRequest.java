package io.devflow.ai.api;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Request payload for {@code POST /api/v1/ai/board-drafts}.
 *
 * @param teamSize people who will do the work, optional
 * @param deadline when it has to be done, optional
 * @param timeZone IANA zone of the member, or {@code null} for the configured default
 */
public record BoardDraftRequest(
        @NotNull(message = "workspaceId is required.") UUID workspaceId,
        @NotBlank(message = "description is required.")
        @Size(max = BoardDraftRequest.MAX_DESCRIPTION_LENGTH,
                message = "description must not exceed 4000 characters.") String description,
        @Min(1) @Max(100) Integer teamSize,
        LocalDate deadline,
        @Pattern(regexp = "en|vi", message = "language must be en or vi") String language,
        @Size(max = 64) String timeZone) {

    public BoardDraftRequest(UUID workspaceId, String description) {
        this(workspaceId, description, null, null, null, null);
    }

    public BoardDraftRequest(UUID workspaceId, String description, Integer teamSize, LocalDate deadline,
            String language) {
        this(workspaceId, description, teamSize, deadline, language, null);
    }

    public static final int MAX_DESCRIPTION_LENGTH = TaskBreakdownRequest.MAX_DESCRIPTION_LENGTH;
}
