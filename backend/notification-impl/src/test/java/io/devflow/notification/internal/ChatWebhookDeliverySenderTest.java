package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.notification.internal.ChatWebhookDeliverySender.Kind;
import io.devflow.notification.internal.ChatWebhookDeliveryStore.Claim;
import io.devflow.notification.internal.ChatWebhookDeliveryStore.Destination;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * T-063 Tasks 4.1/4.2: the decision that turns one claimed row into an attempt.
 *
 * <p>The sender is the only place that decrypts and calls out, so these cases pin the rules that keep a
 * durable queue honest: a disabled or deleted destination cancels with zero upstream calls, a missing
 * key sends nothing, permanent 4xx/redirects never retry, and 408/429/5xx do.
 */
class ChatWebhookDeliverySenderTest {
    private static final UUID DESTINATION = UUID.fromString("ac630000-0000-4000-8000-000000000001");
    private static final UUID WORKSPACE = UUID.fromString("ac630000-0000-4000-8000-000000000002");
    private static final UUID EVENT = UUID.fromString("ac630000-0000-4000-8000-000000000003");
    private static final UUID JOB = UUID.fromString("ac630000-0000-4000-8000-000000000004");
    private static final UUID TOKEN = UUID.fromString("ac630000-0000-4000-8000-000000000005");
    private static final UUID CORRELATION = UUID.fromString("ac630000-0000-4000-8000-000000000006");
    private static final String URL = "https://hooks.slack.com/services/workspace-fixture/channel-fixture/"
            + "fixture-webhook-path-token-8KQ2ZP";

    private final ChatWebhookCipher cipher = mock(ChatWebhookCipher.class);
    private final ChatWebhookHttpClient client = mock(ChatWebhookHttpClient.class);
    private final ChatWebhookDeliveryStore store = mock(ChatWebhookDeliveryStore.class);
    private final ChatWebhookCircuitBreakerRegistry breakers =
            new ChatWebhookCircuitBreakerRegistry(new SimpleMeterRegistry());
    private final ChatWebhookDeliverySender sender = new ChatWebhookDeliverySender(cipher, client, breakers, store);

    private final Claim claim = new Claim(JOB, TOKEN, DESTINATION, WORKSPACE, ChatWebhookPlatform.SLACK,
            "ci.task_failed", EVENT, CORRELATION, 1, Instant.parse("2026-12-15T10:02:00Z"), "{}");
    private final Destination enabled = new Destination(DESTINATION, WORKSPACE, ChatWebhookPlatform.SLACK,
            "v1:1:fixture", 1, true);

    @BeforeEach
    void setUp() {
        when(cipher.available()).thenReturn(true);
        when(cipher.decrypt(any(), any(), any())).thenReturn(URL);
        when(store.destination(DESTINATION)).thenReturn(Optional.of(enabled));
    }

    private static ChatWebhookHttpClient.Outcome outcome(int status, String label) {
        return new ChatWebhookHttpClient.Outcome(status, label, false, null);
    }

    @Test
    void anAcceptedPostIsSentAndCarriesTheClaimedPayload() {
        when(client.post(eq(ChatWebhookPlatform.SLACK), any(), eq("{}"), anyLong()))
                .thenReturn(outcome(200, ChatWebhookHttpClient.SENT));

        var result = sender.deliver(claim);

        assertThat(result.kind()).isEqualTo(Kind.SENT);
        assertThat(result.outcome().status()).isEqualTo(200);
        verify(client).post(eq(ChatWebhookPlatform.SLACK), any(), eq("{}"), anyLong());
    }

    @Test
    void aDisabledDestinationCancelsWithNoDecryptionAndNoCall() {
        var result = sender.deliver(claim, new Destination(DESTINATION, WORKSPACE, ChatWebhookPlatform.SLACK,
                "v1:1:fixture", 1, false));

        assertThat(result.kind()).isEqualTo(Kind.DESTINATION_DISABLED);
        verify(cipher, never()).decrypt(any(), any(), any());
        verify(client, never()).post(any(), any(), any(), anyLong());
    }

    @Test
    void aDeletedDestinationCancelsWithNoUpstreamCall() {
        when(store.destination(DESTINATION)).thenReturn(Optional.empty());

        var result = sender.deliver(claim);

        assertThat(result.kind()).isEqualTo(Kind.DESTINATION_GONE);
        verify(client, never()).post(any(), any(), any(), anyLong());
    }

    @Test
    void anUnavailableKeySendsNothingAndLeavesTheWorkPending() {
        when(cipher.available()).thenReturn(false);

        var result = sender.deliver(claim);

        assertThat(result.kind()).isEqualTo(Kind.KEY_UNAVAILABLE);
        verify(cipher, never()).decrypt(any(), any(), any());
        verify(client, never()).post(any(), any(), any(), anyLong());
    }

    @Test
    void unreadableCiphertextIsPermanentRatherThanAnEndlessRetry() {
        when(cipher.decrypt(any(), any(), any())).thenThrow(new ChatWebhookException(400,
                ChatWebhookException.SECRET_UNREADABLE, "Webhook URL decryption failed."));

        var result = sender.deliver(claim);

        assertThat(result.kind()).isEqualTo(Kind.PERMANENT);
        verify(client, never()).post(any(), any(), any(), anyLong());
    }

    @Test
    void aTransientStatusIsRetryable() {
        when(client.post(any(), any(), any(), anyLong()))
                .thenReturn(outcome(503, ChatWebhookHttpClient.UPSTREAM_FAILED));

        assertThat(sender.deliver(claim).kind()).isEqualTo(Kind.TRANSIENT);
    }

    @Test
    void aRateLimitIsRetryable() {
        when(client.post(any(), any(), any(), anyLong()))
                .thenReturn(outcome(429, ChatWebhookHttpClient.UPSTREAM_FAILED));

        assertThat(sender.deliver(claim).kind()).isEqualTo(Kind.TRANSIENT);
    }

    @Test
    void aPermanentClientErrorNeverRetries() {
        when(client.post(any(), any(), any(), anyLong()))
                .thenReturn(outcome(404, ChatWebhookHttpClient.REJECTED));

        assertThat(sender.deliver(claim).kind()).isEqualTo(Kind.PERMANENT);
    }

    @Test
    void aBlockedRedirectIsPermanent() {
        when(client.post(any(), any(), any(), anyLong()))
                .thenReturn(new ChatWebhookHttpClient.Outcome(302, ChatWebhookHttpClient.REDIRECT_BLOCKED, true, null));

        assertThat(sender.deliver(claim).kind()).isEqualTo(Kind.PERMANENT);
    }

    @Test
    void anOpenBreakerRefusesTheCallBeforeItReachesTheTransport() {
        for (int attempt = 0; attempt < 3; attempt++) {
            when(client.post(any(), any(), any(), anyLong()))
                    .thenReturn(outcome(503, ChatWebhookHttpClient.UPSTREAM_FAILED));
            sender.deliver(claim);
        }
        assertThat(breakers.state(DESTINATION)).isEqualTo("OPEN");

        var refused = sender.deliver(claim);

        assertThat(refused.kind()).isEqualTo(Kind.BREAKER_OPEN);
        // Three calls reached the transport; the fourth was refused by the breaker.
        verify(client, org.mockito.Mockito.times(3)).post(any(), any(), any(), anyLong());
    }

    @Test
    void aPermanentRejectionDoesNotTripTheBreaker() {
        when(client.post(any(), any(), any(), anyLong()))
                .thenReturn(outcome(410, ChatWebhookHttpClient.REJECTED));
        for (int attempt = 0; attempt < 5; attempt++) {
            sender.deliver(claim);
        }

        assertThat(breakers.state(DESTINATION)).isEqualTo(ChatWebhookBreakerStateReader.CLOSED);
    }

    @Test
    void theTestSendUsesTheStoredEnabledOrDisabledDestinationAndTheSameBreaker() {
        when(client.post(any(), any(), eq("{\"text\":\"test\"}"), anyLong()))
                .thenReturn(outcome(200, ChatWebhookHttpClient.SENT));

        var result = sender.test(new Destination(DESTINATION, WORKSPACE, ChatWebhookPlatform.SLACK, "v1:1:fixture",
                1, false), "{\"text\":\"test\"}");

        assertThat(result.kind()).isEqualTo(Kind.SENT);
        verify(client).post(eq(ChatWebhookPlatform.SLACK), any(), eq("{\"text\":\"test\"}"), anyLong());
    }

    @Test
    void theTestSendFailsClosedWithoutAKey() {
        when(cipher.available()).thenReturn(false);

        assertThat(sender.test(enabled, "{}").kind()).isEqualTo(Kind.KEY_UNAVAILABLE);
        verify(client, never()).post(any(), any(), any(), anyLong());
    }

    @Test
    void outcomesAreTheWorkersClosedLabels() {
        assertThat(ChatWebhookDeliverySender.outcome(Kind.SENT)).isEqualTo("sent");
        assertThat(ChatWebhookDeliverySender.outcome(Kind.TRANSIENT)).isEqualTo("retry");
        assertThat(ChatWebhookDeliverySender.outcome(Kind.PERMANENT)).isEqualTo("failed");
        assertThat(ChatWebhookDeliverySender.outcome(Kind.BREAKER_OPEN)).isEqualTo("breaker_open");
        assertThat(ChatWebhookDeliverySender.outcome(Kind.DESTINATION_DISABLED)).isEqualTo("cancelled");
        assertThat(ChatWebhookDeliverySender.outcome(Kind.DESTINATION_GONE)).isEqualTo("cancelled");
    }

    @Test
    void theSenderNeverFormatsTheUrlIntoItsOwnState() {
        assertThat(claim.toString()).doesNotContain("hooks.slack.com").doesNotContain("8KQ2ZP");
        assertThat(enabled.toString()).doesNotContain("v1:1:fixture");
    }
}
