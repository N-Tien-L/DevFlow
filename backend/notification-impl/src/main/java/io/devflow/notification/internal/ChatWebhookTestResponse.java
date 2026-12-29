package io.devflow.notification.internal;

/**
 * The result of one admin Test send (T-063 Task 3.4, spec "Test message").
 *
 * <p>{@code outcome} is one of the worker's closed labels ({@code sent}, {@code retry}, {@code failed},
 * {@code breaker_open}, {@code cancelled}) or a transport decision code such as
 * {@code WEBHOOK_REDIRECT_BLOCKED}. It never carries the URL, the host, the path or an upstream body,
 * and {@code httpStatus} is {@code 0} when no HTTP response was received.
 *
 * @param success true only when the endpoint accepted the sample with a 2xx answer
 * @param outcome the attempt outcome label
 * @param httpStatus the upstream status, or {@code 0} when the call was refused or never completed
 * @param circuitBreakerState the destination's breaker state after the attempt
 */
public record ChatWebhookTestResponse(boolean success, String outcome, int httpStatus,
        String circuitBreakerState) {
}
