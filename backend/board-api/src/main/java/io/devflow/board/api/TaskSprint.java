package io.devflow.board.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * The sprint a task is planned in.
 *
 * @param status {@code PLANNED}, {@code ACTIVE} or {@code COMPLETED}
 */
public record TaskSprint(UUID id, String name, String status, LocalDate startDate, LocalDate endDate) {
}
