package io.devflow.gitci.internal;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Cleans the text of a person with the rules used for CI logs, before it is stored, returned or compared. Three more rules
 * cover what only people write: Markdown around a name or a value, Vietnamese, and webhook addresses. They stay out of the
 * logs, because a log that is cleaned in another way would also change the group of its failure.
 */
final class CiResolutionText {
    static final int MIN = 10;
    static final int MAX = 1_000;
    /** Leaves room for a pasted key, which shrinks to a placeholder. */
    private static final int MAX_RAW = 8_000;
    private static final String BLANK = "[^\\S\\n]";
    /** "Mật khẩu", also without marks or with separate ones, and up to three words, as in "Mật khẩu của máy chủ". */
    private static final String VIETNAMESE_PASSWORD = "m[aâạậ]\\p{M}*+t" + BLANK + "++kh[aâảẩ]\\p{M}*+u"
            + "(?:" + BLANK + "++[\\p{L}\\p{M}\\p{N}_-]{1,24}+){0,3}+";
    /** A digit or a symbol in the first word after the colon. Ordinary sentences ("Lỗi do mật khẩu hết hạn: đổi secret") have none. */
    private static final String LOOKS_LIKE_A_SECRET = "(?=[*_`\"']{0,4}+[^\\s,;]{0,100}?[0-9@#$%^&+=/\\\\|~-])";
    /** Marks may stand on both sides of the colon: **password**: x, `password`: x, **password:** x. */
    private static final Pattern ASSIGNMENT = Pattern.compile("(?iu)[*_`]{0,3}+(?<![\\p{L}\\p{N}])(?:" + CiLogSanitizer.SECRET_NAME
            + "|" + VIETNAMESE_PASSWORD + ")[\"'*_`]{0,4}+" + BLANK + "*+[:=](?:[*_`]{1,3}+(?=" + BLANK + "))?" + BLANK + "*+"
            + LOOKS_LIKE_A_SECRET + "[*_]{0,3}+(?:\"[^\"\\n]*+\"?|'[^'\\n]*+'?|`[^`\\n]*+`?|[^\\s,;]+)[*_`]{0,3}+");
    private static final Pattern HEADER = Pattern.compile("(?im)[*_`]{0,3}+\\b(?:authorization|proxy-authorization|cookie|set-cookie)"
            + "[\"'*_`]{1,4}+" + BLANK + "*+:[^\\n]*+");
    /** The log rule wants a word boundary, which the underscore of _emphasis_ hides. An underscore inside a name (use_hf_hub) starts no token. */
    private static final Pattern TOKEN = Pattern.compile("(?i)(?<![a-z0-9]_{0,2})(?<![a-z0-9])" + CiLogSanitizer.TOKENS);
    /** Whoever knows such an address can post, so the path is a secret. */
    private static final Pattern WEBHOOK = Pattern.compile("(?i)(?:https?://)?(?<![a-z0-9-])(?:hooks\\.slack(?:-gov)?\\.com/"
            + "|(?:[a-z0-9-]{1,32}\\.)?discord(?:app)?\\.com/api/(?:v[0-9]{1,3}/)?webhooks/)[^\\s<>\"'`)\\]]*+");

    private static final List<Pattern> RULES = List.of(WEBHOOK, HEADER, TOKEN, ASSIGNMENT);

    private CiResolutionText() {
    }

    static String clean(String raw) {
        if (raw == null || raw.length() > MAX_RAW) throw unusable();
        String text = CiLogSanitizer.redact(raw, List.of(), RULES).strip();
        int length = text.codePointCount(0, text.length());
        if (length < MIN || length > MAX || CiLogSanitizer.withoutPlaceholders(text).codePoints()
                .noneMatch(Character::isLetterOrDigit)) throw unusable();
        return text;
    }

    /** An optional field. Null when nothing usable is left. */
    static String optional(String raw, int max) {
        if (raw == null) return null;
        if (raw.length() > MAX_RAW) throw tooLong(max);
        String text = CiLogSanitizer.redact(raw, List.of(), RULES).strip();
        if (CiLogSanitizer.withoutPlaceholders(text).codePoints().noneMatch(Character::isLetterOrDigit)) return null;
        if (text.codePointCount(0, text.length()) > max) throw tooLong(max);
        return text;
    }

    private static GitCiReadException tooLong(int max) {
        return GitCiReadException.validationFailed("An optional field is longer than " + max + " characters.");
    }

    private static GitCiReadException unusable() {
        return GitCiReadException.validationFailed("Describe the fix in " + MIN + " to " + MAX
                + " characters. Passwords, tokens and addresses are removed first and do not count.");
    }
}
