package io.devflow.split.contract.transport;

import java.util.UUID;

/**
 * Result of an operator replay request (design.md §4.5).
 */
public record ReplayResult(
        boolean authorized,
        boolean replayed,
        int httpStatus,
        String reason,
        UUID eventId,
        long preservedSequence) {

    public static ReplayResult denied(int httpStatus, String reason, UUID eventId) {
        return new ReplayResult(false, false, httpStatus, reason, eventId, -1);
    }

    public static ReplayResult accepted(UUID eventId, long preservedSequence) {
        return new ReplayResult(true, true, 200, "REPLAYED", eventId, preservedSequence);
    }
}
