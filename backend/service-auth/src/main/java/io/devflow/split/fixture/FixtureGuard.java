package io.devflow.split.fixture;

import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import io.devflow.split.contract.fixture.FixtureRunResult;
import io.devflow.split.contract.fixture.FixtureRunStatus;
import java.util.Optional;

/**
 * Fail-closed guard checks evaluated strictly before any write in both the SPI runner
 * and the offline JDBC bootstrap CLI (design.md §6, tasks.md 4.3).
 */
public final class FixtureGuard {

    private FixtureGuard() {
    }

    public static Optional<FixtureRunResult> validate(FixtureRunRequest request) {
        if (request == null) {
            return Optional.of(refuse(
                    FixtureRunStatus.REFUSED_INVALID_INVOCATION,
                    "Fixture run request must not be null"));
        }
        if (request.environment() == null || !request.environment().isAllowedForFixtures()) {
            return Optional.of(refuse(
                    FixtureRunStatus.REFUSED_PRODUCTION_TARGET,
                    "Refusing fixture bootstrap for disallowed environment: " + request.environment()));
        }
        if (request.invocationMode() != FixtureInvocationMode.OFFLINE_OPERATOR_CLI) {
            return Optional.of(refuse(
                    FixtureRunStatus.REFUSED_INVALID_INVOCATION,
                    "Refusing fixture bootstrap for non-CLI invocation mode: " + request.invocationMode()));
        }
        if (request.clientSuppressionFlagPresent()) {
            return Optional.of(refuse(
                    FixtureRunStatus.REFUSED_CLIENT_SUPPRESSION_FLAG,
                    "Refusing fixture bootstrap: client suppression flags are forbidden"));
        }
        String target = request.targetIdentifier();
        if (target == null || target.isBlank() || !request.allowlistedTargets().contains(target)) {
            return Optional.of(refuse(
                    FixtureRunStatus.REFUSED_UNLISTED_TARGET,
                    "Refusing fixture bootstrap for unlisted or blank target"));
        }
        if (request.fixtureVersion() == null || request.fixtureVersion().isBlank()) {
            return Optional.of(refuse(
                    FixtureRunStatus.REFUSED_INVALID_INVOCATION,
                    "Refusing fixture bootstrap: fixtureVersion must not be blank"));
        }
        if (request.operatorId() == null || request.operatorId().isBlank()) {
            return Optional.of(refuse(
                    FixtureRunStatus.REFUSED_INVALID_INVOCATION,
                    "Refusing fixture bootstrap: operatorId must not be blank"));
        }
        return Optional.empty();
    }

    public static FixtureRunResult refuse(FixtureRunStatus status, String reason) {
        return new FixtureRunResult(status, reason, null, 0, 0);
    }
}
