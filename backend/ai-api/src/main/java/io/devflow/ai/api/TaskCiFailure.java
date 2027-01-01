package io.devflow.ai.api;

/**
 * What DevFlow knows about the newest failed CI attempt of a task. At least one of {@code summary} and {@code evidence}
 * is present.
 *
 * @param commitSha may be null
 * @param summary   the stored summary of this exact attempt, or null
 * @param evidence  text of the errors, failed tests and places that fixed rules took from the full log, or null. Its
 *                  values come from the log and are untrusted
 */
public record TaskCiFailure(String providerRunId, int runAttempt, String repo, String commitSha,
        CiFailureSummary summary, String evidence) {
}
