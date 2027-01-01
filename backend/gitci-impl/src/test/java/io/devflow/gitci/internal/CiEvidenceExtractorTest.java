package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.gitci.api.CiFailureEvidence;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class CiEvidenceExtractorTest {
    private static final String NOISE = "2026-12-06T02:14:19.963Z  INFO 2722 --- [main] o.s.Broker : still running\n";

    @Test
    void keepsTheFirstCompilerErrorHoweverFarFromTheEnd() {
        var facts = read("""
                > Task :board-impl:compileJava FAILED
                /home/runner/work/DevFlow/DevFlow/backend/board-impl/src/main/java/io/devflow/board/Task.java:42: error: cannot find symbol
                    return tsk.id();
                           ^
                  symbol:   variable tsk
                """ + NOISE.repeat(3_000) + "BUILD FAILED in 3m 17s\n##[error]Process completed with exit code 1.\n");

        assertThat(facts.errors()).singleElement().satisfies(error -> {
            assertThat(error.id()).isEqualTo("E1");
            assertThat(error.tool()).isEqualTo("javac");
            assertThat(error.file()).isEqualTo("backend/board-impl/src/main/java/io/devflow/board/Task.java");
            assertThat(error.line()).isEqualTo(42);
            assertThat(error.message()).isEqualTo("cannot find symbol");
            assertThat(error.job()).isEqualTo("Backend");
        });
        assertThat(facts.excerpt()).contains("symbol:   variable tsk").doesNotContain("exit code 1");
    }

    @Test
    void readsTheShortJUnitOutputOfGradleBetweenOtherOutput() {
        var facts = read("""

                GitTaskTransitionIntegrationTest > fiftyDeliveries() FAILED
                    java.lang.AssertionError at GitTaskTransitionIntegrationTest.java:540
                2026-12-06T02:14:19.963Z  INFO 2722 --- [ionShutdownHook] o.s.Broker : Stopping...

                Task breakdown endpoint > rejectsAnonymousCallers() FAILED
                    org.springframework.dao.DataIntegrityViolationException at TaskBreakdownTest.java:96
                        Caused by: org.h2.jdbc.JdbcSQLException at TaskBreakdownTest.java:96

                16 tests completed, 2 failed
                > Task :ai-impl:test FAILED
                """);

        assertThat(facts.errors()).isEmpty();
        assertThat(facts.totalTests()).isEqualTo(2);
        assertThat(facts.tests()).extracting(CiFailureEvidence.FailedTest::id).containsExactly("T1", "T2");
        assertThat(facts.tests().getFirst().name()).isEqualTo("GitTaskTransitionIntegrationTest > fiftyDeliveries()");
        assertThat(facts.tests().getFirst().message()).isEqualTo("java.lang.AssertionError");
        assertThat(facts.tests().getFirst().places()).containsExactly("GitTaskTransitionIntegrationTest.java:540");
        assertThat(facts.tests().get(1).places()).containsExactly("TaskBreakdownTest.java:96");
    }

    @Test
    void readsTheFullJUnitOutputAndDropsPlacesInLibraries() {
        var facts = read("""
                PriceTest > sums() FAILED
                    java.lang.AssertionError:\s

                    expected: 5
                     but was: 3
                        at org.junit.jupiter.api.AssertionFailureBuilder.build(AssertionFailureBuilder.java:151)
                        at java.base/java.util.Optional.get(Optional.java:10)
                        at app//io.devflow.board.internal.Price.sum(Price.java:17)
                        at io.devflow.board.internal.PriceTest.sums(PriceTest.java:30)
                """);

        assertThat(facts.tests()).singleElement().satisfies(test -> {
            assertThat(test.message()).isEqualTo("java.lang.AssertionError: expected: 5 but was: 3");
            assertThat(test.places()).containsExactly("io/devflow/board/internal/Price.java:17",
                    "io/devflow/board/internal/PriceTest.java:30");
        });
    }

    @Test
    void readsVitest() {
        var facts = read("""
                 FAIL  src/pages/BoardPage.crud.test.tsx > BoardPage > resolves a deep link (archived: true)
                Error: Timed out waiting for expected UI state.
                 ❯ waitFor src/pages/BoardPage.crud.test.tsx:47:11
                     45|   const final = check();

                 Test Files  1 failed | 57 passed (58)
                 ❯ node_modules/vitest/dist/index.js:3:1
                 ❯ src/pages/BoardPage.crud.test.tsx:860:7
                ⎯⎯⎯⎯⎯⎯⎯[1/1]⎯
                """);

        assertThat(facts.tests()).singleElement().satisfies(test -> {
            assertThat(test.name()).startsWith("src/pages/BoardPage.crud.test.tsx > BoardPage");
            assertThat(test.message()).isEqualTo("Error: Timed out waiting for expected UI state.");
            assertThat(test.places()).containsExactly("src/pages/BoardPage.crud.test.tsx:47",
                    "src/pages/BoardPage.crud.test.tsx:860");
        });
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "src/api/board.ts(12,5): error TS2322: Type 'a' is not assignable. | tsc | TS2322 | src/api/board.ts | 12",
            "src/api/board.ts:12:5 - error TS2322: Type 'a' is not assignable. | tsc | TS2322 | src/api/board.ts | 12",
            "./scripts/check.py:7:1: undefined name 'x'                       | log |        | scripts/check.py  | 7",
            "npm error code ERESOLVE\\nnpm error could not resolve            | npm | ERESOLVE |                 |  ",
            "> Could not resolve org.example:lib:1.0.                         | dependency |  |                  |  "})
    void readsOneLineErrors(String log, String tool, String code, String file, Integer line) {
        assertThat(read(log.replace("\\n", "\n")).errors().getFirst()).satisfies(error -> {
            assertThat(error.tool()).isEqualTo(tool);
            assertThat(error.code()).isEqualTo(code);
            assertThat(error.file()).isEqualTo(file);
            assertThat(error.line()).isEqualTo(line);
        });
    }

    @Test
    void readsEslintUnderTheRightFileAndSkipsWarnings() {
        var facts = read("""
                /home/runner/work/DevFlow/DevFlow/frontend/src/Sample.tsx
                   3:10  warning  Unexpected any     @typescript-eslint/no-explicit-any
                  12:7   error    'x' is never used  @typescript-eslint/no-unused-vars

                ✖ 2 problems (1 error, 1 warning)
                """);

        assertThat(facts.errors()).singleElement().satisfies(error -> {
            assertThat(error.file()).isEqualTo("frontend/src/Sample.tsx");
            assertThat(error.line()).isEqualTo(12);
            assertThat(error.code()).isEqualTo("@typescript-eslint/no-unused-vars");
            assertThat(error.message()).isEqualTo("'x' is never used");
        });
    }

    @Test
    void readsTheLastProjectPlaceOfAPythonTraceback() {
        var facts = read("""
                Traceback (most recent call last):
                  File "/home/runner/work/DevFlow/DevFlow/scripts/sample/test_sample.py", line 120, in test_x
                    self.assertEqual(1, 2)
                  File "/opt/hostedtoolcache/Python/3.12/x64/lib/python3.12/unittest/case.py", line 885, in assertEqual
                    assertion_func(first, second, msg=msg)
                AssertionError: 1 != 2
                """);

        assertThat(facts.errors()).singleElement().satisfies(error -> {
            assertThat(error.file()).isEqualTo("scripts/sample/test_sample.py");
            assertThat(error.line()).isEqualTo(120);
            assertThat(error.message()).isEqualTo("AssertionError: 1 != 2");
        });
    }

    @Test
    void keepsTheFirstAndLastErrorLineOfAnUnknownTool() {
        var facts = read("starting\nwidget: fatal: no such gear\n" + NOISE.repeat(50)
                + "widget: failed to stop\n##[error]Process completed with exit code 2.\n");

        assertThat(facts.errors()).extracting(CiFailureEvidence.Failure::message)
                .containsExactly("widget: fatal: no such gear", "widget: failed to stop");
        assertThat(facts.errors()).extracting(CiFailureEvidence.Failure::tool).containsOnly("log");
    }

    @Test
    void prefersWhatTheToolItselfCallsAnError() {
        var facts = read("""
                "result": "failure",
                dependency-graph-continue-on-failure: true
                ✓ spec/api-error-codes
                2026-12-18T20:04:40.159Z  INFO 2759 --- [main] o.s.Broker : 0 sent, error count 3
                ✗ spec/mcp-server
                Totals: 44 passed, 1 failed (45 items)
                ##[error]Process completed with exit code 1.
                """);

        assertThat(facts.errors()).extracting(CiFailureEvidence.Failure::message).containsExactly("✗ spec/mcp-server");
    }

    @Test
    void oneFileWithManyErrorsDoesNotHideTheOthers() {
        var log = new StringBuilder();
        for (int i = 1; i <= 50; i++) log.append("src/A.java:").append(i).append(": error: broken\n");
        log.append("src/B.java:1: error: broken\n");
        var facts = read(log.toString());

        assertThat(facts.errors()).hasSize(20).first().extracting(CiFailureEvidence.Failure::line).isEqualTo(1);
        assertThat(facts.errors()).last().extracting(CiFailureEvidence.Failure::file).isEqualTo("src/B.java");
        assertThat(facts.totalErrors()).isEqualTo(51);
    }

    @Test
    void aKnownToolInOneJobDoesNotHideAnUnknownToolInAnother() {
        var extractor = extractor();
        extractor.read("Backend", "src/A.java:1: error: broken\nsome failure text");
        extractor.read("Deploy", "widget: fatal: no such gear");

        assertThat(extractor.result().facts().errors()).extracting(CiFailureEvidence.Failure::message)
                .containsExactly("broken", "widget: fatal: no such gear");
    }

    @Test
    void countsOnceWhatTheArchiveHoldsTwice() {
        var extractor = extractor();
        for (int copy = 0; copy < 2; copy++)
            extractor.read("Backend", "src/A.java:1: error: broken\nATest > a() FAILED\n    x.Y at ATest.java:3\n");

        var facts = extractor.result().facts();
        assertThat(facts.totalErrors()).isEqualTo(1);
        assertThat(facts.totalTests()).isEqualTo(1);
    }

    @Test
    void keepsTheFirstOfManyErrorsAndCountsTheRest() {
        var log = new StringBuilder();
        for (int i = 1; i <= 200; i++) log.append("src/File").append(i).append(".java:1: error: ").append("x".repeat(900)).append('\n');
        var result = extractor(log.toString());
        String json = CiEvidenceExtractor.toJson(result.facts());

        assertThat(result.facts().errors()).hasSize(CiEvidenceExtractor.MAX_FACTS);
        assertThat(result.facts().errors().getFirst().file()).isEqualTo("src/File1.java");
        assertThat(result.facts().totalErrors()).isEqualTo(200);
        assertThat(result.facts().errors().getFirst().message()).hasSize(CiEvidenceExtractor.MAX_TEXT);
        assertThat(json.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(CiEvidenceExtractor.MAX_BYTES);
        assertThat(CiEvidenceExtractor.fromJson(json).errors()).isNotEmpty();
    }

    @Test
    void staysBelowTheSizeLimitWithWideCharacters() {
        var log = new StringBuilder();
        for (int i = 1; i <= 40; i++) log.append("src/File").append(i).append(".java:1: error: ").append("ế😀".repeat(200)).append('\n');
        String json = CiEvidenceExtractor.toJson(extractor(log.toString()).facts());

        assertThat(json.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(CiEvidenceExtractor.MAX_BYTES);
        assertThat(CiEvidenceExtractor.fromJson(json)).satisfies(kept -> {
            assertThat(kept.totalErrors()).isEqualTo(40);
            assertThat(kept.excerpt()).isNull();
        });
    }

    @Test
    void neverCutsACharacterInHalf() {
        String line = "fatal:" + " ".repeat(1_993) + "😀 more";
        String json = CiEvidenceExtractor.toJson(read(line + "\n" + "error: x" + "😀".repeat(400) + "\n"));

        assertThat(StandardCharsets.UTF_8.newEncoder().canEncode(json)).isTrue();
    }

    @Test
    void findsNothingInACleanLog() {
        assertThat(extractor(NOISE + "0 errors\nBUILD SUCCESSFUL\n"))
                .isEqualTo(new CiEvidenceExtractor.Result(null, "empty"));
        assertThat(CiEvidenceExtractor.toJson(null)).isNull();
        assertThat(CiEvidenceExtractor.fromJson("{broken")).isNull();
    }

    @Test
    void stopsAtTheDeadlineWithoutAnError() {
        var extractor = new CiEvidenceExtractor(System.nanoTime() - 1);
        extractor.read("Backend", "src/A.java:1: error: broken");
        assertThat(extractor.result().outcome()).isEqualTo("empty");
    }

    @ParameterizedTest
    @ValueSource(strings = {"a", "a.", "/a.b", "a/", " ", "1:1 error x  ", "(", "at a.", "$", "[", "src/a.ts:1: ", "> ", "😀"})
    void hostileLinesStayFast(String part) {
        String line = part.repeat(2_000 / part.length());
        String log = ("src/App.tsx\n  1:1  error  x" + " ".repeat(1_900) + "!\nA > b() FAILED\n    " + line + "\n  at " + line
                + "\n" + line + "\n FAIL  a.ts > b\n ❯ " + line + "\nFile \"" + line + "\n").repeat(40);
        long start = System.nanoTime();
        var result = extractor(log);
        assertThat(System.nanoTime() - start).isLessThan(TimeUnit.MILLISECONDS.toNanos(1_500));
        assertThat(result.outcome()).isNotEqualTo("failed");
    }

    @ParameterizedTest
    @CsvSource({"/home/runner/work/repo/repo/src/a.ts, src/a.ts", "D:\\a\\repo\\repo\\src\\a.ts, src/a.ts",
            "/__w/repo/repo/a.py, a.py", "./src/a.ts, src/a.ts", "/usr/lib/a.py,", "frontend/node_modules/x/a.js,",
            "/home/runner/.gradle/caches/A.java,"})
    void mapsPathsOfTheRunnerToTheRepository(String raw, String path) {
        assertThat(CiEvidenceExtractor.projectPath(raw)).isEqualTo(path);
    }

    @Test
    void cleansEveryText() {
        var facts = read("src/secret.ts:1: secret\nsecret > t() FAILED\n    secret at Secret.java:3\n");
        var clean = CiEvidenceExtractor.clean(facts, text -> text.replace("secret", "***"));
        assertThat(CiEvidenceExtractor.toJson(clean)).doesNotContain("secret").contains("***");
        assertThat(extractor("fatal: secret").toString()).doesNotContain("secret");
    }

    private static CiEvidenceExtractor extractor() {
        return new CiEvidenceExtractor(System.nanoTime() + TimeUnit.SECONDS.toNanos(30));
    }

    private static CiEvidenceExtractor.Result extractor(String log) {
        var extractor = extractor();
        extractor.read("Backend", log);
        return extractor.result();
    }

    private static CiFailureEvidence read(String log) {
        return extractor(log).facts();
    }
}
