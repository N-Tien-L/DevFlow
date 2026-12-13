package io.devflow.board.api;

import java.util.UUID;

/** Per-column WIP limit and active task count summary returned by the board schedule endpoint. */
public record BoardScheduleColumnItem(
        UUID columnId,
        String name,
        ColumnStatusCategory statusCategory,
        Integer wipLimit,
        int activeTaskCount,
        boolean wipExceeded) {

    public BoardScheduleColumnItem {
        if (activeTaskCount < 0) {
            throw new IllegalArgumentException("activeTaskCount must not be negative");
        }
    }
}
