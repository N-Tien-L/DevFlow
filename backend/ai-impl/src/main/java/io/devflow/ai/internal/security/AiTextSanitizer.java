package io.devflow.ai.internal.security;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Shared untrusted-text sanitizer for AI prompts and outputs (T-073 D8).
 *
 * <p>Neutralizes hostile or pathological inputs before prompting:
 * <ol>
 *   <li>Strips ASCII/ISO control characters except {@code \n} and {@code \t}, plus Unicode format/bidi/tag
 *       characters ({@code \p{Cf}} and code points {@code U+E0000..U+E007F}) first, so invisible characters
 *       cannot split or hide HTML tags.</li>
 *   <li>Strips HTML comments, {@code <script>}/{@code <style>} blocks, and HTML tags cleanly in a bounded
 *       linear-time pass without decoding HTML entities (so {@code &lt;script&gt;} is never re-interpreted as
 *       executable markup).</li>
 *   <li>Caps any single contiguous non-whitespace token to {@value #MAX_TOKEN_CHARS} characters to prevent
 *       tokenizer blowup.</li>
 * </ol>
 */
public final class AiTextSanitizer {

    public static final int MAX_TOKEN_CHARS = 256;

    private static final int UNICODE_TAG_MIN = 0xE0000;
    private static final int UNICODE_TAG_MAX = 0xE007F;

    private static final Pattern WHITESPACE_RUN = Pattern.compile("\\s+");
    private static final Pattern INLINE_CODE = Pattern.compile("`([^`\\r\\n]+)`");

    private AiTextSanitizer() {
    }

    /**
     * Sanitizes multi-line text while preserving {@code \n} and {@code \t}. Returns an empty string for
     * {@code null} or fully stripped inputs.
     */
    public static String sanitize(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String withoutControlAndFormat = stripControlAndFormat(input);
        String withoutHtml = stripHtml(withoutControlAndFormat);
        return capLongTokens(withoutHtml).strip();
    }

    /**
     * Sanitizes text and collapses all whitespace (including newlines and tabs) into single spaces.
     */
    public static String sanitizeSingleLine(String input) {
        String sanitized = sanitize(input);
        if (sanitized.isEmpty()) {
            return "";
        }
        return WHITESPACE_RUN.matcher(sanitized).replaceAll(" ").strip();
    }

    /** Removes the backticks around inline code, for text that people edit or read without Markdown. */
    public static String withoutCodeMarks(String input) {
        return input == null ? "" : INLINE_CODE.matcher(input).replaceAll("$1");
    }

    /**
     * Returns {@code true} if any contiguous non-whitespace token in {@code input} exceeds
     * {@value #MAX_TOKEN_CHARS} chars after control/format/HTML stripping (meaning {@link #sanitize} truncated it).
     */
    public static boolean hasOverlongToken(String input) {
        if (input == null || input.length() <= MAX_TOKEN_CHARS) {
            return false;
        }
        String withoutHtml = stripHtml(stripControlAndFormat(input));
        int tokenChars = 0;
        int i = 0;
        int len = withoutHtml.length();
        while (i < len) {
            int cp = withoutHtml.codePointAt(i);
            int charCount = Character.charCount(cp);
            if (Character.isWhitespace(cp)) {
                tokenChars = 0;
            } else {
                tokenChars += charCount;
                if (tokenChars > MAX_TOKEN_CHARS) {
                    return true;
                }
            }
            i += charCount;
        }
        return false;
    }

    /**
     * Safely truncates {@code text} to at most {@code maxChars} Java UTF-16 chars without splitting a surrogate pair.
     */
    public static String truncate(String text, int maxChars) {
        if (text == null || maxChars <= 0) {
            return "";
        }
        if (text.length() <= maxChars) {
            return text;
        }
        int end = maxChars;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    /**
     * Truncates {@code text} to at most {@code maxChars} chars, appending {@code "..."} when shortened and
     * {@code maxChars > 3}, without splitting a surrogate pair.
     */
    public static String truncateWithEllipsis(String text, int maxChars) {
        if (text == null || maxChars <= 0) {
            return "";
        }
        if (text.length() <= maxChars) {
            return text;
        }
        if (maxChars <= 3) {
            return truncate(text, maxChars);
        }
        return truncate(text, maxChars - 3).stripTrailing() + "...";
    }

    private static String stripControlAndFormat(String input) {
        StringBuilder out = new StringBuilder(input.length());
        int i = 0;
        int len = input.length();
        while (i < len) {
            int cp = input.codePointAt(i);
            int charCount = Character.charCount(cp);
            if (!isDisallowedCodePoint(cp)) {
                out.appendCodePoint(cp);
            }
            i += charCount;
        }
        return out.toString();
    }

    private static boolean isDisallowedCodePoint(int cp) {
        if (cp == '\n' || cp == '\t') {
            return false;
        }
        if (Character.isISOControl(cp)) {
            return true;
        }
        if (Character.getType(cp) == Character.FORMAT) {
            return true;
        }
        return cp >= UNICODE_TAG_MIN && cp <= UNICODE_TAG_MAX;
    }

    /**
     * Linear-time HTML comment, script/style block, and tag stripper. Loops until a fixed point (each reducing
     * pass strictly shortens the string) so arbitrarily nested obfuscations like
     * {@code <scr<scr<scr<scr<script>ipt>ipt>ipt>ipt>} cannot leave residual HTML, without decoding entities.
     */
    private static String stripHtml(String input) {
        String current = input;
        while (true) {
            String next = stripHtmlOnce(current);
            if (next.equals(current) || next.length() >= current.length()) {
                return next;
            }
            current = next;
        }
    }

    private static String stripHtmlOnce(String text) {
        if (text.indexOf('<') < 0) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        int len = text.length();
        int i = 0;
        while (i < len) {
            char c = text.charAt(i);
            if (c != '<') {
                out.append(c);
                i++;
                continue;
            }
            // HTML comment: <!-- ... -->
            if (text.startsWith("<!--", i)) {
                int endComment = text.indexOf("-->", i + 4);
                if (endComment >= 0) {
                    i = endComment + 3;
                    continue;
                }
                // Unclosed comment: drop to end of string so hidden payload is not retained.
                break;
            }
            // Check whether '<' begins a plausible tag: </name, <name, <!..., <?...
            int tagEnd = findTagEnd(text, i);
            if (tagEnd < 0) {
                out.append(c);
                i++;
                continue;
            }
            String tagName = extractOpeningTagName(text, i + 1, tagEnd);
            if ("script".equals(tagName) || "style".equals(tagName)) {
                int closingEnd = findClosingRawTagEnd(text, tagEnd + 1, tagName);
                if (closingEnd >= 0) {
                    i = closingEnd;
                    continue;
                }
                // Unclosed <script> or <style>: drop remainder so script payload is not retained.
                break;
            }
            i = tagEnd + 1;
        }
        return out.toString();
    }

    private static int findTagEnd(String text, int ltIndex) {
        int len = text.length();
        if (ltIndex + 1 >= len) {
            return -1;
        }
        char first = text.charAt(ltIndex + 1);
        int cursor = ltIndex + 1;
        if (first == '/') {
            cursor++;
            if (cursor >= len || !isAsciiLetter(text.charAt(cursor))) {
                return -1;
            }
        } else if (first == '!' || first == '?') {
            cursor++;
        } else if (!isAsciiLetter(first)) {
            return -1;
        }

        char quote = 0;
        for (int i = cursor; i < len; i++) {
            char ch = text.charAt(i);
            if (quote != 0) {
                if (ch == quote) {
                    quote = 0;
                }
            } else if (ch == '"' || ch == '\'') {
                quote = ch;
            } else if (ch == '>') {
                return i;
            } else if (ch == '<') {
                // Nested '<' before closing '>': treat the outer '<' as literal so the inner tag is scanned next.
                return -1;
            }
        }
        return -1;
    }

    private static String extractOpeningTagName(String text, int start, int tagEnd) {
        if (start >= tagEnd || !isAsciiLetter(text.charAt(start))) {
            return "";
        }
        int end = start;
        while (end < tagEnd && isTagNameChar(text.charAt(end))) {
            end++;
        }
        return text.substring(start, end).toLowerCase(Locale.ROOT);
    }

    private static int findClosingRawTagEnd(String text, int fromIndex, String tagName) {
        String lower = text.toLowerCase(Locale.ROOT);
        String needle = "</" + tagName;
        int search = fromIndex;
        int len = lower.length();
        while (search < len) {
            int idx = lower.indexOf(needle, search);
            if (idx < 0) {
                return -1;
            }
            int afterName = idx + needle.length();
            if (afterName < len) {
                char next = lower.charAt(afterName);
                if (next == '>' || Character.isWhitespace(next) || next == '/') {
                    int gt = lower.indexOf('>', afterName);
                    if (gt >= 0) {
                        return gt + 1;
                    }
                    return len;
                }
            }
            search = afterName;
        }
        return -1;
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isTagNameChar(char c) {
        return isAsciiLetter(c) || (c >= '0' && c <= '9') || c == '-' || c == ':' || c == '_';
    }

    private static String capLongTokens(String text) {
        StringBuilder out = new StringBuilder(text.length());
        int tokenChars = 0;
        boolean tokenCapped = false;
        int i = 0;
        int len = text.length();
        while (i < len) {
            int cp = text.codePointAt(i);
            int charCount = Character.charCount(cp);
            if (Character.isWhitespace(cp)) {
                tokenChars = 0;
                tokenCapped = false;
                out.appendCodePoint(cp);
            } else if (!tokenCapped) {
                if (tokenChars + charCount <= MAX_TOKEN_CHARS) {
                    tokenChars += charCount;
                    out.appendCodePoint(cp);
                } else {
                    tokenCapped = true;
                }
            }
            i += charCount;
        }
        return out.toString();
    }
}
