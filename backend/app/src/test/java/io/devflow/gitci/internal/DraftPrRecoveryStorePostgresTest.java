package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.devflow.testsupport.SharedPostgresDatabase;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class DraftPrRecoveryStorePostgresTest extends SharedPostgresDatabase {
    private final Database DB = newPostgresDatabase();
    private static final String BROWSER = "b".repeat(43);
    private static final String GRANT = "g".repeat(43);
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");
    private static final String BASE_SHA = "a".repeat(40);
    private static final String TREE_SHA = "c".repeat(40);
    private static final String COMMIT_SHA = "d".repeat(40);

    private final UUID actor = UUID.randomUUID();
    private final UUID workspace = UUID.randomUUID();
    private final UUID board = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();
    private final UUID pipeline = UUID.randomUUID();
    private final UUID repository = UUID.randomUUID();
    private final UUID flow = UUID.randomUUID();
    private final UUID preview = UUID.randomUUID();
    private final UUID operation = UUID.randomUUID();

    private JdbcTemplate jdbc;
    private DataSourceTransactionManager transactions;
    private MutableClock clock;
    private DraftPrAdmission admission;
    private DraftPrAdmission.Admitted admitted;
    private DraftPrAdmission.Scope scope;
    private DraftPrAdmission.Request request;
    private DraftPrRecoveryStore recovery;
    private DraftPrOperationStore operations;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource data = new DriverManagerDataSource(
                DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
        data.setDriverClassName(DB.getDriverClassName());
        jdbc = new JdbcTemplate(data);
        transactions = new DataSourceTransactionManager(data);
        recreateSchema();

        clock = new MutableClock(NOW, ZoneOffset.UTC);
        Instant grantExpires = NOW.plusSeconds(900);
        scope = new DraftPrAdmission.Scope(actor, workspace, board, task, pipeline, "789", 2,
                "f".repeat(40), repository, 456L, 123L, "org/repo", 1L, 1L, flow, grantExpires);
        request = new DraftPrAdmission.Request(actor, task, pipeline, BROWSER, GRANT);

        admission = mock(DraftPrAdmission.class);
        admitted = mock(DraftPrAdmission.Admitted.class);
        when(admitted.scope()).thenReturn(scope);
        when(admission.admit(any(DraftPrAdmission.Request.class))).thenReturn(admitted);
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            return null;
        }).when(admission).requireCurrent(any(DraftPrAdmission.Request.class), any());

        recovery = new DraftPrRecoveryStore(jdbc, transactions, admission, clock);
        operations = new DraftPrOperationStore(jdbc, transactions, admission, clock);
    }

    @Test
    void expiredLeaseIsTakenOverAndOldFenceIsRejected() {
        seed(DraftPrOperation.Stage.CLAIMED, null, null, null,
                NOW.plusSeconds(30), NOW.plusSeconds(300), NOW.plusSeconds(900), NOW.minusSeconds(60));
        clock.set(NOW.plusSeconds(31));

        DraftPrRecoveryStore.ResumeGrant resumed = recovery.resume(operation, observation(
                1L, DraftPrOperation.Stage.CLAIMED, null, null, null), request, admitted);

        assertThat(resumed.operation().stage()).isEqualTo(DraftPrOperation.Stage.CLAIMED);
        assertThat(resumed.operation().leaseEpoch()).isEqualTo(2L);
        assertThat(resumed.operation().leaseUntil()).isAfter(clock.instant());
        assertThat(resumed.preview().id()).isEqualTo(preview);
        assertThat(resumed.preview().baseSha()).isEqualTo(BASE_SHA);
        assertThat(resumed.scope()).isSameAs(scope);

        assertThatThrownBy(() -> operations.transition(operation, 1L,
                new DraftPrOperation.Update(DraftPrOperation.Stage.CLAIMED,
                        DraftPrOperation.Stage.TREE_PENDING, null, null, null),
                request, admitted))
                .isInstanceOfSatisfying(DraftPrPreviewException.class,
                        error -> assertThat(error.code()).isEqualTo("DRAFT_PR_CONFLICT"));

        DraftPrOperation.Status advanced = operations.transition(operation, 2L,
                new DraftPrOperation.Update(DraftPrOperation.Stage.CLAIMED,
                        DraftPrOperation.Stage.TREE_PENDING, null, null, null),
                request, admitted);
        assertThat(advanced.stage()).isEqualTo(DraftPrOperation.Stage.TREE_PENDING);
    }

    @Test
    void provenRefProgressFencesLateResultFromTheExpiredLease() {
        seed(DraftPrOperation.Stage.REF_PENDING, TREE_SHA, COMMIT_SHA, null,
                NOW.plusSeconds(30), NOW.plusSeconds(300), NOW.plusSeconds(900), NOW.minusSeconds(60));
        DraftPrOperation.Status pending = operations.findByPreview(preview).orElseThrow();
        clock.set(NOW.plusSeconds(31));
        DraftPrReconciliation.Progress progress = new DraftPrReconciliation.Progress(
                DraftPrOperation.Stage.REF_READY, TREE_SHA, COMMIT_SHA);

        DraftPrOperation.Status proven = recovery.advanceObservedProgress(pending, progress);
        assertThat(proven.stage()).isEqualTo(DraftPrOperation.Stage.REF_READY);
        assertThat(proven.leaseEpoch()).isEqualTo(2L);
        assertThatThrownBy(() -> operations.recordOutcome(pending,
                new DraftPrOperation.Update(DraftPrOperation.Stage.REF_PENDING,
                        DraftPrOperation.Stage.REF_READY, null, null, null), null))
                .isInstanceOf(DraftPrPreviewException.class);
        assertThat(operations.findByPreview(preview)).contains(proven);
    }

    @Test
    void concurrentResumeHasSingleWinner() throws Exception {
        seed(DraftPrOperation.Stage.TREE_READY, TREE_SHA, null, null,
                NOW.plusSeconds(30), NOW.plusSeconds(300), NOW.plusSeconds(900), NOW.minusSeconds(60));
        clock.set(NOW.plusSeconds(31));
        DraftPrRecoveryStore.Observation observed = observation(
                1L, DraftPrOperation.Stage.TREE_READY, TREE_SHA, null, null);

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Attempt> first = executor.submit(() -> attempt(start, observed));
            Future<Attempt> second = executor.submit(() -> attempt(start, observed));
            start.countDown();

            List<Attempt> attempts = List.of(
                    first.get(15, TimeUnit.SECONDS),
                    second.get(15, TimeUnit.SECONDS));
            assertThat(attempts.stream().map(Attempt::success).filter(Boolean::booleanValue).count()).isEqualTo(1L);
        } finally {
            executor.shutdownNow();
        }

        assertThat(jdbc.queryForObject(
                "SELECT lease_epoch FROM github_draft_operations WHERE id=?",
                Long.class, operation)).isEqualTo(2L);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM github_draft_operations WHERE id=? AND lease_epoch=2",
                Long.class, operation)).isEqualTo(1L);
    }

    @Test
    void staleObservationAndLiveLeaseAreRejected() {
        seed(DraftPrOperation.Stage.TREE_READY, TREE_SHA, null, null,
                NOW.plusSeconds(60), NOW.plusSeconds(300), NOW.plusSeconds(900), NOW.minusSeconds(60));
        clock.set(NOW.plusSeconds(30));

        assertThatThrownBy(() -> recovery.resume(operation,
                observation(1L, DraftPrOperation.Stage.TREE_READY, TREE_SHA, null, null),
                request, admitted))
                .isInstanceOfSatisfying(DraftPrPreviewException.class,
                        error -> assertThat(error.code()).isEqualTo("DRAFT_PR_CONFLICT"));

        clock.set(NOW.plusSeconds(61));
        assertThatThrownBy(() -> recovery.resume(operation,
                observation(1L, DraftPrOperation.Stage.TREE_READY, COMMIT_SHA, null, null),
                request, admitted))
                .isInstanceOfSatisfying(DraftPrPreviewException.class,
                        error -> assertThat(error.code()).isEqualTo("DRAFT_PR_CONFLICT"));
        assertThatThrownBy(() -> recovery.resume(operation,
                observation(2L, DraftPrOperation.Stage.TREE_READY, TREE_SHA, null, null),
                request, admitted))
                .isInstanceOfSatisfying(DraftPrPreviewException.class,
                        error -> assertThat(error.code()).isEqualTo("DRAFT_PR_CONFLICT"));
    }

    @Test
    void unsafeStageAndExpiredPreviewAreRejected() {
        seed(DraftPrOperation.Stage.PR_PENDING, TREE_SHA, COMMIT_SHA, null,
                NOW.plusSeconds(30), NOW.plusSeconds(300), NOW.plusSeconds(900), NOW.minusSeconds(60));
        clock.set(NOW.plusSeconds(31));

        assertThatThrownBy(() -> recovery.resume(operation,
                observation(1L, DraftPrOperation.Stage.PR_PENDING, TREE_SHA, COMMIT_SHA, null),
                request, admitted))
                .isInstanceOfSatisfying(DraftPrPreviewException.class,
                        error -> assertThat(error.code()).isEqualTo("DRAFT_PR_CONFLICT"));
        assertThat(jdbc.queryForObject(
                "SELECT lease_epoch FROM github_draft_operations WHERE id=?",
                Long.class, operation)).isEqualTo(1L);

        assertThatThrownBy(() -> recovery.resume(operation,
                observation(1L, DraftPrOperation.Stage.RECONCILIATION_REQUIRED,
                        TREE_SHA, COMMIT_SHA, null),
                request, admitted))
                .isInstanceOfSatisfying(DraftPrPreviewException.class,
                        error -> assertThat(error.code()).isEqualTo("DRAFT_PR_CONFLICT"));

        clock.set(NOW.plusSeconds(301));
        assertThatThrownBy(() -> recovery.resume(operation,
                observation(1L, DraftPrOperation.Stage.PR_PENDING, TREE_SHA, COMMIT_SHA, null),
                request, admitted))
                .isInstanceOfSatisfying(GitCiReadException.class,
                        error -> assertThat(error.code()).isEqualTo("DRAFT_PREVIEW_STALE"));
        assertThat(jdbc.queryForObject(
                "SELECT lease_epoch FROM github_draft_operations WHERE id=?",
                Long.class, operation)).isEqualTo(1L);
    }

    @Test
    void verifiedExistingPullRequestCompletesAfterExpiryIdempotently() {
        seed(DraftPrOperation.Stage.PR_PENDING, TREE_SHA, COMMIT_SHA, null,
                NOW.plusSeconds(30), NOW.plusSeconds(300), NOW.plusSeconds(900), NOW.minusSeconds(60));
        clock.set(NOW.plusSeconds(400));
        DraftPrRecoveryStore.VerifiedPullRequest verified =
                new DraftPrRecoveryStore.VerifiedPullRequest(77L, TREE_SHA, COMMIT_SHA);

        DraftPrOperation.Status completed = recovery.completeVerifiedPullRequest(operation,
                observation(1L, DraftPrOperation.Stage.PR_PENDING, TREE_SHA, COMMIT_SHA, null),
                verified, request, admitted);

        assertThat(completed.stage()).isEqualTo(DraftPrOperation.Stage.SUCCEEDED);
        assertThat(completed.prNumber()).isEqualTo(77L);
        assertThat(completed.terminalAt()).isEqualTo(NOW.plusSeconds(300));
        assertThat(completed.leaseUntil()).isNull();

        Instant firstTerminal = completed.terminalAt();
        clock.set(NOW.plusSeconds(420));
        DraftPrOperation.Status repeated = recovery.completeVerifiedPullRequest(operation,
                DraftPrRecoveryStore.Observation.of(completed),
                verified, request, admitted);
        assertThat(repeated.terminalAt()).isEqualTo(firstTerminal);
        assertThat(repeated.prNumber()).isEqualTo(77L);

        assertThatThrownBy(() -> recovery.completeVerifiedPullRequest(operation,
                DraftPrRecoveryStore.Observation.of(completed),
                new DraftPrRecoveryStore.VerifiedPullRequest(78L, TREE_SHA, COMMIT_SHA),
                request, admitted))
                .isInstanceOfSatisfying(DraftPrPreviewException.class,
                        error -> assertThat(error.code()).isEqualTo("DRAFT_PR_CONFLICT"));
    }

    @Test
    void failedOutcomePersistenceRollsBackAndRetainsRecoverablePendingStage() {
        seed(DraftPrOperation.Stage.PR_PENDING, TREE_SHA, COMMIT_SHA, null,
                NOW.plusSeconds(30), NOW.plusSeconds(300), NOW.plusSeconds(900), NOW.minusSeconds(60));
        DraftPrOperation.Status pending = operations.findByPreview(preview).orElseThrow();
        jdbc.execute("ALTER TABLE github_draft_operations ADD CONSTRAINT fault_no_success CHECK (stage <> 'SUCCEEDED')");

        assertThatThrownBy(() -> operations.recordOutcome(pending,
                new DraftPrOperation.Update(DraftPrOperation.Stage.PR_PENDING,
                        DraftPrOperation.Stage.SUCCEEDED, null, null, 77L),
                "https://github.com/org/repo/pull/77"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(operations.findByPreview(preview)).contains(pending);
        jdbc.execute("ALTER TABLE github_draft_operations DROP CONSTRAINT fault_no_success");

        clock.set(NOW.plusSeconds(400));
        DraftPrOperation.Status completed = recovery.completeVerifiedPullRequest(operation,
                DraftPrRecoveryStore.Observation.of(pending),
                new DraftPrRecoveryStore.VerifiedPullRequest(77L, TREE_SHA, COMMIT_SHA,
                        "https://github.com/org/repo/pull/77"), request, admitted);
        assertThat(completed.stage()).isEqualTo(DraftPrOperation.Stage.SUCCEEDED);
        assertThat(completed.prUrl()).isEqualTo("https://github.com/org/repo/pull/77");
    }

    @Test
    void cleanupDeletesPreviewAtExpiryButKeepsOperationWithinRetention() {
        Instant dbNow = dbNow();
        Instant resumeUntil = dbNow.minusSeconds(120);
        seed(DraftPrOperation.Stage.RECONCILIATION_REQUIRED, TREE_SHA, COMMIT_SHA, null,
                null, resumeUntil, dbNow.plusSeconds(3600), resumeUntil.minusSeconds(60));

        DraftPrOperation.Status before = operations.status(actor, task, operation).orElseThrow();
        GitHubAppCleanup cleanup = new GitHubAppCleanup(
                jdbc, mock(WorkspaceWriteFence.class), transactions);
        cleanup.clean();

        assertThat(count("github_draft_previews", preview)).isZero();
        assertThat(count("github_draft_operations", operation)).isEqualTo(1L);
        assertThat(count("github_app_flows", flow)).isEqualTo(1L);
        DraftPrOperation.Status after = operations.status(actor, task, operation).orElseThrow();
        assertThat(after.resumeUntil()).isEqualTo(before.resumeUntil());
    }

    @Test
    void cleanupPurgesOperationAfterThirtyDays() {
        Instant dbNow = dbNow();
        Instant expired = dbNow.minus(Duration.ofHours(721));
        seed(DraftPrOperation.Stage.RECONCILIATION_REQUIRED, TREE_SHA, COMMIT_SHA, null,
                null, expired, expired, expired.minusSeconds(60));

        new GitHubAppCleanup(jdbc, mock(WorkspaceWriteFence.class), transactions).clean();

        assertThat(count("github_draft_operations", operation)).isZero();
        assertThat(count("github_draft_previews", preview)).isZero();
        assertThat(count("github_app_flows", flow)).isZero();
    }

    @Test
    void repositoryErasureRemovesDraftDataImmediately() {
        seed(DraftPrOperation.Stage.REF_READY, TREE_SHA, COMMIT_SHA, null,
                NOW.plusSeconds(30), NOW.plusSeconds(300), NOW.plusSeconds(900), NOW.minusSeconds(60));

        jdbc.update("DELETE FROM repositories WHERE id=?", repository);

        assertThat(count("github_draft_operations", operation)).isZero();
        assertThat(count("github_draft_previews", preview)).isZero();
        assertThat(count("github_app_flows", flow)).isZero();
    }

    private Attempt attempt(CountDownLatch start, DraftPrRecoveryStore.Observation observed) {
        try {
            start.await(5, TimeUnit.SECONDS);
            return new Attempt(recovery.resume(operation, observed, request, admitted), null);
        } catch (RuntimeException failure) {
            return new Attempt(null, failure);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Attempt(null, new IllegalStateException("Interrupted"));
        }
    }

    private DraftPrRecoveryStore.Observation observation(long epoch,
            DraftPrOperation.Stage stage, String tree, String commit, Long pullRequest) {
        return new DraftPrRecoveryStore.Observation(epoch, stage, tree, commit, pullRequest);
    }

    private void seed(DraftPrOperation.Stage stage, String tree, String commit, Long pullRequest,
            Instant leaseUntil, Instant resumeUntil, Instant grantExpires, Instant createdAt) {
        Timestamp lease = leaseUntil == null ? null : Timestamp.from(leaseUntil);
        jdbc.update("INSERT INTO repositories(id,workspace_id) VALUES (?,?)", repository, workspace);
        jdbc.update("""
                INSERT INTO github_app_flows
                    (id,workspace_id,actor_id,intent,state_hash,browser_hash,continuation_hash,
                     consumed_at,repository_id,task_id,expires_at)
                VALUES (?,?,?,'DRAFT',?,?,?,now(),?,?,?)
                """, flow, workspace, actor, "s".repeat(64), "b".repeat(64), "c".repeat(64),
                repository, task, Timestamp.from(grantExpires));
        jdbc.update("""
                INSERT INTO github_draft_previews
                    (id,flow_id,repository_id,task_id,grant_expires_at,pipeline_id,run_attempt,
                     binding_revision,opt_in_revision,base_ref,base_sha,base_tree_sha,digest,
                     file_count,diff_bytes,patch_envelope,created_at,expires_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, preview, flow, repository, task, Timestamp.from(grantExpires), pipeline, 2,
                1L, 1L, "main", BASE_SHA, "e".repeat(40), "h".repeat(64), 1, 12,
                new byte[]{1, 2, 3}, Timestamp.from(createdAt), Timestamp.from(resumeUntil));
        jdbc.update("""
                INSERT INTO github_draft_operations
                    (id,preview_id,workspace_id,repository_id,task_id,actor_id,binding_revision,
                     base_sha,expected_tree_sha,expected_commit_sha,pr_number,stage,lease_epoch,
                     lease_until,created_at,resume_until,terminal_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, operation, preview, workspace, repository, task, actor, 1L, BASE_SHA,
                tree, commit, pullRequest, stage.name(), 1L, lease,
                Timestamp.from(createdAt), Timestamp.from(resumeUntil), null);
    }

    private long count(String table, UUID id) {
        return switch (table) {
            case "github_draft_operations" -> jdbc.queryForObject(
                    "SELECT COUNT(*) FROM github_draft_operations WHERE id=?", Long.class, id);
            case "github_draft_previews" -> jdbc.queryForObject(
                    "SELECT COUNT(*) FROM github_draft_previews WHERE id=?", Long.class, id);
            case "github_app_flows" -> jdbc.queryForObject(
                    "SELECT COUNT(*) FROM github_app_flows WHERE id=?", Long.class, id);
            default -> throw new IllegalArgumentException("Unexpected table");
        };
    }

    private Instant dbNow() {
        return jdbc.queryForObject("SELECT now()", Timestamp.class).toInstant();
    }

    private void recreateSchema() {
        jdbc.execute("DROP FUNCTION IF EXISTS github_guard_operation() CASCADE");
        jdbc.execute("DROP TABLE IF EXISTS github_app_lifecycle_receipts CASCADE");
        jdbc.execute("DROP TABLE IF EXISTS github_draft_operations CASCADE");
        jdbc.execute("DROP TABLE IF EXISTS github_draft_previews CASCADE");
        jdbc.execute("DROP TABLE IF EXISTS github_app_flows CASCADE");
        jdbc.execute("DROP TABLE IF EXISTS repositories CASCADE");

        jdbc.execute("""
                CREATE TABLE repositories(
                    id UUID PRIMARY KEY,
                    workspace_id UUID NOT NULL,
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
                    continuation_hash VARCHAR(64),
                    consumed_at TIMESTAMPTZ,
                    repository_id UUID,
                    task_id UUID,
                    expires_at TIMESTAMPTZ NOT NULL,
                    FOREIGN KEY(repository_id,workspace_id)
                        REFERENCES repositories(id,workspace_id) ON DELETE CASCADE)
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
                    FOREIGN KEY(flow_id) REFERENCES github_app_flows(id) ON DELETE CASCADE)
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
                    FOREIGN KEY(repository_id,workspace_id)
                        REFERENCES repositories(id,workspace_id) ON DELETE CASCADE)
                """);
        jdbc.execute("""
                CREATE TABLE github_app_lifecycle_receipts(
                    delivery_id VARCHAR(128) PRIMARY KEY,
                    payload_sha256 VARCHAR(64) NOT NULL UNIQUE,
                    received_at TIMESTAMPTZ NOT NULL DEFAULT now())
                """);
        jdbc.execute("""
                CREATE FUNCTION github_guard_operation() RETURNS TRIGGER LANGUAGE plpgsql AS $$
                BEGIN
                    IF (NEW.id, NEW.preview_id, NEW.workspace_id, NEW.repository_id, NEW.task_id,
                        NEW.actor_id, NEW.binding_revision, NEW.base_sha, NEW.created_at,
                        NEW.resume_until)
                        IS DISTINCT FROM
                       (OLD.id, OLD.preview_id, OLD.workspace_id, OLD.repository_id, OLD.task_id,
                        OLD.actor_id, OLD.binding_revision, OLD.base_sha, OLD.created_at,
                        OLD.resume_until)
                       OR (OLD.terminal_at IS NOT NULL
                           AND NEW.terminal_at IS DISTINCT FROM OLD.terminal_at)
                       OR NEW.lease_epoch < OLD.lease_epoch
                    THEN
                        RAISE EXCEPTION 'Draft scope, deadline or fence violation'
                            USING ERRCODE = '23514';
                    END IF;
                    RETURN NEW;
                END;
                $$
                """);
        jdbc.execute("""
                CREATE TRIGGER trg_github_draft_operation
                    BEFORE UPDATE ON github_draft_operations
                    FOR EACH ROW EXECUTE FUNCTION github_guard_operation()
                """);
    }

    private record Attempt(DraftPrRecoveryStore.ResumeGrant grant, RuntimeException failure) {
        boolean success() {
            return grant != null;
        }
    }

    private static final class MutableClock extends Clock {
        private Instant instant;
        private final ZoneId zone;

        private MutableClock(Instant instant, ZoneId zone) {
            this.instant = instant;
            this.zone = zone;
        }

        void set(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
