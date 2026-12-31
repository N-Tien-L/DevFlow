package io.devflow.gitci.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Version-2 multi-language normalized CI failure signature (T-080).
 * Replaces the legacy 12-JDK allow-list with secret/PII/dynamic-token redaction, innermost
 * {@code Caused by:} selection, 17-prefix boilerplate filtering (with empty-guard), recursion cycle
 * collapse (k = 1..5), sparse error messages (&lt;= 3 frames), and {@code log <template>} fallback.
 */
public record CiClusterSignature(String hash, int version, String exportSignature, String safeLabel) {
    static final int VERSION = 2;
    static final int MAX_FRAMES = 10;
    private static final int PKG_DEPTH = 3;
    private static final int MAX_EXPORT_CHARS = 1024;
    private static final int MAX_SPARSE_MSG_CHARS = 120;
    private static final int MAX_LOG_TEMPLATE_CHARS = 280;
    private static final int MAX_FALLBACK_LINES = 3;
    private static final int SPARSE_FRAME_THRESHOLD = 3;
    private static final String REDACTED = "[REDACTED]";
    private static final String HASH_PREFIX = "gci_v2\n";
    private static final String DEFAULT_LABEL = "CI failure";

    private static final Pattern ANSI = Pattern.compile(
            "(?:\u001b(?:\\][^\u0007\u001b]*(?:\u0007|\u001b\\\\)|\\[[0-?]*+[ -/]*+[@-~]|[@-_])"
                    + "|\\^\\[\\[[0-?]*+[ -/]*+[@-~])");
    private static final Pattern CONTROLS = Pattern.compile("[\\p{Cc}\\p{Cf}&&[^\\n\\t]]");
    private static final Pattern WRAPPER_HEADER = Pattern.compile(
            "^\\[(?:Failed job \\d+|Workflow log, job unspecified)\\]$");

    // Secret & PII redaction (self-contained in gitci-impl; mirrors LogSanitizer patterns + github_pat_ + email).
    private static final Pattern PRIVATE_KEY = Pattern.compile(
            "(?is)-----BEGIN[ \\t]+[A-Z0-9_-]*[ \\t]*PRIVATE[ \\t]+KEY-----.*?"
                    + "(?:-----END[ \\t]+[A-Z0-9_-]*[ \\t]*PRIVATE[ \\t]+KEY-----|\\z)");
    private static final Pattern JWT = Pattern.compile(
            "(?<![A-Za-z0-9_-])eyJ[A-Za-z0-9_-]{8,}+\\.[A-Za-z0-9_-]{8,}+"
                    + "(?:\\.[A-Za-z0-9_-]++)?(?![A-Za-z0-9_-])");
    private static final Pattern AUTH_HEADER = Pattern.compile(
            "(?im)\\b(?:authorization|proxy-authorization|cookie|set-cookie)[^\\S\\n]*+:[^\\n]*+");
    private static final Pattern BEARER = Pattern.compile(
            "(?i)\\bbearer[^\\S\\n]++[^\\s,;'\"\\])]++");
    private static final Pattern URI_SCHEME = Pattern.compile(
            "(?i)\\b(?:jdbc:[a-z0-9]++|postgresql|postgres|mysql|mongodb|redis|https?|amqps?|s?ftp)://");
    private static final Pattern API_KEYS = Pattern.compile(
            "(?i)\\b(?:github_pat_[a-z0-9_]++|gh[pousr]_[a-z0-9_]{8,}+|glpat-[a-z0-9_-]{8,}+"
                    + "|xox[baprs]-[a-z0-9-]{8,}+|sk-[a-z0-9_-]{10,}+|sk_[a-z0-9_-]{10,}+"
                    + "|hf_[a-z0-9_-]{10,}+|AKIA[0-9A-Z]{12,}+|ASIA[0-9A-Z]{12,}+)\\b");
    private static final Pattern KEY_VALUE_SECRET = Pattern.compile(
            "(?i)\\b[a-z0-9_.-]{0,64}(?:password|passwd|pwd|secret|api[_-]?key|access[_-]?token"
                    + "|refresh[_-]?token|auth[_-]?token|client[_-]?secret|private[_-]?key|credential)"
                    + "[a-z0-9_.-]{0,16}[\"']?[^\\S\\n]*+[:=][^\\S\\n]*+"
                    + "(?:\"[^\"\\r\\n]*+\"|'[^'\\r\\n]*+'|[^\\s,;'\"\\])]++)");
    private static final Pattern RAW_EMAIL = Pattern.compile(
            "(?i)\\b[a-z0-9._%+-]{1,64}@[a-z0-9.-]{1,253}\\.[a-z]{2,24}\\b");
    private static final Pattern SENSITIVE_TOKEN = Pattern.compile(
            "(?i)(?:github_pat_|(?<![A-Za-z0-9])gh[pousr]_|(?<![A-Za-z0-9])sk-[A-Za-z0-9_-]"
                    + "|(?<![A-Za-z0-9])xox[bpars]-|(?<![A-Za-z0-9])glpat-|(?<![A-Za-z0-9])AKIA"
                    + "|\\bBearer\\s|PRIVATE\\s+KEY)|(?<![A-Za-z0-9])eyJ[A-Za-z0-9_-]");

    // Text normalization (gladiator_ci_v1 + v8 repairs).
    private static final Pattern TS_RE = Pattern.compile(
            "\\b\\d{4}[-/]\\d{1,2}[-/]\\d{1,2}(?:[T :]\\d{1,2}:\\d{2}:\\d{2}(?:[.,]\\d+)?)?(?:Z|[+-]\\d{2}:?\\d{2})?\\b"
                    + "|\\b\\d{1,2}:\\d{2}:\\d{2}(?:[.,]\\d+)?\\b");
    private static final Pattern UUID_RE = Pattern.compile(
            "\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b");
    private static final Pattern URL_RE = Pattern.compile(
            "(?i)\\b(?:jdbc:[a-z0-9]+|postgresql|postgres|mysql|mongodb|redis|https?|amqps?|s?ftp)://[^\\s,;\"'\\]\\)]++");
    private static final Pattern IP_PORT_RE = Pattern.compile(
            "\\b\\d{1,3}(?:\\.\\d{1,3}){3}(?::\\d+)?\\b");
    private static final Pattern HOST_PORT_RE = Pattern.compile(
            "\\b(?:[a-zA-Z0-9-]+\\.){1,10}(?:com|org|net|edu|gov|io|cn|hk|de|uk|jp|ru|fr|nl|co|local|internal)(?::\\d+)?\\b");
    private static final Pattern BYTE_PAREN_RE = Pattern.compile(
            "(?i)\\(\\s*\\d+(?:\\.\\d+)?\\s*(?:KB|MB|GB|TB|B|KiB|MiB|GiB)\\s*\\)");
    private static final Pattern BLK_TASK_RE = Pattern.compile(
            "\\b(?:blk_-?\\d+|attempt_[0-9_]++|task_[0-9_]++|job_[0-9_]++|container_[0-9_]++"
                    + "|node-\\d+|pid[-= ]\\d+|u\\d+a\\d+)\\b");
    private static final Pattern AT_HASH_RE = Pattern.compile("@[0-9a-fA-F]{4,16}\\b");
    private static final Pattern HEX_RE = Pattern.compile(
            "\\b0x[0-9a-fA-F]++\\b|\\b(?=[0-9a-fA-F]*[a-fA-F])[0-9a-fA-F]{8,}+\\b");
    private static final Pattern WIN_PATH_RE = Pattern.compile("\\b[A-Za-z]:\\\\[^\\s,;\"'\\]\\)]++");
    private static final Pattern UNIX_PATH_RE = Pattern.compile("(?<![A-Za-z0-9_])(?:/[A-Za-z0-9._~+-]++){2,}");
    private static final Pattern NUM_RE = Pattern.compile("(?<![A-Za-z0-9_])-?\\d+(?:\\.\\d+)?(?![A-Za-z0-9_])");
    private static final Pattern WS_RE = Pattern.compile("\\s++");
    private static final Pattern PLACEHOLDER_ONLY = Pattern.compile(
            "(?i)(?:\\[redacted(?:\\s+url|_[a-z_]++)?\\]|<(?:TS|UUID|URL|HOST|IP|ID|HASH|HEX|PATH|NUM|EMAIL)>|[^A-Za-z0-9])++");

    // Line & frame parsers.
    private static final Pattern PREFIX_RE = Pattern.compile(
            "^(?:\\[?\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,12})?(?:Z|[+-]\\d{2}:?\\d{2})?\\]?\\s+)?"
                    + "(?:(?:##\\[error]|::error::)\\s*)?"
                    + "(?:(?:Suppressed:|Exception in thread \"[^\"\\r\\n]{1,100}\")\\s+)?");
    private static final Pattern CAUSED_BY_RE = Pattern.compile("^Caused by:\\s*");
    private static final Pattern EXC_LINE_RE = Pattern.compile(
            "^((?:[A-Za-z_$][A-Za-z0-9_$]{0,63}\\.){0,8}[A-Za-z_$][A-Za-z0-9_$]{0,63}"
                    + "(?:Exception|Error|Throwable))(?:\\s*:\\s*(.*))?$");
    private static final Pattern CODE_LINE_RE = Pattern.compile(
            "^(?:error\\s+)?(TS\\d{4,5}|CS\\d{4}|E\\d{4}|ENOENT|EACCES|EPERM|ECONNREFUSED|ETIMEDOUT|EADDRINUSE|ENOSPC)"
                    + "(?:\\s*:\\s*(.*))?$");
    private static final Pattern NPM_CODE_RE = Pattern.compile("\\bnpm (?:error|ERR!) code (E[A-Z0-9]{2,30})\\b");
    private static final Pattern TSC_CODE_RE = Pattern.compile("\\berror (TS\\d{4,5}):");
    private static final Pattern JAVA_FRAME_RE = Pattern.compile(
            "^at\\s+(?:(?:[A-Za-z0-9_.@-]{0,80}/){1,2})?([A-Za-z_$][A-Za-z0-9_.$<>]{1,200})\\s*\\([^\\r\\n()]{0,512}\\)");
    private static final Pattern PY_FRAME_RE = Pattern.compile(
            "^File\\s+\"([^\"\\r\\n]{1,300})\",\\s+line\\s+\\d+,\\s+in\\s+([A-Za-z0-9_.<>]+)");
    private static final Pattern JS_FRAME_RE = Pattern.compile(
            "^at\\s+(?:async\\s+)?([A-Za-z0-9_.$<>]+)\\s+\\([^\\r\\n()]{1,300}\\)");
    private static final Pattern JS_ANON_FRAME_RE = Pattern.compile(
            "^at\\s+(?:async\\s+)?(?:file://)?((?:[A-Za-z]:\\\\|/|node:|\\.\\.?/|[A-Za-z0-9_.-]+/)"
                    + "[^\\s()\\r\\n:]{1,300}|[A-Za-z0-9_.-]+\\.(?:[cm]?[jt]sx?)):\\d+(?::\\d+)?\\s*$");
    private static final Pattern RUST_FRAME_RE = Pattern.compile(
            "^\\d+:\\s+(?:0x[0-9a-fA-F]+\\s+-\\s+)?([A-Za-z0-9_:<>]+)");
    private static final Pattern GO_FRAME_RE = Pattern.compile(
            "^((?:[a-zA-Z0-9_.-]++/)++[a-zA-Z0-9_-]++(?:\\.(?:\\(\\*?[A-Za-z0-9_]++\\)|[A-Za-z0-9_]++))++)\\([^)]*\\)\\s*$");
    private static final Pattern SAFE_FRAME_CHARS = Pattern.compile(
            "[A-Za-z0-9_.$:<>/~*()+@,\\\\\\[\\]-]{1,300}");
    private static final Pattern PROXY_NUM_RE = Pattern.compile("\\$Proxy\\d+\\b");
    private static final Pattern ANON_INNER_RE = Pattern.compile("\\$\\d+\\b");

    private static final List<String> BOILERPLATE_PREFIXES = List.of(
            "java.awt.EventDispatchThread.",
            "java.awt.EventQueue.",
            "java.awt.EventQueue$",
            "java.awt.Component.dispatchEvent",
            "java.awt.Container.dispatchEvent",
            "java.awt.LightweightDispatcher.",
            "java.awt.Window.dispatchEvent",
            "javax.swing.plaf.",
            "java.lang.reflect.Method.invoke",
            "java.lang.reflect.Constructor.newInstance",
            "sun.reflect.",
            "jdk.internal.reflect.",
            "java.lang.Thread.run",
            "java.util.concurrent.ThreadPoolExecutor.",
            "java.util.concurrent.ThreadPoolExecutor$",
            "java.security.AccessController.doPrivileged",
            "org.netbeans.core.TimableEventQueue."
    );

    private record Block(String kind, String msg, List<String> frames) { }

    public static CiClusterSignature extract(String excerpt) {
        if (excerpt == null || excerpt.isBlank()) return null;
        String bounded = excerpt.length() > CiLogSanitizer.MAX_SNIPPET
                ? excerpt.substring(0, CiLogSanitizer.MAX_SNIPPET)
                : excerpt;
        String cleaned = preprocess(bounded);
        if (cleaned.isBlank()) return null;

        List<String> lines = cleaned.lines().toList();
        List<Block> blocks = parseBlocks(lines);
        if (blocks.isEmpty()) {
            return extractLogFallback(lines);
        }

        Block first = blocks.getFirst();
        Block last = blocks.getLast();
        Block chosen = blocks.size() > 1 && (last.kind() != null || !last.frames().isEmpty()) ? last : first;
        String kind = chosen.kind() != null ? chosen.kind() : (first.kind() != null ? first.kind() : "UnknownError");
        String msg = !chosen.msg().isEmpty() ? chosen.msg() : first.msg();
        List<String> rawFrames = !chosen.frames().isEmpty() ? chosen.frames() : first.frames();

        List<String> filtered = new ArrayList<>(rawFrames.size());
        for (String frame : rawFrames) {
            if (!isBoilerplate(frame)) filtered.add(frame);
        }
        if (filtered.isEmpty()) filtered = rawFrames;

        List<String> collapsed = collapseCycles(filtered);
        int limit = Math.min(collapsed.size(), MAX_FRAMES);
        List<String> formattedFrames = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            String formatted = formatFrame(collapsed.get(i));
            if (isSafeFrame(formatted)) formattedFrames.add(formatted);
        }

        String shortKind = kind.substring(kind.lastIndexOf('.') + 1);
        String normMsg = "";
        if (formattedFrames.size() <= SPARSE_FRAME_THRESHOLD && !msg.isEmpty()) {
            normMsg = normalizeText(msg, MAX_SPARSE_MSG_CHARS, false);
            if (!isSafeText(normMsg)) {
                normMsg = "";
            }
        }
        String header = normMsg.isEmpty() ? "error " + shortKind : "error " + shortKind + ": " + normMsg;
        StringBuilder sb = new StringBuilder(Math.min(MAX_EXPORT_CHARS, header.length() + formattedFrames.size() * 48));
        sb.append(truncateChars(header, MAX_EXPORT_CHARS));
        for (String frame : formattedFrames) {
            String frameLine = "\nat " + frame;
            if (sb.length() + frameLine.length() > MAX_EXPORT_CHARS) break;
            sb.append(frameLine);
        }
        String canonical = sb.toString();
        if (!isSafeText(canonical)) {
            canonical = redact(canonical);
            if (!isSafeText(canonical)) return null;
        }
        String label = "UnknownError".equals(shortKind) ? DEFAULT_LABEL : truncateChars(shortKind, 120);
        return new CiClusterSignature(sha256(HASH_PREFIX + canonical), VERSION, canonical, label);
    }

    private static CiClusterSignature extractLogFallback(List<String> lines) {
        List<String> selected = new ArrayList<>(MAX_FALLBACK_LINES);
        for (String rawLine : lines) {
            String stripped = rawLine.strip();
            if (stripped.isEmpty() || WRAPPER_HEADER.matcher(stripped).matches() || isPlaceholderOnly(stripped)) {
                continue;
            }
            selected.add(stripped);
            if (selected.size() == MAX_FALLBACK_LINES) break;
        }
        if (selected.isEmpty()) return null;
        String template = normalizeText(String.join(" | ", selected), MAX_LOG_TEMPLATE_CHARS, true);
        if (template.isBlank() || isPlaceholderOnly(template)) return null;
        String canonical = truncateChars("log " + template, MAX_EXPORT_CHARS);
        if (!isSafeText(canonical)) {
            canonical = redact(canonical);
            if (!isSafeText(canonical) || canonical.length() <= 4 || isPlaceholderOnly(canonical.substring(4))) {
                return null;
            }
        }
        return new CiClusterSignature(sha256(HASH_PREFIX + canonical), VERSION, canonical, toolLabel(lines));
    }

    /** Names the error code of common tools. Only the code is taken: other log text stays out of titles and alerts. */
    private static String toolLabel(List<String> lines) {
        for (String line : lines) {
            Matcher npm = NPM_CODE_RE.matcher(line);
            if (npm.find()) return "npm " + npm.group(1);
            Matcher typescript = TSC_CODE_RE.matcher(line);
            if (typescript.find()) return "TypeScript " + typescript.group(1);
        }
        return DEFAULT_LABEL;
    }

    private static List<Block> parseBlocks(List<String> lines) {
        List<Block> blocks = new ArrayList<>();
        String curKind = null;
        String curMsg = "";
        List<String> curFrames = new ArrayList<>();

        for (String rawLine : lines) {
            String stripped = rawLine.strip();
            if (stripped.isEmpty() || WRAPPER_HEADER.matcher(stripped).matches()) continue;
            String line = PREFIX_RE.matcher(stripped).replaceFirst("").strip();
            if (line.isEmpty()) continue;

            Matcher caused = CAUSED_BY_RE.matcher(line);
            if (caused.find()) {
                if (curKind != null || !curFrames.isEmpty()) {
                    blocks.add(new Block(curKind, curMsg, curFrames));
                }
                curKind = null;
                curMsg = "";
                curFrames = new ArrayList<>();
                line = line.substring(caused.end()).strip();
                if (line.isEmpty()) continue;
            }

            if (curKind == null) {
                Matcher exc = EXC_LINE_RE.matcher(line);
                if (exc.matches()) {
                    String candidate = exc.group(1);
                    if (isSafeToken(candidate)) {
                        curKind = candidate;
                        curMsg = exc.group(2) == null ? "" : exc.group(2).strip();
                    }
                    continue;
                }
                Matcher code = CODE_LINE_RE.matcher(line);
                if (code.matches()) {
                    String candidate = code.group(1);
                    if (isSafeToken(candidate)) {
                        curKind = candidate;
                        curMsg = code.group(2) == null ? "" : code.group(2).strip();
                    }
                    continue;
                }
            }

            String frame = parseFrame(line);
            if (frame != null && isSafeFrame(frame)) {
                curFrames.add(frame);
            }
        }
        if (curKind != null || !curFrames.isEmpty()) {
            blocks.add(new Block(curKind, curMsg, curFrames));
        }
        return blocks;
    }

    private static String parseFrame(String line) {
        Matcher java = JAVA_FRAME_RE.matcher(line);
        if (java.find()) return java.group(1);

        Matcher py = PY_FRAME_RE.matcher(line);
        if (py.find()) return basename(py.group(1)) + ":" + py.group(2);

        Matcher js = JS_FRAME_RE.matcher(line);
        if (js.find()) return js.group(1);

        Matcher jsAnon = JS_ANON_FRAME_RE.matcher(line);
        if (jsAnon.matches()) return basename(jsAnon.group(1)) + ":<anonymous>";

        Matcher rust = RUST_FRAME_RE.matcher(line);
        if (rust.find()) return rust.group(1);

        Matcher go = GO_FRAME_RE.matcher(line);
        if (go.matches() && go.group(1).contains("/")) return go.group(1);

        return null;
    }

    private static String basename(String path) {
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        int colon = name.lastIndexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    private static boolean isBoilerplate(String frame) {
        for (String prefix : BOILERPLATE_PREFIXES) {
            if (frame.startsWith(prefix)) return true;
        }
        return false;
    }

    static List<String> collapseCycles(List<String> items) {
        if (items.size() <= 1) return items;
        List<String> dedup = new ArrayList<>(items.size());
        for (String item : items) {
            if (dedup.isEmpty() || !dedup.getLast().equals(item)) {
                dedup.add(item);
            }
        }
        List<String> out = new ArrayList<>(dedup.size());
        int i = 0;
        while (i < dedup.size()) {
            int matched = 0;
            for (int k = 2; k <= 5; k++) {
                if (out.size() >= k && i + k <= dedup.size()
                        && out.subList(out.size() - k, out.size()).equals(dedup.subList(i, i + k))) {
                    matched = k;
                    break;
                }
            }
            if (matched > 0) {
                i += matched;
            } else {
                out.add(dedup.get(i));
                i++;
            }
        }
        return out;
    }

    private static String formatFrame(String frame) {
        String sym = PROXY_NUM_RE.matcher(frame).replaceAll("\\$Proxy");
        sym = ANON_INNER_RE.matcher(sym).replaceAll("");
        if (sym.contains(".") && !sym.contains(":")) {
            String[] parts = sym.split("\\.", -1);
            if (parts.length > PKG_DEPTH) {
                return String.join(".", Arrays.copyOfRange(parts, parts.length - PKG_DEPTH, parts.length));
            }
        }
        return sym;
    }

    private static String preprocess(String input) {
        String clean = ANSI.matcher(input).replaceAll("");
        clean = clean.replace("\r\n", "\n").replace('\r', '\n');
        clean = CONTROLS.matcher(clean).replaceAll("");
        return redact(clean);
    }

    private static String redact(String input) {
        String s = PRIVATE_KEY.matcher(input).replaceAll(REDACTED);
        s = JWT.matcher(s).replaceAll(REDACTED);
        s = AUTH_HEADER.matcher(s).replaceAll(REDACTED);
        s = BEARER.matcher(s).replaceAll(REDACTED);
        s = redactUriCredentials(s);
        s = API_KEYS.matcher(s).replaceAll(REDACTED);
        s = KEY_VALUE_SECRET.matcher(s).replaceAll(REDACTED);
        return RAW_EMAIL.matcher(s).replaceAll("<EMAIL>");
    }

    static String redactUriCredentials(String input) {
        if (input == null || input.indexOf("://") < 0) return input;
        Matcher matcher = URI_SCHEME.matcher(input);
        int len = input.length();
        int cursor = 0;
        int searchFrom = 0;
        StringBuilder out = null;
        while (searchFrom < len && matcher.find(searchFrom)) {
            int authStart = matcher.end();
            int authEnd = authStart;
            while (authEnd < len && !isAuthorityTerminator(input.charAt(authEnd))) {
                authEnd++;
            }
            int lastAt = -1;
            int firstColon = -1;
            for (int i = authStart; i < authEnd; i++) {
                char c = input.charAt(i);
                if (c == '@') {
                    lastAt = i;
                } else if (c == ':' && firstColon < 0) {
                    firstColon = i;
                }
            }
            if (lastAt > authStart && firstColon >= authStart && firstColon + 1 < lastAt) {
                int chosenAt = -1;
                int hostEnd = -1;
                for (int i = lastAt, nextAt = authEnd; i > firstColon + 1; i--) {
                    if (input.charAt(i) == '@') {
                        int candidateHostEnd = scanValidHostEnd(input, i + 1, nextAt);
                        if (candidateHostEnd > i + 1) {
                            chosenAt = i;
                            hostEnd = candidateHostEnd;
                            break;
                        }
                        nextAt = i;
                    }
                }
                if (chosenAt > firstColon + 1) {
                    if (out == null) out = new StringBuilder(len);
                    out.append(input, cursor, firstColon + 1).append(REDACTED);
                    cursor = chosenAt;
                    searchFrom = hostEnd;
                    continue;
                }
            }
            // Only keep scanning inside [authStart, authEnd) when authEnd stopped at '/', which can begin
            // a concatenated scheme (e.g. "redis://h1:6379,redis://u2:p2@h2"); [authStart, authEnd) spans are disjoint.
            searchFrom = authEnd < len && input.charAt(authEnd) == '/' ? authStart : authEnd;
        }
        if (out == null) return input;
        return out.append(input, cursor, len).toString();
    }

    private static boolean isAuthorityTerminator(char c) {
        return c == '/' || c == '?' || c == '#' || c == '"' || c == '\'' || Character.isWhitespace(c);
    }

    private static boolean isHostDelimiter(char c) {
        return c == ')' || c == ']' || c == '}' || c == ',' || c == ';' || c == '<' || c == '>';
    }

    private static int scanValidHostEnd(String input, int hostStart, int authEnd) {
        if (hostStart >= authEnd) return -1;
        if (input.charAt(hostStart) == '[') {
            int close = hostStart + 1;
            while (close < authEnd && input.charAt(close) != ']') {
                close++;
            }
            if (close <= hostStart + 1 || close >= authEnd) return -1;
            int end = close + 1;
            if (end + 1 < authEnd && input.charAt(end) == ':' && isAsciiDigit(input.charAt(end + 1))) {
                end++;
                while (end < authEnd && isAsciiDigit(input.charAt(end))) {
                    end++;
                }
            }
            return end;
        }
        int end = hostStart;
        while (end < authEnd && !isHostDelimiter(input.charAt(end))) {
            end++;
        }
        while (end > hostStart && (input.charAt(end - 1) == ':' || input.charAt(end - 1) == '.')) {
            end--;
        }
        if (end <= hostStart || input.charAt(hostStart) == ':') return -1;
        return end;
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    static String normalizeText(String text, int maxLen, boolean isLog) {
        String s = TS_RE.matcher(text).replaceAll("<TS>");
        s = UUID_RE.matcher(s).replaceAll("<UUID>");
        s = URL_RE.matcher(s).replaceAll("<URL>");
        s = RAW_EMAIL.matcher(s).replaceAll("<EMAIL>");
        s = IP_PORT_RE.matcher(s).replaceAll("<HOST>");
        if (isLog) {
            s = HOST_PORT_RE.matcher(s).replaceAll("<HOST>");
            s = BYTE_PAREN_RE.matcher(s).replaceAll("");
        }
        s = BLK_TASK_RE.matcher(s).replaceAll("<ID>");
        s = AT_HASH_RE.matcher(s).replaceAll("@<HASH>");
        s = HEX_RE.matcher(s).replaceAll("<HEX>");
        s = WIN_PATH_RE.matcher(s).replaceAll("<PATH>");
        s = UNIX_PATH_RE.matcher(s).replaceAll("<PATH>");
        s = NUM_RE.matcher(s).replaceAll("<NUM>");
        s = WS_RE.matcher(s).replaceAll(" ").strip();
        if (isLog && !s.isEmpty()) {
            String[] tokens = s.split(" ");
            if (tokens.length >= 6) {
                s = String.join(" ", collapseCycles(Arrays.asList(tokens)));
            }
        }
        return truncateChars(s, maxLen);
    }

    private static boolean isPlaceholderOnly(String text) {
        return text.isBlank() || PLACEHOLDER_ONLY.matcher(text).matches();
    }

    private static boolean isSafeToken(String value) {
        return value != null && !value.isEmpty() && isSafeText(value);
    }

    private static boolean isSafeFrame(String frame) {
        return frame != null && !frame.isEmpty()
                && !frame.contains(REDACTED)
                && !frame.contains("[redacted]")
                && !frame.contains("<EMAIL>")
                && SAFE_FRAME_CHARS.matcher(frame).matches()
                && isSafeText(frame);
    }

    private static boolean isSafeText(String value) {
        return !SENSITIVE_TOKEN.matcher(value).find() && !RAW_EMAIL.matcher(value).find();
    }

    private static String truncateChars(String value, int maxLen) {
        if (value.length() <= maxLen) return value;
        int end = maxLen;
        if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(0, end).stripTrailing();
    }

    private static String sha256(String canonical) {
        try {
            byte[] fingerprint = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(fingerprint);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required by Java", ex);
        }
    }

    @Override
    public String toString() {
        return "CiClusterSignature[version=" + version + "]";
    }
}
