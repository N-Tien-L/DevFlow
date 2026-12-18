package io.devflow.auth.internal.workspace;

import java.util.List;

/**
 * OWASP-safe RFC 4180 CSV encoder for workspace audit export (T-064). Implemented inside Auth (never imports
 * board-impl). Every data cell is quoted and embedded quotes are doubled; formula-like cells are prefixed with
 * an apostrophe before quoting.
 */
public final class AuditCsvSanitizer {

    public static final String HEADER =
            "id,occurred_at,source,action,resource_type,resource_id,actor_kind,actor_id,changed_fields";

    private AuditCsvSanitizer() {
    }

    public static String encodeCell(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "\"\"";
        }
        String withoutNul = stripNul(raw);
        if (withoutNul.isEmpty()) {
            return "\"\"";
        }
        boolean dangerous = isFormulaInjectionRisk(withoutNul);
        String normalized = normalizeLineBreaks(withoutNul);
        String value = dangerous ? "'" + normalized : normalized;
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    public static String encodeRow(List<String> cells) {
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

    public static boolean isFormulaInjectionRisk(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        if (isRawLeadingTrigger(value.charAt(0))) {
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

    private static String stripNul(String raw) {
        return raw.indexOf('\0') >= 0 ? raw.replace("\0", "") : raw;
    }

    private static String normalizeLineBreaks(String value) {
        return value.replace("\r\n", "\n").replace('\r', '\n');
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
}
