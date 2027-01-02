package io.devflow.ai.internal.security;

import io.devflow.ai.internal.util.LogSanitizer;
import java.util.regex.Pattern;

/**
 * Text that members wrote, for a reader outside DevFlow such as a coding agent. Unlike {@link AiTextSanitizer} it keeps
 * HTML and code as they are, because the agent may need them. Invisible characters go first, so that they cannot hide
 * a secret, and secrets go before the cut, so that no half of one is left.
 */
public final class MemberText {
    private static final Pattern INVISIBLE = Pattern.compile("[\\p{Cc}\\p{Cf}\\x{E0000}-\\x{E007F}&&[^\\n\\t]]");
    private static final Pattern LINE_BREAK = Pattern.compile("\\r\\n?|[\\u0085\\u2028\\u2029]");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    private MemberText() {
    }

    /** Keeps line breaks and tabs. */
    public static String block(LogSanitizer secrets, String value) {
        if (value == null) {
            return "";
        }
        String lines = LINE_BREAK.matcher(value).replaceAll("\n");
        return secrets.sanitize(INVISIBLE.matcher(lines).replaceAll("")).strip();
    }

    /** One line, so that a title cannot forge another one. */
    public static String line(LogSanitizer secrets, String value, int maxChars) {
        String line = SPACES.matcher(block(secrets, value)).replaceAll(" ");
        return AiTextSanitizer.truncateWithEllipsis(line, maxChars);
    }
}
