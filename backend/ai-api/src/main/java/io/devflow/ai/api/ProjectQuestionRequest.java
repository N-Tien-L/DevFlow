package io.devflow.ai.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/**
 * A question in words, or a filter the reader changed by hand. With both, the filter is what the words were turned into.
 *
 * @param boardId  the board to answer for, {@code null} for the whole workspace
 * @param filter   runs as it is, without any interpretation or AI
 * @param previous filter of the answer before, which a follow-up changes
 * @param language en or vi, for the words the AI writes
 */
public record ProjectQuestionRequest(
        @NotNull UUID workspaceId,
        UUID boardId,
        @Size(max = MAX_QUESTION_LENGTH) String question,
        @Valid ProjectFilter filter,
        @Valid ProjectFilter previous,
        @Size(max = 64) String timeZone,
        @Pattern(regexp = "en|vi") String language) {

    public static final int MAX_QUESTION_LENGTH = 500;
}
