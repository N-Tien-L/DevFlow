package io.devflow.split.fixture;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Thread-safe in-memory ownership and committed-step store used by the fast SPI runner
 * so repeated invocations (including across {@code ServiceLoader} lookups in the same JVM)
 * observe idempotency, partial commits, and owner/version conflicts.
 */
public final class InMemoryFixtureStore {

    static final InMemoryFixtureStore SHARED = new InMemoryFixtureStore();

    private final ConcurrentMap<String, ClaimState> claims = new ConcurrentHashMap<>();

    public Object lockFor(String claimKey) {
        return claims.computeIfAbsent(claimKey, unused -> new ClaimState()).monitor;
    }

    public TargetRecord find(String claimKey) {
        ClaimState state = claims.get(claimKey);
        return state == null ? null : state.record;
    }

    public void save(String claimKey, TargetRecord record) {
        claims.computeIfAbsent(claimKey, unused -> new ClaimState()).record = record;
    }

    public record TargetRecord(
            String environmentSlug,
            String targetIdentifier,
            String fixtureVersionKey,
            String operatorId,
            AuthBootstrapPlan plan,
            Set<String> committedSteps
    ) {
        public TargetRecord {
            committedSteps = Set.copyOf(new LinkedHashSet<>(committedSteps));
        }

        public boolean matchesOwnerAndVersion(String versionKey, String operator) {
            return this.fixtureVersionKey.equals(versionKey) && this.operatorId.equals(operator);
        }
    }

    private static final class ClaimState {
        final Object monitor = new Object();
        volatile TargetRecord record;
    }
}
