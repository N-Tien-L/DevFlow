package io.devflow.split.contract.transport;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * SPI for the split durable transport engine (tasks.md 6.1–6.2, design.md §4).
 */
public interface SplitTransportEngine {

    /**
     * Atomically enqueues an event with per-destination pending deliveries and monotonic sequence allocation.
     */
    List<SplitEventEnvelope> enqueueOutbox(
            String producer,
            String eventType,
            UUID workspaceId,
            UUID aggregateId,
            UUID correlationId,
            UUID causationId,
            String payloadJson,
            Instant occurredAt);

    /**
     * Dispatches pending deliveries whose lease is free or expired, respecting ACLs and mandatory confirms.
     */
    int dispatchPending(String workerId, Instant now, Duration leaseDuration);

    /**
     * Simulates or performs broker delivery to a consumer with receipt dedup, sequence ordering, retry, and quarantine.
     */
    ConsumerDeliveryOutcome deliverToConsumer(
            String consumer,
            SplitEventEnvelope envelope,
            Instant now,
            boolean failTransient,
            boolean crashBeforeAck);

    /**
     * Operator-authenticated replay of a quarantined or retained envelope preserving eventId, scope, and sequence.
     */
    ReplayResult replay(String consumer, UUID eventId, ReplayAuthorization auth, Instant now);

    /**
     * Checks whether the parent outbox record is marked COMPLETE (only when every required destination is CONFIRMED).
     */
    boolean isOutboxComplete(UUID eventId);

    /**
     * Returns pending destination names for an outbox event.
     */
    List<String> pendingDestinations(UUID eventId);

    /**
     * Returns ordered sequence numbers committed for (consumer, producer, workspace, aggregate).
     */
    List<Long> committedSequences(String consumer, String producer, UUID workspaceId, UUID aggregateId);

    /**
     * Configures fault injection on a destination queue for deterministic broker failure testing.
     */
    void configureDestinationFault(String destination, BrokerPublishStatus faultOrNull);

    /**
     * Configures whether a consumer queue binding exists.
     */
    void setBindingPresent(String destination, boolean present);

    /**
     * Returns current transport counters.
     */
    SplitTransportCounters counters();
}
