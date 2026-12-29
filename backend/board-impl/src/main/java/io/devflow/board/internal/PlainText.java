package io.devflow.board.internal;

/**
 * Normalizes user-entered plain text without changing its meaning.
 *
 * <p>The text is stored exactly as typed, so {@code R&D} and {@code List<String>} survive a round trip. It is
 * never HTML: every consumer that renders markup (React, e-mail templates, chat webhooks) escapes it on output.
 */
final class PlainText {

    private static final int NEXT_LINE = 0x85;
    private static final int NO_BREAK_SPACE = 0xA0;
    private static final int SOFT_HYPHEN = 0xAD;
    private static final int ZERO_WIDTH_SPACE = 0x200B;

    private PlainText() {
    }

    /**
     * For names and titles: trims, collapses each whitespace run (line breaks included) to one space, and drops
     * control characters and invisible break hints so two names that look the same compare the same.
     */
    static String singleLine(String raw) {
        StringBuilder text = new StringBuilder(raw.length());
        raw.codePoints().forEach(point -> {
            if (Character.isWhitespace(point) || point == NO_BREAK_SPACE || point == NEXT_LINE) {
                if (!text.isEmpty() && text.charAt(text.length() - 1) != ' ') {
                    text.append(' ');
                }
            } else if (!Character.isISOControl(point) && point != SOFT_HYPHEN && point != ZERO_WIDTH_SPACE) {
                text.appendCodePoint(point);
            }
        });
        return text.toString().strip();
    }

    /** For longer text: trims, uses LF line breaks, and drops control characters except line breaks and tabs. */
    static String multiLine(String raw) {
        String lineFeeds = raw.replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder text = new StringBuilder(lineFeeds.length());
        lineFeeds.codePoints()
                .filter(point -> !Character.isISOControl(point) || point == '\n' || point == '\t')
                .forEach(text::appendCodePoint);
        return text.toString().strip();
    }

    /** Whether the text has at least one character a person can see. */
    static boolean hasVisibleText(String text) {
        return text != null && text.codePoints()
                .anyMatch(point -> !Character.isWhitespace(point) && !Character.isSpaceChar(point)
                        && !Character.isISOControl(point) && Character.getType(point) != Character.FORMAT);
    }
}
