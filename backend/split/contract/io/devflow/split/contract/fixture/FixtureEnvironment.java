package io.devflow.split.contract.fixture;

/** Target environment classification for offline fixture/bootstrap guards (design.md §6). */
public enum FixtureEnvironment {
    LOCAL_ISOLATED,
    STAGING_ISOLATED,
    RESTRICTED_DEMO,
    PRODUCTION,
    UNKNOWN;

    public boolean isAllowedForFixtures() {
        return this == LOCAL_ISOLATED || this == STAGING_ISOLATED || this == RESTRICTED_DEMO;
    }
}
