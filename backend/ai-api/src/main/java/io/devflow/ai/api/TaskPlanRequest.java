package io.devflow.ai.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/**
 * Work to plan, in the words of the user.
 *
 * @param boardId       where the tasks will go, may be {@code null}
 * @param answers       to the questions of an earlier reply. With answers no further question is asked
 * @param ignoreSimilar the user has seen the similar tasks and wants a plan anyway
 * @param taskId        the task to split, may be {@code null}
 */
public record TaskPlanRequest(
        @NotNull UUID workspaceId,
        UUID boardId,
        @NotBlank @Size(max = TaskBreakdownRequest.MAX_DESCRIPTION_LENGTH) String request,
        @Size(max = 3) List<@NotNull @jakarta.validation.Valid Answer> answers,
        boolean ignoreSimilar,
        @Pattern(regexp = "en|vi", message = "language must be en or vi") String language,
        UUID taskId) {

    public record Answer(@NotBlank @Size(max = 300) String question, @NotBlank @Size(max = 500) String answer) {
    }
}
