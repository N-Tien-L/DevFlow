package io.devflow.board.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * Reviewed draft payload for {@code POST /api/v1/workspaces/{workspaceId}/boards/from-draft} (T-073).
 * Creates the board, ordered columns (with {@link ColumnStatusCategory}), and ordered starter tasks atomically.
 */
public record CreateBoardFromDraftRequest(
        @NotBlank @Size(max = CreateBoardFromDraftRequest.MAX_BOARD_NAME_LENGTH) String name,
        @NotNull @Size(min = CreateBoardFromDraftRequest.MIN_COLUMNS,
                max = CreateBoardFromDraftRequest.MAX_COLUMNS) List<@Valid DraftColumnInput> columns,
        @NotNull @Size(min = CreateBoardFromDraftRequest.MIN_TASKS,
                max = CreateBoardFromDraftRequest.MAX_TASKS) List<@Valid DraftTaskInput> tasks) {

    public static final int MAX_BOARD_NAME_LENGTH = 100;
    public static final int MIN_COLUMNS = 2;
    public static final int MAX_COLUMNS = 6;
    public static final int MIN_TASKS = 1;
    public static final int MAX_TASKS = 12;
}
