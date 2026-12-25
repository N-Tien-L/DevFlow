package io.devflow.split.contract.fixture;

/** Invocation channel; only offline operator CLI runs are permitted for fixtures (design.md §6). */
public enum FixtureInvocationMode {
    OFFLINE_OPERATOR_CLI,
    HTTP_REQUEST,
    BROKER_MESSAGE
}
