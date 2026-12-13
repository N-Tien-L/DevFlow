package io.devflow.board.internal;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * RFC 4180 CSV encoder hardened against OWASP CSV / spreadsheet formula injection (T-076).
 *
 * <p>Neutralizes cells starting with formula-trigger characters ({@code =}, {@code +}, {@code -},
 * {@code @}, {@code \t}, {@code \r}, {@code \n}) both at the raw leading character and after
 * skipping any leading Unicode whitespace, control, or format characters.
 */
final class CsvExportSanitizer {

    private static final byte[] UTF8_BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern NON_SLUG_CHARS = Pattern.compile("[^a-z0-9_-]+");
    private static final int MAX_SLUG_LENGTH = 60;

    private CsvExportSanitizer() {
    }

    static String encodeCell(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String withoutNul = stripNul(raw);
        if (withoutNul.isEmpty()) {
            return "";
        }
        boolean dangerous = isFormulaInjectionRisk(withoutNul);
        String normalized = withoutNul.replace("\r\n", "\n").replace('\r', '\n');
        String value = dangerous ? "'" + normalized : normalized;
        if (needsRfc4180Quoting(value)) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }

    static String encodeRow(List<String> cells) {
        StringBuilder builder = new StringBuilder();
        for (int index = 0; index < cells.size(); index++) {
            if (index > 0) {
                builder.append(',');
            }
            builder.append(encodeCell(cells.get(index)));
        }
        builder.append("\r\n");
        return builder.toString();
    }

    static byte[] toUtf8WithBom(String csvContent) {
        byte[] contentBytes = (csvContent == null ? "" : csvContent).getBytes(StandardCharsets.UTF_8);
        byte[] result = new byte[UTF8_BOM.length + contentBytes.length];
        System.arraycopy(UTF8_BOM, 0, result, 0, UTF8_BOM.length);
        System.arraycopy(contentBytes, 0, result, UTF8_BOM.length, contentBytes.length);
        return result;
    }

    static String sanitizeFilenameSlug(String boardName) {
        if (boardName == null || boardName.isBlank()) {
            return "board";
        }
        String vietnameseNormalized = boardName
                .replace('\u0111', 'd')
                .replace('\u0110', 'D');
        String decomposed = Normalizer.normalize(vietnameseNormalized, Normalizer.Form.NFD);
        String ascii = COMBINING_MARKS.matcher(decomposed).replaceAll("").toLowerCase(Locale.ROOT);
        String slug = NON_SLUG_CHARS.matcher(ascii).replaceAll("-");
        slug = trimDashes(slug);
        if (slug.length() > MAX_SLUG_LENGTH) {
            slug = trimDashes(slug.substring(0, MAX_SLUG_LENGTH));
        }
        return slug.isEmpty() ? "board" : slug;
    }

    static boolean isFormulaInjectionRisk(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        char firstChar = value.charAt(0);
        if (isRawLeadingTrigger(firstChar)) {
            return true;
        }
        int index = 0;
        while (index < value.length()) {
            int cp = value.codePointAt(index);
            if (!isIgnorablePrefixCodePoint(cp)) {
                return cp == '=' || cp == '+' || cp == '-' || cp == '@';
            }
            index += Character.charCount(cp);
        }
        return false;
    }

    private static boolean isRawLeadingTrigger(char ch) {
        return ch == '=' || ch == '+' || ch == '-' || ch == '@'
                || ch == '\t' || ch == '\r' || ch == '\n'
                || ch == '\u000B' || ch == '\u000C';
    }

    private static boolean isIgnorablePrefixCodePoint(int cp) {
        return cp <= 0x20
                || Character.isWhitespace(cp)
                || Character.isSpaceChar(cp)
                || Character.isISOControl(cp)
                || Character.getType(cp) == Character.FORMAT;
    }

    private static boolean needsRfc4180Quoting(String value) {
        if (value.isEmpty()) {
            return false;
        }
        if (Character.isWhitespace(value.charAt(0)) || Character.isWhitespace(value.charAt(value.length() - 1))) {
            return true;
        }
        if (value.length() > 1 && value.charAt(0) == '\'' && Character.isWhitespace(value.charAt(1))) {
            return true;
        }
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            if (ch == ',' || ch == '"' || ch == '\n' || ch == '\r' || ch == '\t') {
                return true;
            }
        }
        return false;
    }

    private static String stripNul(String raw) {
        return raw.indexOf('\0') >= 0 ? raw.replace("\0", "") : raw;
    }

    private static String trimDashes(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && (value.charAt(start) == '-' || value.charAt(start) == '_')) {
            start++;
        }
        while (end > start && (value.charAt(end - 1) == '-' || value.charAt(end - 1) == '_')) {
            end--;
        }
        return value.substring(start, end);
    }
}
