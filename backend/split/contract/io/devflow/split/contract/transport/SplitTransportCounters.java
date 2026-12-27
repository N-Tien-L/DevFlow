package io.devflow.split.contract.transport;

/**
 * Bounded-cardinality counter snapshot for design.md §4.5 observability.
 */
public record SplitTransportCounters(
        long publishedConfirmed,
        long publishReturnedUnroutable,
        long publishNacked,
        long publishTimeouts,
        long aclDenied,
        long leaseExpirations,
        long consumedCommitted,
        long duplicatesSuppressed,
        long staleSuppressed,
        long gapsParked,
        long gapsDrained,
        long retriesScheduled,
        long quarantined,
        long replaysAuthorized,
        long replaysDenied) {
}
