package io.devflow.board.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

/** Request payload for creating a planned sprint on a board. */
public record CreateSprintRequest(
        @NotBlank(message = "name is required")
        @Size(max = 120, message = "name must be at most 120 characters")
        String name,
        @Size(max = 1000, message = "goal must be at most 1000 characters")
        String goal,
        LocalDate startDate,
        LocalDate endDate) {
}
