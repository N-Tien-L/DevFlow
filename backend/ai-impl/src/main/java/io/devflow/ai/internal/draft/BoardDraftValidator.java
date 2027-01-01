package io.devflow.ai.internal.draft;

import static io.devflow.ai.api.BoardDraftProposal.MAX_BOARD_NAME_LENGTH;
import static io.devflow.ai.api.BoardDraftProposal.MAX_COLUMNS;
import static io.devflow.ai.api.BoardDraftProposal.MAX_SOURCE_SUMMARY_LENGTH;
import static io.devflow.ai.api.BoardDraftProposal.MAX_TASKS;
import static io.devflow.ai.api.BoardDraftProposal.MIN_COLUMNS;
import static io.devflow.ai.api.BoardDraftProposal.MIN_TASKS;
import static io.devflow.ai.api.ProposedBoardColumn.MAX_NAME_LENGTH;
import static io.devflow.ai.api.ProposedBoardTask.MAX_CHECKLIST_ITEMS;
import static io.devflow.ai.api.ProposedBoardTask.MAX_CHECKLIST_ITEM_LENGTH;
import static io.devflow.ai.api.ProposedBoardTask.MAX_DESCRIPTION_LENGTH;
import static io.devflow.ai.api.ProposedBoardTask.MAX_TITLE_LENGTH;
import static io.devflow.ai.api.ProposedBoardTask.PRIORITIES;

import io.devflow.ai.api.BoardDraftColumnCategory;
import io.devflow.ai.api.BoardDraftProposal;
import io.devflow.ai.api.ProposedBoardColumn;
import io.devflow.ai.api.ProposedBoardTask;
import io.devflow.ai.internal.draft.BoardDraftLlmOutput.RawColumn;
import io.devflow.ai.internal.draft.BoardDraftLlmOutput.RawTask;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.security.AiTextSanitizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Validates and normalizes {@link BoardDraftLlmOutput} against {@link BoardDraftProposal} and Board save invariants
 * (T-073 D5). Out-of-range answers are rejected rather than truncated so a draft returned to the user is always
 * directly saveable, and exception messages name only the failed rule so no model text is logged.
 */
final class BoardDraftValidator {

    static final int MAX_UNPLANNABLE_REASON_LENGTH = 240;
    static final String DEFAULT_UNPLANNABLE_REASON =
            "The project description does not contain enough actionable scope to draft a board.";

    private BoardDraftValidator() {
    }

    static BoardDraftLlmOutput normalize(BoardDraftLlmOutput draft) {
        if (draft == null || draft.plannable() == null) {
            throw new AiMalformedOutputException("plannable flag missing");
        }
        if (Boolean.FALSE.equals(draft.plannable())) {
            String reason = AiTextSanitizer.sanitizeSingleLine(draft.unplannableReason());
            if (reason.isEmpty()) {
                reason = DEFAULT_UNPLANNABLE_REASON;
            } else if (reason.length() > MAX_UNPLANNABLE_REASON_LENGTH) {
                reason = AiTextSanitizer.truncateWithEllipsis(reason, MAX_UNPLANNABLE_REASON_LENGTH);
            }
            return new BoardDraftLlmOutput(Boolean.FALSE, reason, null, null, List.of(), List.of());
        }

        String sourceSummary = requireSingleLine(
                draft.sourceDescriptionSummary(), MAX_SOURCE_SUMMARY_LENGTH, "sourceDescriptionSummary");
        String boardName = requireSingleLine(draft.boardName(), MAX_BOARD_NAME_LENGTH, "boardName");
        List<RawColumn> normalizedColumns = normalizeColumns(draft.columns());
        List<RawTask> normalizedTasks = normalizeTasks(draft.tasks(), normalizedColumns.size());
        normalizedTasks = relocateFinishedTasks(normalizedColumns, normalizedTasks);

        return new BoardDraftLlmOutput(
                Boolean.TRUE,
                null,
                sourceSummary,
                boardName,
                normalizedColumns,
                normalizedTasks);
    }

    static BoardDraftProposal toProposal(UUID workspaceId, BoardDraftLlmOutput normalized) {
        List<ProposedBoardColumn> columns = normalized.columns().stream()
                .map(col -> new ProposedBoardColumn(col.name(), BoardDraftColumnCategory.valueOf(col.statusCategory())))
                .toList();
        List<ProposedBoardTask> tasks = normalized.tasks().stream()
                .map(task -> new ProposedBoardTask(
                        task.columnIndex(), task.title(), task.description(), task.priority(), task.checklist()))
                .toList();
        return new BoardDraftProposal(
                workspaceId,
                normalized.sourceDescriptionSummary(),
                normalized.boardName(),
                columns,
                tasks);
    }

    private static List<RawColumn> normalizeColumns(List<RawColumn> columns) {
        if (columns == null || columns.size() < MIN_COLUMNS || columns.size() > MAX_COLUMNS) {
            throw new AiMalformedOutputException("columns count outside " + MIN_COLUMNS + "-" + MAX_COLUMNS);
        }
        Set<String> seenNames = new HashSet<>();
        List<RawColumn> normalized = new ArrayList<>(columns.size());
        for (RawColumn column : columns) {
            if (column == null) {
                throw new AiMalformedOutputException("null column");
            }
            String name = requireSingleLine(column.name(), MAX_NAME_LENGTH, "column name");
            String dedupKey = name.toLowerCase(Locale.ROOT);
            if (!seenNames.add(dedupKey)) {
                throw new AiMalformedOutputException("duplicate column name");
            }
            String category = normalizeCategory(column.statusCategory());
            normalized.add(new RawColumn(name, category));
        }
        return List.copyOf(normalized);
    }

    private static List<RawTask> normalizeTasks(List<RawTask> tasks, int columnCount) {
        if (tasks == null || tasks.size() < MIN_TASKS || tasks.size() > MAX_TASKS) {
            throw new AiMalformedOutputException("tasks count outside " + MIN_TASKS + "-" + MAX_TASKS);
        }
        List<RawTask> normalized = new ArrayList<>(tasks.size());
        for (RawTask task : tasks) {
            if (task == null) {
                throw new AiMalformedOutputException("null task");
            }
            Integer columnIndex = task.columnIndex();
            if (columnIndex == null || columnIndex < 0 || columnIndex >= columnCount) {
                throw new AiMalformedOutputException("task columnIndex out of range");
            }
            String title = requireSingleLine(task.title(), MAX_TITLE_LENGTH, "task title");
            String description = optionalText(task.description(), MAX_DESCRIPTION_LENGTH, "task description");
            String priority = normalizedPriority(task.priority());
            List<String> checklist = normalizedChecklist(task.checklist());
            normalized.add(new RawTask(columnIndex, title, description, priority, checklist));
        }
        return List.copyOf(normalized);
    }

    private static List<RawTask> relocateFinishedTasks(List<RawColumn> columns, List<RawTask> tasks) {
        int firstTodo = -1;
        int firstNotDone = -1;
        for (int index = 0; index < columns.size(); index++) {
            String category = columns.get(index).statusCategory();
            if (firstTodo < 0 && BoardDraftColumnCategory.TODO.name().equals(category)) {
                firstTodo = index;
            }
            if (firstNotDone < 0 && !BoardDraftColumnCategory.DONE.name().equals(category)) {
                firstNotDone = index;
            }
        }
        int target = firstTodo >= 0 ? firstTodo : firstNotDone;
        List<RawTask> relocated = new ArrayList<>(tasks.size());
        for (RawTask task : tasks) {
            boolean finished = BoardDraftColumnCategory.DONE.name()
                    .equals(columns.get(task.columnIndex()).statusCategory());
            if (!finished) {
                relocated.add(task);
                continue;
            }
            if (target < 0) {
                throw new AiMalformedOutputException("task in a done column without a work column");
            }
            relocated.add(new RawTask(target, task.title(), task.description(),
                    task.priority(), task.checklist()));
        }
        return List.copyOf(relocated);
    }

    private static String normalizedPriority(String rawPriority) {
        if (rawPriority == null) {
            return null;
        }
        String candidate = AiTextSanitizer.sanitizeSingleLine(rawPriority).toUpperCase(Locale.ROOT);
        return PRIORITIES.contains(candidate) ? candidate : null;
    }

    private static List<String> normalizedChecklist(List<String> rawItems) {
        if (rawItems == null) {
            return List.of();
        }
        List<String> items = new ArrayList<>();
        for (String rawItem : rawItems) {
            String cleaned = AiTextSanitizer.sanitizeSingleLine(rawItem);
            if (!cleaned.isEmpty()) {
                items.add(cleaned);
            }
        }
        if (items.size() > MAX_CHECKLIST_ITEMS) {
            throw new AiMalformedOutputException("checklist: at most " + MAX_CHECKLIST_ITEMS);
        }
        if (items.stream().anyMatch(item -> item.length() > MAX_CHECKLIST_ITEM_LENGTH)) {
            throw new AiMalformedOutputException("checklist: at most " + MAX_CHECKLIST_ITEM_LENGTH + " characters");
        }
        return List.copyOf(items);
    }

    private static String normalizeCategory(String rawCategory) {
        String cleaned = AiTextSanitizer.sanitizeSingleLine(rawCategory).toUpperCase(Locale.ROOT);
        for (BoardDraftColumnCategory known : BoardDraftColumnCategory.values()) {
            if (known.name().equals(cleaned)) {
                return known.name();
            }
        }
        throw new AiMalformedOutputException("column statusCategory outside TODO-IN_PROGRESS-IN_REVIEW-DONE");
    }

    private static String requireSingleLine(String value, int maxLength, String field) {
        String cleaned = AiTextSanitizer.sanitizeSingleLine(value);
        if (cleaned.isEmpty() || cleaned.length() > maxLength) {
            throw new AiMalformedOutputException(field + " length outside 1-" + maxLength);
        }
        return cleaned;
    }

    private static String optionalText(String value, int maxLength, String field) {
        if (value == null) {
            return null;
        }
        String cleaned = AiTextSanitizer.sanitize(value);
        if (cleaned.isEmpty()) {
            return null;
        }
        if (cleaned.length() > maxLength) {
            throw new AiMalformedOutputException(field + " length outside 0-" + maxLength);
        }
        return cleaned;
    }
}
