package io.devflow.ai.internal.assistant;

import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.security.AiTextSanitizer;
import io.devflow.ai.internal.security.PromptDefense;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Rejects an answer outside the limits as a whole; nothing is shortened. Messages name the rule only. */
final class AssistantValidator {

    static final int MAX_TEXT = 4000;
    static final int MAX_COMMENT = 2000;
    static final int MAX_SIGN = 200;
    static final int MAX_CAUSE = 500;
    static final int MIN_SUMMARY = 10;
    static final int MAX_SUMMARY = 1000;
    static final int MAX_REFERENCE = 200;

    private static final Pattern TASK_KEY = Pattern.compile("(?<![A-Za-z0-9])T-\\d+(?!\\d)");
    private static final Pattern PULL_REQUEST = Pattern.compile("(?<![0-9])#\\d+(?!\\d)");

    private AssistantValidator() {
    }

    static String text(String answer, int maxLength) {
        return within(clean(answer), 1, maxLength, "text");
    }

    /** Text whose task keys and pull request numbers must occur in the given references. */
    static String text(String answer, int maxLength, String knownReferences) {
        String text = text(answer, maxLength);
        if (!referencesKnown(text, knownReferences)) {
            throw new AiMalformedOutputException("unknown reference");
        }
        return text;
    }

    private static boolean referencesKnown(String answer, String known) {
        Set<String> allowed = references(known);
        Matcher keys = TASK_KEY.matcher(answer);
        while (keys.find()) {
            if (!allowed.contains(keys.group())) {
                return false;
            }
        }
        Matcher pullRequests = PULL_REQUEST.matcher(answer);
        while (pullRequests.find()) {
            if (!allowed.contains(pullRequests.group())) {
                return false;
            }
        }
        return true;
    }

    private static Set<String> references(String text) {
        Set<String> found = new HashSet<>();
        if (text == null || text.isEmpty()) {
            return found;
        }
        Matcher keys = TASK_KEY.matcher(text);
        while (keys.find()) {
            found.add(keys.group());
        }
        Matcher pullRequests = PULL_REQUEST.matcher(text);
        while (pullRequests.find()) {
            found.add(pullRequests.group());
        }
        return found;
    }

    static AssistantFixDraft fix(AssistantFixDraft draft) {
        if (draft == null) {
            throw new AiMalformedOutputException("answer empty");
        }
        String reference = oneLine(draft.reference());
        if (reference.length() > MAX_REFERENCE) {
            throw new AiMalformedOutputException("reference length outside 0-" + MAX_REFERENCE);
        }
        return new AssistantFixDraft(
                within(plain(oneLine(draft.sign())), 1, MAX_SIGN, "sign"),
                within(plain(clean(draft.cause())), 1, MAX_CAUSE, "cause"),
                within(plain(clean(draft.summary())), MIN_SUMMARY, MAX_SUMMARY, "summary"),
                reference.isEmpty() || "null".equals(reference) ? null : reference);
    }

    /** The sanitizer cuts very long tokens; such an answer is refused like any other that is too long. */
    private static void whole(String value) {
        if (AiTextSanitizer.hasOverlongToken(value)) {
            throw new AiMalformedOutputException("answer has an overlong token");
        }
    }

    private static String clean(String value) {
        whole(value);
        return PromptDefense.stripEchoedDatamarkers(AiTextSanitizer.sanitize(value)).strip();
    }

    /** A person edits the draft in a form, which shows Markdown code marks as they are. */
    private static String plain(String value) {
        return AiTextSanitizer.withoutCodeMarks(value);
    }

    private static String oneLine(String value) {
        whole(value);
        return PromptDefense.stripEchoedDatamarkers(AiTextSanitizer.sanitizeSingleLine(value)).strip();
    }

    private static String within(String value, int min, int max, String field) {
        if (value.length() < min || value.length() > max) {
            throw new AiMalformedOutputException(field + " length outside " + min + "-" + max);
        }
        return value;
    }
}
