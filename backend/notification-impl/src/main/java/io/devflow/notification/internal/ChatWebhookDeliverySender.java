package io.devflow.notification.internal;

import io.devflow.notification.internal.ChatWebhookDeliveryStore.Claim;
import io.devflow.notification.internal.ChatWebhookDeliveryStore.Destination;
import java.net.URI;
import java.time.Duration;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Bridges one claimed delivery to the pinned transport (T-063 Tasks 3.4/4.1/4.2, design D6/D8).
 *
 * <p>The class decides nothing about scheduling: it either sends one payload through the destination's
 * circuit breaker and reports the {@link Kind}, or it reports why no call was attempted (missing
 * encryption key, disabled or deleted destination). It performs <strong>no</strong> database work, and
 * the caller guarantees it is not invoked inside a transaction.
 *
 * <p>C9: neither the class nor its {@link Kind} carries a URL, a host, a path or an upstream body; the
 * decrypted URL only ever reaches {@link ChatWebhookHttpClient#post}.
 */
@Component
class ChatWebhookDeliverySender {
    /** The delivery decision for one attempt; {@code SENT} is the only success. */
    enum Kind {
        SENT,
        TRANSIENT,
        PERMANENT,
        BREAKER_OPEN,
        DESTINATION_DISABLED,
        DESTINATION_GONE,
        KEY_UNAVAILABLE,
        /** Split Notification only: Auth or Board could not say whether the message may still be sent. */
        OWNER_UNAVAILABLE
    }

    /** One attempt's result, carrying the transport outcome when a call actually happened. */
    record Result(Kind kind, ChatWebhookHttpClient.Outcome outcome, Duration elapsed) {
    }

    private final ChatWebhookCipher cipher;
    private final ChatWebhookHttpClient client;
    private final ChatWebhookCircuitBreakerRegistry breakers;
    private final ChatWebhookDeliveryStore store;

    ChatWebhookDeliverySender(ChatWebhookCipher cipher, ChatWebhookHttpClient client,
            ChatWebhookCircuitBreakerRegistry breakers, ChatWebhookDeliveryStore store) {
        this.cipher = cipher;
        this.client = client;
        this.breakers = breakers;
        this.store = store;
    }

    /**
     * Sends one claimed payload. Runs outside any transaction: the destination load, the decryption and
     * the HTTP call all happen on the worker's bounded platform thread.
     */
    Result deliver(Claim job) {
        Destination destination;
        try {
            destination = store.destination(job.destinationId()).orElse(null);
        } catch (RuntimeException exception) {
            // A deleted destination and a database hiccup both leave the work queued for a later attempt.
            return new Result(Kind.TRANSIENT, null, Duration.ZERO);
        }
        return deliver(job, destination);
    }

    /** Test seam: the same decision path with an already loaded destination. */
    Result deliver(Claim job, Destination destination) {
        if (destination == null) {
            return new Result(Kind.DESTINATION_GONE, null, Duration.ZERO);
        }
        if (!destination.enabled()) {
            return new Result(Kind.DESTINATION_DISABLED, null, Duration.ZERO);
        }
        if (!cipher.available()) {
            // Design D5: with no valid key nothing is decrypted or sent. Leave the work queued.
            return new Result(Kind.KEY_UNAVAILABLE, null, Duration.ZERO);
        }
        String url;
        try {
            url = cipher.decrypt(destination.workspaceId(), destination.id(), destination.ciphertext());
        } catch (RuntimeException exception) {
            // Unreadable ciphertext cannot be repaired by retrying: fail this delivery closed.
            return new Result(Kind.PERMANENT, null, Duration.ZERO);
        }
        URI target;
        try {
            target = URI.create(url);
        } catch (RuntimeException exception) {
            return new Result(Kind.PERMANENT, null, Duration.ZERO);
        }
        long started = System.nanoTime();
        var attempt = breakers.execute(destination.id(), () -> client.post(destination.platform(), target,
                job.payload(), System.nanoTime() + ChatWebhookHttpClient.RESPONSE_TIMEOUT.toNanos()));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - started);
        if (!attempt.permitted()) {
            return new Result(Kind.BREAKER_OPEN, null, elapsed);
        }
        return new Result(kind(attempt.outcome()), attempt.outcome(), elapsed);
    }

    /** Sends one sample message for the admin Test button (Task 3.4) through the same breaker. */
    Result test(Destination destination, String payload) {
        if (destination == null) {
            return new Result(Kind.DESTINATION_GONE, null, Duration.ZERO);
        }
        if (!cipher.available()) {
            return new Result(Kind.KEY_UNAVAILABLE, null, Duration.ZERO);
        }
        String url;
        try {
            url = cipher.decrypt(destination.workspaceId(), destination.id(), destination.ciphertext());
        } catch (RuntimeException exception) {
            return new Result(Kind.PERMANENT, null, Duration.ZERO);
        }
        URI target;
        try {
            target = URI.create(url);
        } catch (RuntimeException exception) {
            return new Result(Kind.PERMANENT, null, Duration.ZERO);
        }
        long started = System.nanoTime();
        var attempt = breakers.execute(destination.id(), () -> client.post(destination.platform(), target,
                payload, System.nanoTime() + testLimit().toNanos()));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - started);
        if (!attempt.permitted()) {
            return new Result(Kind.BREAKER_OPEN, null, elapsed);
        }
        return new Result(kind(attempt.outcome()), attempt.outcome(), elapsed);
    }

    /** The longest that a test message may take, because somebody waits for the answer. */
    Duration testLimit() {
        return ChatWebhookHttpClient.RESPONSE_TIMEOUT;
    }

    /** Classifies one transport outcome into the worker's closed decision set. */
    static Kind kind(ChatWebhookHttpClient.Outcome outcome) {
        if (outcome == null) {
            return Kind.TRANSIENT;
        }
        if (ChatWebhookHttpClient.SENT.equals(outcome.outcome())) {
            return Kind.SENT;
        }
        if (outcome.permanent()) {
            // Permanent 4xx, a redirect (WEBHOOK_REDIRECT_BLOCKED) and a blocked target never retry.
            return Kind.PERMANENT;
        }
        return Kind.TRANSIENT;
    }

    /** The human-readable outcome stored on the delivery row; never carries upstream text. */
    static String outcome(Kind kind) {
        return switch (kind) {
            case SENT -> "sent";
            case TRANSIENT -> "retry";
            case PERMANENT -> "failed";
            case BREAKER_OPEN -> "breaker_open";
            case DESTINATION_DISABLED, DESTINATION_GONE -> "cancelled";
            case KEY_UNAVAILABLE, OWNER_UNAVAILABLE -> "retry";
        };
    }

    /** Evicts the destination's breaker (delete/disable). Callers own the transaction boundary. */
    void evict(UUID destinationId) {
        breakers.evict(destinationId);
    }
}
