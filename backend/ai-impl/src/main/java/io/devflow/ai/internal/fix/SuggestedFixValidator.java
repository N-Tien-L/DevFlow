package io.devflow.ai.internal.fix;

import io.devflow.ai.api.DraftPrSuggestion;
import io.devflow.ai.api.SuggestedFix;
import io.devflow.ai.api.SuggestedFixConfidence;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Checks a suggested-fix answer against the remediation contract and returns a normalized copy: control characters
 * removed, whitespace trimmed (and collapsed in single-line fields), the diff keeping its newlines and tabs.
 *
 * <p>Anything outside the caps rejects the whole answer; nothing is truncated or partially returned, so a client never
 * shows a silently shortened remediation (T-060 D3). Rejection messages name the rule only — never answer content — so
 * they are safe to log next to untrusted model output.
 */
final class SuggestedFixValidator {

    // Control characters except tab and newline; also strips CR so line endings are uniform.
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}&&[^\\n\\t]]");
    private static final Pattern WHITESPACE_RUN = Pattern.compile("\\s+");

    private SuggestedFixValidator() {
    }

    static SuggestedFixDraft normalize(SuggestedFixDraft draft) {
        return normalize(draft, false);
    }

    static SuggestedFixDraft normalizeForDraftPr(SuggestedFixDraft draft) {
        return normalize(draft, true);
    }

    private static SuggestedFixDraft normalize(SuggestedFixDraft draft, boolean draftPr) {
        if (draft == null) {
            throw new AiMalformedOutputException("answer empty or did not match SuggestedFixDraft");
        }
        return new SuggestedFixDraft(
                singleLine(draft.summary(), SuggestedFix.MAX_SUMMARY_LENGTH, "summary"),
                steps(draft.steps()),
                draftPr ? draftPrDiff(draft.diff()) : diff(draft.diff()),
                confidence(draft.confidence()),
                caveats(draft.caveats()));
    }

    private static List<String> steps(List<String> steps) {
        if (steps == null || steps.size() < SuggestedFix.MIN_STEPS || steps.size() > SuggestedFix.MAX_STEPS) {
            throw new AiMalformedOutputException("steps count outside " + SuggestedFix.MIN_STEPS + "-"
                    + SuggestedFix.MAX_STEPS);
        }
        List<String> normalized = new ArrayList<>(steps.size());
        for (String step : steps) {
            normalized.add(singleLine(step, SuggestedFix.MAX_STEP_LENGTH, "steps item"));
        }
        return List.copyOf(normalized);
    }

    private static List<String> caveats(List<String> caveats) {
        if (caveats == null) {
            return List.of();
        }
        if (caveats.size() > SuggestedFix.MAX_CAVEATS) {
            throw new AiMalformedOutputException("caveats count outside 0-" + SuggestedFix.MAX_CAVEATS);
        }
        List<String> normalized = new ArrayList<>(caveats.size());
        for (String caveat : caveats) {
            normalized.add(singleLine(caveat, SuggestedFix.MAX_CAVEAT_LENGTH, "caveats item"));
        }
        return List.copyOf(normalized);
    }

    /** Keeps newlines and tabs (a diff is multi-line) but drops every other control character, including CR. */
    private static String diff(String diff) {
        if (diff == null) {
            return null;
        }
        String cleaned = CONTROL.matcher(diff).replaceAll("").strip();
        if (cleaned.isEmpty()) {
            return null;
        }
        if (cleaned.length() > SuggestedFix.MAX_DIFF_LENGTH) {
            throw new AiMalformedOutputException("diff length outside 0-" + SuggestedFix.MAX_DIFF_LENGTH);
        }
        return cleaned;
    }

    private static String confidence(String confidence) {
        String normalized = confidence == null ? "" : confidence.strip().toUpperCase(Locale.ROOT);
        for (SuggestedFixConfidence known : SuggestedFixConfidence.values()) {
            if (known.name().equals(normalized)) {
                return known.name();
            }
        }
        throw new AiMalformedOutputException("confidence outside LOW-MEDIUM-HIGH");
    }

    /** Returns no candidate when the patch cannot be represented within the canonical byte budget. */
    private static String draftPrDiff(String diff) {
        // A CRLF input can use up to twice the canonical character count.
        if (diff == null || diff.length() > 2 * DraftPrSuggestion.MAX_DIFF_BYTES || diff.isBlank()) {
            return null;
        }
        String canonical = diff.replace("\r\n", "\n");
        if (CONTROL.matcher(canonical).find()) {
            return null;
        }
        if (!canonical.endsWith("\n")) {
            canonical += "\n";
        }
        try {
            int bytes = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(canonical)).remaining();
            return bytes <= DraftPrSuggestion.MAX_DIFF_BYTES ? canonical : null;
        } catch (CharacterCodingException invalid) {
            return null;
        }
    }

    private static String singleLine(String value, int maxLength, String field) {
        String cleaned = value == null ? "" : WHITESPACE_RUN.matcher(CONTROL.matcher(value).replaceAll(""))
                .replaceAll(" ").strip();
        if (cleaned.isEmpty() || cleaned.length() > maxLength) {
            throw new AiMalformedOutputException(field + " length outside 1-" + maxLength);
        }
        return cleaned;
    }
}
