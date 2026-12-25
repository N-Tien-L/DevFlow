package io.devflow.gitci.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Secret-free diagnosis of a GitHub repository webhook.
 *
 * <p>DevFlow holds no GitHub permission to trigger a delivery, so this reports what the server can prove itself: its
 * own configuration, a sign-and-verify round trip with the stored secret, and the latest delivery GitHub made.
 *
 * @param healthy            true only for {@link Result#READY}
 * @param lastDeliveryEvent  GitHub event name of the latest verified delivery, null when there is none
 * @param lastDeliveryFailed whether that delivery failed, null when there is none
 */
public record GitHubRepositoryConnectionCheckResponse(
        UUID repositoryId,
        Result result,
        boolean healthy,
        Instant lastDeliveryAt,
        String lastDeliveryEvent,
        Boolean lastDeliveryFailed,
        long recentFailureCount,
        Instant checkedAt) {

    /** The first problem found, in the order an OWNER has to fix them. */
    public enum Result {
        RECEIVER_DISABLED,
        CALLBACK_URL_MISSING,
        SECRET_UNREADABLE,
        WAITING_FOR_PING,
        LAST_DELIVERY_FAILED,
        READY
    }
}
