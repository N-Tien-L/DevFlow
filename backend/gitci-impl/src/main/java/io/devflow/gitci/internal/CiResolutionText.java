package io.devflow.gitci.internal;

import java.util.List;

/** Cleans the text of a person with the rules used for CI logs, before it is stored, returned or compared. */
final class CiResolutionText {
    static final int MIN = 10;
    static final int MAX = 1_000;
    /** Leaves room for a pasted key, which shrinks to a placeholder. */
    private static final int MAX_RAW = 8_000;

    private CiResolutionText() {
    }

    static String clean(String raw) {
        if (raw == null || raw.length() > MAX_RAW) throw unusable();
        String text = CiLogSanitizer.redact(raw, List.of()).strip();
        int length = text.codePointCount(0, text.length());
        if (length < MIN || length > MAX || CiLogSanitizer.withoutPlaceholders(text).codePoints()
                .noneMatch(Character::isLetterOrDigit)) throw unusable();
        return text;
    }

    private static GitCiReadException unusable() {
        return GitCiReadException.validationFailed("Describe the fix in " + MIN + " to " + MAX
                + " characters. Passwords, tokens and addresses are removed first and do not count.");
    }
}
