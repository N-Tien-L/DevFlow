package io.devflow.gitci.api;

import java.util.List;

/** The texts of a workspace that wait for approval, the oldest first. */
public record CiFailureResolutionPage(boolean enabled, List<CiFailureResolution> items, boolean hasMore) {
    public static CiFailureResolutionPage disabled() {
        return new CiFailureResolutionPage(false, List.of(), false);
    }
}
