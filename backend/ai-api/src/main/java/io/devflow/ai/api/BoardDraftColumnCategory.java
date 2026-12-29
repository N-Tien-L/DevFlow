package io.devflow.ai.api;

/**
 * Column status category proposed in a {@link BoardDraftProposal}. Wire values match
 * {@code io.devflow.board.api.ColumnStatusCategory} while keeping {@code ai-api} independent of {@code board-api}.
 */
public enum BoardDraftColumnCategory {
    TODO,
    IN_PROGRESS,
    IN_REVIEW,
    DONE
}
