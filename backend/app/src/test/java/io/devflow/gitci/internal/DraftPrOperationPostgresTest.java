package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import io.devflow.testsupport.SharedPostgresDatabase;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

class DraftPrOperationPostgresTest extends SharedPostgresDatabase {
    private final Database DB = newPostgresDatabase();
    private static final String BROWSER = "b".repeat(43);
    private static final String GRANT = "g".repeat(43);
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");
    private static final String BASE_SHA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String TREE_SHA = "cccccccccccccccccccccccccccccccccccccccc";
    private static final String DIFF = """
            diff --git a/src/a.txt b/src/a.txt
            index 1234..5678 100644
            --- a/src/a.txt
            +++ b/src/a.txt
            @@ -1 +1 @@
            -café
            +naïve
            """;

    private final UUID actor = UUID.randomUUID();
    private final UUID workspace = UUID.randomUUID();
    private final UUID board = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();
    private final UUID pipeline = UUID.randomUUID();
    private final UUID repository = UUID.randomUUID();
    private final UUID flow = UUID.randomUUID();

    private JdbcTemplate jdbc;
    private DataSourceTransactionManager transactions;
    private GitHubAppOAuthConfig oauth;
    private DraftPrAdmission admission;
    private DraftPrAdmission.Admitted admitted;
    private DraftPrAdmission.Scope scope;
    private DraftPrAdmission.Request request;
    private DraftPrPreviewStore previewStore;
    private DraftPrOperationStore operationStore;
    private DraftPrConfirmationService service;
    private String digest;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource data = new DriverManagerDataSource(
                DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
        data.setDriverClassName(DB.getDriverClassName());
        jdbc = new JdbcTemplate(data);
        transactions = new DataSourceTransactionManager(data);
        recreateSchema();

        Instant grantExpires = NOW.plusSeconds(600);
        scope = new DraftPrAdmission.Scope(actor, workspace, board, task, pipeline, "789", 2,
                "f".repeat(40), repository, 456L, 123L, "org/repo", 1L, 1L, flow, grantExpires);
        request = new DraftPrAdmission.Request(actor, task, pipeline, BROWSER, GRANT);
        jdbc.update("INSERT INTO repositories(id,workspace_id) VALUES (?,?)", repository, workspace);
        jdbc.update("""
                INSERT INTO github_app_flows
                    (id,workspace_id,actor_id,intent,state_hash,browser_hash,continuation_hash,
                     consumed_at,repository_id,task_id,expires_at)
                VALUES (?,?,?,'DRAFT',?,?,?,now(),?,?,?)
                """, flow, workspace, actor, GitHubAppOAuthConfig.hash(UUID.randomUUID().toString()),
                GitHubAppOAuthConfig.hash(BROWSER), GitHubAppOAuthConfig.hash(GRANT),
                repository, task, Timestamp.from(grantExpires));

        oauth = new GitHubAppOAuthConfig(true, "https://devflow.example.org", "devflow-test", "Iv1.test",
                "synthetic-client-secret", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
        admission = mock(DraftPrAdmission.class);
        admitted = mock(DraftPrAdmission.Admitted.class);
        when(admitted.scope()).thenReturn(scope);
        when(admitted.credential()).thenReturn("scoped-provider-token");
        when(admission.admit(any(DraftPrAdmission.Request.class))).thenReturn(admitted);
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            return null;
        }).when(admission).requireCurrent(any(DraftPrAdmission.Request.class), eq(admitted));

        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        previewStore = new DraftPrPreviewStore(jdbc, transactions, admission, oauth, clock);
        operationStore = new DraftPrOperationStore(jdbc, transactions, admission, clock);
        service = new DraftPrConfirmationService(jdbc, transactions, admission, operationStore, oauth, clock);
    }

    @Test
    void concurrentDuplicateConfirmationCreatesOneOperation() throws Exception {
        DraftPrPreviewStore.Stored stored = persistPreview();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<DraftPrConfirmation.Result> first = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return service.confirm(actor, task, stored.id(), digest, BROWSER, GRANT);
            });
            Future<DraftPrConfirmation.Result> second = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return service.confirm(actor, task, stored.id(), digest, BROWSER, GRANT);
            });
            start.countDown();
            List<DraftPrConfirmation.Result> results =
                    List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));

            assertThat(results.stream().filter(DraftPrConfirmation.Confirmed.class::isInstance).count())
                    .isEqualTo(1L);
            assertThat(results.stream().filter(DraftPrConfirmation.Duplicate.class::isInstance).count())
                    .isEqualTo(1L);
            DraftPrConfirmation.Confirmed confirmed = results.stream()
                    .filter(DraftPrConfirmation.Confirmed.class::isInstance)
                    .map(DraftPrConfirmation.Confirmed.class::cast)
                    .findFirst().orElseThrow();
            DraftPrConfirmation.Duplicate duplicate = results.stream()
                    .filter(DraftPrConfirmation.Duplicate.class::isInstance)
                    .map(DraftPrConfirmation.Duplicate.class::cast)
                    .findFirst().orElseThrow();
            assertThat(duplicate.status().id()).isEqualTo(confirmed.operation().id());
            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM github_draft_operations WHERE preview_id=?",
                    Long.class, stored.id())).isEqualTo(1L);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void completedCancellationReturnsStaleOnlyToTheRequester() {
        DraftPrPreviewStore.Stored stored = persistPreview();
        previewStore.cancel(actor, task, stored.id());

        assertThatThrownBy(() -> service.confirm(actor, task, stored.id(), digest, BROWSER, GRANT))
                .isInstanceOfSatisfying(GitCiReadException.class, error -> {
                    assertThat(error.status().value()).isEqualTo(409);
                    assertThat(error.code()).isEqualTo("DRAFT_PREVIEW_STALE");
                });
        assertThatThrownBy(() -> service.confirm(UUID.randomUUID(), task, stored.id(), digest, BROWSER, GRANT))
                .isInstanceOfSatisfying(DraftPrPreviewException.class,
                        error -> assertThat(error.status().value()).isEqualTo(404));
    }

    @Test
    void cancelWinsRaceReturnsStale() throws Exception {
        DraftPrPreviewStore.Stored stored = persistPreview();
        CountDownLatch enteredAdmission = new CountDownLatch(1);
        CountDownLatch releaseAdmission = new CountDownLatch(1);
        doAnswer(invocation -> {
            enteredAdmission.countDown();
            if (!releaseAdmission.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out");
            }
            return admitted;
        }).when(admission).admit(any(DraftPrAdmission.Request.class));

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<DraftPrConfirmation.Result> future = executor.submit(
                    () -> service.confirm(actor, task, stored.id(), digest, BROWSER, GRANT));
            assertThat(enteredAdmission.await(10, TimeUnit.SECONDS)).isTrue();
            previewStore.cancel(actor, task, stored.id());
            releaseAdmission.countDown();
            Throwable failure = futureFailure(future);
            assertThat(failure).isInstanceOfSatisfying(GitCiReadException.class, error -> {
                assertThat(error.status().value()).isEqualTo(409);
                assertThat(error.code()).isEqualTo("DRAFT_PREVIEW_STALE");
            });
            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM github_draft_operations WHERE preview_id=?",
                    Long.class, stored.id())).isZero();
        } finally {
            releaseAdmission.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void confirmWinsRaceMakesCancelConflict() throws Exception {
        DraftPrPreviewStore.Stored stored = persistPreview();
        CountDownLatch lockedPreview = new CountDownLatch(1);
        CountDownLatch releaseConfirmation = new CountDownLatch(1);
        DraftPrOperationStore pausedStore = spy(operationStore);
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            lockedPreview.countDown();
            await(releaseConfirmation);
            return invocation.callRealMethod();
        }).when(pausedStore).create(eq(scope), eq(stored.id()), eq(BASE_SHA), any(Instant.class));
        var pausedConfirmation = new DraftPrConfirmationService(jdbc, transactions, admission,
                pausedStore, oauth, Clock.fixed(NOW, ZoneOffset.UTC));

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<DraftPrConfirmation.Result> confirm = executor.submit(
                    () -> pausedConfirmation.confirm(actor, task, stored.id(), digest, BROWSER, GRANT));
            assertThat(lockedPreview.await(10, TimeUnit.SECONDS)).isTrue();
            Future<Void> cancel = executor.submit(() -> {
                previewStore.cancel(actor, task, stored.id());
                return null;
            });
            releaseConfirmation.countDown();
            assertThat(confirm.get(15, TimeUnit.SECONDS)).isInstanceOf(DraftPrConfirmation.Confirmed.class);
            Throwable failure = futureFailure(cancel);
            assertThat(failure).isInstanceOfSatisfying(DraftPrPreviewException.class, error -> {
                assertThat(error.status().value()).isEqualTo(409);
                assertThat(error.code()).isEqualTo("DRAFT_PR_CONFLICT");
            });
        } finally {
            releaseConfirmation.countDown();
            executor.shutdownNow();
        }
    }

    private enum Action {
        CONFIRM, TRANSITION, RENEW, RESUME, RECOVERY_COMPLETE
    }

    private enum BarrierMutation {
        MEMBERSHIP, ARCHIVAL
    }

    @ParameterizedTest
    @EnumSource(Action.class)
    void accountErasureCanCascadeWhileDraftWriteWaitsForTheActor(Action action) throws Exception {
        var stored = persistPreview();
        var operation = action == Action.CONFIRM ? null : ((DraftPrConfirmation.Confirmed)
                service.confirm(actor, task, stored.id(), digest, BROWSER, GRANT)).operation();
        UUID family = UUID.randomUUID();
        jdbc.execute("CREATE TABLE test_auth_users(id UUID PRIMARY KEY)");
        jdbc.update("INSERT INTO test_auth_users VALUES (?)", actor);
        jdbc.update("UPDATE github_app_flows SET token_envelope=? WHERE id=?",
                oauth.seal(DraftPrAdmission.grantContext(flow, workspace, actor, task, repository,
                        GitHubAppOAuthConfig.hash(BROWSER)), family + ":scoped-provider-token"), flow);

        var auth = mock(AuthApi.class);
        var boards = mock(BoardApi.class);
        var gitCi = mock(GitCiService.class);
        var settings = mock(DraftPrSettingsService.class);
        var readyToErase = new CountDownLatch(1);
        var erasureHasActor = new CountDownLatch(1);
        var confirmationArrived = new CountDownLatch(1);
        var checks = new AtomicInteger();
        when(auth.currentActiveBrowserFamily(actor)).thenAnswer(call -> {
            if (checks.incrementAndGet() == 3) confirmationArrived.countDown();
            return jdbc.query("SELECT id FROM test_auth_users WHERE id=? FOR UPDATE",
                    (rs, row) -> family, actor).stream().findFirst();
        });
        when(auth.lockWorkspaceMembership(actor, workspace)).thenReturn(true);
        when(auth.isWorkspaceMember(actor, workspace)).thenReturn(true);
        when(boards.findTaskWorkspaceId(task)).thenReturn(Optional.of(workspace));
        when(boards.findTaskContextForUpdate(task)).thenReturn(Optional.of(new TaskContext(workspace, board, actor, true)));
        when(boards.findTaskContext(task)).thenReturn(Optional.of(new TaskContext(workspace, board, actor, true)));
        when(gitCi.findDraftAttempt(workspace, task, pipeline)).thenReturn(Optional.of(
                new GitCiService.DraftAttempt(repository, scope.providerRunId(), scope.runAttempt(),
                        scope.failedCommitSha())));
        when(settings.enabled()).thenReturn(true);
        when(settings.lockBinding(workspace, repository)).thenAnswer(call -> jdbc.query("""
                SELECT id FROM repositories WHERE id=? FOR UPDATE
                """, (rs, row) -> new DraftPrSettingsService.Binding(board, "org/repo", "456", 123L,
                "APP", "ACTIVE", 1L, true, 1L), repository).getFirst());
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var realAdmission = spy(new DraftPrAdmission(jdbc, auth, boards, gitCi, settings, oauth,
                mock(GitHubAppCatalog.class), WorkspaceWriteFence.legacyBackwardCompatible(),
                transactions, clock, new SimpleMeterRegistry()));
        doAnswer(call -> {
            Object result = call.callRealMethod();
            readyToErase.countDown();
            await(erasureHasActor);
            return result;
        }).when(realAdmission).admit(request);
        var realConfirmation = new DraftPrConfirmationService(jdbc, transactions, realAdmission,
                operationStore, oauth, clock);
        var realOperations = new DraftPrOperationStore(jdbc, transactions, realAdmission, clock);
        var realRecovery = new DraftPrRecoveryStore(jdbc, transactions, realAdmission, clock);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var draftWrite = executor.submit(() -> {
                if (action == Action.CONFIRM) {
                    return realConfirmation.confirm(actor, task, stored.id(), digest, BROWSER, GRANT);
                }
                var allowance = realAdmission.admit(request);
                var observation = DraftPrRecoveryStore.Observation.of(operation);
                return switch (action) {
                    case TRANSITION -> realOperations.transition(operation.id(), operation.leaseEpoch(),
                            new DraftPrOperation.Update(DraftPrOperation.Stage.CLAIMED,
                                    DraftPrOperation.Stage.TREE_PENDING, null, null, null), request, allowance);
                    case RENEW -> realOperations.renewLease(operation.id(), operation.leaseEpoch(), request, allowance);
                    case RESUME -> realRecovery.resume(operation.id(), observation, request, allowance);
                    case RECOVERY_COMPLETE -> realRecovery.completeVerifiedPullRequest(operation.id(), observation,
                            new DraftPrRecoveryStore.VerifiedPullRequest(1, TREE_SHA, BASE_SHA), request, allowance);
                    case CONFIRM -> throw new AssertionError("Confirmation has its own admission");
                };
            });
            var erasure = executor.submit(() -> {
                // Let provider verification and its local recheck complete before taking the Auth lock.
                await(readyToErase);
                new TransactionTemplate(transactions).executeWithoutResult(status -> {
                    jdbc.execute("SET LOCAL lock_timeout = '2s'");
                    jdbc.queryForObject("SELECT id FROM test_auth_users WHERE id=? FOR UPDATE", UUID.class, actor);
                    erasureHasActor.countDown();
                    await(confirmationArrived);
                    jdbc.update("DELETE FROM github_app_flows WHERE actor_id=?", actor);
                    jdbc.update("DELETE FROM github_draft_operations WHERE actor_id=?", actor);
                    jdbc.update("DELETE FROM test_auth_users WHERE id=?", actor);
                });
                return null;
            });
            erasure.get(10, TimeUnit.SECONDS);
            assertThatThrownBy(() -> draftWrite.get(10, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(GitCiReadException.class);
        }
        assertThat(operationStore.findByPreview(stored.id())).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_draft_previews WHERE id=?",
                Long.class, stored.id())).isZero();
    }

    @Test
    void committedOptOutDuringProviderReadStopsTheNextMutation() throws Exception {
        var preview = persistPreview();
        UUID family = UUID.randomUUID();
        jdbc.update("UPDATE github_app_flows SET token_envelope=? WHERE id=?",
                oauth.seal(DraftPrAdmission.grantContext(flow, workspace, actor, task, repository,
                        GitHubAppOAuthConfig.hash(BROWSER)), family + ":scoped-provider-token"), flow);
        jdbc.update("UPDATE repositories SET board_id=?,draft_enabled=true WHERE id=?", board, repository);
        var auth = mock(AuthApi.class);
        when(auth.currentActiveBrowserFamily(actor)).thenReturn(Optional.of(family));
        when(auth.lockWorkspaceMembership(actor, workspace)).thenReturn(true);
        when(auth.isWorkspaceMember(actor, workspace)).thenReturn(true);
        var boards = mock(BoardApi.class);
        when(boards.findTaskWorkspaceId(task)).thenReturn(Optional.of(workspace));
        when(boards.findTaskContextForUpdate(task)).thenReturn(Optional.of(new TaskContext(workspace, board, actor, true)));
        when(boards.findTaskContext(task)).thenReturn(Optional.of(new TaskContext(workspace, board, actor, true)));
        var gitCi = mock(GitCiService.class);
        when(gitCi.findDraftAttempt(workspace, task, pipeline)).thenReturn(Optional.of(
                new GitCiService.DraftAttempt(repository, scope.providerRunId(), scope.runAttempt(),
                        scope.failedCommitSha())));
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var metrics = new SimpleMeterRegistry();
        var fence = WorkspaceWriteFence.legacyBackwardCompatible();
        var settings = new DraftPrSettingsService(jdbc, auth, oauth, fence, transactions, metrics, true);
        var realAdmission = new DraftPrAdmission(jdbc, auth, boards, gitCi, settings, oauth,
                mock(GitHubAppCatalog.class), fence, transactions, clock, metrics);
        var realOperations = new DraftPrOperationStore(jdbc, transactions, realAdmission, clock);
        var confirmation = new DraftPrConfirmationService(jdbc, transactions, realAdmission,
                realOperations, oauth, clock);

        var treeReadStarted = new CountDownLatch(1);
        var optOutCommitted = new CountDownLatch(1);
        var json = new ObjectMapper();
        GitHubAppTransport.Exchange exchange = (path, credential, body, timeout) -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(body).as("provider mutation after opt-out").isNull();
            String response = switch (path) {
                case "/repos/org/repo" -> """
                        {"id":456,"full_name":"org/repo","default_branch":"main"}
                        """;
                case "/repos/org/repo/git/ref/heads/main" -> """
                        {"ref":"refs/heads/main","object":{"type":"commit","sha":"%s"}}
                        """.formatted(BASE_SHA);
                case "/repos/org/repo/git/commits/" + BASE_SHA -> """
                        {"sha":"%s","tree":{"sha":"%s"}}
                        """.formatted(BASE_SHA, TREE_SHA);
                case "/repos/org/repo/git/trees/" + TREE_SHA + "?recursive=1" -> {
                    treeReadStarted.countDown();
                    await(optOutCommitted);
                    yield """
                            {"sha":"%s","truncated":false,"tree":[
                                {"path":"src","mode":"040000","type":"tree","sha":"%s"},
                                {"path":"src/a.txt","mode":"100644","type":"blob","sha":"%s"}]}
                            """.formatted(TREE_SHA, "d".repeat(40), "e".repeat(40));
                }
                default -> throw new AssertionError("Unexpected read " + path);
            };
            return new GitHubAppTransport.Reply(json.readTree(response), false);
        };
        var gitObjects = new DraftPrGitObjects(exchange);
        var publish = new DraftPrPublishService(confirmation, realOperations, realAdmission,
                gitObjects, new DraftPrPublishClient(gitObjects, exchange),
                new GitCiReadRateLimiter(10, 60), clock, metrics);

        try (var executor = Executors.newSingleThreadExecutor()) {
            var result = executor.submit(() -> publish.confirm(actor, task, preview.id(), digest, BROWSER, GRANT));
            try {
                await(treeReadStarted);
                new TransactionTemplate(transactions).executeWithoutResult(status -> {
                    jdbc.execute("SET LOCAL lock_timeout = '2s'");
                    jdbc.update("UPDATE repositories SET draft_enabled=false,opt_in_revision=2 WHERE id=?", repository);
                });
            } finally {
                optOutCommitted.countDown();
            }
            assertThat(futureFailure(result)).isInstanceOfSatisfying(GitCiReadException.class,
                    failure -> assertThat(failure.code()).isEqualTo("DRAFT_PR_DISABLED"));
        }
        assertThat(realOperations.findByPreview(preview.id()).orElseThrow().stage())
                .isEqualTo(DraftPrOperation.Stage.CLAIMED);
    }

    @Test
    void outboundMutationRequiresCurrentAdmissionExactPendingStageAndLiveLease() {
        var stored = persistPreview();
        var confirmed = (DraftPrConfirmation.Confirmed)
                service.confirm(actor, task, stored.id(), digest, BROWSER, GRANT);
        var pending = operationStore.transition(confirmed.operation().id(), 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.CLAIMED, DraftPrOperation.Stage.TREE_PENDING,
                null, null, null), request, admitted);
        operationStore.requireMutationAllowed(pending.id(), 1L, pending.stage(), request, admitted);
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThatThrownBy(() -> operationStore.requireMutationAllowed(
                pending.id(), 1L, DraftPrOperation.Stage.REF_PENDING, request, admitted))
                .isInstanceOf(DraftPrPreviewException.class);
        var expired = new DraftPrOperationStore(jdbc, transactions, admission,
                Clock.fixed(pending.leaseUntil(), ZoneOffset.UTC));
        assertThatThrownBy(() -> expired.requireMutationAllowed(
                pending.id(), 1L, pending.stage(), request, admitted))
                .isInstanceOf(DraftPrPreviewException.class);
        doAnswer(call -> { throw GitCiReadException.draftAccessDenied(); })
                .when(admission).requireCurrent(request, admitted);
        assertThatThrownBy(() -> operationStore.requireMutationAllowed(
                pending.id(), 1L, pending.stage(), request, admitted))
                .isInstanceOf(GitCiReadException.class);
    }

    @ParameterizedTest
    @EnumSource(BarrierMutation.class)
    void revocationCommittedAfterGuardFirstReadBlocksDispatch(BarrierMutation mutation) throws Exception {
        var preview = persistPreview();
        UUID family = UUID.randomUUID();
        jdbc.update("UPDATE github_app_flows SET token_envelope=? WHERE id=?",
                oauth.seal(DraftPrAdmission.grantContext(flow, workspace, actor, task, repository,
                        GitHubAppOAuthConfig.hash(BROWSER)), family + ":scoped-provider-token"), flow);
        jdbc.update("UPDATE repositories SET board_id=?,draft_enabled=true,opt_in_revision=1 WHERE id=?",
                board, repository);
        jdbc.execute("CREATE TABLE test_auth_members(user_id UUID, workspace_id UUID, PRIMARY KEY(user_id, workspace_id))");
        jdbc.update("INSERT INTO test_auth_members VALUES (?,?)", actor, workspace);
        jdbc.execute("""
                CREATE TABLE test_board_tasks(id UUID PRIMARY KEY, workspace_id UUID, board_id UUID, active BOOLEAN)
                """);
        jdbc.update("INSERT INTO test_board_tasks VALUES (?,?,?,true)", task, workspace, board);

        var auth = mock(AuthApi.class);
        var boards = mock(BoardApi.class);
        var gitCi = mock(GitCiService.class);
        var gate = new AtomicBoolean(false);
        var firstRead = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(auth.currentActiveBrowserFamily(actor)).thenAnswer(call -> {
            if (gate.get()) firstRead.countDown();
            return Optional.of(family);
        });
        when(auth.lockWorkspaceMembership(actor, workspace)).thenAnswer(call -> {
            if (mutation == BarrierMutation.MEMBERSHIP && gate.get()) await(release);
            return !jdbc.query("SELECT 1 FROM test_auth_members WHERE user_id=? AND workspace_id=? FOR UPDATE",
                    (rs, row) -> 1, actor, workspace).isEmpty();
        });
        when(boards.findTaskWorkspaceId(task)).thenReturn(Optional.of(workspace));
        when(boards.findTaskContextForUpdate(task)).thenAnswer(call -> {
            if (mutation == BarrierMutation.ARCHIVAL && gate.get()) await(release);
            return jdbc.query("SELECT workspace_id,board_id,active FROM test_board_tasks WHERE id=? FOR UPDATE",
                    (rs, row) -> new TaskContext(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                            null, rs.getBoolean(3)), task).stream().findFirst();
        });
        when(gitCi.findDraftAttempt(workspace, task, pipeline)).thenReturn(Optional.of(
                new GitCiService.DraftAttempt(repository, scope.providerRunId(), scope.runAttempt(),
                        scope.failedCommitSha())));
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var metrics = new SimpleMeterRegistry();
        var fence = WorkspaceWriteFence.legacyBackwardCompatible();
        var settings = new DraftPrSettingsService(jdbc, auth, oauth, fence, transactions, metrics, true);
        var realAdmission = new DraftPrAdmission(jdbc, auth, boards, gitCi, settings, oauth,
                mock(GitHubAppCatalog.class), fence, transactions, clock, metrics);
        var realOperations = new DraftPrOperationStore(jdbc, transactions, realAdmission, clock);
        var confirmation = new DraftPrConfirmationService(jdbc, transactions, realAdmission,
                realOperations, oauth, clock);

        var confirmed = (DraftPrConfirmation.Confirmed)
                confirmation.confirm(actor, task, preview.id(), digest, BROWSER, GRANT);
        var allowance = realAdmission.admit(request);
        var pending = realOperations.transition(confirmed.operation().id(),
                confirmed.operation().leaseEpoch(), new DraftPrOperation.Update(
                        DraftPrOperation.Stage.CLAIMED, DraftPrOperation.Stage.TREE_PENDING,
                        null, null, null), request, allowance);

        gate.set(true);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var guarded = executor.submit(() -> {
                realOperations.requireMutationAllowed(pending.id(), pending.leaseEpoch(),
                        pending.stage(), request, allowance);
                return null;
            });
            await(firstRead);
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                if (mutation == BarrierMutation.MEMBERSHIP) {
                    jdbc.update("DELETE FROM test_auth_members WHERE user_id=? AND workspace_id=?", actor, workspace);
                } else {
                    jdbc.update("UPDATE test_board_tasks SET active=false WHERE id=?", task);
                }
            });
            release.countDown();
            assertThat(futureFailure(guarded)).isInstanceOf(GitCiReadException.class);
        }
        DraftPrOperation.Status retained = realOperations.findByPreview(preview.id()).orElseThrow();
        assertThat(retained.stage()).isEqualTo(DraftPrOperation.Stage.TREE_PENDING);
        assertThat(retained.leaseEpoch()).isEqualTo(pending.leaseEpoch());
    }

    @Test
    void clockAtLeaseDeadlineBeforeDispatchRecordsNoDecision() {
        var stored = persistPreview();
        var confirmed = (DraftPrConfirmation.Confirmed)
                service.confirm(actor, task, stored.id(), digest, BROWSER, GRANT);
        var pending = operationStore.transition(confirmed.operation().id(), 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.CLAIMED, DraftPrOperation.Stage.TREE_PENDING,
                null, null, null), request, admitted);
        Clock late = mock(Clock.class);
        when(late.instant()).thenReturn(NOW.plusSeconds(30));
        var lateStore = new DraftPrOperationStore(jdbc, transactions, admission, late);
        assertThatThrownBy(() -> lateStore.requireMutationAllowed(
                pending.id(), pending.leaseEpoch(), pending.stage(), request, admitted))
                .isInstanceOf(DraftPrPreviewException.class);
        assertThat(operationStore.findByPreview(stored.id()).orElseThrow().leaseEpoch())
                .isEqualTo(pending.leaseEpoch());
    }

    @Test
    void dispatchedMutationRetainsVerifiedOutcomeAfterAdmissionEnds() {
        var stored = persistPreview();
        var confirmed = (DraftPrConfirmation.Confirmed)
                service.confirm(actor, task, stored.id(), digest, BROWSER, GRANT);
        var pending = operationStore.transition(confirmed.operation().id(), 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.CLAIMED, DraftPrOperation.Stage.TREE_PENDING,
                null, null, null), request, admitted);
        operationStore.requireMutationAllowed(
                pending.id(), pending.leaseEpoch(), pending.stage(), request, admitted);
        var ready = operationStore.recordOutcome(pending, new DraftPrOperation.Update(
                DraftPrOperation.Stage.TREE_PENDING, DraftPrOperation.Stage.TREE_READY,
                TREE_SHA, null, null), null);
        assertThat(ready.stage()).isEqualTo(DraftPrOperation.Stage.TREE_READY);
        assertThat(ready.leaseEpoch()).isEqualTo(pending.leaseEpoch() + 1);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    @Test
    void v47OperationTriggerProtectsEstablishedMetadata() {
        DraftPrPreviewStore.Stored stored = persistPreview();
        DraftPrConfirmation.Confirmed confirmed = (DraftPrConfirmation.Confirmed)
                service.confirm(actor, task, stored.id(), digest, BROWSER, GRANT);
        UUID operationId = confirmed.operation().id();

        assertThatThrownBy(() -> jdbc.update(
                "UPDATE github_draft_operations SET base_ref='other' WHERE id=?", operationId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE github_draft_operations SET digest=? WHERE id=?", "0".repeat(64), operationId))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("UPDATE github_draft_operations SET pr_number=42 WHERE id=?", operationId);
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE github_draft_operations SET pr_number=43 WHERE id=?", operationId))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("UPDATE github_draft_operations SET stage='SUCCEEDED',pr_url=? WHERE id=?",
                "https://github.com/org/repo/pull/42", operationId);
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE github_draft_operations SET pr_url=? WHERE id=?",
                "https://github.com/org/repo/pull/43", operationId))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void fencedTransitionsWorkWithV47OperationTrigger() {
        DraftPrPreviewStore.Stored stored = persistPreview();
        DraftPrConfirmation.Confirmed confirmed = (DraftPrConfirmation.Confirmed)
                service.confirm(actor, task, stored.id(), digest, BROWSER, GRANT);
        UUID operationId = confirmed.operation().id();
        String tree = "1".repeat(40);
        String commit = "2".repeat(40);

        operationStore.transition(operationId, 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.CLAIMED, DraftPrOperation.Stage.TREE_PENDING,
                null, null, null), request, admitted);
        operationStore.transition(operationId, 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.TREE_PENDING, DraftPrOperation.Stage.TREE_READY,
                tree, null, null), request, admitted);
        operationStore.transition(operationId, 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.TREE_READY, DraftPrOperation.Stage.COMMIT_PENDING,
                null, null, null), request, admitted);
        operationStore.transition(operationId, 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.COMMIT_PENDING, DraftPrOperation.Stage.COMMIT_READY,
                null, commit, null), request, admitted);
        operationStore.transition(operationId, 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.COMMIT_READY, DraftPrOperation.Stage.REF_PENDING,
                null, null, null), request, admitted);
        operationStore.transition(operationId, 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.REF_PENDING, DraftPrOperation.Stage.REF_READY,
                null, null, null), request, admitted);
        operationStore.transition(operationId, 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.REF_READY, DraftPrOperation.Stage.PR_PENDING,
                null, null, null), request, admitted);
        operationStore.transition(operationId, 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.PR_PENDING, DraftPrOperation.Stage.PR_READY,
                null, null, 88L), request, admitted);
        DraftPrOperation.Status succeeded = operationStore.transition(operationId, 1L,
                new DraftPrOperation.Update(DraftPrOperation.Stage.PR_READY,
                        DraftPrOperation.Stage.SUCCEEDED, null, null, null), request, admitted);

        assertThat(succeeded.stage()).isEqualTo(DraftPrOperation.Stage.SUCCEEDED);
        assertThat(succeeded.terminalAt()).isEqualTo(NOW);
        assertThat(succeeded.expectedTreeSha()).isEqualTo(tree);
        assertThat(succeeded.expectedCommitSha()).isEqualTo(commit);
        assertThat(succeeded.prNumber()).isEqualTo(88L);
        assertThatThrownBy(() -> operationStore.transition(operationId, 1L,
                new DraftPrOperation.Update(DraftPrOperation.Stage.SUCCEEDED,
                        DraftPrOperation.Stage.RECONCILIATION_REQUIRED, null, null, null),
                request, admitted)).isInstanceOf(DraftPrPreviewException.class);
    }

    private DraftPrPreviewStore.Stored persistPreview() {
        byte[] before = "café\n".getBytes(StandardCharsets.UTF_8);
        DraftPrPatch.Result patch = DraftPrPatch.parse(DIFF).apply(Map.of("src/a.txt", before));
        digest = patch.digest();
        DraftPrBaseClient.Base base = new DraftPrBaseClient.Base(
                "main", BASE_SHA, TREE_SHA, Map.of("src/a.txt", before));
        return previewStore.save(request, admitted, patch, base);
    }

    private void recreateSchema() {
        jdbc.execute("""
                CREATE TABLE repositories(
                    id UUID PRIMARY KEY,
                    workspace_id UUID NOT NULL,
                    board_id UUID,
                    provider VARCHAR(20) DEFAULT 'GITHUB',
                    name VARCHAR(255) DEFAULT 'org/repo',
                    remote_repo_id VARCHAR(30) DEFAULT '456',
                    installation_id BIGINT DEFAULT 123,
                    connection_mode VARCHAR(20) DEFAULT 'APP',
                    app_access VARCHAR(20) DEFAULT 'ACTIVE',
                    binding_revision BIGINT DEFAULT 1,
                    draft_enabled BOOLEAN DEFAULT FALSE,
                    opt_in_revision BIGINT DEFAULT 1,
                    UNIQUE(id,workspace_id))
                """);
        jdbc.execute("""
                CREATE TABLE github_app_flows(
                    id UUID PRIMARY KEY,
                    workspace_id UUID NOT NULL,
                    actor_id UUID NOT NULL,
                    intent VARCHAR(12) NOT NULL,
                    state_hash VARCHAR(64) NOT NULL UNIQUE,
                    browser_hash VARCHAR(64) NOT NULL,
                    continuation_hash VARCHAR(64) UNIQUE,
                    consumed_at TIMESTAMPTZ,
                    repository_id UUID,
                    task_id UUID,
                    verifier_envelope BYTEA,
                    token_envelope BYTEA,
                    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                    expires_at TIMESTAMPTZ NOT NULL,
                    FOREIGN KEY(repository_id,workspace_id) REFERENCES repositories(id,workspace_id) ON DELETE CASCADE,
                    UNIQUE(id,expires_at,repository_id,task_id))
                """);
        jdbc.execute("""
                CREATE TABLE github_draft_previews(
                    id UUID PRIMARY KEY,
                    flow_id UUID NOT NULL,
                    repository_id UUID NOT NULL,
                    task_id UUID NOT NULL,
                    grant_expires_at TIMESTAMPTZ NOT NULL,
                    pipeline_id UUID NOT NULL,
                    run_attempt INTEGER NOT NULL,
                    binding_revision BIGINT NOT NULL,
                    opt_in_revision BIGINT NOT NULL,
                    base_ref VARCHAR(1024) NOT NULL,
                    base_sha VARCHAR(40) NOT NULL,
                    base_tree_sha VARCHAR(40) NOT NULL,
                    digest VARCHAR(64) NOT NULL,
                    file_count SMALLINT NOT NULL,
                    diff_bytes INTEGER NOT NULL,
                    patch_envelope BYTEA,
                    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                    expires_at TIMESTAMPTZ NOT NULL,
                    FOREIGN KEY(flow_id,grant_expires_at,repository_id,task_id)
                        REFERENCES github_app_flows(id,expires_at,repository_id,task_id) ON DELETE CASCADE)
                """);
        jdbc.execute("""
                CREATE TABLE github_draft_operations(
                    id UUID PRIMARY KEY,
                    preview_id UUID NOT NULL UNIQUE,
                    workspace_id UUID NOT NULL,
                    repository_id UUID NOT NULL,
                    task_id UUID NOT NULL,
                    actor_id UUID NOT NULL,
                    binding_revision BIGINT NOT NULL,
                    base_sha VARCHAR(40) NOT NULL,
                    expected_tree_sha VARCHAR(40),
                    expected_commit_sha VARCHAR(40),
                    pr_number BIGINT, base_ref VARCHAR(1024), digest VARCHAR(64),
                    pr_url VARCHAR(320), reconciliation_from VARCHAR(32),
                    stage VARCHAR(32) NOT NULL,
                    lease_epoch BIGINT NOT NULL DEFAULT 0,
                    lease_until TIMESTAMPTZ,
                    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                    resume_until TIMESTAMPTZ NOT NULL,
                    terminal_at TIMESTAMPTZ,
                    FOREIGN KEY(repository_id,workspace_id) REFERENCES repositories(id,workspace_id) ON DELETE CASCADE)
                """);
        jdbc.execute("""
                CREATE FUNCTION github_guard_preview() RETURNS TRIGGER LANGUAGE plpgsql AS $$
                BEGIN
                    IF OLD.patch_envelope IS NOT NULL AND NEW.patch_envelope IS NULL
                        AND (to_jsonb(NEW) - 'patch_envelope') = (to_jsonb(OLD) - 'patch_envelope')
                    THEN
                        RETURN NEW;
                    END IF;
                    RAISE EXCEPTION 'Reviewed draft is immutable' USING ERRCODE = '23514';
                END;
                $$
                """);
        jdbc.execute("""
                CREATE TRIGGER trg_github_preview BEFORE UPDATE ON github_draft_previews
                    FOR EACH ROW EXECUTE FUNCTION github_guard_preview()
                """);
        jdbc.execute("""
                CREATE FUNCTION github_guard_operation() RETURNS TRIGGER LANGUAGE plpgsql AS $$
                BEGIN
                    IF (NEW.id, NEW.preview_id, NEW.workspace_id, NEW.repository_id, NEW.task_id, NEW.actor_id,
                        NEW.binding_revision, NEW.base_sha, NEW.created_at, NEW.resume_until, NEW.base_ref, NEW.digest)
                        IS DISTINCT FROM
                       (OLD.id, OLD.preview_id, OLD.workspace_id, OLD.repository_id, OLD.task_id, OLD.actor_id,
                        OLD.binding_revision, OLD.base_sha, OLD.created_at, OLD.resume_until, OLD.base_ref, OLD.digest)
                       OR (OLD.pr_url IS NOT NULL AND NEW.pr_url IS DISTINCT FROM OLD.pr_url)
                       OR (OLD.pr_number IS NOT NULL AND NEW.pr_number IS DISTINCT FROM OLD.pr_number)
                       OR (OLD.terminal_at IS NOT NULL AND NEW.terminal_at IS DISTINCT FROM OLD.terminal_at)
                       OR NEW.lease_epoch < OLD.lease_epoch
                    THEN
                        RAISE EXCEPTION 'Draft scope, deadline or fence violation' USING ERRCODE = '23514';
                    END IF;
                    RETURN NEW;
                END;
                $$
                """);
        jdbc.execute("""
                CREATE TRIGGER trg_github_draft_operation BEFORE UPDATE ON github_draft_operations
                    FOR EACH ROW EXECUTE FUNCTION github_guard_operation()
                """);
    }

    private static Throwable futureFailure(Future<?> future) throws Exception {
        try {
            future.get(15, TimeUnit.SECONDS);
            throw new AssertionError("Expected future failure");
        } catch (ExecutionException failure) {
            return failure.getCause();
        }
    }
}
