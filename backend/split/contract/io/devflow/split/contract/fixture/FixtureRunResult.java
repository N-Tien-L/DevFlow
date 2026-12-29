package io.devflow.split.contract.fixture;

import java.util.Objects;

/** Deterministic outcome of an offline fixture/bootstrap invocation (design.md §6). */
public record FixtureRunResult(
        FixtureRunStatus status,
        String reason,
        FixtureParticipantManifest manifest,
        int businessEventsEmitted,
        int outboundEmailsSent
) {
    public FixtureRunResult {
        Objects.requireNonNull(status, "status must not be null");
        reason = reason == null ? "" : reason;
    }
}
