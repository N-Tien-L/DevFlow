package io.devflow.gitci.api;

/** The current fix of the group of one failure. */
public record CiFailureResolutionView(boolean enabled, boolean grouped, CiFailureResolution fix) {
    public static CiFailureResolutionView disabled() {
        return new CiFailureResolutionView(false, false, null);
    }
}
