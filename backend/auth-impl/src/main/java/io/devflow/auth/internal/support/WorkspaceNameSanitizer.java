package io.devflow.auth.internal.support;

import java.text.Normalizer;
import java.util.regex.Pattern;

/**
 * Workspace name normalisation (T-064): Unicode NFC, strip HTML markup/brackets, control characters and Unicode
 * format characters ({@code \p{Cf}}), collapse whitespace, and require 1..100 visible code points.
 */
public final class WorkspaceNameSanitizer {

    public static final int MAX_CODE_POINTS = 100;

    private static final Pattern HTML_TAG = Pattern.compile("<[^>]*>");
    private static final Pattern ANGLE_BRACKETS = Pattern.compile("[<>]");
    private static final Pattern CONTROL_AND_FORMAT = Pattern.compile("[\\p{Cntrl}\\p{Cf}]");
    private static final Pattern WHITESPACE_RUN = Pattern.compile("\\s+");

    private WorkspaceNameSanitizer() {
    }

    /**
     * Returns the normalised name, or {@code null} when the input has no visible content or exceeds 100 code points.
     */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String nfc = Normalizer.normalize(raw, Normalizer.Form.NFC);
        String withoutTags = HTML_TAG.matcher(nfc).replaceAll("");
        String withoutBrackets = ANGLE_BRACKETS.matcher(withoutTags).replaceAll("");
        String withoutInvisible = CONTROL_AND_FORMAT.matcher(withoutBrackets).replaceAll("");
        String collapsed = WHITESPACE_RUN.matcher(withoutInvisible).replaceAll(" ").trim();
        if (collapsed.isEmpty()) {
            return null;
        }
        // Tags/brackets were flushed out before NFC; re-normalise in case removals exposed combining sequences.
        String normalized = Normalizer.normalize(collapsed, Normalizer.Form.NFC);
        int codePoints = normalized.codePointCount(0, normalized.length());
        if (codePoints < 1 || codePoints > MAX_CODE_POINTS) {
            return null;
        }
        return normalized;
    }
}
