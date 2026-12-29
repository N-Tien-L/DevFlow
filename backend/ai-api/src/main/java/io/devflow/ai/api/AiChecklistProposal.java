package io.devflow.ai.api;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A reviewable AI checklist proposal for one task (T-060 D2). It is only a proposal: the AI module has no write path
 * to the board, so nothing is persisted until the user confirms items through the existing Board endpoint
 * {@code POST /api/v1/tasks/{taskId}/checklist-items}.
 *
 * <p>Items are trimmed, must be 1-{@value #MAX_ITEMS} in number and each 1-{@value #MAX_ITEM_LENGTH} characters long
 * (the same cap as the board's checklist service), and an answer outside those bounds is rejected rather than
 * truncated.
 *
 * @param workspaceId workspace the task belongs to; never accepted from the client
 * @param taskId      DevFlow task the proposal is for
 * @param items       1-{@value #MAX_ITEMS} checklist item texts
 * @param answerId    names this answer in a later report of what became of it; null when none can be made
 */
public record AiChecklistProposal(
        @NotNull UUID workspaceId,
        @NotNull UUID taskId,
        @NotNull @Size(min = 1, max = AiChecklistProposal.MAX_ITEMS) List<String> items,
        UUID answerId) {

    public static final int MAX_ITEMS = 10;
    public static final int MAX_ITEM_LENGTH = 255;

    /** A proposal that nobody can report on. */
    public AiChecklistProposal(UUID workspaceId, UUID taskId, List<String> items) {
        this(workspaceId, taskId, items, null);
    }

    public AiChecklistProposal {
        Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        Objects.requireNonNull(taskId, "taskId must not be null");
        if (items == null) {
            throw new IllegalArgumentException("items are required.");
        }
        if (items.isEmpty() || items.size() > MAX_ITEMS) {
            throw new IllegalArgumentException("items must contain between 1 and " + MAX_ITEMS + " items.");
        }
        List<String> trimmed = new ArrayList<>(items.size());
        for (String item : items) {
            if (item == null) {
                throw new IllegalArgumentException("items must not contain null entries.");
            }
            String value = item.strip();
            if (value.isEmpty()) {
                throw new IllegalArgumentException("items must not be blank.");
            }
            if (value.length() > MAX_ITEM_LENGTH) {
                throw new IllegalArgumentException("items must not exceed " + MAX_ITEM_LENGTH + " characters.");
            }
            trimmed.add(value);
        }
        items = List.copyOf(trimmed);
    }
}
