package io.devflow.board.api;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** One reviewed starter task inside {@link CreateBoardFromDraftRequest}. */
public record DraftTaskInput(
        @NotNull @Min(0) Integer columnIndex,
        @NotBlank @Size(max = 200) String title,
        @Size(max = 1000) String description) {
}
