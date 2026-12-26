package io.devflow.split.contract.fixture;

/** Execution status of a protected offline fixture/bootstrap run. */
public enum FixtureRunStatus {
    COMPLETED,
    REFUSED_PRODUCTION_TARGET,
    REFUSED_UNLISTED_TARGET,
    REFUSED_INVALID_INVOCATION,
    REFUSED_CLIENT_SUPPRESSION_FLAG,
    REFUSED_OWNER_CONFLICT,
    INTERRUPTED_PARTIAL_COMMIT
}
