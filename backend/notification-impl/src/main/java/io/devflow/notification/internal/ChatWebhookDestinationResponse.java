package io.devflow.notification.internal;

import java.util.Map;
import java.util.UUID;

/**
 * The admin read/test projection of a destination (design D8, D11).
 *
 * <p>{@code maskedUrl} is the only URL-ish value a client ever receives; the raw URL and the
 * ciphertext never appear here. {@code circuitBreakerState} is {@code CLOSED} until Wave 3's
 * per-destination breaker registry plugs in through {@link ChatWebhookBreakerStateReader}, so the DTO
 * contract does not change when it does.
 */
public record ChatWebhookDestinationResponse(UUID id, String label, String platform, String maskedUrl,
        boolean enabled, java.util.List<String> events, String circuitBreakerState) {

    static ChatWebhookDestinationResponse of(ChatWebhookStore.Destination destination,
            ChatWebhookBreakerStateReader breaker) {
        return new ChatWebhookDestinationResponse(destination.id(), destination.label(),
                destination.platform().name(), destination.maskedUrl(), destination.enabled(),
                destination.events().stream().map(Enum::name).toList(),
                breaker == null ? ChatWebhookBreakerStateReader.CLOSED : breaker.state(destination.id()));
    }

    /** Create/update request body; unknown JSON fields are rejected (input hardening, traps C3/C4). */
    public record UpsertRequest(String label, String platform, String url,
            @jakarta.validation.constraints.Size(max = 4) java.util.List<String> events, Boolean enabled) {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void rejectUnknownField(String key, Object value) {
            throw new IllegalArgumentException("Unexpected chat webhook field");
        }
    }
}
