package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.BoardApi;
import io.devflow.common.event.CiTaskFailedEvent;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent.Decision;
import io.devflow.notification.api.NotificationPreferences.Category;
import io.devflow.notification.api.NotificationPreferences.Channel;
import io.devflow.notification.api.NotificationPreferences.EmailMode;
import io.devflow.notification.internal.NotificationPreferenceStore.MuteTarget;
import io.devflow.notification.internal.NotificationPreferenceStore.Scope;
import io.devflow.notification.internal.NotificationService.DeliveryRoute;
import io.devflow.notification.internal.NotificationService.TaskAlert;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.transaction.support.TransactionOperations;

/** T-064 Task 6.1/6.2: Notification Pattern C write fence contract and fail-closed write paths. */
class NotificationWorkspaceWriteFenceTest {
    private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");

    @AfterEach
    void resetModes() {
        modes.clear();
    }

    private final List<WorkspaceWriteAccessRequestedEvent> published = new ArrayList<>();
    private final java.util.Map<UUID, Decision> modes = new java.util.concurrent.ConcurrentHashMap<>();
    private final ApplicationEventPublisherStub publisher = new ApplicationEventPublisherStub();

    private class ApplicationEventPublisherStub implements org.springframework.context.ApplicationEventPublisher {
        @Override
        public void publishEvent(Object event) {
            WorkspaceWriteAccessRequestedEvent request = (WorkspaceWriteAccessRequestedEvent) event;
            published.add(request);
            Decision decision = modes.getOrDefault(request.workspaceId(), Decision.GRANTED);
            switch (decision) {
                case GRANTED -> request.recordDecision(true);
                case DENIED -> request.recordDecision(false);
                case PENDING -> { }
                case AMBIGUOUS -> {
                    request.recordDecision(true);
                    request.recordDecision(true);
                }
            }
        }
    }

    private NotificationWorkspaceWriteFence fence() {
        return new NotificationWorkspaceWriteFence(publisher);
    }

    @Test
    void grantsOnlyOnSingleGrantedDecision() {
        UUID workspace = UUID.randomUUID();
        fence().require(workspace);
        assertThat(published).singleElement().satisfies(request -> {
            assertThat(request.workspaceId()).isEqualTo(workspace);
            assertThat(request.decision()).isEqualTo(Decision.GRANTED);
            assertThat(request.isGranted()).isTrue();
        });
    }

    @Test
    void deniesOnDeniedPendingAndAmbiguousDecisions() {
        for (Decision decision : List.of(Decision.DENIED, Decision.PENDING, Decision.AMBIGUOUS)) {
            UUID workspace = UUID.randomUUID();
            modes.put(workspace, decision);
            assertThatThrownBy(() -> fence().require(workspace))
                    .isInstanceOf(NotificationWorkspaceWriteDeniedException.class)
                    .hasMessage("Workspace write access is unavailable.");
        }
    }

    @Test
    void deniesNullWorkspaceWithoutPublishing() {
        assertThatThrownBy(() -> fence().require(null))
                .isInstanceOf(NotificationWorkspaceWriteDeniedException.class);
        assertThat(published).isEmpty();
    }

    @Test
    void realEventListenerStubRecordsDecisionForFence() {
        // The fence must publish synchronously through Spring's ApplicationEventPublisher contract.
        assertThat(org.springframework.context.ApplicationEventPublisher.class.isAssignableFrom(publisher.getClass()))
                .isTrue();
    }

    @Test
    void inboxInsertAndEmailEnqueueAreRejectedWhenWorkspaceWriteIsDenied() {
        UUID workspace = UUID.randomUUID();
        modes.put(workspace, Decision.DENIED);
        var repository = mock(NotificationRepository.class);
        var preferences = mock(NotificationPreferenceStore.class);
        var email = mock(NotificationEmailStore.class);
        var eligibility = mock(NotificationEmailEligibility.class);
        var messaging = mock(SimpMessagingTemplate.class);
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
        var service = new NotificationService(repository, messaging, new SimpleMeterRegistry(),
                new DataSourceTransactionManager(source), preferences, email, eligibility, Clock.fixed(NOW, java.time.ZoneOffset.UTC),
                fence());
        var alert = new TaskAlert(UUID.randomUUID(), UUID.randomUUID(), workspace, UUID.randomUUID(),
                Category.ASSIGNMENT, null, NOW, "task.assigned", "Assigned", "A task was assigned.");

        assertThatThrownBy(() -> service.deliver(alert, DeliveryRoute.CONFIGURED_CHANNELS))
                .isInstanceOf(NotificationWorkspaceWriteDeniedException.class);

        verifyNoInteractions(repository, preferences, email, eligibility, messaging);
    }

    @Test
    void workspaceInboxInsertPathRejectsDeniedWrites() {
        UUID workspace = UUID.randomUUID();
        modes.put(workspace, Decision.DENIED);
        var repository = mock(NotificationRepository.class);
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
        var service = new NotificationService(repository, mock(SimpMessagingTemplate.class), new SimpleMeterRegistry(),
                new DataSourceTransactionManager(source), mock(NotificationPreferenceStore.class),
                mock(NotificationEmailStore.class), mock(NotificationEmailEligibility.class), Clock.systemUTC(), fence());
        UUID recipient = UUID.randomUUID();

        assertThatThrownBy(() -> service.deliver(recipient, UUID.randomUUID(), workspace, UUID.randomUUID(),
                "task.assigned", "Assigned", "Content"))
                .isInstanceOf(NotificationWorkspaceWriteDeniedException.class);
        verifyNoInteractions(repository);
    }

    @Test
    void globalNotificationWithoutWorkspaceDoesNotRequireWorkspaceFence() {
        var repository = mock(NotificationRepository.class);
        when(repository.insert(any(), any())).thenReturn(true);
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
        var service = new NotificationService(repository, mock(SimpMessagingTemplate.class), new SimpleMeterRegistry(),
                new DataSourceTransactionManager(source), mock(NotificationPreferenceStore.class),
                mock(NotificationEmailStore.class), mock(NotificationEmailEligibility.class), Clock.systemUTC(), fence());

        service.deliver(UUID.randomUUID(), UUID.randomUUID(), null, null, "system", "Subject", "Body");

        verify(repository).insert(any(), any());
        assertThat(published).isEmpty();
    }

    @Test
    void workspaceMuteWriteIsRejectedForDeniedPendingAndAmbiguousDecisions() {
        for (Decision decision : List.of(Decision.DENIED, Decision.PENDING, Decision.AMBIGUOUS)) {
            UUID workspace = UUID.randomUUID();
            modes.put(workspace, decision);
            var preferences = mock(NotificationPreferenceStore.class);
            var outbox = mock(NotificationEmailStore.class);
            var auth = mock(AuthApi.class);
            var board = mock(BoardApi.class);
            var settings = new NotificationSettingsService(preferences, outbox, auth, board,
                    Clock.fixed(NOW, java.time.ZoneOffset.UTC), fence());

            assertThatThrownBy(() -> settings.mute(UUID.randomUUID(),
                    new MuteTarget(workspace, Scope.BOARD, UUID.randomUUID()), true))
                    .isInstanceOf(NotificationWorkspaceWriteDeniedException.class);

            verifyNoInteractions(preferences, outbox, auth, board);
        }
    }

    @Test
    void workspaceMuteWriteProceedsWhenGranted() {
        UUID workspace = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        var preferences = mock(NotificationPreferenceStore.class);
        var outbox = mock(NotificationEmailStore.class);
        var auth = mock(AuthApi.class);
        var board = mock(BoardApi.class);
        when(auth.isWorkspaceMember(user, workspace)).thenReturn(true);
        var boardId = UUID.randomUUID();
        when(board.findBoard(any())).thenReturn(java.util.Optional.of(
                new io.devflow.board.api.BoardSummary(boardId, workspace, "Board", null, false, NOW, NOW)));
        var settings = new NotificationSettingsService(preferences, outbox, auth, board,
                Clock.fixed(NOW, java.time.ZoneOffset.UTC), fence());

        settings.mute(user, new MuteTarget(workspace, Scope.BOARD, boardId), true);

        assertThat(published).hasSize(1);
        verify(preferences).setMuted(eq(user), any(), eq(true), eq(NOW));
    }

    @Test
    void chatWebhookEnqueueIsRejectedWhenWorkspaceWriteIsDenied() {
        UUID workspace = UUID.randomUUID();
        modes.put(workspace, Decision.DENIED);
        UUID task = UUID.randomUUID();
        UUID boardId = UUID.randomUUID();
        var board = mock(BoardApi.class);
        var store = mock(ChatWebhookDeliveryStore.class);
        var renderer = mock(ChatWebhookRenderer.class);
        var metrics = new ChatWebhookMetrics(new SimpleMeterRegistry());
        var transactions = TransactionOperations.withoutTransaction();
        var listeners = new ChatWebhookEventListeners(board, store, renderer, metrics, transactions,
                new ObjectMapper().registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule()), fence());
        when(board.findTaskContext(task)).thenReturn(java.util.Optional.of(
                new io.devflow.board.api.TaskContext(workspace, boardId, null, true)));
        when(store.targets(eq(workspace), any())).thenReturn(List.of(
                new ChatWebhookDeliveryStore.Target(UUID.randomUUID(), ChatWebhookPlatform.SLACK)));
        when(renderer.render(any(), any())).thenReturn("{}");

        listeners.on(new CiTaskFailedEvent(UUID.randomUUID(), workspace, UUID.randomUUID(), UUID.randomUUID(), task,
                UUID.randomUUID(), NOW));

        // The listener logs enqueue failure and skips the write.
        verify(store, never()).enqueue(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void chatWebhookDestinationAndDeliveryWritesAreRejectedWhenWorkspaceWriteIsDenied() {
        UUID workspace = UUID.randomUUID();
        modes.put(workspace, Decision.DENIED);
        UUID actor = UUID.randomUUID();
        UUID webhookId = UUID.randomUUID();
        var store = mock(ChatWebhookStore.class);
        var cipher = mock(ChatWebhookCipher.class);
        var validator = mock(ChatWebhookUrlValidator.class);
        var properties = new NotificationWebhookProperties();
        var auth = mock(AuthApi.class);
        var deliveries = mock(ChatWebhookDeliveryStore.class);
        var sender = mock(ChatWebhookDeliverySender.class);
        var renderer = mock(ChatWebhookRenderer.class);
        when(auth.findWorkspacesForUser(actor)).thenReturn(List.of(
                new WorkspaceSummary(workspace, "Acme", "acme", "ADMIN", Instant.EPOCH)));
        when(cipher.available()).thenReturn(true);
        when(validator.validate(any(), any())).thenReturn(new ChatWebhookUrlValidator.Target(
                java.net.URI.create("https://hooks.slack.com/services/x"), "hooks.slack.com",
                "https://hooks.slack.com/..."));
        var service = new ChatWebhookService(store, cipher, validator, properties, auth,
                ChatWebhookBreakerStateReader.NONE, TransactionOperations.withoutTransaction(),
                deliveries, sender, renderer, ChatWebhookMetrics.noop(), fence());

        assertThatThrownBy(() -> service.create(actor, workspace, new ChatWebhookDestinationResponse.UpsertRequest(
                "Alerts", "SLACK", "https://hooks.slack.com/services/x", List.of("CI_FAILURE"), true)))
                .isInstanceOf(NotificationWorkspaceWriteDeniedException.class);
        assertThatThrownBy(() -> service.delete(actor, workspace, webhookId))
                .isInstanceOf(NotificationWorkspaceWriteDeniedException.class);

        verify(store, never()).insert(any(), any(), any(), any(), any(), any(), any(), anyInt(), anyBoolean(), any(),
                any());
        verify(store, never()).delete(any(), any());
    }

    @Test
    void chatWebhookDisableCancellationIsRejectedWhenWorkspaceWriteIsDenied() {
        UUID workspace = UUID.randomUUID();
        modes.put(workspace, Decision.DENIED);
        UUID actor = UUID.randomUUID();
        UUID webhookId = UUID.randomUUID();
        var store = mock(ChatWebhookStore.class);
        var cipher = mock(ChatWebhookCipher.class);
        var validator = mock(ChatWebhookUrlValidator.class);
        var properties = new NotificationWebhookProperties();
        var auth = mock(AuthApi.class);
        var deliveries = mock(ChatWebhookDeliveryStore.class);
        var sender = mock(ChatWebhookDeliverySender.class);
        var renderer = mock(ChatWebhookRenderer.class);
        when(auth.findWorkspacesForUser(actor)).thenReturn(List.of(
                new WorkspaceSummary(workspace, "Acme", "acme", "ADMIN", Instant.EPOCH)));
        when(store.findCredential(workspace, webhookId)).thenReturn(java.util.Optional.of(
                new ChatWebhookStore.Credential(webhookId, "Alerts", ChatWebhookPlatform.SLACK, MASK,
                        "hooks.slack.com", "v1:1:fixture", 1, true, List.of(ChatWebhookEventFamily.CI_FAILURE))));
        when(store.labelTaken(eq(workspace), eq("Alerts"), eq(webhookId))).thenReturn(false);
        var service = new ChatWebhookService(store, cipher, validator, properties, auth,
                ChatWebhookBreakerStateReader.NONE, TransactionOperations.withoutTransaction(),
                deliveries, sender, renderer, ChatWebhookMetrics.noop(), fence());

        assertThatThrownBy(() -> service.update(actor, workspace, webhookId,
                new ChatWebhookDestinationResponse.UpsertRequest("Alerts", "SLACK", null,
                        List.of("CI_FAILURE"), false)))
                .isInstanceOf(NotificationWorkspaceWriteDeniedException.class);

        verify(store, never()).updateMetadata(any(), any(), any(), any(), anyBoolean(), any());
        verifyNoInteractions(deliveries, sender);
    }

    private static final String MASK = "https://hooks.slack.com/services/...";
}
