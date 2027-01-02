package io.devflow.ai.internal.util;

import io.devflow.ai.internal.config.AiProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Sanitizes CI logs by masking credentials, tokens, connection strings, and private keys with
 * {@code [REDACTED]}, and reduces oversized logs using the diversity-aware multi-failure reducer
 * ported from {@code gladiator_ci_v4} (T-031, T-080).
 *
 * <p>Full redaction runs unconditionally even on logs exceeding 120 KB; private-key block and URI
 * credential scanning run in linear time to guard against ReDoS on adversarial 200 KB+ inputs.
 */
@Component
public class LogSanitizer {

    public static final String REDACTED = "[REDACTED]";
    public static final String TRUNCATED_MARKER = "... [truncated] ...\n";

    /** Reduced CI log plus optional redacted {@code [VERIFIED LOG SIGNALS]} block. */
    public record ReducedLog(String reducedLog, String signalsBlock) {
        public ReducedLog {
            reducedLog = reducedLog != null ? reducedLog : "";
            signalsBlock = signalsBlock != null ? signalsBlock : "";
        }
    }

    // 1. Private key block boundaries (RSA, EC, DSA, OPENSSH, PKCS8) — scanned linearly
    private static final Pattern PRIVATE_KEY_BEGIN = Pattern.compile(
            "-----BEGIN\\s++(?:[A-Z0-9_-]++\\s*+)?PRIVATE\\s++KEY-----",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PRIVATE_KEY_END = Pattern.compile(
            "-----END\\s++(?:[A-Z0-9_-]++\\s*+)?PRIVATE\\s++KEY-----",
            Pattern.CASE_INSENSITIVE);

    // 2. JWT tokens: eyJ...
    private static final Pattern JWT_PATTERN = Pattern.compile(
            "\\beyJ[A-Za-z0-9_-]{10,}+\\.[A-Za-z0-9_-]{10,}+(?:\\.[A-Za-z0-9_-]++)?\\b");

    // 3. Authorization headers: Authorization: Bearer/Basic <token>
    private static final Pattern AUTH_HEADER_PATTERN = Pattern.compile(
            "(?i)\\b(Authorization\\s*+:\\s*+(?:Bearer|Basic)\\s++)\\S++");

    // 4. URI scheme prefix — authority inspected linearly in a single bounded pass so repeated schemes are O(n)
    private static final Pattern URI_SCHEME_PATTERN = Pattern.compile(
            "(?i)(?:jdbc:[a-z0-9]++|postgresql|postgres|mysql|mongodb|redis|https?|amqps?|s?ftp)://");

    // 5. Key-value secrets: password=..., DB_PASSWORD=..., "password": "...", secret="...", api_key: '...', client_secret=...
    private static final Pattern KEY_VALUE_SECRET_PATTERN = Pattern.compile(
            "(?i)(?:\\b|(?<=_))((?:password|passwd|pwd|secret(?:[_-]?access[_-]?key|[_-]?key)?|api[_-]?key|access[_-]?token|refresh[_-]?token|auth[_-]?token|client[_-]?secret|private[_-]?key)\\b[\"']?)(\\s*+[:=]\\s*+)(?:\"[^\"\\r\\n]*+\"|'[^'\\r\\n]*+'|[^\\s,;'\"\\r\\n]++)");

    // 6. Well-known API key formats (including DevFlow access tokens and fine-grained github_pat_ tokens)
    private static final Pattern API_KEYS_PATTERN = Pattern.compile(
            "\\bdfp_[A-Za-z0-9_-]{20,}+|\\b(?:github_pat_[A-Za-z0-9_]{20,}+|gh[pousr]_[A-Za-z0-9_]{20,}+|glpat-[A-Za-z0-9_-]{20,}+|xox[baprs]-[A-Za-z0-9-]{10,}+|sk-[A-Za-z0-9_-]{20,}+|AKIA[0-9A-Z]{16})\\b");

    private final List<Pattern> configuredPatterns;

    public LogSanitizer(AiProperties properties) {
        Objects.requireNonNull(properties, "properties");
        List<String> rawPatterns = properties.getCiSummary().getSecretPatterns();
        this.configuredPatterns = new ArrayList<>();
        if (rawPatterns != null) {
            for (String regex : rawPatterns) {
                if (StringUtils.hasText(regex)) {
                    try {
                        this.configuredPatterns.add(Pattern.compile(regex));
                    } catch (Exception ignored) {
                        // Ignore malformed regex in config to keep system operational
                    }
                }
            }
        }
    }

    /**
     * Replaces secrets and credentials with {@code [REDACTED]} (or {@code [REDACTED_PRIVATE_KEY]} /
     * {@code [REDACTED_JWT]}). Runs all patterns regardless of input size.
     */
    public String sanitize(String rawLog) {
        if (!StringUtils.hasText(rawLog)) {
            return "";
        }

        String result = redactPrivateKeys(rawLog);
        result = JWT_PATTERN.matcher(result).replaceAll("[REDACTED_JWT]");
        result = AUTH_HEADER_PATTERN.matcher(result).replaceAll("$1" + REDACTED);
        result = redactUriCredentials(result);
        result = KEY_VALUE_SECRET_PATTERN.matcher(result).replaceAll("$1$2" + REDACTED);
        result = API_KEYS_PATTERN.matcher(result).replaceAll(REDACTED);

        for (Pattern pattern : configuredPatterns) {
            result = pattern.matcher(result).replaceAll(REDACTED);
        }

        return result;
    }

    /**
     * Redacts secrets, strips ANSI/CR/BOM/timestamps/benign post-cleanup/download noise, extracts
     * optional {@code [VERIFIED LOG SIGNALS]}, and reduces the log using diversity-aware multi-failure
     * windowing strictly within {@code maxChars} and {@code maxSignalsChars}.
     */
    public ReducedLog reduce(String rawLog, String repo, int maxChars, int maxSignalsChars) {
        if (!StringUtils.hasText(rawLog) || maxChars <= 0) {
            return new ReducedLog("", "");
        }
        String sanitized = sanitize(rawLog);
        int boundedSignals = Math.max(0, maxSignalsChars);
        CiLogReducer.RawReduction raw = CiLogReducer.reduce(
                sanitized, repo, maxChars, boundedSignals, CiLogReducer.OMITTED_MARKER, this::sanitize);
        if (raw.reducedLog().isEmpty()) {
            return new ReducedLog("", "");
        }
        String safeSignals = boundedSignals > 0
                ? CiLogReducer.clampSignalsBlock(sanitize(raw.signalsBlock()), boundedSignals)
                : "";
        String safeLog = CiLogReducer.clampToBudget(sanitize(raw.reducedLog()), maxChars, CiLogReducer.OMITTED_MARKER);
        return new ReducedLog(safeLog, safeSignals);
    }

    /**
     * Truncates a log strictly to at most {@code Math.max(256, maxSizeKb * 1024)} characters while
     * preserving error windows and the log tail.
     */
    public String truncateAroundError(String log, int maxSizeKb) {
        if (!StringUtils.hasText(log)) {
            return "";
        }
        int maxChars = maxSizeKb <= 0
                ? 256
                : (int) Math.max(256L, Math.min(Integer.MAX_VALUE, maxSizeKb * 1024L));
        if (log.length() <= maxChars) {
            return log;
        }
        String markerLine = TRUNCATED_MARKER.stripTrailing();
        String reduced = CiLogReducer.reduceLogOnly(log, null, maxChars, markerLine, UnaryOperator.identity());
        if (reduced.isEmpty()) {
            int tailBudget = Math.max(0, maxChars - TRUNCATED_MARKER.length());
            return TRUNCATED_MARKER + CiLogReducer.safeSuffix(log.stripTrailing(), tailBudget);
        }
        if (!reduced.contains(TRUNCATED_MARKER)) {
            int bodyBudget = Math.max(0, maxChars - TRUNCATED_MARKER.length());
            if (reduced.length() > bodyBudget) {
                reduced = CiLogReducer.safeSuffix(reduced, bodyBudget);
            }
            reduced = TRUNCATED_MARKER + reduced;
        }
        return reduced.length() <= maxChars ? reduced : CiLogReducer.safePrefix(reduced, maxChars);
    }

    private static String redactPrivateKeys(String input) {
        Matcher begin = PRIVATE_KEY_BEGIN.matcher(input);
        if (!begin.find()) {
            return input;
        }
        Matcher end = PRIVATE_KEY_END.matcher(input);
        StringBuilder out = new StringBuilder(input.length());
        int cursor = 0;
        while (true) {
            out.append(input, cursor, begin.start()).append("[REDACTED_PRIVATE_KEY]");
            if (!end.find(begin.end())) {
                return out.toString();
            }
            cursor = end.end();
            if (!begin.find(cursor)) {
                break;
            }
        }
        out.append(input, cursor, input.length());
        return out.toString();
    }

    private static String redactUriCredentials(String input) {
        if (input.indexOf("://") < 0 || input.indexOf('@') < 0) {
            return input;
        }
        Matcher scheme = URI_SCHEME_PATTERN.matcher(input);
        StringBuilder out = null;
        int copiedUntil = 0;
        int len = input.length();
        while (scheme.find()) {
            int schemeEnd = scheme.end();
            int authEnd = schemeEnd;
            int colon = -1;
            int at = -1;
            while (authEnd < len) {
                char c = input.charAt(authEnd);
                if (c == '/' || c == '?' || c == '#' || c == '"' || c == '\'' || Character.isWhitespace(c)) {
                    break;
                }
                if (c == ':' && colon < 0) {
                    colon = authEnd;
                } else if (c == '@') {
                    at = authEnd;
                }
                authEnd++;
            }
            if (colon < 0 || at <= colon + 1) {
                continue;
            }
            // Scan backward bounded by nextAt so a trailing dangling '@' (e.g. ",x@)" or ",x@[::1")
            // cannot skip redacting an earlier credential while keeping repeated "@[" strictly O(n).
            // Continuing with scheme.find() is safe and O(n) without skipping an adjacent ",redis://",
            // because every scheme ends at "://" (where authEnd stops on '/').
            int chosenAt = -1;
            for (int i = at, nextAt = authEnd; i > colon + 1; i--) {
                if (input.charAt(i) == '@') {
                    if (hasValidUriHost(input, i + 1, nextAt)) {
                        chosenAt = i;
                        break;
                    }
                    nextAt = i;
                }
            }
            if (chosenAt <= colon + 1) {
                continue;
            }
            if (out == null) {
                out = new StringBuilder(len);
            }
            out.append(input, copiedUntil, colon + 1).append(REDACTED);
            copiedUntil = chosenAt;
        }
        if (out == null) {
            return input;
        }
        out.append(input, copiedUntil, len);
        return out.toString();
    }

    private static boolean hasValidUriHost(String input, int start, int end) {
        if (start >= end) {
            return false;
        }
        if (input.charAt(start) == '[') {
            for (int i = start + 1; i < end; i++) {
                if (input.charAt(i) == ']') {
                    return i > start + 1;
                }
            }
            return false;
        }
        int hostEnd = start;
        while (hostEnd < end) {
            char c = input.charAt(hostEnd);
            if (c == ')' || c == ']' || c == '}' || c == ',' || c == ';' || c == '<' || c == '>') {
                break;
            }
            hostEnd++;
        }
        while (hostEnd > start && (input.charAt(hostEnd - 1) == ':' || input.charAt(hostEnd - 1) == '.')) {
            hostEnd--;
        }
        return hostEnd > start && input.charAt(start) != ':';
    }
}
