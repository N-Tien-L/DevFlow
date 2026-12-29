package io.devflow.ai.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Editable AI board draft generated from a project description (T-073). Read-only proposal: nothing is created until
 * the user submits a reviewed payload to Board's atomic save endpoint.
 */
public record BoardDraftProposal(
        @NotNull UUID workspaceId,
        @NotBlank @Size(max = BoardDraftProposal.MAX_SOURCE_SUMMARY_LENGTH) String sourceDescriptionSummary,
        @NotBlank @Size(max = BoardDraftProposal.MAX_BOARD_NAME_LENGTH) String boardName,
        @NotNull @Size(min = BoardDraftProposal.MIN_COLUMNS, max = BoardDraftProposal.MAX_COLUMNS) List<ProposedBoardColumn> columns,
        @NotNull @Size(min = BoardDraftProposal.MIN_TASKS, max = BoardDraftProposal.MAX_TASKS) List<ProposedBoardTask> tasks) {

    public static final int MAX_SOURCE_SUMMARY_LENGTH = 300;
    public static final int MAX_BOARD_NAME_LENGTH = 100;
    public static final int MIN_COLUMNS = 2;
    public static final int MAX_COLUMNS = 6;
    public static final int MIN_TASKS = 1;
    public static final int MAX_TASKS = 12;

    public BoardDraftProposal {
        Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        if (sourceDescriptionSummary == null || sourceDescriptionSummary.isBlank()) {
            throw new IllegalArgumentException("sourceDescriptionSummary is required.");
        }
        if (sourceDescriptionSummary.length() > MAX_SOURCE_SUMMARY_LENGTH) {
            throw new IllegalArgumentException(
                    "sourceDescriptionSummary must not exceed " + MAX_SOURCE_SUMMARY_LENGTH + " characters.");
        }
        if (boardName == null || boardName.isBlank()) {
            throw new IllegalArgumentException("boardName is required.");
        }
        if (boardName.length() > MAX_BOARD_NAME_LENGTH) {
            throw new IllegalArgumentException(
                    "boardName must not exceed " + MAX_BOARD_NAME_LENGTH + " characters.");
        }
        Objects.requireNonNull(columns, "columns must not be null");
        if (columns.size() < MIN_COLUMNS || columns.size() > MAX_COLUMNS) {
            throw new IllegalArgumentException(
                    "columns must contain between " + MIN_COLUMNS + " and " + MAX_COLUMNS + " items.");
        }
        Set<String> normalizedColumnNames = new HashSet<>();
        for (ProposedBoardColumn column : columns) {
            Objects.requireNonNull(column, "column must not be null");
            String normalized = column.name().trim().toLowerCase(Locale.ROOT);
            if (!normalizedColumnNames.add(normalized)) {
                throw new IllegalArgumentException("Duplicate column name: " + column.name());
            }
        }
        columns = List.copyOf(columns);

        Objects.requireNonNull(tasks, "tasks must not be null");
        if (tasks.size() < MIN_TASKS || tasks.size() > MAX_TASKS) {
            throw new IllegalArgumentException(
                    "tasks must contain between " + MIN_TASKS + " and " + MAX_TASKS + " items.");
        }
        for (ProposedBoardTask task : tasks) {
            Objects.requireNonNull(task, "task must not be null");
            if (task.columnIndex() < 0 || task.columnIndex() >= columns.size()) {
                throw new IllegalArgumentException(
                        "task columnIndex out of range: " + task.columnIndex());
            }
        }
        tasks = List.copyOf(tasks);
    }
}
