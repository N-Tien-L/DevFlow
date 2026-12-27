package io.devflow.split.contract.transport;

/**
 * Outcome of processing one inbound broker delivery on a consumer (design.md §4.4–§4.5).
 */
public enum ConsumerDeliveryOutcome {
    COMMITTED_AND_ACKED,
    DUPLICATE_SUPPRESSED,
    STALE_SUPPRESSED,
    GAP_PARKED,
    RETRY_SCHEDULED,
    QUARANTINED,
    CRASHED_BEFORE_ACK
}
