package io.devflow.ai.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Objects;

/** One proposed column in a {@link BoardDraftProposal}. */
public record ProposedBoardColumn(
        @NotBlank @Size(max = ProposedBoardColumn.MAX_NAME_LENGTH) String name,
        @NotNull BoardDraftColumnCategory statusCategory) {

    public static final int MAX_NAME_LENGTH = 100;

    public ProposedBoardColumn {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("column name is required.");
        }
        if (name.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("column name must not exceed " + MAX_NAME_LENGTH + " characters.");
        }
        Objects.requireNonNull(statusCategory, "statusCategory must not be null");
    }
}
