package io.devflow.ai.internal.summary;

import static io.devflow.ai.api.TaskSummaryProposal.MAX_ITEMS_PER_SECTION;
import static io.devflow.ai.api.TaskSummaryProposal.MAX_ITEM_LENGTH;
import static io.devflow.ai.api.TaskSummaryProposal.MAX_OVERVIEW_LENGTH;

import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.security.AiTextSanitizer;
import java.util.ArrayList;
import java.util.List;

/**
 * Validates and normalizes {@link TaskSummaryLlmDraft} against {@link io.devflow.ai.api.TaskSummaryProposal} caps
 * (T-073 D5). Out-of-range answers are rejected rather than truncated, and exception messages name only the failed
 * rule so no model text is logged.
 */
final class TaskSummaryValidator {

    private TaskSummaryValidator() {
    }

    static TaskSummaryLlmDraft normalize(TaskSummaryLlmDraft draft) {
        if (draft == null) {
            throw new AiMalformedOutputException("answer empty or did not match TaskSummaryLlmDraft");
        }
        String overview = normalizeOverview(draft.overview());
        List<String> decisions = normalizeSection("decisions", draft.decisions());
        List<String> openQuestions = normalizeSection("openQuestions", draft.openQuestions());
        List<String> nextActions = normalizeSection("nextActions", draft.nextActions());
        return new TaskSummaryLlmDraft(overview, decisions, openQuestions, nextActions);
    }

    private static String normalizeOverview(String value) {
        String cleaned = AiTextSanitizer.sanitizeSingleLine(value);
        if (cleaned.isEmpty() || cleaned.length() > MAX_OVERVIEW_LENGTH) {
            throw new AiMalformedOutputException("overview length outside 1-" + MAX_OVERVIEW_LENGTH);
        }
        return cleaned;
    }

    private static List<String> normalizeSection(String field, List<String> items) {
        if (items == null) {
            throw new AiMalformedOutputException(field + " is required");
        }
        if (items.size() > MAX_ITEMS_PER_SECTION) {
            throw new AiMalformedOutputException(field + " count outside 0-" + MAX_ITEMS_PER_SECTION);
        }
        List<String> normalized = new ArrayList<>(items.size());
        for (String item : items) {
            String cleaned = AiTextSanitizer.sanitizeSingleLine(item);
            if (cleaned.isEmpty() || cleaned.length() > MAX_ITEM_LENGTH) {
                throw new AiMalformedOutputException(field + " item length outside 1-" + MAX_ITEM_LENGTH);
            }
            normalized.add(cleaned);
        }
        return List.copyOf(normalized);
    }
}
