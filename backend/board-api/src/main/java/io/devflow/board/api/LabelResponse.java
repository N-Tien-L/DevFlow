package io.devflow.board.api;

import java.util.UUID;

/** One entry of a board's label catalog. */
public record LabelResponse(
        UUID id,
        UUID boardId,
        String name,
        String color) {
}