package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.devflow.testsupport.SharedPostgresDatabase;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class DraftPrFinalRetentionTest extends SharedPostgresDatabase {
    private static final Database DB = newPostgresDatabase();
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
    private DraftPrOperationStore operations;
    private DraftPrRecoveryStore recovery;
    private DraftPrAdmission admission;
    private DraftPrAdmission.Admitted admitted;
    private DraftPrAdmission.Scope scope;
    private DraftPrAdmission.Request request;
    private MutableClock clock;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource data = new DriverManagerDataSource(
                DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
        data.setDriverClassName(DB.getDriverClassName());
        jdbc = new JdbcTemplate(data);
        transactions = new DataSourceTransactionManager(data);
        recreateSchema();

        clock = new MutableClock(NOW, ZoneOffset.UTC);
        Instant grantExpiresAt = NOW.plusSeconds(900);
        scope = new DraftPrAdmission.Scope(actor, workspace, board, task, pipeline, "789", 2,
                "f".repeat(40), repository, 456L, 123L, "org/repo", 1L, 1L, flow, grantExpiresAt);
        request = new DraftPrAdmission.Request(actor, task, pipeline, BROWSER, GRANT);

        admission = mock(DraftPrAdmission.class);
        admitted = mock(DraftPrAdmission.Admitted.class);
        when(admitted.scope()).thenReturn(scope);
        operations = new DraftPrOperationStore(jdbc, transactions, admission, clock);
        recovery = new DraftPrRecoveryStore(jdbc, transactions, admission, clock);
    }

    @Test
    void terminalOperationMetadataIsPurgedAfterThirtyDaysAndReadsDoNotExtendIt() {
        Instant dbNow = dbNow();
        Instant terminalAt = dbNow.minus(Duration.ofHours(720)).minusSeconds(1);
        Instant resumeUntil = terminalAt.plusSeconds(300);
        seed(DraftPrOperation.Stage.SUCCEEDED, TREE_SHA, COMMIT_SHA, 17L,
                null, resumeUntil, resumeUntil, terminalAt.minusSeconds(60), terminalAt);

        assertThat(count("github_draft_previews", preview)).isEqualTo(1L);
        Instant terminalBefore = columnInstant("terminal_at");
        Instant resumeBefore = columnInstant("resume_until");
        DraftPrOperation.Status read = operations.status(actor, task, operation).orElseThrow();

        assertThat(read.terminalAt()).isEqualTo(terminalBefore);
        assertThat(read.resumeUntil()).isEqualTo(resumeBefore);
        assertThat(columnInstant("terminal_at")).isEqualTo(terminalBefore);
        assertThat(columnInstant("resume_until")).isEqualTo(resumeBefore);

        new GitHubAppCleanup(jdbc, mock(WorkspaceWriteFence.class), transactions).clean();

        assertThat(count("github_draft_operations", operation)).isZero();
        assertThat(count("github_draft_previews", preview)).isZero();
    }

    @Test
    void unresolvedOperationMetadataIsPurgedAfterThirtyDaysAndReadsDoNotExtendIt() {
        Instant dbNow = dbNow();
        Instant resumeUntil = dbNow.minus(Duration.ofHours(720)).minusSeconds(1);
        seed(DraftPrOperation.Stage.RECONCILIATION_REQUIRED, TREE_SHA, COMMIT_SHA, null,
                null, resumeUntil, resumeUntil, resumeUntil.minusSeconds(600), null);

        Instant resumeBefore = columnInstant("resume_until");
        DraftPrOperation.Status read = operations.findByPreview(preview).orElseThrow();

        assertThat(read.resumeUntil()).isEqualTo(resumeBefore);
        assertThat(columnInstant("resume_until")).isEqualTo(resumeBefore);

        new GitHubAppCleanup(jdbc, mock(WorkspaceWriteFence.class), transactions).clean();

        assertThat(count("github_draft_operations", operation)).isZero();
    }

    @Test
    void crashBeforePersistedStageUpdateIsNotReplayedAfterLeaseExpiry() {
        seed(DraftPrOperation.Stage.TREE_PENDING, TREE_SHA, null, null,
                NOW.plusSeconds(30), NOW.plusSeconds(300), NOW.plusSeconds(900),
                NOW.minusSeconds(60), null);
        clock.set(NOW.plusSeconds(31));

        DraftPrRecoveryStore.Observation observed = new DraftPrRecoveryStore.Observation(
                1L, DraftPrOperation.Stage.TREE_PENDING, TREE_SHA, null, null);

        assertThatThrownBy(() -> recovery.resume(operation, observed, request, admitted))
                .isInstanceOfSatisfying(DraftPrPreviewException.class,
                        failure -> assertThat(failure.code()).isEqualTo("DRAFT_PR_CONFLICT"));

        assertThat(jdbc.queryForObject(
                "SELECT stage FROM github_draft_operations WHERE id=?",
                String.class, operation)).isEqualTo(DraftPrOperation.Stage.TREE_PENDING.name());
        assertThat(jdbc.queryForObject(
                "SELECT lease_epoch FROM github_draft_operations WHERE id=?",
                Long.class, operation)).isEqualTo(1L);
    }

    private Instant columnInstant(String column) {
        Timestamp value = jdbc.queryForObject(
                "SELECT " + column + " FROM github_draft_operations WHERE id=?",
                Timestamp.class, operation);
        return value == null ? null : value.toInstant();
    }

    private void seed(DraftPrOperation.Stage stage, String tree, String commit, Long pullRequest,
            Instant leaseUntil, Instant resumeUntil, Instant grantExpires, Instant createdAt,
            Instant terminalAt) {
        Timestamp lease = leaseUntil == null ? null : Timestamp.from(leaseUntil);
        Timestamp terminal = terminalAt == null ? null : Timestamp.from(terminalAt);
        jdbc.update("INSERT INTO repositories(id,workspace_id) VALUES (?,?)", repository, workspace);
        jdbc.update("""
                INSERT INTO github_app_flows
                    (id,workspace_id,actor_id,intent,state_hash,browser_hash,continuation_hash,
                     consumed_at,repository_id,task_id,expires_at)
                VALUES (?,?,?,'DRAFT',?,?,?,?,?,?,?)
                """, flow, workspace, actor, "s".repeat(64), "b".repeat(64), "c".repeat(64),
                Timestamp.from(createdAt), repository, task, Timestamp.from(grantExpires));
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
                Timestamp.from(createdAt), Timestamp.from(resumeUntil), terminal);
    }

    private long count(String table, UUID id) {
        return switch (table) {
            case "github_draft_operations" -> jdbc.queryForObject(
                    "SELECT COUNT(*) FROM github_draft_operations WHERE id=?", Long.class, id);
            case "github_draft_previews" -> jdbc.queryForObject(
                    "SELECT COUNT(*) FROM github_draft_previews WHERE id=?", Long.class, id);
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
                    CHECK (resume_until > created_at AND resume_until <= created_at + interval '15 minutes'),
                    CHECK (terminal_at IS NULL OR terminal_at >= created_at),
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
