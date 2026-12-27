package io.devflow.gitci.internal;

/** The worker behind {@code ci_failure_cluster_jobs}. */
interface CiClusterQueue {
    boolean enabled();

    void wake();
}
