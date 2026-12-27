package io.devflow.split.fixture;

import io.devflow.split.contract.fixture.FixtureRunRequest;
import io.devflow.split.contract.fixture.FixtureRunResult;
import io.devflow.split.contract.fixture.FixtureRunStatus;
import io.devflow.split.contract.fixture.ProtectedFixtureRunner;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * {@link ServiceLoader}-registered {@link ProtectedFixtureRunner} implementation for
 * offline Auth bootstrap (design.md §6, tasks.md 4.3).
 *
 * <p>Executes fail-closed guards before any write, never publishes business events or
 * outbound mail, never seeds MFA/refresh tokens/session families, supports safe idempotent
 * reruns and partial-commit resume, and refuses owner or fixture-version drift without
 * overwriting existing state.
 */
public final class DefaultProtectedFixtureRunner implements ProtectedFixtureRunner {

    private final InMemoryFixtureStore store;

    public DefaultProtectedFixtureRunner() {
        this(InMemoryFixtureStore.SHARED);
    }

    public DefaultProtectedFixtureRunner(InMemoryFixtureStore store) {
        this.store = Objects.requireNonNull(store, "store must not be null");
    }

    @Override
    public FixtureRunResult runAuthBootstrap(FixtureRunRequest request) {
        Optional<FixtureRunResult> guardRefusal = FixtureGuard.validate(request);
        if (guardRefusal.isPresent()) {
            return guardRefusal.get();
        }

        AuthBootstrapPlan plan = AuthBootstrapPlan.forRequest(request);
        String claimKey = AuthBootstrapPlan.targetClaimKey(request.environment(), request.targetIdentifier());
        String interruptStep = AuthBootstrapPlan.normalizeStep(request.interruptAfterStep());

        synchronized (store.lockFor(claimKey)) {
            InMemoryFixtureStore.TargetRecord existing = store.find(claimKey);
            if (existing != null && !existing.matchesOwnerAndVersion(plan.fixtureVersionKey(), plan.operatorId())) {
                return FixtureGuard.refuse(
                        FixtureRunStatus.REFUSED_OWNER_CONFLICT,
                        "Target is already claimed by a different fixture version or operator");
            }

            AuthBootstrapPlan activePlan = existing == null ? plan : existing.plan();
            Set<String> committed = new LinkedHashSet<>(
                    existing == null ? Set.of() : existing.committedSteps());

            for (String step : AuthBootstrapPlan.LOGICAL_STEP_ORDER) {
                committed.add(step);
                store.save(claimKey, new InMemoryFixtureStore.TargetRecord(
                        activePlan.environmentSlug(),
                        activePlan.targetIdentifier(),
                        activePlan.fixtureVersionKey(),
                        activePlan.operatorId(),
                        activePlan,
                        committed));

                if (interruptStep != null
                        && interruptStep.equals(step)
                        && committed.size() < AuthBootstrapPlan.LOGICAL_STEP_ORDER.size()) {
                    return new FixtureRunResult(
                            FixtureRunStatus.INTERRUPTED_PARTIAL_COMMIT,
                            "Interrupted after step '" + step + "' with local commit preserved",
                            null,
                            0,
                            0);
                }
            }

            return new FixtureRunResult(
                    FixtureRunStatus.COMPLETED,
                    existing != null && existing.committedSteps().size() == AuthBootstrapPlan.LOGICAL_STEP_ORDER.size()
                            ? "Idempotent Auth bootstrap rerun verified"
                            : "Auth bootstrap completed",
                    activePlan.toManifest(),
                    0,
                    0);
        }
    }
}
