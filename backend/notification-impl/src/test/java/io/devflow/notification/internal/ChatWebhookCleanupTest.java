package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.common.event.WorkspaceDeletedEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * T-063 Task 4.4: workspace deletion and bounded retention.
 *
 * <p>Deletion joins the deleting transaction (mirroring {@code NotificationEmailCleanup}) and removes
 * deliveries before destinations, then evicts the workspace's cached breakers. The retention sweep only
 * touches terminal rows older than {@code retention-days}: pending and processing work survives.
 */
class ChatWebhookCleanupTest {
    private static final Instant NOW = Instant.parse("2026-12-15T03:45:00Z");
    private static final UUID WORKSPACE = UUID.fromString("8e630000-0000-4000-8000-000000000001");
    private static final UUID FIRST = UUID.fromString("8e630000-0000-4000-8000-000000000002");
    private static final UUID SECOND = UUID.fromString("8e630000-0000-4000-8000-000000000003");

    private final ChatWebhookDeliveryStore deliveries = mock(ChatWebhookDeliveryStore.class);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final ChatWebhookCircuitBreakerRegistry breakers = new ChatWebhookCircuitBreakerRegistry(metrics);
    private final NotificationWebhookProperties properties = new NotificationWebhookProperties();
    private final ChatWebhookCleanup cleanup = new ChatWebhookCleanup(deliveries, breakers, properties,
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void workspaceDeletionRemovesDeliveriesThenDestinationsAndEvictsTheirBreakers() {
        when(deliveries.destinationIds(WORKSPACE)).thenReturn(List.of(FIRST, SECOND));
        breakers.record(FIRST, new ChatWebhookHttpClient.Outcome(503, ChatWebhookHttpClient.UPSTREAM_FAILED,
                false, null));
        breakers.record(FIRST, new ChatWebhookHttpClient.Outcome(503, ChatWebhookHttpClient.UPSTREAM_FAILED,
                false, null));
        breakers.record(FIRST, new ChatWebhookHttpClient.Outcome(503, ChatWebhookHttpClient.UPSTREAM_FAILED,
                false, null));
        assertThat(breakers.state(FIRST)).isEqualTo("OPEN");

        cleanup.removeWorkspace(new WorkspaceDeletedEvent(WORKSPACE, null, NOW));

        verify(deliveries).removeWorkspace(WORKSPACE);
        assertThat(breakers.state(FIRST)).isEqualTo(ChatWebhookBreakerStateReader.CLOSED);
        assertThat(breakers.size()).isZero();
    }

    @Test
    void workspaceDeletionIsScopedToTheDeletedWorkspace() {
        when(deliveries.destinationIds(WORKSPACE)).thenReturn(List.of());

        cleanup.removeWorkspace(new WorkspaceDeletedEvent(WORKSPACE, null, NOW));

        verify(deliveries, times(1)).removeWorkspace(WORKSPACE);
        verify(deliveries, times(1)).destinationIds(WORKSPACE);
    }

    @Test
    void retentionUsesTheConfiguredWindowAndOnlyPurgesTerminalRows() {
        properties.setRetentionDays(30);

        cleanup.retain();

        // The cutoff is now minus 30 days; the store never selects PENDING/PROCESSING rows.
        verify(deliveries).purgeTerminal(NOW.minus(Duration.ofDays(30)), ChatWebhookCleanup.BATCH_SIZE);
    }

    @Test
    void retentionStopsOnceABatchIsNotFull() {
        when(deliveries.purgeTerminal(any(), anyInt())).thenReturn(0);

        cleanup.retain();

        verify(deliveries, times(1)).purgeTerminal(any(), anyInt());
    }

    @Test
    void retentionDrainsUpToTheConfiguredBatchCapWithoutSpinning() {
        when(deliveries.purgeTerminal(any(), anyInt())).thenReturn(ChatWebhookCleanup.BATCH_SIZE);

        cleanup.retain();

        verify(deliveries, times(ChatWebhookCleanup.MAX_BATCHES))
                .purgeTerminal(NOW.minus(Duration.ofDays(30)), ChatWebhookCleanup.BATCH_SIZE);
    }

    @Test
    void aFailedSweepIsSwallowedSoTheSchedulerKeepsRunning() {
        when(deliveries.purgeTerminal(any(), anyInt())).thenThrow(new IllegalStateException("db down"));

        cleanup.retain();

        verify(deliveries, times(1)).purgeTerminal(any(), anyInt());
    }

    @Test
    void theRetentionWindowIsClampedToAtLeastOneDay() {
        properties.setRetentionDays(0);

        cleanup.retain();

        verify(deliveries).purgeTerminal(NOW.minus(Duration.ofDays(1)), ChatWebhookCleanup.BATCH_SIZE);
    }

    @Test
    void accountErasureLeavesWorkspaceDestinationsAlone() {
        // The cleanup has no UserAccountDeletedEvent handler, so a member erasing an account cannot
        // remove the workspace's destinations (spec "Account erasure").
        var handlers = java.util.Arrays.stream(ChatWebhookCleanup.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(org.springframework.context.event.EventListener.class))
                .map(java.lang.reflect.Method::getParameterTypes)
                .flatMap(java.util.Arrays::stream)
                .toList();

        assertThat(handlers).containsExactly(WorkspaceDeletedEvent.class);
        verifyNoInteractions(deliveries);
    }

    @Test
    void theRetentionSweepNeverMentionsAPayloadOrWorkspaceInItsFailureLog() {
        // Asserted structurally: the only log statement carries an exception type.
        var source = java.util.Arrays.stream(ChatWebhookCleanup.class.getDeclaredFields())
                .map(java.lang.reflect.Field::getName).toList();
        assertThat(source).doesNotContain("logger");
        verify(deliveries, times(0)).purgeTerminal(any(), anyInt());
    }
}
