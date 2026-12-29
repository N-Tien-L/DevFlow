package io.devflow.board.api;

import java.time.LocalDate;

/** One daily burndown point comparing ideal vs actual remaining story points and tasks. */
public record BurndownDayPoint(
        LocalDate date,
        double idealRemainingPoints,
        Integer actualRemainingPoints,
        double idealRemainingTasks,
        Integer actualRemainingTasks) {
}
