package io.devflow.ai.api;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Structured, editable AI summary of a card's discussion and optional Git/CI context (T-073). Read-only proposal:
 * never persisted to the board. Server-owned metadata ({@code workspaceId}, {@code taskId}, comment counts,
 * {@code truncated}, {@code selectionStrategy}, {@code gitContextIncluded}, {@code gitContext}) is always populated
 * by backend code and never taken from model output.
 */
public record TaskSummaryProposal(
        @NotNull UUID workspaceId,
        @NotNull UUID taskId,
        @NotBlank @Size(max = TaskSummaryProposal.MAX_OVERVIEW_LENGTH) String overview,
        @NotNull @Size(max = TaskSummaryProposal.MAX_ITEMS_PER_SECTION) List<String> decisions,
        @NotNull @Size(max = TaskSummaryProposal.MAX_ITEMS_PER_SECTION) List<String> openQuestions,
        @NotNull @Size(max = TaskSummaryProposal.MAX_ITEMS_PER_SECTION) List<String> nextActions,
        @Min(0) int includedCommentCount,
        @Min(0) int totalCommentCount,
        boolean truncated,
        @NotNull TaskSummarySelectionStrategy selectionStrategy,
        boolean gitContextIncluded,
        TaskSummaryGitContext gitContext) {

    public static final int MAX_OVERVIEW_LENGTH = 600;
    public static final int MAX_ITEMS_PER_SECTION = 6;
    public static final int MAX_ITEM_LENGTH = 240;

    public TaskSummaryProposal {
        Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        Objects.requireNonNull(taskId, "taskId must not be null");
        if (overview == null || overview.isBlank()) {
            throw new IllegalArgumentException("overview is required.");
        }
        if (overview.length() > MAX_OVERVIEW_LENGTH) {
            throw new IllegalArgumentException("overview must not exceed " + MAX_OVERVIEW_LENGTH + " characters.");
        }
        decisions = List.copyOf(requireBoundedItems("decisions", decisions));
        openQuestions = List.copyOf(requireBoundedItems("openQuestions", openQuestions));
        nextActions = List.copyOf(requireBoundedItems("nextActions", nextActions));
        if (includedCommentCount < 0 || totalCommentCount < 0 || includedCommentCount > totalCommentCount) {
            throw new IllegalArgumentException("Invalid comment counts.");
        }
        Objects.requireNonNull(selectionStrategy, "selectionStrategy must not be null");
        if (!gitContextIncluded && gitContext != null) {
            throw new IllegalArgumentException("gitContext must be null when gitContextIncluded is false.");
        }
    }

    private static List<String> requireBoundedItems(String field, List<String> items) {
        if (items == null) {
            return List.of();
        }
        if (items.size() > MAX_ITEMS_PER_SECTION) {
            throw new IllegalArgumentException(field + " must contain at most " + MAX_ITEMS_PER_SECTION + " items.");
        }
        for (String item : items) {
            if (item == null || item.isBlank()) {
                throw new IllegalArgumentException(field + " items must not be blank.");
            }
            if (item.length() > MAX_ITEM_LENGTH) {
                throw new IllegalArgumentException(field + " items must not exceed " + MAX_ITEM_LENGTH + " characters.");
            }
        }
        return items;
    }
}
