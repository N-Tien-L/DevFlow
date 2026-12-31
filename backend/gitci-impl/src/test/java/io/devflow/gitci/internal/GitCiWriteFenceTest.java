package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.BoardSummary;
import io.devflow.board.api.TaskSummary;
import io.devflow.common.event.CiFailureRecordedEvent;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import io.devflow.common.security.AuthenticatedActor;
import io.devflow.gitci.api.CiFailureClusterRequest;
import io.devflow.gitci.api.RegisterGitHubRepositoryRequest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/** T-064 Pattern C fence coverage across GitCI writers (fail closed on non-GRANTED). */
class GitCiWriteFenceTest {
    private static final UUID USER = UUID.fromString("c0640000-0000-4000-8000-000000000001");
    private static final UUID WORKSPACE = UUID.fromString("c0640000-0000-4000-8000-000000000002");
    private static final UUID BOARD = UUID.fromString("c0640000-0000-4000-8000-000000000003");
    private static final UUID REPOSITORY = UUID.fromString("c0640000-0000-4000-8000-000000000004");

    @BeforeEach
    void authenticate() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new TestActor(), null, List.of()));
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private static WorkspaceWriteFence fence(String mode) {
        return new WorkspaceWriteFence(event -> {
            WorkspaceWriteAccessRequestedEvent request = (WorkspaceWriteAccessRequestedEvent) event;
            switch (mode) {
                case "GRANTED" -> request.recordDecision(true);
                case "DENIED" -> request.recordDecision(false);
                case "PENDING" -> { }
                case "AMBIGUOUS" -> {
                    request.recordDecision(true);
                    request.recordDecision(true);
                }
                default -> throw new IllegalArgumentException("unknown mode " + mode);
            }
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"DENIED", "PENDING", "AMBIGUOUS"})
    void gitWebhookIngestionFailsClosedBeforeDbOrOutboxWrites(String mode) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        GitDomainEventOutbox outbox = mock(GitDomainEventOutbox.class);
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        GitWebhookIngestion ingestion = new GitWebhookIngestion(jdbc, events,
                new GitReferenceSourcePolicy(new TaskReferenceParser()), new SimpleMeterRegistry(), outbox,
                fence(mode));
        GiPlan plan = new GiPlan();

        assertThatThrownBy(() -> ingestion.persist(REPOSITORY, WORKSPACE,
                "https://github.com/acme/app", plan.plan()))
                .isInstanceOf(WorkspaceWriteDeniedException.class);
        verifyNoInteractions(jdbc, outbox, events);
    }

    @Test
    void gitWebhookIngestionWritesWhenGranted() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        GitDomainEventOutbox outbox = mock(GitDomainEventOutbox.class);
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        GitWebhookIngestion ingestion = new GitWebhookIngestion(jdbc, events,
                new GitReferenceSourcePolicy(new TaskReferenceParser()), new SimpleMeterRegistry(), outbox,
                fence("GRANTED"));

        ingestion.persist(REPOSITORY, WORKSPACE, "https://github.com/acme/app", new GiPlan().plan());

        org.mockito.Mockito.verify(outbox).enqueue(List.of());
        verifyNoInteractions(jdbc, events);
    }

    @ParameterizedTest
    @ValueSource(strings = {"DENIED", "PENDING", "AMBIGUOUS"})
    void ciWorkflowIngestionFailsClosedBeforeDbWrites(String mode) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        CiWorkflowIngestion ingestion = new CiWorkflowIngestion(jdbc, new GitHubActionsProperties(),
                new SimpleMeterRegistry(), events, fence(mode));
        Instant now = Instant.now();
        CiWorkflowIngestion.Attempt attempt = new CiWorkflowIngestion.Attempt(
                "12345", 1, "a".repeat(40), "main", "FAILED", "failure", now, now, 7L);

        assertThatThrownBy(() -> ingestion.persist(REPOSITORY, WORKSPACE, attempt))
                .isInstanceOf(WorkspaceWriteDeniedException.class);
        verifyNoInteractions(jdbc, events);
    }

    @ParameterizedTest
    @ValueSource(strings = {"DENIED", "PENDING", "AMBIGUOUS"})
    void ciFailureClusterStoreFailsClosedBeforeClusterOrAdvisoryWrites(String mode) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        CiFailureClusterStore store = new CiFailureClusterStore(jdbc, new NoOpTransactionManager(),
                mock(CiClusterDatabase.class), 0.85, fence(mode));
        UUID pipeline = UUID.randomUUID();
        UUID failure = UUID.randomUUID();
        UUID correlation = UUID.randomUUID();
        CiFailureRecordedEvent recorded = new CiFailureRecordedEvent(UUID.randomUUID(), WORKSPACE, REPOSITORY,
                pipeline, failure, correlation, Instant.now());

        assertThatThrownBy(() -> store.recorded(recorded, null))
                .isInstanceOf(WorkspaceWriteDeniedException.class);
        verifyNoInteractions(jdbc);

        assertThatThrownBy(() -> store.submit(
                new CiFailureClusterRequest(WORKSPACE, REPOSITORY, failure), correlation, true))
                .isInstanceOf(WorkspaceWriteDeniedException.class);
        verifyNoInteractions(jdbc);

        CiFailureClusterStore.Claim claim = new CiFailureClusterStore.Claim(
                WORKSPACE, REPOSITORY, pipeline, failure, UUID.randomUUID(), correlation, 0, Instant.now());
        assertThatThrownBy(() -> store.assign(claim, null))
                .isInstanceOf(WorkspaceWriteDeniedException.class);
        assertThatThrownBy(() -> store.retry(claim))
                .isInstanceOf(WorkspaceWriteDeniedException.class);
        verifyNoInteractions(jdbc);
    }

    @Test
    void ciFailureClusterAssignFencesBeforeClusterAdvisoryAndRepositoryLocks() {
        RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
        WorkspaceWriteFence fence = new WorkspaceWriteFence(event -> {
            jdbc.timeline.add("fence");
            ((WorkspaceWriteAccessRequestedEvent) event).recordDecision(true);
        });
        CiFailureClusterStore store = new CiFailureClusterStore(jdbc, new NoOpTransactionManager(),
                mock(CiClusterDatabase.class), 0.85, fence);
        CiFailureClusterStore.Claim claim = new CiFailureClusterStore.Claim(
                WORKSPACE, REPOSITORY, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), 0, Instant.now());

        assertThat(store.assign(claim, null)).isNull();

        int fenceIndex = indexOfContaining(jdbc.timeline, "fence");
        int advisoryIndex = indexOfContaining(jdbc.timeline, "13724376");
        int repositoryLockIndex = indexOfContaining(jdbc.timeline, "FOR SHARE");
        assertThat(fenceIndex).isEqualTo(0);
        assertThat(advisoryIndex).isGreaterThan(fenceIndex);
        assertThat(repositoryLockIndex).isGreaterThan(advisoryIndex);
    }

    @Test
    void ciFailureClusterPurgeFailsClosedBeforeDeletes() {
        RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
        jdbc.returnUuidsForSqlContaining("FROM ci_failures f", List.of(WORKSPACE));
        CiFailureClusterStore store = new CiFailureClusterStore(jdbc, new NoOpTransactionManager(),
                mock(CiClusterDatabase.class), 0.85, fence("DENIED"));

        assertThatThrownBy(store::purge).isInstanceOf(WorkspaceWriteDeniedException.class);
        assertThat(jdbc.updates).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"DENIED", "PENDING", "AMBIGUOUS"})
    void gitDomainEventOutboxFailsClosedBeforeOutboxWrites(String mode) {
        RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
        jdbc.returnUuidsForSqlContaining("FROM git_domain_event_outbox", List.of(WORKSPACE));
        GitDomainEventOutbox outbox = new GitDomainEventOutbox(jdbc, new NoOpTransactionManager(),
                mock(ApplicationEventPublisher.class), new SimpleMeterRegistry(), null, true,
                10, 120, 7, 1, 30, fence(mode));

        assertThatThrownBy(() -> outbox.requeueInWorkspace(WORKSPACE, UUID.randomUUID()))
                .isInstanceOf(WorkspaceWriteDeniedException.class);
        assertThat(jdbc.queries).isEmpty();
        assertThatThrownBy(() -> outbox.requeueFilteredInWorkspace(WORKSPACE, REPOSITORY, null, 25))
                .isInstanceOf(WorkspaceWriteDeniedException.class);
        assertThat(jdbc.queries).isEmpty();
        assertThatThrownBy(() -> outbox.requeue(UUID.randomUUID()))
                .isInstanceOf(WorkspaceWriteDeniedException.class);
        assertThatThrownBy(outbox::claim)
                .isInstanceOf(WorkspaceWriteDeniedException.class);
        assertThatThrownBy(outbox::cleanWithSummary)
                .isInstanceOf(WorkspaceWriteDeniedException.class);
        assertThat(jdbc.updates).isEmpty();
    }

    @Test
    void gitDomainEventOutboxRequeueRunsWhenGranted() {
        RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
        GitDomainEventOutbox outbox = new GitDomainEventOutbox(jdbc, new NoOpTransactionManager(),
                mock(ApplicationEventPublisher.class), new SimpleMeterRegistry(), null, true,
                10, 120, 7, 1, 30, fence("GRANTED"));

        assertThat(outbox.requeueInWorkspace(WORKSPACE, UUID.randomUUID())).isFalse();

        assertThat(jdbc.queries).anySatisfy(call -> assertThat(call.sql())
                .startsWith("UPDATE git_domain_event_outbox"));
    }

    @Test
    void ciFailureEventOutboxDispatchFailsClosedBeforeWrites() {
        RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
        jdbc.returnUuidsForSqlContaining("SELECT DISTINCT workspace_id FROM ci_failure_event_outbox",
                List.of(WORKSPACE));
        CiFailureEventOutbox outbox = new CiFailureEventOutbox(jdbc, new NoOpTransactionManager(),
                new GitHubActionsProperties(), mock(ApplicationEventPublisher.class),
                new SimpleMeterRegistry(), fence("DENIED"));

        assertThatThrownBy(outbox::dispatch).isInstanceOf(WorkspaceWriteDeniedException.class);
        assertThat(jdbc.updates).isEmpty();
    }

    @Test
    void ciFailureEventOutboxPurgeFailsClosedBeforeWrites() {
        RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
        jdbc.returnUuidsForSqlContaining("FROM ci_failures f", List.of(WORKSPACE));
        CiFailureEventOutbox outbox = new CiFailureEventOutbox(jdbc, new NoOpTransactionManager(),
                new GitHubActionsProperties(), mock(ApplicationEventPublisher.class),
                new SimpleMeterRegistry(), fence("DENIED"));

        outbox.purge();

        assertThat(jdbc.updates).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"DENIED", "PENDING", "AMBIGUOUS"})
    void gitHubRepositoryOnboardingWritesFailClosedBeforeDbWrites(String mode) {
        RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
        AuthApi authApi = mock(AuthApi.class);
        BoardApi boardApi = mock(BoardApi.class);
        RepositorySecretProperties secretProperties = new RepositorySecretProperties();
        secretProperties.setKey(Base64.getEncoder().encodeToString(new byte[32]));
        RepositoryOnboardingProperties onboardingProperties = new RepositoryOnboardingProperties();
        onboardingProperties.setPublicBaseUrl("http://localhost:8080");
        when(authApi.findWorkspacesForUser(USER)).thenReturn(List.of(
                new WorkspaceSummary(WORKSPACE, "Workspace", "workspace", "OWNER", Instant.now())));
        when(boardApi.findBoard(BOARD)).thenReturn(java.util.Optional.of(
                new BoardSummary(BOARD, WORKSPACE, "Board", null, false, Instant.now(), Instant.now())));
        GitHubRepositoryOnboardingService service = new GitHubRepositoryOnboardingService(
                jdbc, new NoOpTransactionManager(), authApi, boardApi, new GitCiReadRateLimiter(100, 60),
                new RepositorySecretCipher(secretProperties), onboardingProperties, new SimpleMeterRegistry(),
                fence(mode), new GitHubWebhookProperties());

        assertThatThrownBy(() -> service.register(WORKSPACE, new RegisterGitHubRepositoryRequest("acme/app", BOARD)))
                .isInstanceOf(WorkspaceWriteDeniedException.class);
        assertThat(jdbc.queries).isEmpty();
        assertThat(jdbc.updates).isEmpty();

        assertThatThrownBy(() -> service.rotate(WORKSPACE, UUID.randomUUID()))
                .isInstanceOf(WorkspaceWriteDeniedException.class);
        assertThat(jdbc.queries).isEmpty();
        assertThat(jdbc.updates).isEmpty();

        assertThatThrownBy(() -> service.disconnect(WORKSPACE, UUID.randomUUID()))
                .isInstanceOf(WorkspaceWriteDeniedException.class);
        assertThat(jdbc.queries).isEmpty();
        assertThat(jdbc.updates).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"DENIED", "PENDING", "AMBIGUOUS"})
    void scheduledGitCiCleanupsFailClosedBeforeDeletes(String mode) {
        RecordingJdbcTemplate attemptJdbc = new RecordingJdbcTemplate();
        attemptJdbc.returnUuidsForSqlContaining("FROM github_webhook_delivery_attempts a", List.of(WORKSPACE));
        GitHubDeliveryAttemptCleanup attemptCleanup = new GitHubDeliveryAttemptCleanup(
                attemptJdbc, new RepositorySecretProperties(), new NoOpTransactionManager(), fence(mode));
        assertThatThrownBy(attemptCleanup::clean).isInstanceOf(WorkspaceWriteDeniedException.class);
        assertThat(attemptJdbc.updates).isEmpty();

        RecordingJdbcTemplate receiptJdbc = new RecordingJdbcTemplate();
        receiptJdbc.returnUuidsForSqlContaining("FROM github_webhook_receipts rr", List.of(WORKSPACE));
        GitHubWebhookProperties webhookProperties = mock(GitHubWebhookProperties.class);
        when(webhookProperties.isEnabled()).thenReturn(true);
        GitHubWebhookReceiptCleanup receiptCleanup = new GitHubWebhookReceiptCleanup(
                receiptJdbc, webhookProperties, new NoOpTransactionManager(), fence(mode));
        assertThatThrownBy(receiptCleanup::clean).isInstanceOf(WorkspaceWriteDeniedException.class);
        assertThat(receiptJdbc.updates).isEmpty();
    }

    private static int indexOfContaining(List<String> entries, String fragment) {
        for (int index = 0; index < entries.size(); index++) {
            if (entries.get(index).contains(fragment)) return index;
        }
        return -1;
    }

    private static final class GiPlan {
        GitWebhookIngestion.Plan plan() {
            return new GitWebhookIngestion.Plan(List.of(), null, null);
        }
    }

    private static final class TestActor implements AuthenticatedActor {
        @Override
        public UUID userId() {
            return USER;
        }
    }
}
