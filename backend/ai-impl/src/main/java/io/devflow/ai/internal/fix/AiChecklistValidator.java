package io.devflow.ai.internal.fix;

import io.devflow.ai.api.AiChecklistProposal;
import io.devflow.ai.internal.ask.Folding;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.security.AiTextSanitizer;
import io.devflow.ai.internal.security.PromptDefense;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Checks a checklist answer against the board's own checklist rules (T-060 D2/D3): 1-10 items, each 1-255 characters
 * after trimming, matching {@code TaskChecklistService.MAX_ITEMS_PER_TASK} and its 255-character title cap.
 *
 * <p>Items are normalized (control characters and line breaks removed, whitespace collapsed, trimmed). An answer
 * outside the bounds rejects the whole proposal; nothing is truncated and no item is silently dropped, so the user
 * reviews exactly what the model proposed. Rejection messages name the rule only.
 */
final class AiChecklistValidator {

    // Control characters except tab and newline; a checklist item is single-line, so both are collapsed too.
    private static final Pattern CONTROL = Pattern.compile("\\p{Cntrl}");
    private static final Pattern WHITESPACE_RUN = Pattern.compile("\\s+");

    private AiChecklistValidator() {
    }

    static AiChecklistDraft normalize(AiChecklistDraft draft) {
        if (draft == null) {
            throw new AiMalformedOutputException("answer empty or did not match AiChecklistDraft");
        }
        List<String> items = draft.items();
        if (items == null || items.isEmpty() || items.size() > AiChecklistProposal.MAX_ITEMS) {
            throw new AiMalformedOutputException("items count outside 1-" + AiChecklistProposal.MAX_ITEMS);
        }
        List<String> normalized = new ArrayList<>(items.size());
        for (String item : items) {
            normalized.add(item(item));
        }
        return new AiChecklistDraft(List.copyOf(normalized));
    }

    /** Drops items that repeat an existing one or each other. An answer with nothing new is unusable. */
    static AiChecklistDraft withoutRepeats(AiChecklistDraft draft, List<String> existing) {
        var known = new HashSet<String>();
        existing.forEach(title -> known.add(key(title)));
        List<String> fresh = draft.items().stream().map(PromptDefense::stripEchoedDatamarkers)
                .filter(item -> known.add(key(item))).toList();
        if (fresh.isEmpty()) {
            throw new AiMalformedOutputException("every item is in the checklist already");
        }
        return new AiChecklistDraft(fresh);
    }

    /** Text without a Latin letter or digit folds to nothing, so it is compared as it is. */
    private static String key(String item) {
        String folded = Folding.fold(item);
        return folded.isEmpty() ? item.strip() : folded;
    }

    private static String item(String item) {
        String cleaned = item == null ? "" : WHITESPACE_RUN.matcher(CONTROL.matcher(item).replaceAll(""))
                .replaceAll(" ").strip();
        cleaned = AiTextSanitizer.withoutCodeMarks(cleaned);
        if (cleaned.isEmpty() || cleaned.length() > AiChecklistProposal.MAX_ITEM_LENGTH) {
            throw new AiMalformedOutputException("items item length outside 1-" + AiChecklistProposal.MAX_ITEM_LENGTH);
        }
        return cleaned;
    }
}
