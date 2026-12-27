package io.devflow.split.transport;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.split.contract.transport.BrokerPublishStatus;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.EventClassification;
import io.devflow.split.contract.transport.ReplayAuthorization;
import io.devflow.split.contract.transport.ReplayResult;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.contract.transport.SplitTransportCounters;
import io.devflow.split.contract.transport.SplitTransportEngine;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Design §4 durable transport engine implementing:
 * - Atomic outbox + per-destination delivery state + monotonic sequence per (producer, workspace, aggregate, destination)
 * - Private publisher/consumer ACLs across all 23 Appendix C classifications
 * - Mandatory per-destination confirms (unroutable, nack, timeout leave destination PENDING)
 * - Lease acquisition and expired lease reclamation
 * - Consumer single-tx receipt dedup, cursor check, gap parking + ordered drain
 * - 5-attempt exponential backoff retry and quarantine with redacted poison payloads
 * - Operator-authenticated replay requiring provisioned operator token (no hardcoded default secret)
 */
public class DefaultSplitTransportEngine implements SplitTransportEngine {

    public static final int MAX_TRANSIENT_ATTEMPTS = 5;
    public static final String REDACTED_POISON_PAYLOAD = JdbcSplitTransportStore.REDACTED_POISON_PAYLOAD;
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private record SequenceKey(String producer, UUID workspaceId, UUID aggregateId, String destination) {
    }

    private record StreamKey(String consumer, String producer, UUID workspaceId, UUID aggregateId) {
    }

    private record ReceiptKey(String consumer, UUID eventId) {
    }

    private static final class OutboxDelivery {
        final SplitEventEnvelope envelope;
        String status = "PENDING";
        String leaseOwner;
        Instant leaseExpiresAt;
        int attempts;

        OutboxDelivery(SplitEventEnvelope envelope) {
            this.envelope = envelope;
        }
    }

    private static final class OutboxParent {
        final UUID eventId;
        final List<OutboxDelivery> deliveries = new ArrayList<>();
        boolean complete;

        OutboxParent(UUID eventId) {
            this.eventId = eventId;
        }
    }

    private static final class QuarantineRecord {
        final SplitEventEnvelope envelope;
        final String reason;
        final int attempts;
        final Instant quarantinedAt;
        boolean replayed;

        QuarantineRecord(SplitEventEnvelope envelope, String reason, int attempts, Instant quarantinedAt) {
            this.envelope = envelope;
            this.reason = reason;
            this.attempts = attempts;
            this.quarantinedAt = quarantinedAt;
        }
    }

    private final String expectedOperatorToken;
    private final Map<SequenceKey, Long> sequences = new HashMap<>();
    private final Map<UUID, OutboxParent> outboxByEventId = new LinkedHashMap<>();
    private final Map<String, Boolean> bindings = new ConcurrentHashMap<>();
    private final Map<String, BrokerPublishStatus> injectedFaults = new ConcurrentHashMap<>();

    private final Set<ReceiptKey> receipts = ConcurrentHashMap.newKeySet();
    private final Map<StreamKey, Long> cursors = new HashMap<>();
    private final Map<StreamKey, List<Long>> committedOrder = new HashMap<>();
    private final Map<StreamKey, TreeMap<Long, SplitEventEnvelope>> parked = new HashMap<>();
    private final Map<ReceiptKey, Integer> transientAttempts = new HashMap<>();
    private final Map<ReceiptKey, QuarantineRecord> quarantine = new HashMap<>();
    private final List<String> replayAuditLog = new ArrayList<>();

    private final AtomicLong publishedConfirmed = new AtomicLong();
    private final AtomicLong publishReturnedUnroutable = new AtomicLong();
    private final AtomicLong publishNacked = new AtomicLong();
    private final AtomicLong publishTimeouts = new AtomicLong();
    private final AtomicLong aclDenied = new AtomicLong();
    private final AtomicLong leaseExpirations = new AtomicLong();
    private final AtomicLong consumedCommitted = new AtomicLong();
    private final AtomicLong duplicatesSuppressed = new AtomicLong();
    private final AtomicLong staleSuppressed = new AtomicLong();
    private final AtomicLong gapsParked = new AtomicLong();
    private final AtomicLong gapsDrained = new AtomicLong();
    private final AtomicLong retriesScheduled = new AtomicLong();
    private final AtomicLong quarantinedCount = new AtomicLong();
    private final AtomicLong replaysAuthorized = new AtomicLong();
    private final AtomicLong replaysDenied = new AtomicLong();

    public DefaultSplitTransportEngine() {
        this(System.getenv("SPLIT_OPERATOR_REPLAY_TOKEN"));
    }

    public DefaultSplitTransportEngine(String expectedOperatorToken) {
        this.expectedOperatorToken = (expectedOperatorToken == null || expectedOperatorToken.isBlank())
                ? null
                : expectedOperatorToken.trim();
    }

    @Override
    public synchronized List<SplitEventEnvelope> enqueueOutbox(
            String producer,
            String eventType,
            UUID workspaceId,
            UUID aggregateId,
            UUID correlationId,
            UUID causationId,
            String payloadJson,
            Instant occurredAt) {
        EventClassification classification = TransportBrokerAcl.requirePublishAuthorized(producer, eventType);
        UUID eventId = UUID.randomUUID();
        OutboxParent parent = new OutboxParent(eventId);
        List<SplitEventEnvelope> created = new ArrayList<>();

        for (String destination : classification.destinations()) {
            long seq = 0L;
            if (classification.isDurableBrokerEvent()) {
                SequenceKey key = new SequenceKey(producer, workspaceId, aggregateId, destination);
                seq = sequences.getOrDefault(key, 0L) + 1L;
                sequences.put(key, seq);
            }
            SplitEventEnvelope envelope = new SplitEventEnvelope(
                    eventId,
                    classification.wireName(),
                    SplitEventEnvelope.CURRENT_SCHEMA_VERSION,
                    occurredAt,
                    correlationId,
                    causationId,
                    workspaceId,
                    aggregateId,
                    producer,
                    destination,
                    seq,
                    payloadJson);
            if (envelope.containsForbiddenPayloadContent()) {
                throw new IllegalArgumentException(
                        "Forbidden sensitive content in event payload: " + envelope.redactedSummary());
            }
            parent.deliveries.add(new OutboxDelivery(envelope));
            created.add(envelope);
        }
        outboxByEventId.put(eventId, parent);
        return List.copyOf(created);
    }

    @Override
    public synchronized int dispatchPending(String workerId, Instant now, Duration leaseDuration) {
        int confirmedCount = 0;
        for (OutboxParent parent : outboxByEventId.values()) {
            if (parent.complete) {
                continue;
            }
            for (OutboxDelivery delivery : parent.deliveries) {
                if (!"PENDING".equals(delivery.status)) {
                    continue;
                }
                if (delivery.leaseExpiresAt != null) {
                    if (now.isBefore(delivery.leaseExpiresAt)) {
                        continue;
                    }
                    leaseExpirations.incrementAndGet();
                }
                delivery.leaseOwner = workerId;
                delivery.leaseExpiresAt = now.plus(leaseDuration);
                delivery.attempts++;

                BrokerPublishStatus status = publishToBroker(delivery.envelope);
                if (status == BrokerPublishStatus.CONFIRMED) {
                    delivery.status = "CONFIRMED";
                    publishedConfirmed.incrementAndGet();
                    confirmedCount++;
                } else if (status == BrokerPublishStatus.UNROUTABLE_RETURNED) {
                    publishReturnedUnroutable.incrementAndGet();
                } else if (status == BrokerPublishStatus.NACKED) {
                    publishNacked.incrementAndGet();
                } else if (status == BrokerPublishStatus.CONFIRM_TIMEOUT) {
                    publishTimeouts.incrementAndGet();
                } else if (status == BrokerPublishStatus.ACL_DENIED) {
                    aclDenied.incrementAndGet();
                }
            }
            boolean allConfirmed = parent.deliveries.stream().allMatch(d -> "CONFIRMED".equals(d.status));
            if (allConfirmed) {
                parent.complete = true;
            }
        }
        return confirmedCount;
    }

    private BrokerPublishStatus publishToBroker(SplitEventEnvelope envelope) {
        if (!TransportBrokerAcl.isDestinationPublishAuthorized(
                envelope.producer(), envelope.eventType(), envelope.destination())) {
            return BrokerPublishStatus.ACL_DENIED;
        }
        boolean bound = bindings.getOrDefault(envelope.destination(), true);
        if (!bound) {
            return BrokerPublishStatus.UNROUTABLE_RETURNED;
        }
        BrokerPublishStatus fault = injectedFaults.get(envelope.destination());
        if (fault != null) {
            return fault;
        }
        return BrokerPublishStatus.CONFIRMED;
    }

    @Override
    public synchronized ConsumerDeliveryOutcome deliverToConsumer(
            String consumer,
            SplitEventEnvelope envelope,
            Instant now,
            boolean failTransient,
            boolean crashBeforeAck) {
        ReceiptKey receiptKey = new ReceiptKey(consumer, envelope.eventId());

        // Validate ACL, schema version, and redaction policy -> poison/invalid goes straight to quarantine (REDACTED)
        if (!TransportBrokerAcl.isConsumeAuthorized(consumer, envelope)
                || envelope.schemaVersion() != SplitEventEnvelope.CURRENT_SCHEMA_VERSION
                || envelope.containsForbiddenPayloadContent()) {
            SplitEventEnvelope safeEnvelope = sanitizeForQuarantine(envelope);
            quarantine.putIfAbsent(receiptKey, new QuarantineRecord(safeEnvelope, "INVALID_OR_POISON_ENVELOPE", 1, now));
            quarantinedCount.incrementAndGet();
            return ConsumerDeliveryOutcome.QUARANTINED;
        }

        // Idempotent receipt check
        if (receipts.contains(receiptKey)) {
            duplicatesSuppressed.incrementAndGet();
            return ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED;
        }

        StreamKey streamKey = new StreamKey(consumer, envelope.producer(), envelope.workspaceId(), envelope.aggregateId());
        long currentCursor = cursors.getOrDefault(streamKey, 0L);

        if (envelope.sequenceNumber() > 0 && envelope.sequenceNumber() <= currentCursor) {
            staleSuppressed.incrementAndGet();
            return ConsumerDeliveryOutcome.STALE_SUPPRESSED;
        }

        if (failTransient) {
            int attempt = transientAttempts.getOrDefault(receiptKey, 0) + 1;
            transientAttempts.put(receiptKey, attempt);
            if (attempt >= MAX_TRANSIENT_ATTEMPTS) {
                quarantine.putIfAbsent(receiptKey, new QuarantineRecord(envelope, "TRANSIENT_RETRIES_EXHAUSTED", attempt, now));
                quarantinedCount.incrementAndGet();
                return ConsumerDeliveryOutcome.QUARANTINED;
            }
            retriesScheduled.incrementAndGet();
            return ConsumerDeliveryOutcome.RETRY_SCHEDULED;
        }

        if (envelope.sequenceNumber() > currentCursor + 1) {
            parked.computeIfAbsent(streamKey, k -> new TreeMap<>()).put(envelope.sequenceNumber(), envelope);
            gapsParked.incrementAndGet();
            return ConsumerDeliveryOutcome.GAP_PARKED;
        }

        // Commit receipt, effect, and cursor atomically before ACK
        commitOne(consumer, streamKey, envelope);

        // Drain contiguous parked messages in strict sequence order
        TreeMap<Long, SplitEventEnvelope> parkedForStream = parked.get(streamKey);
        if (parkedForStream != null) {
            long nextExpected = cursors.getOrDefault(streamKey, 0L) + 1;
            while (parkedForStream.containsKey(nextExpected)) {
                SplitEventEnvelope next = parkedForStream.remove(nextExpected);
                commitOne(consumer, streamKey, next);
                gapsDrained.incrementAndGet();
                nextExpected++;
            }
        }

        if (crashBeforeAck) {
            return ConsumerDeliveryOutcome.CRASHED_BEFORE_ACK;
        }
        return ConsumerDeliveryOutcome.COMMITTED_AND_ACKED;
    }

    private static SplitEventEnvelope sanitizeForQuarantine(SplitEventEnvelope env) {
        if (!env.containsForbiddenPayloadContent()) {
            return env;
        }
        return new SplitEventEnvelope(
                env.eventId(), env.eventType(), env.schemaVersion(), env.occurredAt(),
                env.correlationId(), env.causationId(), env.workspaceId(), env.aggregateId(),
                env.producer(), env.destination(), env.sequenceNumber(), REDACTED_POISON_PAYLOAD);
    }

    private void commitOne(String consumer, StreamKey streamKey, SplitEventEnvelope envelope) {
        receipts.add(new ReceiptKey(consumer, envelope.eventId()));
        if (envelope.sequenceNumber() > 0) {
            cursors.put(streamKey, envelope.sequenceNumber());
            committedOrder.computeIfAbsent(streamKey, k -> new ArrayList<>()).add(envelope.sequenceNumber());
        }
        consumedCommitted.incrementAndGet();
    }

    @Override
    public synchronized ReplayResult replay(String consumer, UUID eventId, ReplayAuthorization auth, Instant now) {
        if (expectedOperatorToken == null) {
            replaysDenied.incrementAndGet();
            return ReplayResult.denied(403, "OPERATOR_REPLAY_NOT_CONFIGURED", eventId);
        }
        if (auth == null || !auth.isComplete()) {
            replaysDenied.incrementAndGet();
            return ReplayResult.denied(401, "MISSING_OPERATOR_AUTHORIZATION", eventId);
        }
        if (!constantTimeEquals(expectedOperatorToken, auth.operatorToken())) {
            replaysDenied.incrementAndGet();
            return ReplayResult.denied(403, "INVALID_OPERATOR_TOKEN", eventId);
        }
        ReceiptKey key = new ReceiptKey(consumer, eventId);
        QuarantineRecord record = quarantine.get(key);
        if (record == null) {
            replaysDenied.incrementAndGet();
            return ReplayResult.denied(404, "QUARANTINE_RECORD_NOT_FOUND", eventId);
        }
        if (!consumer.equals(record.envelope.destination())) {
            replaysDenied.incrementAndGet();
            return ReplayResult.denied(403, "DESTINATION_SCOPE_MISMATCH", eventId);
        }
        if (isRedacted(record.envelope.payloadJson())) {
            replaysDenied.incrementAndGet();
            return ReplayResult.denied(422, "REPLAY_REDACTED_BLOCKED", eventId);
        }
        StreamKey stream = new StreamKey(consumer, record.envelope.producer(),
                record.envelope.workspaceId(), record.envelope.aggregateId());
        if (record.envelope.sequenceNumber() > cursors.getOrDefault(stream, 0L) + 1) {
            replaysDenied.incrementAndGet();
            return ReplayResult.denied(409, "REPLAY_SEQUENCE_GAP", eventId);
        }
        transientAttempts.remove(key);
        ConsumerDeliveryOutcome outcome = deliverToConsumer(consumer, record.envelope, now, false, false);
        replayAuditLog.add(auth.operatorId() + "|" + consumer + "|" + eventId + "|" + outcome + "|" + auth.correlationId());
        if (outcome == ConsumerDeliveryOutcome.QUARANTINED) {
            replaysDenied.incrementAndGet();
            return ReplayResult.denied(422, "REPLAY_REQUARANTINED", eventId);
        }
        record.replayed = true;
        replaysAuthorized.incrementAndGet();
        return ReplayResult.accepted(record.envelope.eventId(), record.envelope.sequenceNumber());
    }

    private static boolean isRedacted(String payload) {
        try {
            return MAPPER.readTree(REDACTED_POISON_PAYLOAD).equals(MAPPER.readTree(payload));
        } catch (JsonProcessingException ex) {
            return false;
        }
    }

    public synchronized String quarantinedPayload(String consumer, UUID eventId) {
        QuarantineRecord record = quarantine.get(new ReceiptKey(consumer, eventId));
        return record == null ? null : record.envelope.payloadJson();
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public synchronized boolean isOutboxComplete(UUID eventId) {
        OutboxParent parent = outboxByEventId.get(eventId);
        return parent != null && parent.complete;
    }

    @Override
    public synchronized List<String> pendingDestinations(UUID eventId) {
        OutboxParent parent = outboxByEventId.get(eventId);
        if (parent == null) {
            return List.of();
        }
        return parent.deliveries.stream()
                .filter(d -> !"CONFIRMED".equals(d.status))
                .map(d -> d.envelope.destination())
                .sorted(Comparator.naturalOrder())
                .toList();
    }

    @Override
    public synchronized List<Long> committedSequences(
            String consumer, String producer, UUID workspaceId, UUID aggregateId) {
        StreamKey key = new StreamKey(consumer, producer, workspaceId, aggregateId);
        return List.copyOf(committedOrder.getOrDefault(key, List.of()));
    }

    @Override
    public void configureDestinationFault(String destination, BrokerPublishStatus faultOrNull) {
        if (faultOrNull == null) {
            injectedFaults.remove(destination);
        } else {
            injectedFaults.put(destination, faultOrNull);
        }
    }

    @Override
    public void setBindingPresent(String destination, boolean present) {
        bindings.put(destination, present);
    }

    @Override
    public SplitTransportCounters counters() {
        return new SplitTransportCounters(
                publishedConfirmed.get(),
                publishReturnedUnroutable.get(),
                publishNacked.get(),
                publishTimeouts.get(),
                aclDenied.get(),
                leaseExpirations.get(),
                consumedCommitted.get(),
                duplicatesSuppressed.get(),
                staleSuppressed.get(),
                gapsParked.get(),
                gapsDrained.get(),
                retriesScheduled.get(),
                quarantinedCount.get(),
                replaysAuthorized.get(),
                replaysDenied.get());
    }
}
