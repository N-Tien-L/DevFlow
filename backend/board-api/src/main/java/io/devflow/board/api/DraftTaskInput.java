package io.devflow.board.api;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** One reviewed starter task inside {@link CreateBoardFromDraftRequest}. */
public record DraftTaskInput(
        @NotNull @Min(0) Integer columnIndex,
        @NotBlank @Size(max = 200) String title,
        @Size(max = 1000) String description,
        TaskPriority priority,
        @Size(max = DraftTaskInput.MAX_CHECKLIST_ITEMS)
        List<@NotBlank @Size(max = DraftTaskInput.MAX_CHECKLIST_ITEM_LENGTH) String> checklist) {

    public static final int MAX_CHECKLIST_ITEMS = 5;
    public static final int MAX_CHECKLIST_ITEM_LENGTH = 200;

    public DraftTaskInput(Integer columnIndex, String title, String description) {
        this(columnIndex, title, description, null, null);
    }
}
