package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionOperations;

/**
 * T-063 Task 2.4, traps C3 and C4.
 *
 * <p>Proves the scoped advice covers both sides: {@link ChatWebhookController} is registered, every
 * new webhook code is emitted explicitly, and the pre-existing notification codes still resolve from
 * the HTTP status exactly as they did before the optional {@code code} field existed.
 */
class ChatWebhookErrorMessageTest {
    static final UUID WORKSPACE = UUID.fromString("d0630000-0000-4000-8000-000000000001");
    static final UUID OTHER_WORKSPACE = UUID.fromString("d0630000-0000-4000-8000-000000000002");
    static final UUID WEBHOOK = UUID.fromString("d0630000-0000-4000-8000-000000000003");
    static final UUID ACTOR = UUID.fromString("d0630000-0000-4000-8000-000000000004");

    private final ObjectMapper json = new ObjectMapper();
    private MockMvc mvc;
    private UsernamePasswordAuthenticationToken principal;

    @BeforeEach
    void setUp() {
        var store = mock(ChatWebhookStore.class);
        var cipher = mock(ChatWebhookCipher.class);
        var validator = mock(ChatWebhookUrlValidator.class);
        var properties = new NotificationWebhookProperties();
        var auth = mock(AuthApi.class);
        when(cipher.available()).thenReturn(true);
        when(auth.findWorkspacesForUser(ACTOR)).thenReturn(List.of(
                new WorkspaceSummary(WORKSPACE, "Acme", "acme", "ADMIN", Instant.EPOCH),
                new WorkspaceSummary(OTHER_WORKSPACE, "Other", "other", "MEMBER", Instant.EPOCH)));
        when(store.list(any())).thenReturn(List.of());
        when(store.find(any(), any())).thenReturn(java.util.Optional.empty());

        var service = new ChatWebhookService(store, cipher, validator, properties, auth,
                ChatWebhookBreakerStateReader.NONE, TransactionOperations.withoutTransaction(),
                mock(ChatWebhookDeliveryStore.class), mock(ChatWebhookDeliverySender.class),
                new ChatWebhookRenderer(json, "https://app.devflow.test"), ChatWebhookMetrics.noop());
        var configuration = new NotificationRateLimiter(new NotificationProperties());
        mvc = MockMvcBuilders.standaloneSetup(new ChatWebhookController(service, configuration))
                .setControllerAdvice(new NotificationExceptionHandler()).build();
        principal = UsernamePasswordAuthenticationToken.authenticated((io.devflow.common.security.AuthenticatedActor)
                () -> ACTOR, null, List.of());
    }

    @Test
    void webhookControllerIsRegisteredOnTheScopedAdviceAndEmitsItsOwnCodes() throws Exception {
        // C3: without registration these requests would fall through to the generic 500 handler.
        mvc.perform(get("/api/v1/workspaces/" + OTHER_WORKSPACE + "/webhooks").principal(principal)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ADMIN_REQUIRED"))
                .andExpect(jsonPath("$.instance").value(org.hamcrest.Matchers.containsString("/webhooks")));

        mvc.perform(get("/api/v1/workspaces/" + UUID.randomUUID() + "/webhooks").principal(principal))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("WORKSPACE_NOT_FOUND"));

        mvc.perform(post("/api/v1/workspaces/" + WORKSPACE + "/webhooks/" + WEBHOOK).principal(principal))
                .andExpect(status().isMethodNotAllowed());
    }

    @Test
    void invalidBodiesOnWebhookPathsReportInvalidWebhookRequest() throws Exception {
        mvc.perform(post("/api/v1/workspaces/" + WORKSPACE + "/webhooks").principal(principal)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"label\":\"A\",\"platform\":\"NOPE\",\"url\":\"https://fixture.test/x\","
                                + "\"events\":[\"CI_FAILURE\"],\"enabled\":true}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_WEBHOOK_REQUEST"))
                .andExpect(jsonPath("$.errors.platform").exists())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("NOPE"))));
    }

    @Test
    void aSuppliedWebhookCodeWinsOverTheStatusDerivedOne() throws Exception {
        var stored = new ChatWebhookStore.Credential(WEBHOOK, "Alerts", ChatWebhookPlatform.SLACK,
                "https://hooks.slack.com/services/fixture/\u2026/****8KQ2", "hooks.slack.com", "v1:1:abc", 1,
                true, List.of(ChatWebhookEventFamily.CI_FAILURE));
        var store = mock(ChatWebhookStore.class);
        var cipher = mock(ChatWebhookCipher.class);
        var validator = mock(ChatWebhookUrlValidator.class);
        var properties = new NotificationWebhookProperties();
        var auth = mock(AuthApi.class);
        when(auth.findWorkspacesForUser(ACTOR)).thenReturn(List.of(
                new WorkspaceSummary(WORKSPACE, "Acme", "acme", "OWNER", Instant.EPOCH)));
        when(store.findCredential(any(), any())).thenReturn(java.util.Optional.of(stored));
        when(cipher.available()).thenReturn(true);
        // A URL rotation onto a host the platform's allow-list rejects (D6a): 400 WEBHOOK_TARGET_BLOCKED.
        when(validator.validate(any(), any())).thenThrow(new ChatWebhookException(400,
                ChatWebhookException.TARGET_BLOCKED, "Webhook URL host is not allowed for SLACK."));
        var service = new ChatWebhookService(store, cipher, validator, properties, auth,
                ChatWebhookBreakerStateReader.NONE, TransactionOperations.withoutTransaction(),
                mock(ChatWebhookDeliveryStore.class), mock(ChatWebhookDeliverySender.class),
                new ChatWebhookRenderer(json, "https://app.devflow.test"), ChatWebhookMetrics.noop());
        var scoped = MockMvcBuilders.standaloneSetup(
                        new ChatWebhookController(service, new NotificationRateLimiter(new NotificationProperties())))
                .setControllerAdvice(new NotificationExceptionHandler()).build();

        scoped.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/v1/workspaces/" + WORKSPACE + "/webhooks/" + WEBHOOK).principal(principal)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"label\":\"Alerts\",\"platform\":\"SLACK\",\"url\":"
                                + "\"https://evil.fixture.test/hooks\",\"events\":[\"CI_FAILURE\"],"
                                + "\"enabled\":true}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WEBHOOK_TARGET_BLOCKED"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("evil.fixture.test"))));
    }

    @Test
    void storageUnavailableUsesItsOwnCodeAndTheExistingNotificationCodesStayUnchanged() throws Exception {
        var exception = new ChatWebhookException(503, ChatWebhookException.SECRET_UNAVAILABLE,
                "Webhook URL storage is unavailable.");
        assertThat(exception.code()).isEqualTo("WEBHOOK_SECRET_STORAGE_UNAVAILABLE");

        // C4: an exception without an explicit code keeps the status-derived notification code.
        var advice = new NotificationExceptionHandler();
        var request = new org.springframework.mock.web.MockHttpServletRequest("GET", "/api/v1/notifications");
        assertThat(advice.handle(new NotificationException(400, "Bad."), request).getBody().getProperties())
                .containsEntry("code", "INVALID_NOTIFICATION_REQUEST");
        assertThat(advice.handle(new NotificationException(401, "No session."), request).getBody().getProperties())
                .containsEntry("code", "AUTHENTICATION_REQUIRED");
        assertThat(advice.handle(new NotificationException(404, "Missing."), request).getBody().getProperties())
                .containsEntry("code", "NOTIFICATION_NOT_FOUND");
        assertThat(advice.handle(new NotificationException(409, "Conflict."), request).getBody().getProperties())
                .containsEntry("code", "NOTIFICATION_PREFERENCES_CONFLICT");
        assertThat(advice.handle(new NotificationException(429, "Slow down.", 5L), request).getBody().getProperties())
                .containsEntry("code", "NOTIFICATION_RATE_LIMITED");
        assertThat(advice.handle(new NotificationException(503, "Down.", 5L), request).getBody().getProperties())
                .containsEntry("code", "NOTIFICATION_UNAVAILABLE");
        // …and an explicit code is honoured verbatim.
        assertThat(advice.handle(new NotificationException(404, "WEBHOOK_NOT_FOUND", "Not found."), request)
                .getBody().getProperties()).containsEntry("code", "WEBHOOK_NOT_FOUND");
    }

    @Test
    void webhookNotFoundIsReportedForAnUnknownButInScopeDestination() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/v1/workspaces/" + WORKSPACE + "/webhooks/" + WEBHOOK).principal(principal)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("label", "Alerts", "platform", "SLACK",
                                "events", List.of("CI_FAILURE"), "enabled", true))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("WEBHOOK_NOT_FOUND"));
    }
}
