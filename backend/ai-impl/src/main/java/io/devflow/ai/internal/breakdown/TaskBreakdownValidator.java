package io.devflow.ai.internal.breakdown;

import static io.devflow.ai.api.TaskBreakdownProposal.MAX_CHECKLIST_ITEMS;
import static io.devflow.ai.api.TaskBreakdownProposal.MAX_CHECKLIST_ITEM_LENGTH;
import static io.devflow.ai.api.TaskBreakdownProposal.MAX_DESCRIPTION_LENGTH;
import static io.devflow.ai.api.TaskBreakdownProposal.MAX_SUBTASKS;
import static io.devflow.ai.api.TaskBreakdownProposal.MAX_TITLE_LENGTH;
import static io.devflow.ai.api.TaskBreakdownProposal.MIN_SUBTASKS;

import io.devflow.ai.api.TaskBreakdownProposal;
import io.devflow.ai.api.TaskBreakdownProposal.ProposedTask;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Checks a model answer against the proposal contract and returns a normalized copy: control characters
 * removed, whitespace trimmed (and collapsed in single-line fields). Anything outside the limits rejects
 * the whole answer; nothing is truncated or partially returned. Rejection messages name only failed
 * rules, indices, and bounds (never raw proposal text), so they are safe to log and embed in repair
 * prompts.
 */
final class TaskBreakdownValidator {

    static final int MAX_LOGGED_ERRORS = TaskBreakdownPrompts.MAX_REPAIR_DIAGNOSTICS;

    // Control characters except tab and newline; also strips CR so line endings are uniform.
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}&&[^\\n\\t]]");
    private static final Pattern WHITESPACE_RUN = Pattern.compile("\\s+");

    /** Outcome of validating a candidate proposal, collecting all {@code [HARD]} contract violations. */
    record ValidationResult(TaskBreakdownProposal normalized, List<String> errors) {
        ValidationResult {
            errors = errors == null ? List.of() : List.copyOf(errors);
        }

        boolean valid() {
            return errors.isEmpty() && normalized != null;
        }
    }

    private TaskBreakdownValidator() {
    }

    static TaskBreakdownProposal normalize(TaskBreakdownProposal proposal) {
        ValidationResult result = validateWithDetails(proposal);
        if (!result.valid()) {
            throw new AiMalformedOutputException(summarizeErrors(result.errors()));
        }
        return result.normalized();
    }

    static String summarizeErrors(List<String> errors) {
        if (errors == null || errors.isEmpty()) {
            return "";
        }
        if (errors.size() <= MAX_LOGGED_ERRORS) {
            return String.join("; ", errors);
        }
        int extra = errors.size() - MAX_LOGGED_ERRORS;
        return String.join("; ", errors.subList(0, MAX_LOGGED_ERRORS)) + "; (+" + extra + " more)";
    }

    static ValidationResult validateWithDetails(TaskBreakdownProposal proposal) {
        List<ProposedTask> subtasks = proposal == null ? null : proposal.subtasks();
        if (subtasks == null) {
            return new ValidationResult(null, List.of(
                    "[HARD] subtasks: missing subtasks array (allowed " + MIN_SUBTASKS + "-" + MAX_SUBTASKS + ")."));
        }

        List<String> errors = new ArrayList<>();
        int count = subtasks.size();
        if (count < MIN_SUBTASKS) {
            errors.add("[HARD] subtasks: count is " + count + " (allowed " + MIN_SUBTASKS + "-" + MAX_SUBTASKS
                    + "); split or add to reach at least " + MIN_SUBTASKS + " subtasks.");
        } else if (count > MAX_SUBTASKS) {
            errors.add("[HARD] subtasks: count is " + count + " (allowed " + MIN_SUBTASKS + "-" + MAX_SUBTASKS
                    + "); merge or reduce to at most " + MAX_SUBTASKS + " subtasks.");
        }

        List<ProposedTask> normalized = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            ProposedTask subtask = subtasks.get(i);
            String prefix = "subtasks[" + i + "]";
            if (subtask == null) {
                errors.add("[HARD] " + prefix + ": subtask entry is null.");
                continue;
            }
            String title = cleanSingleLine(subtask.title());
            checkLength(title, MAX_TITLE_LENGTH, prefix + ".title", errors);

            String description = cleanText(subtask.description());
            checkLength(description, MAX_DESCRIPTION_LENGTH, prefix + ".description", errors);

            List<String> checklist = validateChecklist(subtask.checklist(), prefix + ".checklist", errors);
            if (errors.isEmpty()) {
                normalized.add(new ProposedTask(title, description, checklist));
            }
        }
        return errors.isEmpty()
                ? new ValidationResult(new TaskBreakdownProposal(normalized), List.of())
                : new ValidationResult(null, errors);
    }

    private static List<String> validateChecklist(List<String> items, String fieldPath, List<String> errors) {
        if (items == null || items.isEmpty()) {
            errors.add("[HARD] " + fieldPath + ": has 0 items (allowed 1-" + MAX_CHECKLIST_ITEMS + ").");
            return List.of();
        }
        if (items.size() > MAX_CHECKLIST_ITEMS) {
            errors.add("[HARD] " + fieldPath + ": has " + items.size() + " items (allowed 1-"
                    + MAX_CHECKLIST_ITEMS + ").");
        }
        List<String> normalized = new ArrayList<>(items.size());
        for (int j = 0; j < items.size(); j++) {
            String cleaned = cleanSingleLine(items.get(j));
            checkLength(cleaned, MAX_CHECKLIST_ITEM_LENGTH, fieldPath + "[" + j + "]", errors);
            if (errors.isEmpty()) {
                normalized.add(cleaned);
            }
        }
        return normalized;
    }

    private static String cleanSingleLine(String value) {
        return value == null ? "" : WHITESPACE_RUN.matcher(CONTROL.matcher(value).replaceAll(""))
                .replaceAll(" ").strip();
    }

    private static String cleanText(String value) {
        return value == null ? "" : CONTROL.matcher(value).replaceAll("").strip();
    }

    private static void checkLength(String value, int maxLength, String fieldPath, List<String> errors) {
        if (value.isEmpty()) {
            errors.add("[HARD] " + fieldPath + ": field is empty. Provide a concrete non-empty value (1-"
                    + maxLength + " chars).");
        } else if (value.length() > maxLength) {
            int delta = value.length() - maxLength;
            errors.add("[HARD] " + fieldPath + ": length is " + value.length() + " chars (max " + maxLength
                    + "). Shorten by at least " + delta + " chars.");
        }
    }
}
