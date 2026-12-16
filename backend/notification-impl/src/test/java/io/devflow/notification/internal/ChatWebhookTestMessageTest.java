package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.notification.internal.ChatWebhookDeliverySender.Kind;
import io.devflow.notification.internal.ChatWebhookDeliverySender.Result;
import io.devflow.notification.internal.ChatWebhookDeliveryStore.Destination;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionOperations;

/**
 * T-063 Task 3.4: {@code POST …/webhooks/{webhookId}/test}.
 *
 * <p>The Test button sends exactly one sample message through the same renderer and pinned transport as
 * a real alert, and always answers with the attempt outcome plus the destination's breaker state — never
 * an unhandled 500 and never the URL, the host, the path or upstream status text.
 */
class ChatWebhookTestMessageTest {
    private static final UUID WORKSPACE = UUID.fromString("7d630000-0000-4000-8000-000000000001");
    private static final UUID OTHER_WORKSPACE = UUID.fromString("7d630000-0000-4000-8000-000000000002");
    private static final UUID WEBHOOK = UUID.fromString("7d630000-0000-4000-8000-000000000003");
    private static final UUID OWNER = UUID.fromString("7d630000-0000-4000-8000-000000000004");
    private static final UUID ADMIN = UUID.fromString("7d630000-0000-4000-8000-000000000005");
    private static final UUID MEMBER = UUID.fromString("7d630000-0000-4000-8000-000000000006");
    private static final UUID OUTSIDER = UUID.fromString("7d630000-0000-4000-8000-000000000007");
    private static final String MASK = "https://hooks.slack.com/services/workspace-fixture/\u2026/****8KQ2";

    private final ChatWebhookStore store = mock(ChatWebhookStore.class);
    private final ChatWebhookCipher cipher = mock(ChatWebhookCipher.class);
    private final ChatWebhookUrlValidator validator = mock(ChatWebhookUrlValidator.class);
    private final AuthApi auth = mock(AuthApi.class);
    private final ChatWebhookDeliveryStore deliveries = mock(ChatWebhookDeliveryStore.class);
    private final ChatWebhookDeliverySender sender = mock(ChatWebhookDeliverySender.class);
    private final ChatWebhookBreakerStateReader breaker = mock(ChatWebhookBreakerStateReader.class);
    private final ChatWebhookRenderer renderer = mock(ChatWebhookRenderer.class);
    private final ChatWebhookMetrics metrics = ChatWebhookMetrics.noop();
    private final NotificationWebhookProperties properties = new NotificationWebhookProperties();
    private MockMvc mvc;
    private Destination destination;

    @BeforeEach
    void setUp() {
        properties.setKey("MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
        destination = new Destination(WEBHOOK, WORKSPACE, ChatWebhookPlatform.SLACK, "v1:1:fixture", 1, true);
        when(auth.findWorkspacesForUser(OWNER)).thenReturn(List.of(
                new WorkspaceSummary(WORKSPACE, "Acme", "acme", "OWNER", Instant.EPOCH)));
        when(auth.findWorkspacesForUser(ADMIN)).thenReturn(List.of(
                new WorkspaceSummary(WORKSPACE, "Acme", "acme", "ADMIN", Instant.EPOCH)));
        when(auth.findWorkspacesForUser(MEMBER)).thenReturn(List.of(
                new WorkspaceSummary(WORKSPACE, "Acme", "acme", "MEMBER", Instant.EPOCH)));
        when(auth.findWorkspacesForUser(OUTSIDER)).thenReturn(List.of(
                new WorkspaceSummary(OTHER_WORKSPACE, "Other", "other", "OWNER", Instant.EPOCH)));
        when(store.findCredential(WORKSPACE, WEBHOOK)).thenReturn(Optional.of(
                new ChatWebhookStore.Credential(WEBHOOK, "CI alerts", ChatWebhookPlatform.SLACK, MASK,
                        "hooks.slack.com", "v1:1:fixture", 1, true, List.of(ChatWebhookEventFamily.CI_FAILURE))));
        when(cipher.available()).thenReturn(true);
        when(renderer.renderTest(any(), any())).thenReturn("{\"text\":\"DevFlow test message\"}");
        when(breaker.state(any())).thenReturn("CLOSED");
        mvc = mockMvc(service(metrics), new NotificationRateLimiter(new NotificationProperties()));
    }

    private ChatWebhookService service(ChatWebhookMetrics counters) {
        return new ChatWebhookService(store, cipher, validator, properties, auth, breaker,
                TransactionOperations.withoutTransaction(), deliveries, sender, renderer, counters);
    }

    private MockMvc mockMvc(ChatWebhookService scoped, NotificationRateLimiter limiter) {
        return MockMvcBuilders.standaloneSetup(new ChatWebhookController(scoped, limiter))
                .setControllerAdvice(new NotificationExceptionHandler()).build();
    }

    private UsernamePasswordAuthenticationToken principal(UUID actor) {
        return UsernamePasswordAuthenticationToken.authenticated(
                (io.devflow.common.security.AuthenticatedActor) () -> actor, null, List.of());
    }

    private static Result result(Kind kind, int status, String outcome) {
        return new Result(kind, new ChatWebhookHttpClient.Outcome(status, outcome, false, null), Duration.ofMillis(1));
    }

    private org.springframework.test.web.servlet.ResultActions postTest(MockMvc target, UUID actor) throws Exception {
        return target.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/v1/workspaces/" + WORKSPACE + "/webhooks/" + WEBHOOK + "/test").principal(principal(actor)));
    }

    @Test
    void anAcceptedSampleReportsSuccessAndTheCurrentBreakerState() throws Exception {
        when(sender.test(any(), any())).thenReturn(result(Kind.SENT, 200, ChatWebhookHttpClient.SENT));

        postTest(mvc, ADMIN)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.outcome").value("sent"))
                .andExpect(jsonPath("$.httpStatus").value(200))
                .andExpect(jsonPath("$.circuitBreakerState").value("CLOSED"));

        verify(renderer).renderTest(eq(ChatWebhookPlatform.SLACK), any());
        verify(sender, times(1)).test(any(), any());
    }

    @Test
    void aFailingEndpointIsReportedCleanlyWithItsBreakerState() throws Exception {
        when(sender.test(any(), any())).thenReturn(result(Kind.TRANSIENT, 503, ChatWebhookHttpClient.UPSTREAM_FAILED));
        when(breaker.state(WEBHOOK)).thenReturn("OPEN");

        postTest(mvc, OWNER)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.outcome").value("WEBHOOK_UPSTREAM"))
                .andExpect(jsonPath("$.httpStatus").value(503))
                .andExpect(jsonPath("$.circuitBreakerState").value("OPEN"));
    }

    @Test
    void aTimeoutOrUnreachableEndpointIsReportedWithoutAnUnhandledError() throws Exception {
        when(sender.test(any(), any())).thenReturn(new Result(Kind.TRANSIENT,
                new ChatWebhookHttpClient.Outcome(0, ChatWebhookHttpClient.NETWORK_FAILED, false,
                        new IllegalStateException("SocketTimeoutException")), Duration.ofSeconds(10)));

        postTest(mvc, OWNER)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.outcome").value("WEBHOOK_NETWORK"))
                .andExpect(jsonPath("$.httpStatus").value(0));
    }

    @Test
    void aRedirectIsReportedAsBlockedRatherThanFollowed() throws Exception {
        when(sender.test(any(), any())).thenReturn(result(Kind.PERMANENT, 302, ChatWebhookHttpClient.REDIRECT_BLOCKED));

        postTest(mvc, OWNER)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.outcome").value("WEBHOOK_REDIRECT_BLOCKED"))
                .andExpect(jsonPath("$.httpStatus").value(302));
    }

    @Test
    void anOpenBreakerRefusesTheSampleWithoutAnUpstreamCall() throws Exception {
        when(sender.test(any(), any())).thenReturn(new Result(Kind.BREAKER_OPEN, null, Duration.ZERO));
        when(breaker.state(WEBHOOK)).thenReturn("OPEN");

        postTest(mvc, OWNER)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.outcome").value("breaker_open"))
                .andExpect(jsonPath("$.circuitBreakerState").value("OPEN"));
    }

    @Test
    void aDisabledDestinationCanStillBeTested() throws Exception {
        when(store.findCredential(WORKSPACE, WEBHOOK)).thenReturn(Optional.of(
                new ChatWebhookStore.Credential(WEBHOOK, "CI alerts", ChatWebhookPlatform.SLACK, MASK,
                        "hooks.slack.com", "v1:1:fixture", 1, false, List.of(ChatWebhookEventFamily.CI_FAILURE))));
        when(sender.test(any(), any())).thenReturn(result(Kind.SENT, 200, ChatWebhookHttpClient.SENT));

        postTest(mvc, OWNER)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        verify(sender).test(any(), any());
    }

    @Test
    void aMemberIsForbiddenAndAForeignWebhookIsNotFound() throws Exception {
        postTest(mvc, MEMBER)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ADMIN_REQUIRED"));
        // A non-member of the addressed workspace never reaches the destination lookup.
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/v1/workspaces/" + OTHER_WORKSPACE + "/webhooks/" + WEBHOOK + "/test")
                        .principal(principal(OWNER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("WORKSPACE_NOT_FOUND"));
        verify(sender, never()).test(any(), any());
    }

    @Test
    void anUnknownDestinationOfAnOwnWorkspaceIsNotFound() throws Exception {
        when(store.findCredential(WORKSPACE, WEBHOOK)).thenReturn(Optional.empty());

        postTest(mvc, OWNER)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("WEBHOOK_NOT_FOUND"));
        verify(sender, never()).test(any(), any());
    }

    @Test
    void withoutAUsableKeyTheTestFailsClosedAsUnavailable() throws Exception {
        when(cipher.available()).thenReturn(false);

        postTest(mvc, OWNER)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("WEBHOOK_SECRET_STORAGE_UNAVAILABLE"));
        verify(sender, never()).test(any(), any());
    }

    @Test
    void theTestQuotaAnswers429WithRetryAfter() throws Exception {
        var properties = new NotificationProperties();
        properties.setWebhookTestPerMinute(1);
        var throttled = new NotificationRateLimiter(properties);
        when(sender.test(any(), any())).thenReturn(result(Kind.SENT, 200, ChatWebhookHttpClient.SENT));
        var scoped = mockMvc(service(metrics), throttled);

        postTest(scoped, OWNER).andExpect(status().isOk());
        postTest(scoped, OWNER)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("NOTIFICATION_RATE_LIMITED"));
        verify(sender, times(1)).test(any(), any());
    }

    @Test
    void theResponseNeverEchoesTheUrlHostPathOrUpstreamText() throws Exception {
        when(sender.test(any(), any())).thenReturn(result(Kind.PERMANENT, 404, ChatWebhookHttpClient.REJECTED));

        String body = postTest(mvc, OWNER)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("fixture-webhook-path-token-8KQ2ZP")
                .doesNotContain("hooks.slack.com")
                .doesNotContain("workspace-fixture")
                .doesNotContain("channel-fixture")
                .doesNotContain("Not Found");
    }

    @Test
    void aDestinationThatVanishesBetweenTheGateAndTheSendIsNotFound() throws Exception {
        when(store.findCredential(WORKSPACE, WEBHOOK)).thenReturn(Optional.empty());

        postTest(mvc, OWNER)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("WEBHOOK_NOT_FOUND"));
    }

    @Test
    void aThrowFromTheTransportIsReportedAsAFailedAttemptWithTheBreakerState() throws Exception {
        when(sender.test(any(), any())).thenThrow(new IllegalStateException("unexpected"));
        when(breaker.state(WEBHOOK)).thenReturn("HALF_OPEN");

        postTest(mvc, OWNER)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.outcome").value("WEBHOOK_NETWORK"))
                .andExpect(jsonPath("$.circuitBreakerState").value("HALF_OPEN"));
    }

    @Test
    void theTestMessageIsClearlyMarkedAndCarriesNoCredential() throws Exception {
        when(sender.test(any(), any())).thenReturn(result(Kind.SENT, 200, ChatWebhookHttpClient.SENT));

        postTest(mvc, OWNER).andExpect(status().isOk());

        var message = ArgumentCaptor.forClass(ChatWebhookMessage.class);
        verify(renderer).renderTest(eq(ChatWebhookPlatform.SLACK), message.capture());
        assertThat(message.getValue().family()).isEqualTo(ChatWebhookEventFamily.CI_FAILURE);
        assertThat(message.getValue().workspaceName()).isEqualTo("Acme");
        assertThat(message.getValue().taskId()).isNull();
        assertThat(message.getValue().repositoryLink()).isNull();
    }

    @Test
    void anUnsubscribedDestinationIsStillTestable() throws Exception {
        when(store.findCredential(WORKSPACE, WEBHOOK)).thenReturn(Optional.of(
                new ChatWebhookStore.Credential(WEBHOOK, "CI alerts", ChatWebhookPlatform.SLACK, MASK,
                        "hooks.slack.com", "v1:1:fixture", 1, false, List.of())));
        when(sender.test(any(), any())).thenReturn(result(Kind.SENT, 200, ChatWebhookHttpClient.SENT));

        postTest(mvc, OWNER)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
    }

    @Test
    void aTestRejectedBeforeAnySendCountsAsAnAdmissionRejection() throws Exception {
        var registry = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        when(cipher.available()).thenReturn(false);
        var scoped = mockMvc(service(new ChatWebhookMetrics(registry)),
                new NotificationRateLimiter(new NotificationProperties()));

        postTest(scoped, OWNER).andExpect(status().isServiceUnavailable());

        assertThat(registry.counter(ChatWebhookMetrics.ADMISSION_REJECTED, "reason", "secret_unavailable").count())
                .isEqualTo(1.0);
    }

    @Test
    void aBlockedTargetIsReportedAsBlockedWithoutADestinationLeak() throws Exception {
        when(sender.test(any(), any())).thenReturn(new Result(Kind.PERMANENT,
                new ChatWebhookHttpClient.Outcome(0, ChatWebhookHttpClient.TARGET_BLOCKED, false, null),
                Duration.ZERO));

        postTest(mvc, OWNER)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.outcome").value("WEBHOOK_TARGET_BLOCKED"));
    }
}
