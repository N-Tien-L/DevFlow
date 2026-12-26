package io.devflow.split.contract.fixture;

/**
 * Frozen SPI for the protected offline fixture runner and Auth bootstrap (tasks.md 4.3, design.md §6).
 *
 * <p>Enforces environment + allowlist guards before any write, refuses production and unknown targets,
 * rejects non-CLI invocations and client suppression flags, bootstraps two verified members in
 * workspace A, one outsider in workspace B, and prebound disposable GitHub IDs with signup closed,
 * and supports safe idempotent reruns and partial-commit recovery without overwriting owner conflicts.
 */
public interface ProtectedFixtureRunner {

    FixtureRunResult runAuthBootstrap(FixtureRunRequest request);
}
