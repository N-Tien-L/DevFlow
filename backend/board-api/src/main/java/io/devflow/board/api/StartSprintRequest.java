package io.devflow.board.api;

import jakarta.validation.constraints.Size;
import java.time.LocalDate;

/** Optional payload accepted when starting a planned sprint. */
public record StartSprintRequest(
        LocalDate startDate,
        LocalDate endDate,
        @Size(max = 1000, message = "goal must be at most 1000 characters")
        String goal) {
}
