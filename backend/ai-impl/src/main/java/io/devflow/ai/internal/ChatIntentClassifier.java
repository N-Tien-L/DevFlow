package io.devflow.ai.internal;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic, linear-time EN/VI intent classifier for STOMP chat messages (T-082).
 *
 * <p>Routes standalone greetings to {@link ChatIntent#GREETING}, explicit creation or decomposition
 * imperatives to {@link ChatIntent#TASK_BREAKDOWN}, and informational questions (including queries that
 * mention {@code "subtask"} or {@code "breakdown"}) as well as ambiguous inputs to
 * {@link ChatIntent#PROJECT_QA}.
 */
final class ChatIntentClassifier {

    enum ChatIntent {
        GREETING,
        PROJECT_QA,
        TASK_BREAKDOWN
    }

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}++");
    private static final Pattern WHITESPACE = Pattern.compile("\\s++");

    // Keep EN and VI addressees paired with their own greeting family so ASCII-folded "ban" ("bạn")
    // never matches an English message such as "hi, ban user".
    private static final String GREETING_CORE =
            "(?:(?:hi|hello|hey|good (?:morning|afternoon|evening)|greetings)"
                    + "(?:,? (?:there|everyone|bot|ai|devflow))?"
                    + "|(?:xin )?chao(?: buoi (?:sang|chieu|toi))?"
                    + "(?:,? (?:ban|bot|ai|devflow|moi nguoi|everyone))?)";

    private static final Pattern STANDALONE_GREETING = Pattern.compile("^" + GREETING_CORE + "$");
    private static final Pattern LEADING_GREETING_PREFIX = Pattern.compile(
            "^" + GREETING_CORE + "\\s*+[,!.:;~\\-]++\\s++");
    // Strip a punctuation-less standalone greeting only before an explicit query starter,
    // e.g. "Hello list my tasks that split the API" -> "list my tasks that split the API".
    private static final Pattern LEADING_BARE_GREETING_BEFORE_QUERY = Pattern.compile(
            "^(?:hello|hi|hey|xin chao) (?=(?:list|show|how|what|who|which|when|where|why"
                    + "|count|did|does|has|have|had|is|are|was|were|bao nhieu|con|liet ke)\\b)");

    // Informational query prefixes checked before breakdown verb matching. Intentionally excludes
    // "how can/should/do" and bare "can/could/would you" so polite decomposition requests still match.
    private static final Pattern QA_INTERROGATIVE_PREFIX = Pattern.compile(
            "^(?:(?:please|can you please|could you please|can you|could you|would you) )?"
                    + "(?:how (?:many|much|long|often|old|far)\\b"
                    + "|what(?:'s| (?:is|are|was|were|tasks?|sub-?tasks?|breakdown|percentage|percent"
                    + "|status|progress|did|does|do|has|have))\\b"
                    + "|which\\b"
                    + "|who(?:'s|\\b)"
                    + "|when\\b"
                    + "|where\\b"
                    + "|why\\b"
                    + "|(?:did|does|has|had|is|are|was|were) "
                    + "|(?:do|have) "
                    + "(?:the|this|that|these|those|my|our|your|we|they|you|he|she"
                    + "|anyone|anybody|someone|it|there|i|all|any)\\b"
                    + "|(?:list|show|display|count|find|look up|lookup|check|get|fetch|summarize"
                    + "|explain|tell me|describe)\\b"
                    + "|give me (?:the |a )?(?:list|count|status|summary|overview|breakdown of)\\b"
                    + "|(?:con (?:lai )?|co |hien (?:co|con) )?bao nhieu\\b"
                    + "|(?:con (?:lai )?|co |hien (?:co|con) )may\\b"
                    + "|may (?:sub-?tasks?|tasks?|cong viec|nhiem vu)\\b"
                    + "|(?:liet ke|dem|hien thi|kiem tra|thong ke|tom tat|trang thai|tien do)\\b"
                    + "|(?:cho (?:toi|minh) )?xem\\b"
                    + "|ai (?:da|dang|la|phu trach|duoc)\\b"
                    + "|(?:khi nao|tai sao|vi sao|o dau)\\b"
                    + "|(?:co nhung|co|nhung) (?:sub-?tasks?|tasks?|cong viec|nhiem vu) nao\\b)");

    private static final Pattern EN_BREAKDOWN = Pattern.compile(
            "\\b(?:"
                    + "break down"
                    + "|breaking down (?:into|this task|the task|this feature|the feature)"
                    + "|decompose"
                    + "|subdivide"
                    + "|(?:create|generate|propose|suggest|draft|make) (?:\\d++ )?"
                    + "(?:sub-?tasks?|tasks?|a (?:task )?breakdown)"
                    + "|(?<!\\bbeen split )(?<!\\bwas split )(?<!\\bwere split )(?<!\\balready split )"
                    + "into (?:\\d++ )?sub-?tasks?"
                    + "|turn [^?!.]{1,120}? into (?:\\d++ )?tasks?"
                    + ")\\b"
                    + "|(?<!\\ba )(?<!\\bthe )(?<!\\bwas )(?<!\\bwere )(?<!\\bbeen )(?<!\\balready )"
                    + "(?<!\\bis )(?<!\\bare )(?<!\\bgot )(?<!\\bhas )(?<!\\bhave )(?<!\\bhad )"
                    + "\\bsplit(?: up)?\\b(?!-)"
                    + "|^(?:(?:please|can you please|could you please|can you|could you|would you|help me) )?"
                    + "breakdown (?:this|the|my|our)\\b");

    private static final Pattern VI_BREAKDOWN = Pattern.compile(
            "(?<!\\bda )(?<!\\bduoc )\\b(?:"
                    + "chia nho"
                    + "|chia (?:cac )?(?:sub-?tasks?|tasks?|nhiem vu|cong viec)"
                    + "|tach nho"
                    + "|tach (?:cac )?(?:sub-?tasks?|tasks?|nhiem vu|cong viec)"
                    + "|tao (?:cac )?(?:\\d++ )?(?:sub-?tasks?|tasks?|nhiem vu|cong viec)"
                    + "|phan ra"
                    + "|goi y (?:chia|tao|(?:cac )?(?:\\d++ )?(?:sub-?tasks?|tasks?|nhiem vu|cong viec))"
                    + "|de xuat (?:chia|tao|(?:cac )?(?:\\d++ )?(?:sub-?tasks?|tasks?|nhiem vu|cong viec))"
                    + ")\\b");

    private ChatIntentClassifier() {
    }

    /**
     * Classifies {@code message} into {@link ChatIntent#GREETING}, {@link ChatIntent#TASK_BREAKDOWN},
     * or {@link ChatIntent#PROJECT_QA}. Returns {@link ChatIntent#PROJECT_QA} for {@code null}, blank,
     * punctuation-only, or unrecognized messages.
     */
    static ChatIntent classify(String message) {
        if (message == null || message.isBlank()) {
            return ChatIntent.PROJECT_QA;
        }
        String normalized = normalize(message);
        if (normalized.isEmpty()) {
            return ChatIntent.PROJECT_QA;
        }

        if (isStandaloneGreeting(normalized)) {
            return ChatIntent.GREETING;
        }

        // Strip a leading greeting prefix when followed by punctuation and real content,
        // so "Xin chào, còn bao nhiêu task?" or "Hi! Break down login" routes by its payload.
        String candidate = normalized;
        Matcher prefix = LEADING_GREETING_PREFIX.matcher(normalized);
        if (prefix.find()) {
            candidate = normalized.substring(prefix.end()).strip();
            if (candidate.isEmpty() || isStandaloneGreeting(candidate)) {
                return ChatIntent.GREETING;
            }
        } else {
            Matcher barePrefix = LEADING_BARE_GREETING_BEFORE_QUERY.matcher(normalized);
            if (barePrefix.find()) {
                candidate = normalized.substring(barePrefix.end());
            }
        }

        if (QA_INTERROGATIVE_PREFIX.matcher(candidate).find()) {
            return ChatIntent.PROJECT_QA;
        }
        if (EN_BREAKDOWN.matcher(candidate).find() || VI_BREAKDOWN.matcher(candidate).find()) {
            return ChatIntent.TASK_BREAKDOWN;
        }
        return ChatIntent.PROJECT_QA;
    }

    private static boolean isStandaloneGreeting(String normalized) {
        String stripped = stripTrailingPunctuation(normalized);
        return !stripped.isEmpty() && STANDALONE_GREETING.matcher(stripped).matches();
    }

    // Backward scan avoids quadratic retries of an unanchored "[...]+$" regex on long punctuation runs.
    private static String stripTrailingPunctuation(String text) {
        int end = text.length();
        while (end > 0) {
            char c = text.charAt(end - 1);
            if (c == '!' || c == '?' || c == '.' || c == ',' || c == '~' || Character.isWhitespace(c)) {
                end--;
            } else {
                break;
            }
        }
        return text.substring(0, end);
    }

    private static String normalize(String text) {
        String lower = Normalizer.normalize(text, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
        String decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD);
        String folded = COMBINING_MARKS.matcher(decomposed).replaceAll("").replace('\u0111', 'd');
        return WHITESPACE.matcher(folded).replaceAll(" ").strip();
    }
}
