package io.devflow.board.api;

import java.util.UUID;

/** Task count summary for one column on a board. */
public record BoardProgressColumnMetric(
        UUID columnId,
        String name,
        ColumnStatusCategory statusCategory,
        long taskCount) {
}
