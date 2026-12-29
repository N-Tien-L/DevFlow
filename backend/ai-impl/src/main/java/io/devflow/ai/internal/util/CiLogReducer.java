package io.devflow.ai.internal.util;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Diversity-aware multi-failure CI log reducer and verified-signal extractor ported from
 * {@code gladiator_ci_v4} (T-080). Package-private helper backing {@link LogSanitizer}.
 *
 * <p>Every cleaned line is capped at {@value #MAX_SINGLE_LINE_CHARS} characters before scoring and
 * pattern extraction, and all regexes over unbounded lines use linear-time/possessive constructs to
 * guard against backtracking on 200 KB+ inputs.
 */
final class CiLogReducer {

    static final String OMITTED_MARKER = "... [omitted] ...";
    static final int MAX_SINGLE_LINE_CHARS = 520;
    private static final int MID_KEEP_HEAD = 248;
    private static final int MID_KEEP_TAIL = 256;
    private static final String MID_MARKER = " ...[mid]... ";

    private static final String SIGNALS_OPEN = "[VERIFIED LOG SIGNALS]\n";
    private static final String SIGNALS_CLOSE = "\n[/VERIFIED LOG SIGNALS]\n";
    private static final Pattern SIGNALS_TAG_RE = Pattern.compile("\\[/?VERIFIED LOG SIGNALS\\]",
            Pattern.CASE_INSENSITIVE);
    private static final String TRIM_CHARS = "`'\"(),:;<>|";

    private static final Pattern ANSI_ESCAPE_RE = Pattern.compile(
            "\\u001B(?:\\][^\\u0007\\u001B]*+(?:\\u0007|\\u001B\\\\)|\\[[0-?]*+[ -/]*+[@-~]|[@-_])"
                    + "|\\^\\[(?:\\][^\\u0007\\u001B]*+(?:\\u0007|\\u001B\\\\)|\\[[0-?]*+[ -/]*+[@-~])");

    private static final Pattern TIMESTAMP_PREFIX_RE = Pattern.compile(
            "^(?:\\[?\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,12}+)?(?:Z|[+-]\\d{2}:?\\d{2})?\\]?[ \\t]++|\\[\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,6}+)?\\][ \\t]++)");

    private static final Pattern PROGRESS_DOTS_RE = Pattern.compile(
            "([.sSxXfFeE])\\1{12,}+|(?:\\.[ \\t]*+){12,}+");

    private static final Pattern STEP_HEADER_RE = Pattern.compile(
            "^(?:##\\[group\\](?:Step:|Run\\s+|Post\\s+)|={3,}\\s*Step:)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern POST_CLEANUP_START_RE = Pattern.compile(
            "^(?:(?:##\\[group\\])?Post\\s+Run\\b|Post job cleanup\\b|Cleaning up orphan processes\\b)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern POST_CLEANUP_ERROR_RE = Pattern.compile(
            "(?:##\\[error\\]|::error::|\\bHTTP\\s+[45]\\d\\d\\b|Resource not accessible|Permission\\s+denied|Process completed with exit code [1-9])",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern SPAM_LINE_RE = Pattern.compile(
            "^(?:(?:INFO\\s+)?downloading\\b|(?:INFO\\s+)?downloaded\\b|progress\\s*\\(|receiving objects:|resolving deltas:|unpacking objects:|remote:\\s*(?:counting|compressing)\\s+objects|collecting\\s+\\S+|using cached\\s+\\S+|installing collected packages|requirement already satisfied|reading package lists|building dependency tree|reading state information|get:\\d+\\s+https?://|hit:\\d+\\s+https?://|ign:\\d+\\s+https?://|fetching\\s+|pulling fs layer|verifying checksum|download complete|extracting\\s+\\[|already exists|waiting\\s*$|added\\s+\\d+\\s+packages|up to date,\\s+audited|##\\[endgroup\\]\\s*$|\\[command\\]/usr/bin/git\\s+config\\s+--local\\s+--(?:unset|get-all|name-only)|\\[command\\]/usr/bin/git\\s+submodule\\s+foreach|Terminate orphan process:|Cleaning up orphan processes|##\\[warning\\]Node\\.js\\s+\\d+\\s+actions are deprecated|\\d{1,3}%\\s*\\|[#=\\-\\s>]++\\||\\[[#=\\-\\s>.]{6,}+\\])",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern COVERAGE_ROW_RE = Pattern.compile(
            "^\\S+\\.(?:py|ts|tsx|js|jsx|go)\\s+\\d+\\s+\\d+\\s+(?:\\d+\\s+){0,3}\\d+%\\s*$");

    private static final Pattern CONTINUATION_RE = Pattern.compile("^\\s*\\[continuation\\]");

    private static final Pattern BENIGN_NOISE_RE = Pattern.compile(
            "(?:error\\s*=\\s*(?:nil|null|none|false|0)\\b|\\b0\\s+(?:errors?|failures?|failed)\\b|fail-on-cache-miss|continue-on-error|ignore[-_]errors?|no\\s+errors?\\b|without\\s+errors?\\b|0\\s+warnings?\\b|error\\s+utf-8\\s+\\(No ANSI\\)|passed,\\s*0\\s+failed|0\\s+failures?\\s+in\\s+doctest|^\\s*PASS\\s+\\S+|^\\s*ok\\s+\\S+)",
            Pattern.CASE_INSENSITIVE);

    private static final String[] FAST_SIGNAL_SUBSTRS = {
            "err", "fail", "excep", "fatal", "panic", "warn", "trace", "segfault", "segmentation",
            "sigsegv", "sigabrt", "oom", "core dumped", "bus error", "hook id", "modified by this hook",
            "reformat", "fixing ", "rewriting ", "diff --git", "filecheck", "check", "coverage",
            "denied", "resource not accessible", "http 4", "http 5", "status code ", "403", "404",
            "500", "502", "503", "vulnerable", "patched", "eresolve", "exit code", "exit status",
            "caused by", "make: ***", "recipe", "cannot find", "not found", "data race", "doctest",
            "docstring", "build finished with problems", "severe", "at ", "file \"", "-->", ": error",
            "- error", ": note:", "==> ", "incorrectly sorted", "prettier", "code style", "\u25CF ",
            "path:", "--- ", "+++ ", ": in ", "_test.go:", "collecting ", "sphinx."
    };

    private static final String[] FAST_COLON_EXTS = {
            ".py:", ".pyi:", ".ts:", ".tsx:", ".js:", ".jsx:", ".go:", ".rs:", ".java:", ".kt:",
            ".kts:", ".rst:", ".c:", ".cc:", ".cpp:", ".h:", ".hpp:", ".cs:", ".rb:"
    };

    private static final Pattern COMPILER_ERR_RE = Pattern.compile(
            "(?:^|[\\s\"'(])[^\\s:;\"'()]+\\.(?:py|pyi|c|cc|cpp|cxx|h|hpp|hxx|java|kt|kts|ts|tsx|js|jsx|rs|go|cs|rb)(?::\\d+(?::\\d+)?|\\(\\d+,\\d+\\))\\s*(?::|-)\\s*(?:fatal\\s+)?error\\b");

    private static final Pattern LINT_CODE_RE = Pattern.compile(
            "(?:^|[\\s\"'(])[^\\s:;\"'()]+\\.(?:py|pyi|js|jsx|ts|tsx|go|rs|java|kt|kts):\\d+(?::\\d+)?:\\s*(?:[A-Z]{1,5}\\d{2,5}\\b|\\[[A-Z]\\d{4}\\()");

    private static final Pattern SPHINX_WARNING_RE = Pattern.compile(
            "(?:[^\\s:;]+:\\d*:\\s*(?:WARNING|ERROR|SEVERE):|docstring of [\\w.]+:\\d*:\\s*WARNING:|sphinx\\.errors\\.\\w+:|\\b[1-9]\\d*\\s+failures?\\s+in\\s+(?:doctest|tests)\\b|Doctest summary|Warning,\\s*treated as error!|build finished with problems)");

    private static final Pattern TIER1_ROOT_CAUSE_RE = Pattern.compile(
            "(?:Fatal Python error:|Segmentation fault|SIGSEGV|SIGABRT|OOMKilled|core dumped|bus error"
                    + "|^\\s*panic:|WARNING:\\s*DATA RACE|\\berror\\[E\\d{4}\\]|\\berror\\s+(?:TS\\d{4,5}|CS\\d{4})\\b"
                    + "|Found\\s+[1-9]\\d*\\s+errors?(?:\\s+in\\s+\\d+\\s+files?)?|\\.{5,}Failed\\b"
                    + "|Files were modified by this hook"
                    + "|^(?:would reformat|Reformatting|reformatted|Fixing|Rewriting)\\s+\\S+"
                    + "|Imports are incorrectly sorted|^diff --git\\s+a/\\S+"
                    + "|={3,}\\s*(?:FAILURES|ERRORS|short test summary info)\\s*={3,}"
                    + "|_{3,}\\s*ERROR collecting\\s+\\S+"
                    + "|^\\s*FAILED\\s+\\S+|^\\s*FAILED:\\s*\\[code=[1-9]\\d*\\]|^\\s*E\\s{2,}\\S"
                    + "|^\\s*---\\s*FAIL:|^\\s*FAIL\\t|^\\s*FAIL\\s+\\S+\\.(?:test|spec)\\.[A-Za-z]+"
                    + "|^\\s*\\u25CF\\s+\\S+|^\\s*FAIL:\\s+\\S+\\s+\\([\\w.]+\\)"
                    + "|^\\s*[\\w./-]+_test\\.go:\\d+:\\s+\\S+|\\btest\\s+\\S+.*\\.\\.\\.\\s+FAILED\\b"
                    + "|FileCheck|error:\\s*CHECK|>\\s*[\\w$.()]+\\s+FAILED\\b"
                    + "|Tests run:.*(?:Failures|Errors):\\s*[1-9]"
                    + "|No tests found,\\s*exiting with code [1-9]"
                    + "|failed to pass within \\d+ retries"
                    + "|Traceback \\(most recent call last\\):"
                    + "|\\b(?:[A-Z][A-Za-z0-9_]*(?:Error|Exception)|AssertionFailedError|PSQLException)\\s*:"
                    + "|Coverage failure:|FAIL Required test coverage"
                    + "|ERROR:\\s*failed to solve|did not complete successfully:\\s*exit code"
                    + "|(?:HTTP\\s+[45]\\d\\d|status code\\s+[45]\\d\\d|returned error:\\s*[45]\\d\\d|502 Bad Gateway)"
                    + "|Resource not accessible by integration|Permission\\s+to\\s+\\S+\\s+denied|Permission denied"
                    + "|Vulnerable versions|Patched versions|ERESOLVE|npm ERR!|ERR_PNPM"
                    + "|error:\\s*Recipe\\s+`[^`]+`\\s+failed|^\\s*fatal:\\s+\\S+|==>\\s+\\S+"
                    + "|Code style issues found|Forgot to run Prettier)");

    private static final Pattern TIER2_SUPPORT_RE = Pattern.compile(
            "(?:##\\[error\\]|::error::|^\\s*Caused by:|^\\s*WARNING:\\s+\\S+|FAILURE:\\s*Build failed"
                    + "|BUILD FAILED|BUILD FAILURE|COMPILATION ERROR|COMPILATION FAILURE"
                    + "|evaluation failed\\s*:\\(|make:\\s*\\*\\*\\*|> Task\\s+:\\S+\\s+FAILED"
                    + "|={2,}\\s*\\d+\\s+failed.*={2,}|Test Suites:\\s*\\d+\\s+failed"
                    + "|Process completed with exit code [1-9]\\d*|returned non-zero exit status"
                    + "|^\\s*(?:stderr:\\s*)?ERROR:\\s+\\S+|^\\s*Error:\\s+\\S+"
                    + "|^(?:---|\\+\\+\\+)\\s+(?:a/|b/|\\./|/)?\\S+\\.\\w+|^\\s*Path:\\s+\\S+"
                    + "|Cannot find module|ModuleNotFoundError|ImportError|SyntaxError|AssertionError"
                    + "|NullPointerException|AttributeError|TypeError|ValueError|RuntimeError|KeyError"
                    + "|^\\s*failures:\\s*$)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern COMPILER_NOTE_RE = Pattern.compile(
            "(?:^|[\\s\"'(])[^\\s:;\"'()]+\\.(?:c|cc|cpp|cxx|h|hpp|hxx|rs|py|ts|tsx|go|java|kt|kts):\\d+(?::\\d+)?:\\s*note:");

    private static final Pattern STACK_FRAME_RE = Pattern.compile(
            "^\\s*(?:at\\s+(?:async\\s+)?[\\w$.<>/\\-]+\\s*\\([^\\r\\n()]{1,260}\\)"
                    + "|at\\s+/[^\\r\\n]{1,260}:\\d+:\\d+"
                    + "|File\\s+\"[^\"\\r\\n]{1,260}\",\\s+line\\s+\\d+"
                    + "|[\\w./-]+\\.(?:py|pyi):\\d+:\\s+in\\s+\\S+"
                    + "|-->\\s+\\S+:\\d+:\\d+"
                    + "|\\S+\\.go:\\d+\\s+\\+0x[0-9a-f]+)");

    private static final String FILE_EXTS =
            "py|pyi|java|kt|kts|ts|tsx|js|jsx|mjs|cjs|go|rs|rb|c|cc|cpp|cxx|h|hpp|hxx|cs"
                    + "|yml|yaml|json|toml|xml|sh|bash|gradle|groovy|md|rst|ipynb|cfg|ini|cmake"
                    + "|proto|sql|css|scss|html|vue|svelte|swift|scala|php|tf";

    private static final Pattern FILE_REF_RE = Pattern.compile(
            "(?:^|[\\s\"'(,`\\]:=>|])((?:/|\\.\\.?/)?(?:[\\w.+@-]++/)++[\\w.+@-]+\\.(?:" + FILE_EXTS + "))(?=$|[:\\s\"'),`\\]|;])");

    private static final Pattern FILE_REF_FULL_RE = Pattern.compile(
            "(?:/|\\.\\.?/)?(?:[\\w.+@-]++/)++[\\w.+@-]+\\.(?:" + FILE_EXTS + ")");

    private static final Pattern BARE_LOC_FILE_RE = Pattern.compile(
            "(?:^|[\\s\"'(,`\\]:=>])([A-Za-z0-9_.-]+\\.(?:py|pyi|java|kt|kts|ts|tsx|js|jsx|go|rs|cpp|hpp|c|h|cs|rb|rst|md|yml|yaml|toml|json|gradle|sh))(?::\\d+|\\(\\d+,\\d+\\))");

    private static final Pattern SITE_PKG_SPLIT_RE = Pattern.compile("(?:site-packages|dist-packages)/(.+)$");

    private static final Pattern THIRD_PARTY_NOISE_RE = Pattern.compile(
            "(?:/usr/lib/|/usr/include/|/opt/hostedtoolcache/|/root/\\.cache/|node_modules/|/go/pkg/mod/"
                    + "|site-packages/|dist-packages/|\\.tox/|\\.venv/|venv/|conda/|micromamba/"
                    + "|(?:^|/)\\.\\./deps/|(?:^|/)deps/openssl/|/lib/python\\d|(?:^|/)dist/(?:build|esm|cjs)/"
                    + "|^sys/|meson-private/|/tmp/|tmp[a-z0-9_]+/testfile\\.)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern RUNNER_WORK_PREFIX_RE = Pattern.compile(
            "^(?:/(?:home|Users)/runner/work/[^/]++/[^/]++/|/github/workspace/|/__w/[^/]++/[^/]++/|/workspace/|/app/|\\.\\./\\.\\./|\\./|a/|b/)");

    private static final Pattern TRAILING_DIFF_SIDE_RE = Pattern.compile(":(?:before|after)$");
    private static final Pattern REPO_PREFIX_RE = Pattern.compile("^(?:python|py|django|flask|fastapi)[-_]");
    private static final Pattern DIGIT_NORM_RE = Pattern.compile("\\b\\d+(?:\\.\\d+)?\\b");

    private static final Pattern FRAMEWORK_BARE_FILE_RE = Pattern.compile(
            "^(?:assert(?:ion)?[a-z]*|executeactionstaskexecuter|native?methodaccessorimpl"
                    + "|delegatingmethodaccessorimpl|method|reflect[a-z]*|thread|object"
                    + "|testlauncher[a-z]*|gradle[a-z]*executer|junit[a-z]*)\\.(?:java|kt|py|js)$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern TEST_FILE_HINT_RE = Pattern.compile(
            "(?:^tests?/|/tests?/|test_[^/]+$|_test\\.[^/]+$|Tests?\\.[A-Za-z]+$|\\.spec\\.|\\.test\\.|__tests__/)",
            Pattern.CASE_INSENSITIVE);

    private static final List<Pattern> FAIL_TEST_PATTERNS = List.of(
            Pattern.compile("^\\s*FAILED\\s+([^\\s]+\\.(?:py|ts|tsx|js|jsx|rs|go)::[^\\s]+)"),
            Pattern.compile("^\\s*---\\s*FAIL:\\s+([A-Za-z0-9_./-]+)"),
            Pattern.compile(">\\s*([A-Za-z0-9_$.]+(?:\\s*>\\s*[A-Za-z0-9_$().]+)?)\\s+FAILED\\b"),
            Pattern.compile("\\btest\\s+([^\\s]+(?:\\s+[^\\s]+)?)\\s+\\.\\.\\.\\s+FAILED\\b"),
            Pattern.compile("^\\s*FAIL\\s+([^\\s]+\\.(?:test|spec)\\.[A-Za-z]+)"),
            Pattern.compile("^\\s*FAIL:\\s+([A-Za-z0-9_.]+\\s+\\([\\w.]+\\))"),
            Pattern.compile("^\\s*\\u25CF\\s+([^\\r\\n]{3,110})"),
            Pattern.compile("^\\s*Path:\\s+([A-Za-z0-9_./-]+)"),
            Pattern.compile("^\\s*>\\s*Task\\s+(:[^\\s]+)\\s+FAILED\\b"),
            Pattern.compile("^\\s*([^\\s]+)\\s+failed to pass within \\d+ retries"),
            Pattern.compile("\\[([A-Za-z0-9_.-]+test[A-Za-z0-9_.-]*)\\].*(?:timed?\\s*out|FAILED|failed)")
    );

    private static final Pattern PRECOMMIT_FAIL_RE = Pattern.compile("^([A-Za-z0-9_ /()-]{2,48}?)\\.{5,}Failed\\b");
    private static final Pattern HOOK_ID_RE = Pattern.compile("^\\s*-\\s*hook id:\\s*([A-Za-z0-9_.-]+)");
    private static final Pattern GRADLE_TASK_FAIL_RE = Pattern.compile("^>\\s*Task\\s+(:[^\\s]+)\\s+FAILED\\b");
    private static final Pattern DOCSTRING_MODULE_RE = Pattern.compile("docstring of ([A-Za-z0-9_.]+)");
    private static final Pattern UNITTEST_MOD_RE = Pattern.compile("^\\s*FAIL:\\s+\\S+\\s+\\(([\\w.]+)\\)");

    private static final Set<String> IGNORED_REPO_TOKENS = Set.of("python", "repo", "core", "app", "lib", "cli");
    private static final List<String> COMMON_REPO_ROOTS = List.of(
            "test/", "tests/", "src/", "lib/", "packages/", "cmd/", "internal/", "pkg/", "docs/");

    private CiLogReducer() {
    }

    record RawReduction(String reducedLog, String signalsBlock) {
    }

    private record LogEntry(String line, int score, boolean isHdr, String header) {
    }

    private record Window(int start, int end, int score, String header) {
    }

    private record SelectedBlock(int start, int end, String text) {
    }

    private static final class FileStat {
        int maxScore;
        int count;
        final int firstIdx;
        boolean isTest;
        final boolean hasSlash;

        FileStat(int score, int firstIdx, boolean isTest, boolean hasSlash) {
            this.maxScore = score;
            this.count = 1;
            this.firstIdx = firstIdx;
            this.isTest = isTest;
            this.hasSlash = hasSlash;
        }
    }

    private record BareCandidate(String file, int score, int idx) {
    }

    static RawReduction reduce(String sanitizedInput, String repo, int maxChars, int maxSignalsChars,
            String separator, UnaryOperator<String> postCleanRedactor) {
        if (sanitizedInput == null || sanitizedInput.isBlank() || maxChars <= 0) {
            return new RawReduction("", "");
        }
        String repoName = extractRepoName(repo);
        Set<String> repoTokens = deriveRepoPkgTokens(repoName);

        List<String> cleanedLines = cleanAllLines(sanitizedInput, postCleanRedactor);
        if (cleanedLines.isEmpty()) {
            return new RawReduction("", "");
        }

        cleanedLines = stripTrailingPostCleanup(cleanedLines);
        List<LogEntry> entries = scoreAndFilterSpam(cleanedLines);
        if (entries.isEmpty()) {
            return new RawReduction("", "");
        }

        String signalsBlock = maxSignalsChars > 0
                ? extractSignalsBlock(entries, repoTokens, repoName, maxSignalsChars)
                : "";

        List<LogEntry> deduped = dedupEntriesPreservingFiles(entries, repoTokens, repoName);
        String reducedLog = reduceDiversityAware(deduped, maxChars, separator, repoTokens, repoName);
        return new RawReduction(reducedLog, signalsBlock);
    }

    static String reduceLogOnly(String input, String repo, int maxChars, String separator,
            UnaryOperator<String> postCleanRedactor) {
        return reduce(input, repo, maxChars, 0, separator, postCleanRedactor).reducedLog();
    }

    private static List<String> cleanAllLines(String input, UnaryOperator<String> postCleanRedactor) {
        List<String> out = new ArrayList<>();
        int start = 0;
        int len = input.length();
        while (start <= len) {
            int nl = input.indexOf('\n', start);
            String rawLine = nl < 0 ? input.substring(start) : input.substring(start, nl);
            String cleaned = cleanLine(rawLine, postCleanRedactor);
            if (cleaned != null) {
                out.add(cleaned);
            }
            if (nl < 0) {
                break;
            }
            start = nl + 1;
        }
        return out;
    }

    private static String cleanLine(String rawLine, UnaryOperator<String> postCleanRedactor) {
        if (rawLine.isEmpty()) {
            return null;
        }
        String line = rawLine;
        boolean hadAnsiOrCr = false;

        if (line.indexOf('\r') >= 0) {
            hadAnsiOrCr = true;
            String lastNonBlank = null;
            int segStart = 0;
            int len = line.length();
            while (segStart <= len) {
                int cr = line.indexOf('\r', segStart);
                String seg = cr < 0 ? line.substring(segStart) : line.substring(segStart, cr);
                if (!seg.isBlank()) {
                    lastNonBlank = seg;
                }
                if (cr < 0) {
                    break;
                }
                segStart = cr + 1;
            }
            if (lastNonBlank == null) {
                return null;
            }
            line = lastNonBlank;
        }

        if (line.indexOf('\u001B') >= 0 || line.contains("^[[") || line.contains("^[]")) {
            hadAnsiOrCr = true;
            line = ANSI_ESCAPE_RE.matcher(line).replaceAll("");
        }

        if (!line.isEmpty() && line.charAt(0) == '\uFEFF') {
            line = line.substring(1);
        }

        if (!line.isEmpty()) {
            char first = line.charAt(0);
            if ((first >= '0' && first <= '9') || first == '[') {
                Matcher ts = TIMESTAMP_PREFIX_RE.matcher(line);
                if (ts.lookingAt()) {
                    line = line.substring(ts.end());
                }
            }
        }

        line = line.stripTrailing();
        if (line.isBlank()) {
            return null;
        }

        // Re-redact if ANSI/CR stripping could have joined a split secret before any line cap cuts it.
        if (hadAnsiOrCr) {
            line = postCleanRedactor.apply(line);
            if (line.isBlank()) {
                return null;
            }
        }

        if (line.length() > 160 && (line.contains(".....") || line.contains(". . ."))) {
            line = PROGRESS_DOTS_RE.matcher(line).replaceAll(" [...] ");
        }

        if (line.length() > MAX_SINGLE_LINE_CHARS) {
            line = safePrefix(line, MID_KEEP_HEAD) + MID_MARKER + safeSuffix(line, MID_KEEP_TAIL);
        }

        return line.isBlank() ? null : line;
    }

    private static List<String> stripTrailingPostCleanup(List<String> lines) {
        int n = lines.size();
        if (n < 25) {
            return lines;
        }
        int scanFloor = Math.max(0, n - 250);
        int cleanupStart = -1;
        for (int i = n - 1; i >= scanFloor; i--) {
            if (POST_CLEANUP_START_RE.matcher(lines.get(i)).lookingAt()) {
                cleanupStart = i;
            }
        }
        if (cleanupStart < 10) {
            return lines;
        }
        for (int i = cleanupStart; i < n; i++) {
            String line = lines.get(i);
            if (POST_CLEANUP_ERROR_RE.matcher(line).find() || scoreLine(line) >= 65) {
                return lines;
            }
        }
        return new ArrayList<>(lines.subList(0, cleanupStart));
    }

    private static List<LogEntry> scoreAndFilterSpam(List<String> lines) {
        List<LogEntry> entries = new ArrayList<>(lines.size());
        String currentHeader = null;
        for (String line : lines) {
            boolean isHdr = STEP_HEADER_RE.matcher(line).lookingAt();
            if (isHdr) {
                currentHeader = line;
                entries.add(new LogEntry(line, 0, true, currentHeader));
                continue;
            }
            int score = scoreLine(line);
            if (score == 0 && SPAM_LINE_RE.matcher(line).lookingAt()) {
                continue;
            }
            entries.add(new LogEntry(line, score, false, currentHeader));
        }
        return entries;
    }

    static int scoreLine(String line) {
        if (COVERAGE_ROW_RE.matcher(line).matches() || BENIGN_NOISE_RE.matcher(line).find()) {
            return 0;
        }
        if (!passesFastPrefilter(line)) {
            return 0;
        }
        if (COMPILER_ERR_RE.matcher(line).find()
                || LINT_CODE_RE.matcher(line).find()
                || SPHINX_WARNING_RE.matcher(line).find()
                || TIER1_ROOT_CAUSE_RE.matcher(line).find()) {
            return 100;
        }
        if (TIER2_SUPPORT_RE.matcher(line).find() || COMPILER_NOTE_RE.matcher(line).find()) {
            return 65;
        }
        if (STACK_FRAME_RE.matcher(line).find()) {
            return 45;
        }
        return 0;
    }

    private static boolean passesFastPrefilter(String line) {
        if (line.stripLeading().startsWith("E  ")) {
            return true;
        }
        String lower = line.toLowerCase(Locale.ROOT);
        for (String token : FAST_SIGNAL_SUBSTRS) {
            if (lower.contains(token)) {
                return true;
            }
        }
        if (lower.indexOf(':') >= 0) {
            for (String ext : FAST_COLON_EXTS) {
                if (lower.contains(ext)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<LogEntry> dedupEntriesPreservingFiles(
            List<LogEntry> entries, Set<String> repoTokens, String repoName) {
        List<LogEntry> out = new ArrayList<>(entries.size());
        String prevKey = null;
        int runCount = 0;
        int skipped = 0;
        String skippedHeader = null;
        LinkedHashSet<String> skippedFiles = new LinkedHashSet<>();

        for (LogEntry entry : entries) {
            if (entry.isHdr()) {
                flushSkipped(out, skipped, skippedFiles, skippedHeader);
                prevKey = null;
                runCount = 0;
                skipped = 0;
                skippedFiles.clear();
                skippedHeader = null;
                out.add(entry);
                continue;
            }

            String key = DIGIT_NORM_RE.matcher(entry.line()).replaceAll("<N>");
            if (key.equals(prevKey)) {
                runCount++;
                int maxKeep = entry.score() >= 65 ? 3 : 1;
                if (runCount <= maxKeep) {
                    out.add(entry);
                } else {
                    skipped++;
                    skippedHeader = entry.header();
                    if (entry.score() >= 65 && skippedFiles.size() < 20) {
                        for (String ref : extractNormalizedFileRefs(entry.line(), repoTokens, repoName)) {
                            skippedFiles.add(ref);
                            if (skippedFiles.size() >= 20) {
                                break;
                            }
                        }
                    }
                }
            } else {
                flushSkipped(out, skipped, skippedFiles, skippedHeader);
                prevKey = key;
                runCount = 1;
                skipped = 0;
                skippedFiles.clear();
                skippedHeader = null;
                out.add(entry);
            }
        }
        flushSkipped(out, skipped, skippedFiles, skippedHeader);
        return out;
    }

    private static void flushSkipped(
            List<LogEntry> out, int skipped, LinkedHashSet<String> skippedFiles, String header) {
        if (skipped <= 0) {
            return;
        }
        String marker;
        if (!skippedFiles.isEmpty()) {
            List<String> sample = skippedFiles.stream().limit(6).toList();
            marker = "... [repeated " + skipped + " similar lines (also affecting: "
                    + String.join(", ", sample) + ")] ...";
        } else {
            marker = "... [repeated " + skipped + " similar lines] ...";
        }
        out.add(new LogEntry(marker, 0, false, header));
    }

    private static String extractSignalsBlock(
            List<LogEntry> entries, Set<String> repoTokens, String repoName, int maxSignalsChars) {
        if (maxSignalsChars < SIGNALS_OPEN.length() + SIGNALS_CLOSE.length() + 1) {
            return "";
        }
        LinkedHashSet<String> failingTests = new LinkedHashSet<>();
        LinkedHashSet<String> failedHooks = new LinkedHashSet<>();
        LinkedHashMap<String, FileStat> fileStats = new LinkedHashMap<>();
        List<BareCandidate> bareCandidates = new ArrayList<>();
        List<String> headlines = new ArrayList<>();
        Set<String> seenHeadlineKeys = new HashSet<>();

        int prettierCountdown = 0;
        int n = entries.size();
        for (int i = 0; i < n; i++) {
            LogEntry entry = entries.get(i);
            String line = entry.line();
            int sc = entry.score();
            String lower = line.toLowerCase(Locale.ROOT);
            if (lower.contains("prettier") || lower.contains("code style issues")
                    || lower.contains("checking formatting")) {
                prettierCountdown = 3;
            }
            boolean isCont = CONTINUATION_RE.matcher(line).find();
            int effScore = (isCont && sc > 30) ? 30 : sc;

            if (sc >= 65) {
                if (failingTests.size() < 10) {
                    for (Pattern p : FAIL_TEST_PATTERNS) {
                        Matcher m = p.matcher(line);
                        if (m.find()) {
                            String testName = stripSignalsTags(m.group(1));
                            if (!testName.isEmpty() && testName.length() <= 150) {
                                failingTests.add(testName);
                                if (failingTests.size() >= 10) {
                                    break;
                                }
                            }
                        }
                    }
                }
                if (failedHooks.size() < 6) {
                    Matcher pc = PRECOMMIT_FAIL_RE.matcher(line);
                    if (pc.find()) {
                        String hookName = stripSignalsTags(pc.group(1));
                        String hookId = null;
                        for (int look = i + 1; look <= Math.min(n - 1, i + 4); look++) {
                            Matcher hm = HOOK_ID_RE.matcher(entries.get(look).line());
                            if (hm.find()) {
                                hookId = stripSignalsTags(hm.group(1));
                                break;
                            }
                        }
                        String hookLabel;
                        if (hookId != null && !hookId.isEmpty() && !hookName.isEmpty()
                                && !hookId.equalsIgnoreCase(hookName)) {
                            hookLabel = hookName + " (" + hookId + ")";
                        } else {
                            hookLabel = (hookId != null && !hookId.isEmpty()) ? hookId : hookName;
                        }
                        if (!hookLabel.isEmpty()) {
                            failedHooks.add(hookLabel);
                        }
                    }
                    Matcher gt = GRADLE_TASK_FAIL_RE.matcher(line);
                    if (gt.find() && failedHooks.size() < 6) {
                        String task = stripSignalsTags(gt.group(1));
                        if (!task.isEmpty()) {
                            failedHooks.add(task);
                        }
                    }
                }
            }

            if (sc >= 100 && headlines.size() < 5) {
                String trimmed = stripSignalsTags(line);
                if (trimmed.length() >= 10
                        && !trimmed.startsWith("====")
                        && !trimmed.startsWith("diff --git")
                        && !trimmed.startsWith("- hook id:")) {
                    String prefix = trimmed.substring(0, Math.min(70, trimmed.length())).toLowerCase(Locale.ROOT);
                    String key = DIGIT_NORM_RE.matcher(prefix).replaceAll("<N>");
                    if (seenHeadlineKeys.add(key)) {
                        headlines.add(safePrefix(trimmed, 140));
                    }
                }
            }

            if (sc >= 45) {
                for (String ref : extractNormalizedFileRefs(line, repoTokens, repoName)) {
                    if (ref.endsWith(".d.ts") && sc < 100) {
                        continue;
                    }
                    recordFile(fileStats, ref, effScore, i, TEST_FILE_HINT_RE.matcher(ref).find());
                }
                Matcher doc = DOCSTRING_MODULE_RE.matcher(line);
                if (doc.find()) {
                    String resolved = resolveDottedModule(doc.group(1));
                    if (resolved != null) {
                        recordFile(fileStats, resolved, 95, i, false);
                    }
                }
                Matcher ut = UNITTEST_MOD_RE.matcher(line);
                if (ut.find()) {
                    String resolved = resolveDottedModule(ut.group(1));
                    if (resolved != null) {
                        recordFile(fileStats, resolved, 90, i, TEST_FILE_HINT_RE.matcher(resolved).find());
                    }
                }
                if (!isCont) {
                    Matcher bare = BARE_LOC_FILE_RE.matcher(line);
                    while (bare.find()) {
                        String file = bare.group(1);
                        if ((file.endsWith(".d.ts") && sc < 100) || FRAMEWORK_BARE_FILE_RE.matcher(file).matches()) {
                            continue;
                        }
                        bareCandidates.add(new BareCandidate(file, effScore - 5, i));
                    }
                }
            } else if (prettierCountdown > 0) {
                String trimmed = line.strip();
                if (FILE_REF_FULL_RE.matcher(trimmed).matches()) {
                    String norm = normalizeRepoPath(trimmed, repoTokens, repoName);
                    if (norm != null) {
                        recordFile(fileStats, norm, 90, i, TEST_FILE_HINT_RE.matcher(norm).find());
                    }
                }
                prettierCountdown--;
            }
        }

        if (!bareCandidates.isEmpty()) {
            Set<String> basenames = new HashSet<>(fileStats.size());
            for (String existing : fileStats.keySet()) {
                int slash = existing.lastIndexOf('/');
                basenames.add(slash < 0 ? existing : existing.substring(slash + 1));
            }
            for (BareCandidate candidate : bareCandidates) {
                if (fileStats.containsKey(candidate.file()) || basenames.contains(candidate.file())) {
                    continue;
                }
                recordFile(fileStats, candidate.file(), candidate.score(), candidate.idx(),
                        TEST_FILE_HINT_RE.matcher(candidate.file()).find());
            }
        }

        List<String> topFiles = rankFiles(fileStats);
        if (failingTests.isEmpty() && topFiles.isEmpty() && failedHooks.isEmpty() && headlines.isEmpty()) {
            return "";
        }

        StringBuilder sb = new StringBuilder(SIGNALS_OPEN);
        if (!failingTests.isEmpty()) {
            sb.append("Failing tests: ")
                    .append(String.join(", ", failingTests.stream().limit(8).toList()))
                    .append('\n');
        }
        if (!topFiles.isEmpty()) {
            sb.append("Referenced repo files: ")
                    .append(String.join(", ", topFiles.stream().limit(8).toList()))
                    .append('\n');
        }
        if (!failedHooks.isEmpty()) {
            sb.append("Failed hooks/tasks: ")
                    .append(String.join(", ", failedHooks.stream().limit(5).toList()))
                    .append('\n');
        }
        if (!headlines.isEmpty()) {
            sb.append("Key error lines: ")
                    .append(String.join(" | ", headlines.stream().limit(4).toList()))
                    .append('\n');
        }
        sb.append("[/VERIFIED LOG SIGNALS]\n");
        return clampSignalsBlock(sb.toString(), maxSignalsChars);
    }

    private static String stripSignalsTags(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        String current = value;
        while (current.indexOf('[') >= 0) {
            String next = SIGNALS_TAG_RE.matcher(current).replaceAll("");
            if (next.length() == current.length()) {
                break;
            }
            current = next;
        }
        return current.strip();
    }

    static String clampSignalsBlock(String block, int maxSignalsChars) {
        if (block == null || block.isBlank()
                || maxSignalsChars < SIGNALS_OPEN.length() + SIGNALS_CLOSE.length() + 1) {
            return "";
        }
        String normalized = block.endsWith("\n") ? block : block + "\n";
        if (normalized.length() <= maxSignalsChars) {
            return normalized;
        }
        int cut = maxSignalsChars - SIGNALS_CLOSE.length();
        String head = safePrefix(normalized, cut).stripTrailing();
        if (head.length() <= SIGNALS_OPEN.stripTrailing().length()) {
            return "";
        }
        return head + SIGNALS_CLOSE;
    }

    private static void recordFile(Map<String, FileStat> stats, String path, int score, int idx, boolean isTest) {
        FileStat existing = stats.get(path);
        if (existing == null) {
            stats.put(path, new FileStat(score, idx, isTest, path.indexOf('/') >= 0));
        } else {
            existing.count++;
            if (score > existing.maxScore) {
                existing.maxScore = score;
            }
            existing.isTest = existing.isTest && isTest;
        }
    }

    private static List<String> rankFiles(Map<String, FileStat> stats) {
        List<Map.Entry<String, FileStat>> ordered = new ArrayList<>(stats.entrySet());
        ordered.sort(Comparator
                .<Map.Entry<String, FileStat>>comparingInt(e -> -fileTier(e.getValue().maxScore))
                .thenComparingInt(e -> e.getValue().hasSlash ? 0 : 1)
                .thenComparingInt(e -> e.getValue().isTest ? 1 : 0)
                .thenComparingInt(e -> -Math.min(e.getValue().count, 5))
                .thenComparingInt(e -> e.getValue().firstIdx));
        List<String> all = ordered.stream().map(Map.Entry::getKey).toList();
        List<String> top = all.size() <= 8 ? new ArrayList<>(all) : new ArrayList<>(all.subList(0, 8));
        boolean allTests = !top.isEmpty() && top.stream().allMatch(f -> stats.get(f).isTest);
        if (allTests) {
            List<String> sources = all.stream().filter(f -> !stats.get(f).isTest).limit(3).toList();
            if (!sources.isEmpty()) {
                List<String> mixed = new ArrayList<>(sources);
                for (String f : top) {
                    if (mixed.size() >= 8) {
                        break;
                    }
                    if (!mixed.contains(f)) {
                        mixed.add(f);
                    }
                }
                return mixed;
            }
        }
        return top;
    }

    private static int fileTier(int score) {
        if (score >= 90) {
            return 3;
        }
        if (score >= 60) {
            return 2;
        }
        if (score >= 40) {
            return 1;
        }
        return 0;
    }

    private static String resolveDottedModule(String dotted) {
        String[] parts = dotted.split("\\.");
        if (parts.length < 2) {
            return null;
        }
        List<String> lowerLeading = new ArrayList<>();
        for (String part : parts) {
            if (!part.isEmpty() && part.equals(part.toLowerCase(Locale.ROOT))) {
                lowerLeading.add(part);
            } else {
                break;
            }
        }
        List<String> chosen;
        if (lowerLeading.size() >= 2) {
            chosen = lowerLeading;
        } else if (parts.length >= 3) {
            chosen = List.of(parts).subList(0, parts.length - 1);
        } else {
            chosen = List.of(parts);
        }
        if (chosen.size() < 2) {
            return null;
        }
        return String.join("/", chosen) + ".py";
    }

    private static String reduceDiversityAware(
            List<LogEntry> entries, int budgetChars, String sep, Set<String> repoTokens, String repoName) {
        if (entries.isEmpty() || budgetChars <= 0) {
            return "";
        }
        String joined = joinEntries(entries, 0, entries.size() - 1);
        if (joined.length() <= budgetChars) {
            return joined;
        }

        int n = entries.size();
        boolean hasStrong = entries.stream().anyMatch(e -> e.score() >= 100);
        double tailRatio = hasStrong ? 0.18 : 0.32;
        int tailBudget = Math.max(750, (int) (budgetChars * tailRatio));
        if (budgetChars < 1800) {
            tailBudget = Math.min(tailBudget, Math.max(120, budgetChars / 2));
        }
        int sepCost = sep.length() + 2;
        int maxTailAllowed = Math.max(0, budgetChars - sepCost);
        tailBudget = Math.min(tailBudget, maxTailAllowed);

        int tailStartIdx = n;
        int tailChars = 0;
        for (int i = n - 1; i >= 0; i--) {
            int lineLen = entries.get(i).line().length();
            int added = tailStartIdx == n ? lineLen : lineLen + 1;
            if (tailStartIdx < n && tailChars + added > tailBudget) {
                break;
            }
            tailChars += added;
            tailStartIdx = i;
        }
        String tailBlock = joinEntries(entries, tailStartIdx, n - 1);

        int errorBudget = budgetChars - tailBlock.length() - sep.length() - 8;
        if (errorBudget < 0) {
            errorBudget = 0;
        }

        List<Window> rawWindows = new ArrayList<>();
        for (int idx = 0; idx < tailStartIdx; idx++) {
            int sc = entries.get(idx).score();
            if (sc < 65) {
                continue;
            }
            int before = sc >= 100 ? 3 : 2;
            int after = sc >= 100 ? 10 : 5;
            int wStart = Math.max(0, idx - before);
            int wEnd = Math.min(tailStartIdx - 1, idx + after);
            while (wEnd + 1 < tailStartIdx && (wEnd - idx) < 20) {
                LogEntry next = entries.get(wEnd + 1);
                if (next.score() >= 45 || next.line().stripLeading().startsWith("E ")) {
                    wEnd++;
                } else {
                    break;
                }
            }
            rawWindows.add(new Window(wStart, wEnd, sc, entries.get(idx).header()));
        }

        if (rawWindows.isEmpty()) {
            int headBudget = Math.max(0, budgetChars - tailBlock.length() - sepCost);
            StringBuilder head = new StringBuilder();
            for (int i = 0; i < tailStartIdx; i++) {
                String line = entries.get(i).line();
                int added = head.isEmpty() ? line.length() : line.length() + 1;
                if (head.length() + added > headBudget) {
                    break;
                }
                if (!head.isEmpty()) {
                    head.append('\n');
                }
                head.append(line);
            }
            String combined;
            if (!head.isEmpty()) {
                combined = head + "\n" + sep + "\n" + tailBlock;
            } else {
                combined = sep + "\n" + tailBlock;
            }
            return clampWithTail(combined, tailBlock, budgetChars, sep);
        }

        rawWindows.sort(Comparator.comparingInt(Window::start).thenComparingInt(Window::end));
        List<Window> merged = new ArrayList<>();
        for (Window w : rawWindows) {
            if (merged.isEmpty()) {
                merged.add(w);
            } else {
                Window prev = merged.get(merged.size() - 1);
                if (w.start() <= prev.end() + 3) {
                    merged.set(merged.size() - 1, new Window(
                            prev.start(),
                            Math.max(prev.end(), w.end()),
                            Math.max(prev.score(), w.score()),
                            prev.header() != null ? prev.header() : w.header()));
                } else {
                    merged.add(w);
                }
            }
        }

        List<Window> tier1 = new ArrayList<>();
        List<Window> tier2 = new ArrayList<>();
        for (Window w : merged) {
            if (w.score() >= 100) {
                tier1.add(w);
            } else {
                tier2.add(w);
            }
        }

        Map<Window, String> keys = new HashMap<>();
        for (Window w : merged) {
            keys.put(w, windowKey(entries, w, repoTokens, repoName));
        }

        List<Window> orderedT1 = diversityOrder(tier1, keys);
        List<Window> orderedT2 = diversityOrder(tier2, keys);
        List<Window> prioritized = new ArrayList<>(orderedT1.size() + orderedT2.size());
        prioritized.addAll(orderedT1);
        prioritized.addAll(orderedT2);

        Set<String> t1Groups = new HashSet<>();
        for (Window w : tier1) {
            t1Groups.add(keys.get(w));
        }
        int nT1 = t1Groups.size();
        int t1Cap;
        if (nT1 <= 1) {
            t1Cap = errorBudget;
        } else if (nT1 == 2) {
            t1Cap = (int) (0.52 * errorBudget);
        } else if (nT1 == 3) {
            t1Cap = Math.max(1800, (int) (0.35 * errorBudget));
        } else {
            t1Cap = Math.max(1500, (int) (0.27 * errorBudget));
        }
        int t2Cap = Math.max(1200, (int) (0.26 * errorBudget));

        List<SelectedBlock> selected = new ArrayList<>();
        int remaining = errorBudget;
        for (Window w : prioritized) {
            if (remaining < 260) {
                break;
            }
            int cap = Math.min(w.score() >= 100 ? t1Cap : t2Cap, remaining);
            boolean includeHdr = w.header() != null && !entries.get(w.start()).line().equals(w.header());
            String rawText = joinEntries(entries, w.start(), w.end());
            if (includeHdr) {
                rawText = w.header() + "\n" + rawText;
            }
            if (rawText.length() + sepCost <= cap) {
                selected.add(new SelectedBlock(w.start(), w.end(), rawText));
                remaining -= (rawText.length() + sepCost);
            } else {
                int maxBody = cap - sepCost;
                if (maxBody < 120) {
                    continue;
                }
                String compressed = compressOversizedWindow(entries, w, includeHdr, maxBody, repoTokens, repoName);
                if (!compressed.isEmpty()) {
                    selected.add(new SelectedBlock(w.start(), w.end(), compressed));
                    remaining -= (compressed.length() + sepCost);
                }
            }
        }

        selected.sort(Comparator.comparingInt(SelectedBlock::start));
        StringBuilder sb = new StringBuilder();
        int lastEnd = -1;
        for (SelectedBlock block : selected) {
            if (block.start() > lastEnd + 1) {
                appendLine(sb, sep);
            }
            appendLine(sb, block.text());
            lastEnd = block.end();
        }
        if (tailStartIdx > lastEnd + 1) {
            appendLine(sb, sep);
        }
        if (!tailBlock.isEmpty()) {
            appendLine(sb, tailBlock);
        }
        return clampWithTail(sb.toString(), tailBlock, budgetChars, sep);
    }

    private static String windowKey(List<LogEntry> entries, Window w, Set<String> repoTokens, String repoName) {
        int limit = Math.min(w.end(), w.start() + 14);
        String hookKey = null;
        String taskKey = null;
        String fileKey = null;
        for (int i = w.start(); i <= limit; i++) {
            String line = entries.get(i).line();
            for (int p = 0; p < 6; p++) {
                Matcher m = FAIL_TEST_PATTERNS.get(p).matcher(line);
                if (m.find()) {
                    return "test:" + m.group(1).strip();
                }
            }
            if (hookKey == null) {
                Matcher pc = PRECOMMIT_FAIL_RE.matcher(line);
                if (pc.find()) {
                    hookKey = "hook:" + pc.group(1).strip();
                }
            }
            if (taskKey == null) {
                Matcher gt = GRADLE_TASK_FAIL_RE.matcher(line);
                if (gt.find()) {
                    taskKey = "task:" + gt.group(1).strip();
                }
            }
            if (fileKey == null) {
                List<String> refs = extractNormalizedFileRefs(line, repoTokens, repoName);
                if (!refs.isEmpty()) {
                    fileKey = "file:" + refs.get(0);
                }
            }
        }
        if (hookKey != null) {
            return hookKey;
        }
        if (taskKey != null) {
            return taskKey;
        }
        if (fileKey != null) {
            return fileKey;
        }
        if (w.header() != null) {
            return "hdr:" + safePrefix(w.header(), 60);
        }
        return "pos:" + (w.start() / 40);
    }

    private static List<Window> diversityOrder(List<Window> windows, Map<Window, String> keys) {
        int size = windows.size();
        if (size <= 1) {
            return new ArrayList<>(windows);
        }
        List<Window> traversal = new ArrayList<>(size);
        traversal.add(windows.get(size - 1));
        traversal.add(windows.get(0));
        for (int i = size - 2; i >= 1; i--) {
            traversal.add(windows.get(i));
        }
        Set<String> seen = new HashSet<>();
        List<Window> picked = new ArrayList<>();
        List<Window> rest = new ArrayList<>();
        for (Window w : traversal) {
            if (seen.add(keys.get(w))) {
                picked.add(w);
            } else {
                rest.add(w);
            }
        }
        picked.addAll(rest);
        return picked;
    }

    private static String compressOversizedWindow(
            List<LogEntry> entries, Window w, boolean includeHdr, int maxBody,
            Set<String> repoTokens, String repoName) {
        int hdrCost = includeHdr ? w.header().length() + 1 : 0;
        if (hdrCost >= maxBody) {
            return safePrefix(joinEntries(entries, w.start(), w.end()), maxBody);
        }
        int avail = Math.max(0, maxBody - hdrCost - 96);
        int headBudget = (int) (avail * 0.45);
        int tailBudget = avail - headBudget;

        List<String> headLines = new ArrayList<>();
        int headChars = 0;
        int headEnd = w.start() - 1;
        for (int i = w.start(); i <= w.end(); i++) {
            String line = entries.get(i).line();
            int added = headLines.isEmpty() ? line.length() : line.length() + 1;
            if (!headLines.isEmpty() && headChars + added > headBudget) {
                break;
            }
            if (headLines.isEmpty() && added > headBudget && headBudget > 0) {
                headLines.add(safePrefix(line, headBudget));
                headChars = headLines.get(0).length();
                headEnd = i;
                break;
            }
            headLines.add(line);
            headChars += added;
            headEnd = i;
        }

        List<String> tailLinesRev = new ArrayList<>();
        int tailChars = 0;
        int tailStart = w.end() + 1;
        for (int i = w.end(); i > headEnd; i--) {
            String line = entries.get(i).line();
            int added = tailLinesRev.isEmpty() ? line.length() : line.length() + 1;
            if (tailChars + added > tailBudget) {
                break;
            }
            tailLinesRev.add(line);
            tailChars += added;
            tailStart = i;
        }

        StringBuilder sb = new StringBuilder();
        if (includeHdr) {
            sb.append(w.header()).append('\n');
        }
        sb.append(String.join("\n", headLines));

        int omitted = tailStart - headEnd - 1;
        if (omitted > 0) {
            LinkedHashSet<String> midFiles = new LinkedHashSet<>();
            for (int i = headEnd + 1; i < tailStart && midFiles.size() < 8; i++) {
                for (String ref : extractNormalizedFileRefs(entries.get(i).line(), repoTokens, repoName)) {
                    midFiles.add(ref);
                    if (midFiles.size() >= 8) {
                        break;
                    }
                }
            }
            sb.append('\n');
            if (!midFiles.isEmpty()) {
                sb.append("... [").append(omitted).append(" lines omitted; files also referenced: ")
                        .append(String.join(", ", midFiles)).append("] ...");
            } else {
                sb.append("... [").append(omitted).append(" lines omitted] ...");
            }
        }
        for (int i = tailLinesRev.size() - 1; i >= 0; i--) {
            sb.append('\n').append(tailLinesRev.get(i));
        }
        String result = sb.toString();
        return result.length() <= maxBody ? result : safePrefix(result, maxBody);
    }

    static String clampToBudget(String text, int budgetChars, String sep) {
        if (text == null || text.isEmpty() || budgetChars <= 0) {
            return "";
        }
        if (text.length() <= budgetChars) {
            return text;
        }
        return clampWithTail(text, text, budgetChars, sep);
    }

    private static String clampWithTail(String combined, String tailBlock, int budgetChars, String sep) {
        if (combined.length() <= budgetChars) {
            return combined;
        }
        String tailSource = (tailBlock == null || tailBlock.isEmpty()) ? combined : tailBlock;
        int sepCost = sep.length() + 2;
        if (budgetChars <= sepCost) {
            return safeSuffix(tailSource, budgetChars);
        }
        int keepTail = Math.min(tailSource.length(), Math.max(600, budgetChars / 3));
        keepTail = Math.min(keepTail, budgetChars - sepCost);
        int keepHead = Math.max(0, budgetChars - keepTail - sepCost);
        String out;
        if (keepHead > 0) {
            out = safePrefix(combined, keepHead) + "\n" + sep + "\n" + safeSuffix(tailSource, keepTail);
        } else {
            out = sep + "\n" + safeSuffix(tailSource, keepTail);
        }
        return out.length() <= budgetChars ? out : safePrefix(out, budgetChars);
    }

    private static String joinEntries(List<LogEntry> entries, int start, int end) {
        if (start > end) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = start; i <= end; i++) {
            if (i > start) {
                sb.append('\n');
            }
            sb.append(entries.get(i).line());
        }
        return sb.toString();
    }

    private static void appendLine(StringBuilder sb, String text) {
        if (!sb.isEmpty()) {
            sb.append('\n');
        }
        sb.append(text);
    }

    private static List<String> extractNormalizedFileRefs(String line, Set<String> repoTokens, String repoName) {
        List<String> refs = new ArrayList<>();
        Matcher m = FILE_REF_RE.matcher(line);
        while (m.find()) {
            String norm = normalizeRepoPath(m.group(1), repoTokens, repoName);
            if (norm != null) {
                refs.add(norm);
            }
        }
        return refs;
    }

    private static String normalizeRepoPath(String rawPath, Set<String> repoTokens, String repoName) {
        String p = stripEdgeChars(rawPath);
        p = TRAILING_DIFF_SIDE_RE.matcher(p).replaceFirst("");
        if (p.isEmpty()) {
            return null;
        }
        Matcher sp = SITE_PKG_SPLIT_RE.matcher(p);
        if (sp.find()) {
            String rel = sp.group(1);
            int slash = rel.indexOf('/');
            String top = (slash < 0 ? rel : rel.substring(0, slash)).toLowerCase(Locale.ROOT);
            for (String tok : repoTokens) {
                if (top.equals(tok) || top.startsWith(tok + "_")) {
                    return rel;
                }
            }
            return null;
        }
        if (THIRD_PARTY_NOISE_RE.matcher(p).find()) {
            return null;
        }
        p = RUNNER_WORK_PREFIX_RE.matcher(p).replaceFirst("");
        if (!repoName.isEmpty()) {
            int slash = p.indexOf('/');
            if (slash > 0) {
                String first = p.substring(0, slash);
                String rest = p.substring(slash + 1);
                if (first.equalsIgnoreCase(repoName) && startsWithAny(rest, COMMON_REPO_ROOTS)) {
                    p = rest;
                }
            }
        }
        while (p.startsWith("./")) {
            p = p.substring(2);
        }
        if (p.startsWith("../")) {
            String rest = p.substring(3);
            int slash = rest.indexOf('/');
            String top = (slash < 0 ? rest : rest.substring(0, slash)).toLowerCase(Locale.ROOT);
            if (repoTokens.contains(top)) {
                p = rest;
            } else {
                return null;
            }
        }
        if (p.startsWith("/work/")) {
            return p;
        }
        if (p.isEmpty() || p.startsWith("/") || p.startsWith("http:") || p.startsWith("https:")) {
            return null;
        }
        return p;
    }

    private static String stripEdgeChars(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && TRIM_CHARS.indexOf(value.charAt(start)) >= 0) {
            start++;
        }
        while (end > start && TRIM_CHARS.indexOf(value.charAt(end - 1)) >= 0) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean startsWithAny(String value, List<String> prefixes) {
        for (String prefix : prefixes) {
            if (value.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static String extractRepoName(String repo) {
        if (repo == null || repo.isBlank()) {
            return "";
        }
        String trimmed = repo.strip();
        int slash = trimmed.lastIndexOf('/');
        String segment = slash < 0 ? trimmed : trimmed.substring(slash + 1);
        return segment.toLowerCase(Locale.ROOT);
    }

    private static Set<String> deriveRepoPkgTokens(String repoName) {
        if (repoName.isEmpty()) {
            return Set.of();
        }
        String cleaned = REPO_PREFIX_RE.matcher(repoName).replaceFirst("");
        Set<String> tokens = new HashSet<>();
        addNonEmpty(tokens, repoName);
        addNonEmpty(tokens, cleaned);
        addNonEmpty(tokens, repoName.replace('-', '_'));
        addNonEmpty(tokens, cleaned.replace('-', '_'));
        addNonEmpty(tokens, repoName.replace("-", "").replace("_", ""));
        addNonEmpty(tokens, cleaned.replace("-", "").replace("_", ""));
        for (String part : cleaned.split("[-_]")) {
            if (part.length() >= 3 && !IGNORED_REPO_TOKENS.contains(part)) {
                tokens.add(part);
            }
        }
        return tokens;
    }

    private static void addNonEmpty(Set<String> tokens, String value) {
        if (value != null && !value.isEmpty()) {
            tokens.add(value);
        }
    }

    static String safePrefix(String text, int maxChars) {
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

    static String safeSuffix(String text, int maxChars) {
        if (text == null || maxChars <= 0) {
            return "";
        }
        if (text.length() <= maxChars) {
            return text;
        }
        int start = text.length() - maxChars;
        if (Character.isLowSurrogate(text.charAt(start))) {
            start++;
        }
        return text.substring(start);
    }
}
