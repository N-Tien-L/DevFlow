package io.devflow.ai.api;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Set;

/** One proposed starter task in a {@link BoardDraftProposal}, referencing its column by 0-based {@code columnIndex}. */
public record ProposedBoardTask(
        @Min(0) int columnIndex,
        @NotBlank @Size(max = ProposedBoardTask.MAX_TITLE_LENGTH) String title,
        @Size(max = ProposedBoardTask.MAX_DESCRIPTION_LENGTH) String description,
        @Pattern(regexp = "LOW|MEDIUM|HIGH|URGENT", message = "priority must be LOW, MEDIUM, HIGH or URGENT.")
        String priority,
        @Size(max = ProposedBoardTask.MAX_CHECKLIST_ITEMS)
        List<@NotBlank @Size(max = ProposedBoardTask.MAX_CHECKLIST_ITEM_LENGTH) String> checklist) {

    public static final int MAX_TITLE_LENGTH = 200;
    public static final int MAX_DESCRIPTION_LENGTH = 1000;
    public static final int MAX_CHECKLIST_ITEMS = 5;
    public static final int MAX_CHECKLIST_ITEM_LENGTH = 200;
    public static final Set<String> PRIORITIES = Set.of("LOW", "MEDIUM", "HIGH", "URGENT");

    public ProposedBoardTask(int columnIndex, String title, String description) {
        this(columnIndex, title, description, null, List.of());
    }

    public ProposedBoardTask {
        if (columnIndex < 0) {
            throw new IllegalArgumentException("columnIndex must not be negative.");
        }
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("task title is required.");
        }
        if (title.length() > MAX_TITLE_LENGTH) {
            throw new IllegalArgumentException("task title must not exceed " + MAX_TITLE_LENGTH + " characters.");
        }
        if (description != null && description.length() > MAX_DESCRIPTION_LENGTH) {
            throw new IllegalArgumentException(
                    "task description must not exceed " + MAX_DESCRIPTION_LENGTH + " characters.");
        }
        if (priority != null && !PRIORITIES.contains(priority)) {
            throw new IllegalArgumentException("priority must be LOW, MEDIUM, HIGH or URGENT.");
        }
        if (checklist == null) {
            checklist = List.of();
        }
        if (checklist.size() > MAX_CHECKLIST_ITEMS) {
            throw new IllegalArgumentException(
                    "task checklist must not contain more than " + MAX_CHECKLIST_ITEMS + " items.");
        }
        for (String item : checklist) {
            if (item == null || item.isBlank()) {
                throw new IllegalArgumentException("task checklist item is required.");
            }
            if (item.length() > MAX_CHECKLIST_ITEM_LENGTH) {
                throw new IllegalArgumentException(
                        "task checklist item must not exceed " + MAX_CHECKLIST_ITEM_LENGTH + " characters.");
            }
        }
        checklist = List.copyOf(checklist);
    }
}
