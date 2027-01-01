package io.devflow.gitci.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.gitci.api.CiFailureEvidence;
import io.devflow.gitci.api.CiFailureEvidence.FailedTest;
import io.devflow.gitci.api.CiFailureEvidence.Failure;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Takes errors and failed tests out of the redacted text of a log, before it is cut (ci-failure-evidence D2). Pass the
 * files of one run to {@link #read} and call {@link #finish} once. Every rule sees every line, whatever kind of failure
 * it is. Patterns run on one line of bounded length and use possessive parts where a line could make them backtrack.
 */
public final class CiEvidenceExtractor {
    /**
     * For a redaction rule of the form {@code name: value}, in front of the colon. Without it {@code TokenService.java:42}
     * looks like a token with the value 42, and failures in security code lose their place.
     */
    public static final String NOT_A_PLACE = "(?!(?<=\\.(?:java|kt|kts|ts|tsx|js|jsx|mjs|py|go|rs|vue|sql))"
            + ":\\d{1,6}(?:[:)\\s]|$))";
    static final int VERSION = 1;
    static final int MAX_FACTS = 20;
    static final int MAX_TEXT = 400;
    static final int MAX_BYTES = 16_384;
    private static final int MAX_COUNTED = 1_000;
    private static final int MAX_LINE = 2_000;
    private static final int MAX_EXCERPT = 6_000;
    private static final int MAX_EXCERPT_LINE = 300;
    private static final int MAX_EXCERPT_FACTS = 6;
    private static final int MAX_PLACES = 3;
    private static final int MAX_TEST_LINES = 60;
    private static final long TIME_LIMIT = TimeUnit.SECONDS.toNanos(1);
    private static final ObjectMapper JSON = new ObjectMapper()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private static final String PATH = "(?:[A-Za-z]:)?[\\w@./\\\\+$\\[\\]()-]{1,300}\\.[A-Za-z]{1,5}";
    private static final Pattern TIME = Pattern.compile("^\\uFEFF?\\d{4}-\\d\\d-\\d\\dT[\\d:.]{8,20}Z ?");
    private static final Pattern MARK = Pattern.compile("^(?:##\\[error]|::error[^:]{0,300}::)");
    private static final Pattern PLACED = Pattern.compile(
            "^(" + PATH + "):(\\d{1,6})(?::\\d{1,6})?(?::? - |: |:$| (?=\\S))(.*)$");
    private static final Pattern TSC = Pattern.compile("^(" + PATH + ")\\((\\d{1,6}),\\d{1,6}\\): error (TS\\d{1,6}): (.+)$");
    private static final Pattern TSC_CODE = Pattern.compile("^error (TS\\d{1,6}): (.+)$");
    private static final Pattern NOT_AN_ERROR = Pattern.compile(
            "(?i)^(?:\\[?(?:warn(?:ing)?|note|info|debug)\\b|\\w{0,40}Warning\\b)");
    private static final Pattern FILE_ONLY = Pattern.compile("^" + PATH + "$");
    private static final Pattern ESLINT = Pattern.compile("^(\\d{1,6}):\\d{1,6}\\s{1,8}error\\s{1,8}(\\S.*)$");
    private static final Pattern ESLINT_RULE = Pattern.compile("(?<!\\s)\\s{2,}+([@\\w/-]{2,100})$");
    private static final Pattern VITEST = Pattern.compile("^FAIL\\s{1,4}(?:\\|[^|]{1,60}\\| )?(" + PATH + ")((?: > | \\[).*)?$");
    private static final Pattern ARROW = Pattern.compile("^❯ (?:\\S{1,200} )?(" + PATH + "):(\\d{1,6}):\\d{1,6}$");
    private static final Pattern JAVA_FRAME = Pattern.compile(
            "^at (?:[\\w.-]{0,60}/{1,2})?([\\w.$]{1,300})\\.[\\w$<>]{1,200}\\(([\\w$]{1,200}\\.(?:java|kt)):(\\d{1,6})\\)$");
    private static final Pattern SHORT_FRAME = Pattern.compile("^(.{1,500}) at ([\\w$]{1,200}\\.(?:java|kt)):(\\d{1,6})$");
    private static final Pattern LIBRARY = Pattern.compile("^(?:java|javax|jdk|sun|com\\.sun|kotlin|jakarta|org\\.(?:junit|"
            + "opentest4j|assertj|hamcrest|mockito|springframework|gradle|hibernate|apache|postgresql|testcontainers|"
            + "awaitility|h2)|com\\.(?:zaxxer|fasterxml|github\\.dockerjava))\\.");
    private static final Pattern PYTHON_FRAME = Pattern.compile("^File \"([^\"]{1,400})\", line (\\d{1,6})");
    private static final Pattern PYTHON_ERROR = Pattern.compile("^[A-Za-z_][\\w.]{0,150}(?:Error|Exception|Exit|Interrupt)(?:: .*)?$");
    private static final Pattern DEPENDENCY = Pattern.compile("^(?:> )?(Could not (?:resolve(?! all)|find|download|GET) .+"
            + "|(?:ERROR: )?(?:No matching distribution|Could not find a version|ResolutionImpossible).*)$");
    private static final Pattern NPM = Pattern.compile("^npm (?:error|ERR!) (.+)$");
    private static final Pattern NPM_CODE = Pattern.compile("^code (E(?!LIFECYCLE)[A-Z0-9]{2,30})$");
    private static final Pattern ANY_ERROR = Pattern.compile(
            "(?i)\\b(?:error|failed|failure|exception|fatal|traceback|panic|assertion)\\b");
    /** Lines that the tool itself calls an error. Without one, any line with a word for an error counts. */
    private static final Pattern CALLED_ERROR = Pattern.compile("^(?:##\\[error]|::error|[✗✘✖×] |(?i:error|fatal)\\b)");
    private static final Pattern SAYS_NOTHING = Pattern.compile("(?i)process completed with exit code|^BUILD FAILED"
            + "|^FAILURE: Build failed|\\b0 (?:errors?|failed|failures?)\\b|^> Task |^Run .|^with:|continue-on-(?:error|failure)"
            + "|^\"[\\w-]{1,40}\": \"?\\w{1,20}\"?,?$|^[✓✔] |\\b(?:INFO|WARN|DEBUG|TRACE) \\d|^\\[?WARN|^⚠"
            + "|--stacktrace|^shell: ");
    private static final Pattern RUNNER_ROOT = Pattern.compile("^(?:/home/runner/work|/Users/runner/work|/__w"
            + "|[A-Za-z]:/a)/[^/]{1,100}/[^/]{1,100}/(.+)$");
    private static final Pattern FOREIGN = Pattern.compile("(?:^|/)(?:node_modules|site-packages|dist-packages|\\.venv|\\.tox|"
            + "\\.gradle|\\.m2|hostedtoolcache)/|^(?:/|[A-Za-z]:)|^node:|^<");

    private final Map<String, Failure> errors = new LinkedHashMap<>();
    private final Map<String, TestFacts> tests = new LinkedHashMap<>();
    /** For each job the first and last line that only looks like an error. */
    private final Map<String, List<Failure>> unknown = new LinkedHashMap<>();
    private final Map<String, String> unknownText = new LinkedHashMap<>();
    private final Set<String> explained = new HashSet<>();
    private final StringBuilder excerpt = new StringBuilder();
    private final long deadline;
    private long budget = TIME_LIMIT;
    private long end;
    private int excerptFacts;
    private boolean partial;
    private boolean failed;

    private static final class TestFacts {
        private final String name;
        private final String job;
        private final List<String> places = new ArrayList<>();
        private String message;

        private TestFacts(String name, String job) {
            this.name = name;
            this.job = job;
        }
    }

    /**
     * @param facts   null when there are none
     * @param outcome {@code stored}, {@code partial}, {@code empty} or {@code failed}, for a metric
     */
    public record Result(CiFailureEvidence facts, String outcome) {
        @Override public String toString() { return "Result[outcome=" + outcome + "]"; }
    }

    /** @param deadline of {@link System#nanoTime()}; the rules also stop after one second of their own */
    public CiEvidenceExtractor(long deadline) {
        this.deadline = deadline;
    }

    /** Never throws, because the log counts more than the evidence. @param job redacted, or null if unknown */
    public void read(String job, String redacted) {
        read(job, () -> redacted);
    }

    /** @param redacted is asked only while there is time, and its work counts against the limit */
    void read(String job, Supplier<String> redacted) {
        if (failed) return;
        long start = System.nanoTime();
        end = start + budget - deadline < 0 ? start + budget : deadline;
        if (start - end >= 0) {
            partial = true;
            return;
        }
        try {
            new LogFile(job, redacted.get().split("\n", -1)).read();
        } catch (RuntimeException | StackOverflowError broken) {
            failed = true;
        }
        budget = Math.max(0, budget - (System.nanoTime() - start));
    }

    public Result result() {
        if (failed) return new Result(null, "failed");
        CiFailureEvidence facts = finish();
        return new Result(facts, facts == null ? "empty" : partial ? "partial" : "stored");
    }

    private CiFailureEvidence finish() {
        unknown.forEach((job, lines) -> {
            if (explained.contains(job)) return;
            for (Failure line : lines) errors.putIfAbsent(line.toString(), line);
            append(unknownText.get(job));
        });
        if (errors.isEmpty() && tests.isEmpty()) return null;
        var failures = new ArrayList<Failure>();
        for (Failure error : kept()) {
            failures.add(new Failure("E" + (failures.size() + 1), error.tool(), error.code(), error.message(),
                    error.file(), error.line(), error.job()));
        }
        var failed = new ArrayList<FailedTest>();
        for (TestFacts test : tests.values()) {
            if (failed.size() == MAX_FACTS) break;
            failed.add(new FailedTest("T" + (failed.size() + 1), test.name, test.message, test.places, test.job));
        }
        return new CiFailureEvidence(VERSION, failures, errors.size(), failed, tests.size(), partial,
                excerpt.toString().stripTrailing());
    }

    /** The first errors, but of each file only two when there are too many, so that one file does not hide the others. */
    private List<Failure> kept() {
        if (errors.size() <= MAX_FACTS) return List.copyOf(errors.values());
        Map<String, Integer> perFile = new HashMap<>();
        var first = errors.values().stream()
                .filter(error -> error.file() == null || perFile.merge(error.file(), 1, Integer::sum) <= 2)
                .limit(MAX_FACTS).collect(Collectors.toCollection(HashSet::new));
        errors.values().stream().filter(error -> !first.contains(error)).limit(MAX_FACTS - first.size())
                .toList().forEach(first::add);
        return errors.values().stream().filter(first::contains).toList();
    }

    /** At most {@link #MAX_BYTES}: the excerpt goes first, then the last facts. */
    public static String toJson(CiFailureEvidence evidence) {
        if (evidence == null) return null;
        try {
            var kept = evidence;
            String json = JSON.writeValueAsString(kept);
            while (json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
                var failures = kept.errors();
                var failed = kept.tests();
                if (kept.excerpt() == null) {
                    if (failures.size() >= failed.size()) failures = failures.subList(0, failures.size() - 1);
                    else failed = failed.subList(0, failed.size() - 1);
                }
                kept = new CiFailureEvidence(kept.version(), failures, kept.totalErrors(), failed, kept.totalTests(),
                        kept.partial(), null);
                json = JSON.writeValueAsString(kept);
            }
            return json;
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException("The evidence could not be written");
        }
    }

    /** Null for a missing or unreadable value. */
    static CiFailureEvidence fromJson(String json) {
        if (json == null) return null;
        try {
            return JSON.readValue(json, CiFailureEvidence.class);
        } catch (JsonProcessingException unreadable) {
            return null;
        }
    }

    /** Applies further redaction rules to each text. */
    public static CiFailureEvidence clean(CiFailureEvidence evidence, UnaryOperator<String> rules) {
        if (evidence == null) return null;
        UnaryOperator<String> text = value -> value == null ? null : rules.apply(value);
        return new CiFailureEvidence(evidence.version(), evidence.errors().stream().map(e -> new Failure(e.id(),
                e.tool(), e.code(), text.apply(e.message()), text.apply(e.file()), e.line(), text.apply(e.job()))).toList(),
                evidence.totalErrors(), evidence.tests().stream().map(t -> new FailedTest(t.id(), text.apply(t.name()),
                text.apply(t.message()), t.places().stream().map(text).toList(), text.apply(t.job()))).toList(),
                evidence.totalTests(), evidence.partial(), text.apply(evidence.excerpt()));
    }

    /** A path inside the repository, or null for a library, a tool or an unknown folder of the runner. */
    static String projectPath(String raw) {
        String path = raw.replace('\\', '/');
        if (path.startsWith("file://")) path = path.substring("file://".length());
        Matcher root = RUNNER_ROOT.matcher(path);
        if (root.matches()) path = root.group(1);
        while (path.startsWith("./")) path = path.substring(2);
        return path.isEmpty() || FOREIGN.matcher(path).find() ? null : clip(path, 300);
    }

    private static String clip(String value, int limit) {
        return cut(value.strip(), limit);
    }

    /** Never leaves half a character, which PostgreSQL refuses together with the whole log. */
    private static String cut(String text, int limit) {
        if (text.length() <= limit) return text;
        return text.substring(0, Character.isHighSurrogate(text.charAt(limit - 1)) ? limit - 1 : limit);
    }

    private void append(String lines) {
        if (lines == null || lines.isEmpty() || excerpt.length() >= MAX_EXCERPT) return;
        excerpt.append(clip(lines, MAX_EXCERPT - excerpt.length())).append("\n\n");
    }

    /** The state of one file. Logs of parallel tasks can mix, so each rule keeps its own. */
    private final class LogFile {
        private final String job;
        private final String[] lines;
        private final TreeSet<Integer> shown = new TreeSet<>();
        private TestFacts test;
        private int testStart;
        private boolean vitest;
        private boolean messageOpen;
        private String eslintFile;
        private String pythonFile;
        private int pythonLine;
        private int npmLines;
        private String npmCode;
        private boolean calledError;
        private int firstUnknown = -1;
        private int lastUnknown = -1;

        private LogFile(String job, String[] lines) {
            this.job = job;
            this.lines = lines;
        }

        private void read() {
            for (int i = 0; i < lines.length; i++) {
                if ((i & 31) == 0 && System.nanoTime() - end >= 0) {
                    partial = true;
                    break;
                }
                String raw = text(i);
                String line = MARK.matcher(raw.strip()).replaceFirst("").strip();
                if (!line.isEmpty()) line(i, raw, line);
            }
            if (!shown.isEmpty()) append(around(shown));
            if (firstUnknown >= 0 && !unknown.containsKey(job)) {
                var found = new ArrayList<Failure>();
                found.add(new Failure(null, "log", null, clip(text(firstUnknown), MAX_TEXT), null, null, job));
                if (lastUnknown != firstUnknown)
                    found.add(new Failure(null, "log", null, clip(text(lastUnknown), MAX_TEXT), null, null, job));
                unknown.put(job, found);
                unknownText.put(job, around(new TreeSet<>(List.of(firstUnknown, lastUnknown))));
            }
        }

        private String text(int i) {
            return TIME.matcher(cut(lines[i], MAX_LINE)).replaceFirst("");
        }

        private void line(int i, String raw, String line) {
            if (startsTest(i, line) || test != null && insideTest(i, raw, line)) return;
            if (python(i, line) || placed(i, line) || eslint(i, raw, line) || dependency(i, line)) return;
            boolean called = CALLED_ERROR.matcher(raw.strip()).find();
            if (!called && (calledError || !ANY_ERROR.matcher(line).find()) || SAYS_NOTHING.matcher(line).find()) return;
            if (firstUnknown < 0 || called && !calledError) firstUnknown = i;
            lastUnknown = i;
            calledError |= called;
        }

        private boolean startsTest(int i, String line) {
            if (line.endsWith(" FAILED") && line.contains(" > ") && !line.startsWith(">")) {
                open(i, line.substring(0, line.length() - " FAILED".length()), false);
                return true;
            }
            if (line.startsWith("FAIL")) {
                Matcher matcher = VITEST.matcher(line);
                if (matcher.matches()) {
                    open(i, line.substring("FAIL".length()), true);
                    return true;
                }
            }
            return false;
        }

        private void open(int i, String rawName, boolean fromVitest) {
            String name = clip(rawName, MAX_TEXT);
            String key = job + "\n" + name;
            test = tests.get(key);
            if (test == null && tests.size() < MAX_COUNTED) {
                test = new TestFacts(name, job);
                tests.put(key, test);
                show(i);
            }
            explained.add(job);
            testStart = i;
            vitest = fromVitest;
            messageOpen = test != null && test.message == null;
        }

        private boolean insideTest(int i, String raw, String line) {
            if (i - testStart > MAX_TEST_LINES || line.startsWith("⎯")) {
                test = null;
                return false;
            }
            Matcher matcher = vitest ? ARROW.matcher(line) : JAVA_FRAME.matcher(line);
            if (matcher.matches()) {
                String file = vitest ? projectPath(matcher.group(1)) : javaPath(matcher.group(1), matcher.group(2));
                if (file != null) place(file + ":" + matcher.group(vitest ? 2 : 3));
                messageOpen = false;
                return true;
            }
            if (vitest) {
                if (test.message != null) return false;
                test.message = clip(line, MAX_TEXT);
                return true;
            }
            // Gradle indents what belongs to the test. Output of another task may stand in between.
            if (!Character.isWhitespace(raw.charAt(0))) return false;
            Matcher frame = SHORT_FRAME.matcher(line);
            if (frame.matches()) {
                if (test.message == null) test.message = clip(frame.group(1), MAX_TEXT);
                place(frame.group(2) + ":" + frame.group(3));
                messageOpen = false;
            } else if (line.startsWith("at ") || line.startsWith("Caused by:")) {
                messageOpen = false;
            } else if (messageOpen) {
                test.message = clip(test.message == null ? line : test.message + " " + line, MAX_TEXT);
            } else {
                return false;
            }
            return true;
        }

        private void place(String place) {
            if (test.places.size() < MAX_PLACES && !test.places.contains(place)) test.places.add(place);
        }

        private static String javaPath(String type, String file) {
            if (LIBRARY.matcher(type).find()) return null;
            int end = type.lastIndexOf('.');
            return (end < 0 ? "" : type.substring(0, end).replace('.', '/') + "/") + file;
        }

        private boolean python(int i, String line) {
            if (line.startsWith("File \"")) {
                Matcher frame = PYTHON_FRAME.matcher(line);
                if (frame.find()) {
                    String file = projectPath(frame.group(1));
                    if (file != null) {
                        pythonFile = file;
                        pythonLine = Integer.parseInt(frame.group(2));
                    }
                    return true;
                }
            }
            if (pythonFile == null || !PYTHON_ERROR.matcher(line).matches()) return false;
            error(i, "python", null, line, pythonFile, pythonLine);
            pythonFile = null;
            return true;
        }

        private boolean placed(int i, String line) {
            Matcher tsc = TSC.matcher(line);
            if (tsc.matches()) {
                error(i, "tsc", tsc.group(3), tsc.group(4), projectPath(tsc.group(1)), Integer.parseInt(tsc.group(2)));
                return true;
            }
            Matcher matcher = PLACED.matcher(line);
            if (!matcher.matches()) return false;
            String file = projectPath(matcher.group(1));
            String message = matcher.group(3).strip();
            if (file == null || message.isEmpty() || NOT_AN_ERROR.matcher(message).find()) return false;
            String tool = "log";
            String code = null;
            Matcher found;
            if ((found = TSC_CODE.matcher(message)).matches()) {
                tool = "tsc";
                code = found.group(1);
                message = found.group(2);
            } else if (file.endsWith(".java") && message.startsWith("error: ")) {
                tool = "javac";
                message = message.substring("error: ".length());
            }
            error(i, tool, code, message, file, Integer.parseInt(matcher.group(2)));
            return true;
        }

        private boolean eslint(int i, String raw, String line) {
            if (!Character.isWhitespace(raw.charAt(0)) && FILE_ONLY.matcher(line).matches()) {
                eslintFile = projectPath(line);
                return false;
            }
            if (eslintFile == null) return false;
            Matcher matcher = ESLINT.matcher(line);
            if (!matcher.matches()) return false;
            String message = matcher.group(2);
            String code = null;
            Matcher rule = ESLINT_RULE.matcher(message);
            if (rule.find()) {
                code = rule.group(1);
                message = message.substring(0, rule.start());
            }
            error(i, "eslint", code, message, eslintFile, Integer.parseInt(matcher.group(1)));
            return true;
        }

        private boolean dependency(int i, String line) {
            Matcher npm = NPM.matcher(line);
            if (npm.matches()) {
                Matcher code = NPM_CODE.matcher(npm.group(1));
                if (code.matches()) {
                    npmCode = code.group(1);
                    npmLines = 3;
                } else if (npmLines > 0) {
                    npmLines--;
                    error(i, "npm", npmCode, npm.group(1), null, null);
                }
                return true;
            }
            Matcher matcher = DEPENDENCY.matcher(line);
            if (!matcher.matches()) return false;
            error(i, "dependency", null, matcher.group(1), null, null);
            return true;
        }

        private void error(int i, String tool, String code, String message, String file, Integer line) {
            // A line with a place may also be harmless, so it does not replace the first and last error line.
            if (!"log".equals(tool)) explained.add(job);
            var error = new Failure(null, tool, code, clip(message, MAX_TEXT), file, line, job);
            if (errors.size() < MAX_COUNTED && errors.putIfAbsent(error.toString(), error) == null) show(i);
        }

        private void show(int i) {
            if (excerptFacts++ < MAX_EXCERPT_FACTS) shown.add(i);
        }

        private String around(TreeSet<Integer> facts) {
            var near = new TreeSet<Integer>();
            for (int fact : facts)
                for (int i = Math.max(0, fact - 2); i <= Math.min(fact + 8, lines.length - 1); i++) near.add(i);
            var text = new StringBuilder();
            for (int i : near) {
                String line = text(i).stripTrailing();
                if (!line.isBlank())
                    text.append(line, 0, clip("x" + line, MAX_EXCERPT_LINE).length() - 1).append('\n');
            }
            return text.toString();
        }
    }
}
