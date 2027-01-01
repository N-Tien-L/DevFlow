package io.devflow.gitci.api;

import java.util.List;

/**
 * Facts that fixed rules took from the full log of a failed run (ci-failure-evidence). All text comes from the log, so
 * it is untrusted data. Paths are as precise as the log: a Java stack trace gives only the path of the package.
 *
 * @param version     version of the rules
 * @param totalErrors how many errors the log holds, kept or not
 * @param totalTests  how many failed tests the log holds, kept or not
 * @param partial     the rules ran out of time, so there may be more
 * @param excerpt     log lines around the first facts
 */
public record CiFailureEvidence(int version, List<Failure> errors, int totalErrors, List<FailedTest> tests,
        int totalTests, boolean partial, String excerpt) {

    public CiFailureEvidence {
        errors = errors == null ? List.of() : List.copyOf(errors);
        tests = tests == null ? List.of() : List.copyOf(tests);
    }

    /**
     * @param tool the source of the line, for example {@code javac}, or {@code log} when no rule knew it
     * @param code code or rule of the tool, or null
     * @param file null when the log names none
     */
    public record Failure(String id, String tool, String code, String message, String file, Integer line, String job) { }

    /** @param places {@code file:line} in project code, nearest to the failure first */
    public record FailedTest(String id, String name, String message, List<String> places, String job) {
        public FailedTest {
            places = places == null ? List.of() : List.copyOf(places);
        }
    }
}
