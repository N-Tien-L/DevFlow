package io.devflow.board.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Reviewed tasks that are created together or not at all.
 *
 * @param planId   chosen by the client for one reviewed plan. Sending it again returns the tasks that already exist
 * @param proposed how many tasks the model proposed, for counting only
 * @param edited   how many of the proposed tasks the user changed, for counting only
 */
public record PlannedTasksRequest(@NotNull UUID planId, @NotNull UUID columnId,
        @NotNull @Size(min = 1, max = 6) List<@NotNull @Valid Task> tasks,
        @Min(0) @Max(6) Integer proposed, @Min(0) @Max(6) Integer edited) {

    public PlannedTasksRequest(UUID planId, UUID columnId, List<@NotNull @Valid Task> tasks) {
        this(planId, columnId, tasks, null, null);
    }

    /** @param sprintId a sprint of the same board that is not completed, or {@code null} */
    public record Task(@NotBlank @Size(max = 200) String title, @Size(max = 4_000) String description,
            TaskPriority priority, UUID assigneeId, Instant dueDate, UUID sprintId, Integer storyPoints,
            @Size(max = 10) List<@NotBlank @Size(max = 200) String> checklist) {
    }
}
