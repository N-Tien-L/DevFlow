package io.devflow.split.contract.transport;

/**
 * Outcome of publishing one destination delivery to the message broker (design.md §4.3).
 */
public enum BrokerPublishStatus {
    CONFIRMED,
    UNROUTABLE_RETURNED,
    NACKED,
    CONFIRM_TIMEOUT,
    ACL_DENIED
}
