package io.devflow.split.contract.fixture;

import java.util.Locale;

/**
 * Stable idempotency key for every offline fixture step (design.md §6):
 * keyed by {@code (environment, fixtureVersion, logicalIdentity)}.
 */
public record FixtureKey(
        String environment,
        String fixtureVersion,
        String logicalIdentity
) {
    public FixtureKey {
        if (environment == null || environment.isBlank()) {
            throw new IllegalArgumentException("environment must not be blank");
        }
        if (fixtureVersion == null || fixtureVersion.isBlank()) {
            throw new IllegalArgumentException("fixtureVersion must not be blank");
        }
        if (logicalIdentity == null || logicalIdentity.isBlank()) {
            throw new IllegalArgumentException("logicalIdentity must not be blank");
        }
        environment = environment.trim().toLowerCase(Locale.ROOT);
        fixtureVersion = fixtureVersion.trim().toLowerCase(Locale.ROOT);
        logicalIdentity = logicalIdentity.trim().toLowerCase(Locale.ROOT);
    }

    public String canonicalString() {
        return environment + ":" + fixtureVersion + ":" + logicalIdentity;
    }
}
