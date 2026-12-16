package io.devflow.board.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** One reviewed column inside {@link CreateBoardFromDraftRequest}. */
public record DraftColumnInput(
        @NotBlank @Size(max = 100) String name,
        @NotNull ColumnStatusCategory statusCategory) {
}
