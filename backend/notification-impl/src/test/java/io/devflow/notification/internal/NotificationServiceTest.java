package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.devflow.board.api.TaskContext;
import io.devflow.notification.api.NotificationPreferences.Category;
import io.devflow.notification.api.NotificationPreferences.Channel;
import io.devflow.notification.api.NotificationPreferences.EmailMode;
import io.devflow.notification.api.NotificationResponse;
import io.devflow.notification.internal.NotificationService.DeliveryRoute;
import io.devflow.notification.internal.NotificationService.TaskAlert;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.messaging.simp.SimpMessagingTemplate;

class NotificationServiceTest {
    final NotificationRepository repository = mock(NotificationRepository.class);
    final SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
    final NotificationPreferenceStore preferences = mock(NotificationPreferenceStore.class);
    final NotificationEmailStore email = mock(NotificationEmailStore.class);
    final NotificationEmailEligibility eligibility = mock(NotificationEmailEligibility.class);
    final UUID user = UUID.randomUUID(), event = UUID.randomUUID();
    final SimpleMeterRegistry metrics = new SimpleMeterRegistry();

    NotificationService service(MeterRegistry registry) {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
        return new NotificationService(repository, messaging, registry, new DataSourceTransactionManager(source),
                preferences, email, eligibility, Clock.systemUTC());
    }
    void deliver(NotificationService service) {
        service.deliver(user, event, null, null, "task.created", " Assigned ", "Change List<String> to a < b & c > d");
    }

    @Test void onlyNewRowsArePushedAndCountedAndContentIsKeptAsTyped() {
        when(repository.insert(eq(user), any())).thenReturn(true, false);
        var service = service(metrics);
        deliver(service); deliver(service);
        var payload = ArgumentCaptor.forClass(NotificationResponse.class);
        verify(messaging).convertAndSendToUser(eq(user.toString()), eq("/queue/notifications"), payload.capture());
        assertThat(payload.getValue().title()).isEqualTo("Assigned");
        assertThat(payload.getValue().content()).isEqualTo("Change List<String> to a < b & c > d");
        assertThat(metrics.get("devflow.notification.delivered").counter().count()).isEqualTo(1);
    }

    @Test void aPersistenceFailureNeverPushesUncommittedData() {
        when(repository.insert(any(), any())).thenThrow(new IllegalStateException("database unavailable"));
        assertThatThrownBy(() -> deliver(service(metrics))).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(messaging);
        assertThat(metrics.find("devflow.notification.delivered").counter()).isNull();
    }

    @Test void metricsFailureDoesNotPreventRealtimeDelivery() {
        MeterRegistry brokenMetrics = mock(MeterRegistry.class);
        when(brokenMetrics.counter(anyString(), any(String[].class))).thenThrow(new IllegalStateException("metrics unavailable"));
        when(repository.insert(any(), any())).thenReturn(true);
        assertThatCode(() -> deliver(service(brokenMetrics))).doesNotThrowAnyException();
        verify(messaging).convertAndSendToUser(eq(user.toString()), eq("/queue/notifications"), any(Object.class));
    }

    @Test void aRealtimeFailureDoesNotRetryCommittedInboxAndEmailWork() {
        UUID workspace = UUID.randomUUID(), task = UUID.randomUUID(), board = UUID.randomUUID();
        var alert = new TaskAlert(user, event, workspace, task, Category.ASSIGNMENT, null, Instant.now(),
                "task.assigned", "Assigned", "A task was assigned.");
        when(eligibility.currentTask(user, workspace, task))
                .thenReturn(Optional.of(new TaskContext(workspace, board, user, true)));
        when(email.receipt(eq(event), eq(user), any())).thenReturn(true, false);
        when(preferences.channel(user, Category.ASSIGNMENT)).thenReturn(new Channel(true, EmailMode.IMMEDIATE));
        when(repository.insert(eq(user), any())).thenReturn(true);
        doThrow(new IllegalStateException("broker unavailable"))
                .when(messaging).convertAndSendToUser(eq(user.toString()), eq("/queue/notifications"), any(Object.class));
        var service = service(metrics);

        assertThatCode(() -> {
            service.deliver(alert, DeliveryRoute.CONFIGURED_CHANNELS);
            service.deliver(alert, DeliveryRoute.CONFIGURED_CHANNELS);
        }).doesNotThrowAnyException();
        verify(repository).insert(eq(user), any());
        verify(email).enqueue(eq(event), any());
        assertThat(metrics.get("devflow.notification.realtime.failed").counter().count()).isOne();
    }

    @Test void invalidSystemTextIsRejectedBeforePersistence() {
        var service = service(metrics);
        assertThatThrownBy(() -> service.sendToUser(user, "  ", "body")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.sendToUser(user, " \u00A0\u2003\u200B\u2060\u0000\n", "body"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.sendToUser(user, "a".repeat(256), "body")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.sendToUser(user, "title", "a".repeat(4001))).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(repository, messaging);
    }

    @Test void controlAndInvisibleFormatCharactersAreStrippedWhileVisibleTextSurvives() {
        when(repository.insert(eq(user), any())).thenReturn(true);
        var service = service(metrics);
        service.sendToUser(user, "  Re\u00ADlease\u200B\u0000\u0007 ", "  one\r\n\ttwo\u2060\u0000\u0007  ");
        var payload = ArgumentCaptor.forClass(NotificationResponse.class);
        verify(messaging).convertAndSendToUser(eq(user.toString()), eq("/queue/notifications"), payload.capture());
        assertThat(payload.getValue().title()).isEqualTo("Release");
        assertThat(payload.getValue().content()).isEqualTo("one\n\ttwo");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void legacyCiSummaryRemainsSuppressedAfterMuteOrInboxOptOut(boolean muted) {
        UUID workspace = UUID.randomUUID(), task = UUID.randomUUID(), board = UUID.randomUUID();
        var alert = new TaskAlert(user, event, workspace, task, Category.CI_FAILURE, null, Instant.now(),
                "ci.failure_summarized", "CI failure analyzed", "A CI pipeline failed.");
        when(eligibility.currentTask(user, workspace, task)).thenReturn(Optional.of(new TaskContext(workspace, board, user, true)));
        when(email.receipt(eq(event), eq(user), any())).thenReturn(true, false);
        when(preferences.muted(user, workspace, board, task)).thenReturn(muted);
        when(preferences.channel(user, Category.CI_FAILURE)).thenReturn(new Channel(muted, EmailMode.IMMEDIATE));
        var service = service(metrics);

        service.deliver(alert, DeliveryRoute.LEGACY_INBOX);
        when(preferences.muted(user, workspace, board, task)).thenReturn(false);
        when(preferences.channel(user, Category.CI_FAILURE)).thenReturn(new Channel(true, EmailMode.IMMEDIATE));
        service.deliver(alert, DeliveryRoute.LEGACY_INBOX);

        verify(email, times(2)).receipt(eq(event), eq(user), any());
        verify(email, never()).enqueue(any(), any());
        verifyNoInteractions(repository, messaging);
    }
}
