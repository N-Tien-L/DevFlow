package io.devflow.split.contract.fixture;

import java.util.Objects;
import java.util.Set;

/** Request contract for the protected offline Auth fixture/bootstrap runner (design.md §6). */
public record FixtureRunRequest(
        FixtureEnvironment environment,
        String targetIdentifier,
        Set<String> allowlistedTargets,
        String fixtureVersion,
        FixtureInvocationMode invocationMode,
        boolean clientSuppressionFlagPresent,
        String operatorId,
        String interruptAfterStep
) {
    public FixtureRunRequest {
        Objects.requireNonNull(environment, "environment must not be null");
        Objects.requireNonNull(invocationMode, "invocationMode must not be null");
        allowlistedTargets = allowlistedTargets == null ? Set.of() : Set.copyOf(allowlistedTargets);
        targetIdentifier = targetIdentifier == null ? "" : targetIdentifier.trim();
        fixtureVersion = fixtureVersion == null ? "" : fixtureVersion.trim();
        operatorId = operatorId == null ? "" : operatorId.trim();
    }
}
