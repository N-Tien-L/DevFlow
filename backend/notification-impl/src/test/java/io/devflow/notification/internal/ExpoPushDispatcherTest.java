package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.devflow.common.event.EventTypes;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Severity;
import io.devflow.notification.api.NotificationPreferences.Category;
import io.devflow.notification.api.NotificationResponse;
import io.devflow.notification.internal.ExpoPushClient.PushResult;
import io.devflow.notification.internal.ExpoPushClient.TicketResult;
import io.devflow.notification.internal.ExpoPushDispatcher.PushRequest;
import io.devflow.notification.internal.NotificationPreferenceStore.PushSettings;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class ExpoPushDispatcherTest {
    private static final Instant NOW = Instant.parse("2026-12-20T23:30:00Z");
    private static final String TOKEN_OK = "ExponentPushToken[secretTokenAlpha1234]";
    private static final String TOKEN_DEAD = "ExponentPushToken[secretTokenStale9876]";

    private NotificationPushProperties properties;
    private NotificationPreferenceStore preferences;
    private NotificationDeviceService devices;
    private ExpoPushClient client;
    private SimpleMeterRegistry metrics;
    private List<Duration> sleeps;
    private ExpoPushDispatcher dispatcher;
    private UUID user;
    private UUID workspace;

    @BeforeEach
    void setUp() {
        properties = new NotificationPushProperties();
        properties.setEnabled(true);
        properties.setMaxAttempts(3);
        properties.setInitialBackoff(Duration.ofMillis(100));
        preferences = mock(NotificationPreferenceStore.class);
        devices = mock(NotificationDeviceService.class);
        client = mock(ExpoPushClient.class);
        metrics = new SimpleMeterRegistry();
        sleeps = new ArrayList<>();
        user = UUID.randomUUID();
        workspace = UUID.randomUUID();
        dispatcher = new ExpoPushDispatcher(properties, preferences, devices, client,
                Runnable::run, metrics, Clock.fixed(NOW, ZoneOffset.UTC),
                sleeps::add, ExpoPushDispatcher.defaultCircuitBreaker());
        when(preferences.findPushSettings(user)).thenReturn(PushSettings.defaults());
        when(devices.findActiveTokens(user)).thenReturn(List.of(TOKEN_OK));
    }

    private NotificationResponse notification(String type, String title, String content) {
        return new NotificationResponse(UUID.randomUUID(), UUID.randomUUID(), workspace,
                type, title, content, UUID.randomUUID(), false, NOW, null);
    }

    @Test
    void disabledFlagIsCompleteNoOp() {
        properties.setEnabled(false);
        dispatcher.dispatch(new PushRequest(user, notification(EventTypes.TASK_COMMENTED, "T", "B"),
                Category.COMMENT, null));
        verifyNoInteractions(preferences, devices, client);
    }

    @Test
    void deliversHappyPathAndAutoRevokesDeviceNotRegisteredWithoutLeakingTokensInLogs() {
        when(devices.findActiveTokens(user)).thenReturn(List.of(TOKEN_OK, TOKEN_DEAD));
        when(client.sendBatch(any(), any())).thenReturn(new PushResult(200,
                List.of(TicketResult.delivered(), TicketResult.unregistered()), false, null));

        Logger logger = (Logger) LoggerFactory.getLogger(ExpoPushDispatcher.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            dispatcher.dispatchNow(new PushRequest(user,
                    notification(EventTypes.TASK_COMMENTED, "Sensitive Title", "Sensitive Body"),
                    Category.COMMENT, null));
        } finally {
            logger.detachAppender(appender);
        }

        verify(devices).revokeByToken(TOKEN_DEAD);
        verify(devices, never()).revokeByToken(TOKEN_OK);
        assertThat(metrics.counter(ExpoPushDispatcher.METRIC_NAME, "outcome", "sent").count()).isOne();
        assertThat(metrics.counter(ExpoPushDispatcher.METRIC_NAME, "outcome", "token_revoked").count()).isOne();
        assertThat(appender.list).noneMatch(event -> {
            String msg = event.getFormattedMessage();
            return msg.contains(TOKEN_OK) || msg.contains(TOKEN_DEAD)
                    || msg.contains("Sensitive Title") || msg.contains("Sensitive Body");
        });
    }

    @Test
    void retriesTransientFailureWithExponentialBackoffAndRecovers() {
        when(client.sendBatch(any(), any()))
                .thenReturn(PushResult.transientError(503, "http_503"))
                .thenReturn(new PushResult(200, List.of(TicketResult.delivered()), false, null));

        dispatcher.dispatchNow(new PushRequest(user,
                notification(EventTypes.TASK_COMMENTED, "Title", "Body"), Category.COMMENT, null));

        verify(client, times(2)).sendBatch(any(), any());
        assertThat(sleeps).containsExactly(Duration.ofMillis(100));
        assertThat(metrics.counter(ExpoPushDispatcher.METRIC_NAME, "outcome", "sent").count()).isOne();
        assertThat(dispatcher.circuitBreakerState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void circuitBreakerOpensAfterTransientFailuresAndShortCircuitsSubsequentPush() {
        when(client.sendBatch(any(), any())).thenReturn(PushResult.transientError(503, "http_503"));
        PushRequest request = new PushRequest(user,
                notification(EventTypes.TASK_COMMENTED, "Title", "Body"), Category.COMMENT, null);

        dispatcher.dispatchNow(request);
        dispatcher.dispatchNow(request);
        dispatcher.dispatchNow(request);
        assertThat(dispatcher.circuitBreakerState()).isEqualTo(CircuitBreaker.State.OPEN);

        dispatcher.dispatchNow(request);
        verify(client, times(9)).sendBatch(any(), any());
        assertThat(metrics.counter(ExpoPushDispatcher.METRIC_NAME, "outcome", "failed").count()).isEqualTo(3);
        assertThat(metrics.counter(ExpoPushDispatcher.METRIC_NAME, "outcome", "circuit_open").count()).isOne();
        assertThat(sleeps).containsExactly(
                Duration.ofMillis(100), Duration.ofMillis(200),
                Duration.ofMillis(100), Duration.ofMillis(200),
                Duration.ofMillis(100), Duration.ofMillis(200));
    }

    @Test
    void quietHoursSuppressesRegularPushButBypassesCriticalAlerts() {
        when(preferences.findPushSettings(user)).thenReturn(new PushSettings(
                ZoneOffset.UTC, true, true, LocalTime.of(22, 0), LocalTime.of(7, 0), true, null));
        when(client.sendBatch(any(), any())).thenReturn(new PushResult(200,
                List.of(TicketResult.delivered()), false, null));

        dispatcher.dispatchNow(new PushRequest(user,
                notification("task.comment_mentioned", "Mention", "Content"), Category.MENTION, null));
        verify(client, never()).sendBatch(any(), any());
        assertThat(metrics.counter(ExpoPushDispatcher.METRIC_NAME, "outcome", "suppressed_quiet_hours").count())
                .isOne();

        dispatcher.dispatchNow(new PushRequest(user,
                notification(EventTypes.RISK_DEADLINE_FLAGGED, "Risk", "Due soon"),
                Category.DEADLINE_RISK, Severity.HIGH));
        dispatcher.dispatchNow(new PushRequest(user,
                notification(EventTypes.CI_TASK_FAILED, "CI", "Failed"),
                Category.CI_FAILURE, null));

        verify(client, times(2)).sendBatch(any(), any());
        assertThat(metrics.counter(ExpoPushDispatcher.METRIC_NAME, "outcome", "critical_bypass").count()).isEqualTo(2);
        assertThat(metrics.counter(ExpoPushDispatcher.METRIC_NAME, "outcome", "sent").count()).isEqualTo(2);
    }

    @Test
    void workspaceMuteSuppressesNonTaskAlertPush() {
        NotificationResponse notif = notification(EventTypes.TASK_STATUS_CHANGED, "Status", "Changed");
        when(preferences.muted(user, workspace, null, notif.referenceId())).thenReturn(true);

        dispatcher.dispatchNow(new PushRequest(user, notif, null, null));

        verifyNoInteractions(devices, client);
        assertThat(metrics.counter(ExpoPushDispatcher.METRIC_NAME, "outcome", "suppressed_muted").count()).isOne();
    }

    @Test
    void permanent4xxDoesNotRetryOrOpenCircuitBreaker() {
        when(client.sendBatch(any(), any())).thenReturn(PushResult.permanentError(400, "http_400"));
        PushRequest request = new PushRequest(user,
                notification(EventTypes.TASK_COMMENTED, "Title", "Body"), Category.COMMENT, null);

        for (int i = 0; i < 4; i++) {
            dispatcher.dispatchNow(request);
        }

        verify(client, times(4)).sendBatch(any(), any());
        assertThat(sleeps).isEmpty();
        assertThat(dispatcher.circuitBreakerState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }
}
