package io.devflow.split.contract.transport;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Design §4 canonical event envelope for durable cross-service messaging.
 *
 * <p>Excludes secrets, raw logs, full prompts, signatures, callback queries, and unrelated PII.
 */
public record SplitEventEnvelope(
        UUID eventId,
        String eventType,
        int schemaVersion,
        Instant occurredAt,
        UUID correlationId,
        UUID causationId,
        UUID workspaceId,
        UUID aggregateId,
        String producer,
        String destination,
        long sequenceNumber,
        String payloadJson) {

    public static final int CURRENT_SCHEMA_VERSION = 1;

    private static final List<String> FORBIDDEN_PAYLOAD_MARKERS = List.of(
            "\"password\"",
            "\"passwordhash\"",
            "\"secret\"",
            "\"webhooksecret\"",
            "\"accesstoken\"",
            "\"refreshtoken\"",
            "\"authorization\"",
            "\"rawlog\"",
            "\"rawprompt\"",
            "\"signature\"",
            "\"callbackquery\"",
            "\"dfp_");

    public SplitEventEnvelope {
        if (eventId == null) {
            throw new IllegalArgumentException("eventId is required");
        }
        if (eventType == null || eventType.isBlank()) {
            throw new IllegalArgumentException("eventType is required");
        }
        if (schemaVersion < 1) {
            throw new IllegalArgumentException("schemaVersion must be >= 1");
        }
        if (occurredAt == null) {
            throw new IllegalArgumentException("occurredAt is required");
        }
        if (correlationId == null) {
            throw new IllegalArgumentException("correlationId is required");
        }
        if (causationId == null) {
            throw new IllegalArgumentException("causationId is required");
        }
        if (workspaceId == null) {
            throw new IllegalArgumentException("workspaceId is required");
        }
        if (aggregateId == null) {
            throw new IllegalArgumentException("aggregateId is required");
        }
        if (producer == null || producer.isBlank()) {
            throw new IllegalArgumentException("producer is required");
        }
        if (destination == null || destination.isBlank()) {
            throw new IllegalArgumentException("destination is required");
        }
        if (sequenceNumber < 0) {
            throw new IllegalArgumentException("sequenceNumber must be >= 0");
        }
        if (payloadJson == null || payloadJson.isBlank()) {
            throw new IllegalArgumentException("payloadJson is required");
        }
    }

    public boolean containsForbiddenPayloadContent() {
        String lower = payloadJson.toLowerCase(Locale.ROOT);
        for (String marker : FORBIDDEN_PAYLOAD_MARKERS) {
            if (lower.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Structured-log safe summary: never includes payloadJson or any sensitive content.
     */
    public String redactedSummary() {
        return "SplitEventEnvelope[eventId=" + eventId
                + ", type=" + eventType
                + ", v=" + schemaVersion
                + ", workspace=" + workspaceId
                + ", aggregate=" + aggregateId
                + ", producer=" + producer
                + ", destination=" + destination
                + ", seq=" + sequenceNumber
                + ", correlationId=" + correlationId
                + ", payloadBytes=" + payloadJson.length()
                + ", payload=[REDACTED]]";
    }
}
