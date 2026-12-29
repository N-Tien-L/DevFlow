package io.devflow.notification.internal;

import java.util.UUID;

/**
 * Reads a destination's circuit-breaker state for the admin projections (T-063 Task 3.1 seam).
 *
 * <p>Wave 3 ({@code ChatWebhookDeliveryWorker}/{@code ChatWebhookBreakerRegistry}) plugs the real
 * per-destination registry in as a bean; until then {@link #NONE} keeps the DTO contract stable and
 * every destination reports {@code CLOSED}.
 */
@FunctionalInterface
interface ChatWebhookBreakerStateReader {
    String CLOSED = "CLOSED";

    /** Reports the breaker state of one destination; never null. */
    String state(UUID destinationId);

    /** The neutral reader used before the breaker registry exists. */
    ChatWebhookBreakerStateReader NONE = destinationId -> CLOSED;
}
