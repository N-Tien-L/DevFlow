package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

class DraftPrAdmissionH2IntegrationTest {
    private static final String TOKEN = "ghu_synthetic_draft";
    private static final String BROWSER = "b".repeat(43);
    private static final String HANDLE = "g".repeat(43);
    private static final String SHA = "a".repeat(40);
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");
    private static final String INSTALLATIONS = "/user/installations?per_page=100&page=1";
    private static final String REPOSITORIES = "/user/installations/123/repositories?per_page=100&page=1";
    private static final String REPOSITORY = "/repos/org/repo";

    private final UUID actor = UUID.randomUUID();
    private final UUID family = UUID.randomUUID();
    private final UUID workspace = UUID.randomUUID();
    private final UUID board = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();
    private final UUID repository = UUID.randomUUID();
    private final UUID pipeline = UUID.randomUUID();
    private final UUID flow = UUID.randomUUID();
    private final AuthApi auth = mock(AuthApi.class);
    private final BoardApi boards = mock(BoardApi.class);
    private final Clock clock = mock(Clock.class);
    private final ObjectMapper json = new ObjectMapper();
    private final List<String> calls = new ArrayList<>();

    private JdbcTemplate jdbc;
    private DataSourceTransactionManager transactions;
    private DraftPrAdmission admission;
    private GitHubAppOAuthConfig oauth;
    private Runnable duringProvider = () -> {};
    private String appContents = "write";
    private boolean push = true;
    private long remote = 456;
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();

    @BeforeEach
    void setUp() {
        var data = new DriverManagerDataSource("jdbc:h2:mem:" + workspace + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        jdbc = new JdbcTemplate(data);
        transactions = new DataSourceTransactionManager(data);
        jdbc.execute("""
                CREATE TABLE repositories(id UUID PRIMARY KEY, workspace_id UUID, board_id UUID, name VARCHAR,
                    provider VARCHAR, connection_mode VARCHAR, app_access VARCHAR, installation_id BIGINT,
                    remote_repo_id VARCHAR, binding_revision BIGINT, draft_enabled BOOLEAN DEFAULT FALSE,
                    opt_in_revision BIGINT DEFAULT 0, updated_at TIMESTAMP WITH TIME ZONE)
                """);
        jdbc.execute("""
                CREATE TABLE ci_pipelines(id UUID PRIMARY KEY, repository_id UUID, pipeline_id VARCHAR, run_attempt INT,
                    commit_sha VARCHAR, status VARCHAR, provider_status VARCHAR, provider_conclusion VARCHAR,
                    finished_at TIMESTAMP, started_at TIMESTAMP, created_at TIMESTAMP)
                """);
        jdbc.execute("CREATE TABLE ci_failed_task_links(pipeline_id UUID, task_id UUID)");
        jdbc.execute("CREATE TABLE ci_failures(id UUID, pipeline_id UUID, failure_key VARCHAR, log_status VARCHAR, log_error_code VARCHAR)");
        jdbc.execute("""
                CREATE TABLE github_app_flows(id UUID PRIMARY KEY, workspace_id UUID, actor_id UUID, task_id UUID,
                    repository_id UUID, intent VARCHAR, browser_hash VARCHAR, continuation_hash VARCHAR,
                    consumed_at TIMESTAMP WITH TIME ZONE, expires_at TIMESTAMP WITH TIME ZONE, token_envelope BYTEA)
                """);
        jdbc.update("""
                INSERT INTO repositories (id,workspace_id,board_id,name,provider,connection_mode,app_access,
                    installation_id,remote_repo_id,binding_revision)
                VALUES (?,?,?,'org/repo','GITHUB','APP','ACTIVE',123,'456',1)
                """, repository, workspace, board);
        jdbc.update("INSERT INTO ci_pipelines VALUES (?,?,'789',2,?,'FAILED','completed','failure',now(),null,now())",
                pipeline, repository, SHA);
        jdbc.update("INSERT INTO ci_failed_task_links VALUES (?,?)", pipeline, task);
        when(auth.currentActiveBrowserFamily(actor)).thenReturn(Optional.of(family));
        when(auth.lockWorkspaceMembership(actor, workspace)).thenReturn(true);
        when(auth.isWorkspaceMember(actor, workspace)).thenReturn(true);
        when(boards.findTaskWorkspaceId(task)).thenReturn(Optional.of(workspace));
        when(boards.findTaskContextForUpdate(task)).thenReturn(Optional.of(new TaskContext(workspace, board, null, true)));
        when(boards.findTaskContext(task)).thenReturn(Optional.of(new TaskContext(workspace, board, null, true)));
        when(clock.instant()).thenReturn(NOW);
        oauth = new GitHubAppOAuthConfig(true, "https://devflow.example.org", "devflow-test", "Iv1.test",
                "synthetic-client-secret", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
        admission = admission(true);
        String browserHash = GitHubAppOAuthConfig.hash(BROWSER);
        String context = DraftPrAdmission.grantContext(flow, workspace, actor, task, repository, browserHash);
        jdbc.update("""
                INSERT INTO github_app_flows VALUES (?,?,?,?,?,'DRAFT',?,?,?,?,?)
                """, flow, workspace, actor, task, repository, browserHash, GitHubAppOAuthConfig.hash(HANDLE),
                Timestamp.from(NOW), Timestamp.from(NOW.plusSeconds(600)), oauth.seal(context, family + ":" + TOKEN));
    }

    @Test
    void globalOrRepositorySwitchOffDeniesBeforeGitHub() {
        denied(admission, request(BROWSER, HANDLE), "DRAFT_PR_DISABLED");
        enable();
        denied(admission(false), request(BROWSER, HANDLE), "DRAFT_PR_DISABLED");
        assertThat(calls).isEmpty();
    }

    @Test
    void returnsAnExactAttemptAndVersionsOnlyAfterFreshPermissionReads() {
        enable();
        var result = admission.admit(request(BROWSER, HANDLE));
        assertThat(result.scope().pipelineId()).isEqualTo(pipeline);
        assertThat(result.scope().providerRunId()).isEqualTo("789");
        assertThat(result.scope().runAttempt()).isEqualTo(2);
        assertThat(result.scope().repositoryId()).isEqualTo(repository);
        assertThat(result.scope().optInRevision()).isEqualTo(1);
        assertThat(result.scope().bindingRevision()).isEqualTo(1);
        assertThat(result.scope().grantExpiresAt()).isEqualTo(NOW.plusSeconds(600));
        assertThat(result.credential()).isEqualTo(TOKEN);
        assertThat(result.toString()).doesNotContain(TOKEN, HANDLE, BROWSER);
        assertThat(calls).containsExactly(INSTALLATIONS, REPOSITORIES, REPOSITORY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"session", "membership", "archived", "board", "workspace", "link", "failed", "suspended"})
    void currentLocalScopeMustMatchBeforeProvider(String drift) {
        enable();
        switch (drift) {
            case "session" -> when(auth.currentActiveBrowserFamily(actor)).thenReturn(Optional.empty());
            case "membership" -> when(auth.lockWorkspaceMembership(actor, workspace)).thenReturn(false);
            case "archived" -> when(boards.findTaskContextForUpdate(task))
                    .thenReturn(Optional.of(new TaskContext(workspace, board, null, false)));
            case "board" -> jdbc.update("UPDATE repositories SET board_id=?", UUID.randomUUID());
            case "workspace" -> jdbc.update("UPDATE repositories SET workspace_id=?", UUID.randomUUID());
            case "link" -> jdbc.update("UPDATE ci_failed_task_links SET task_id=?", UUID.randomUUID());
            case "failed" -> jdbc.update("UPDATE ci_pipelines SET status='SUCCESS'");
            case "suspended" -> jdbc.update("UPDATE repositories SET app_access='SUSPENDED'");
            default -> throw new AssertionError(drift);
        }
        assertThatThrownBy(() -> admission.admit(request(BROWSER, HANDLE))).isInstanceOf(GitCiReadException.class);
        assertThat(calls).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"actor", "workspace", "task", "repository", "intent", "expiry", "family", "browser",
            "handle", "unconsumed", "envelope"})
    void grantMustBeLiveAndBoundToExactScope(String mismatch) {
        enable();
        String browser = BROWSER;
        String handle = HANDLE;
        switch (mismatch) {
            case "actor" -> jdbc.update("UPDATE github_app_flows SET actor_id=?", UUID.randomUUID());
            case "workspace" -> jdbc.update("UPDATE github_app_flows SET workspace_id=?", UUID.randomUUID());
            case "task" -> jdbc.update("UPDATE github_app_flows SET task_id=?", UUID.randomUUID());
            case "repository" -> jdbc.update("UPDATE github_app_flows SET repository_id=?", UUID.randomUUID());
            case "intent" -> jdbc.update("UPDATE github_app_flows SET intent='INSTALL'");
            case "expiry" -> when(clock.instant()).thenReturn(NOW.plusSeconds(600));
            case "family" -> when(auth.currentActiveBrowserFamily(actor)).thenReturn(Optional.of(UUID.randomUUID()));
            case "browser" -> browser = "x".repeat(43);
            case "handle" -> handle = "x".repeat(43);
            case "unconsumed" -> jdbc.update("UPDATE github_app_flows SET consumed_at=null");
            case "envelope" -> jdbc.update("UPDATE github_app_flows SET token_envelope=?", new byte[29]);
            default -> throw new AssertionError(mismatch);
        }
        denied(admission, request(browser, handle), "DRAFT_PR_GRANT_REQUIRED");
        assertThat(calls).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"app", "user", "repository"})
    void freshGitHubPermissionMustCoverBothAppAndUserOnTheSameRepository(String deniedBy) {
        enable();
        switch (deniedBy) {
            case "app" -> appContents = "read";
            case "user" -> push = false;
            case "repository" -> remote = 999;
            default -> throw new AssertionError(deniedBy);
        }
        denied(admission, request(BROWSER, HANDLE), "DRAFT_PR_ACCESS_DENIED");
        assertThat(calls).startsWith(INSTALLATIONS);
    }

    @Test
    void changedOptInDuringGitHubReadInvalidatesTheAdmissionEvenWhenReenabled() {
        enable();
        duringProvider = () -> jdbc.update("UPDATE repositories SET opt_in_revision=3");
        denied(admission, request(BROWSER, HANDLE), "DRAFT_PREVIEW_STALE");
        assertThat(calls).containsExactly(INSTALLATIONS, REPOSITORIES, REPOSITORY);
    }

    @Test
    void currentScopeIsRequiredAgainInsideThePersistenceTransaction() {
        enable();
        var request = request(BROWSER, HANDLE);
        var result = admission.admit(request);
        jdbc.update("UPDATE ci_failed_task_links SET task_id=?", UUID.randomUUID());
        assertThatThrownBy(() -> new TransactionTemplate(transactions)
                .executeWithoutResult(status -> admission.requireCurrent(request, result)))
                .isInstanceOfSatisfying(GitCiReadException.class,
                        failure -> assertThat(failure.code()).isEqualTo("DRAFT_PR_INELIGIBLE"));
        assertThat(calls).containsExactly(INSTALLATIONS, REPOSITORIES, REPOSITORY);
    }

    @Test
    void existingTransactionCannotBeHeldAcrossNetwork() {
        enable();
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                assertThatThrownBy(() -> admission.admit(request(BROWSER, HANDLE)))
                        .isInstanceOf(IllegalStateException.class));
        assertThat(calls).isEmpty();
    }

    @Test
    void providerOutageCannotAdmitEvenAfterEarlierPermissionChecksPassed() {
        enable();
        duringProvider = () -> {
            throw new GitHubAppTransport.ProviderFailure(GitHubAppTransport.Failure.TRANSIENT);
        };
        denied(admission, request(BROWSER, HANDLE), "GITHUB_APP_UNAVAILABLE");
        assertThat(calls).containsExactly(INSTALLATIONS, REPOSITORIES, REPOSITORY, REPOSITORY);
    }

    @Test
    void failedAttemptChangedDuringProviderReadCannotBeUsed() {
        enable();
        duringProvider = () -> jdbc.update("UPDATE ci_pipelines SET run_attempt=run_attempt+1");
        denied(admission, request(BROWSER, HANDLE), "DRAFT_PREVIEW_STALE");
        assertThat(calls).containsExactly(INSTALLATIONS, REPOSITORIES, REPOSITORY);
    }

    private DraftPrAdmission admission(boolean deploymentEnabled) {
        var fence = WorkspaceWriteFence.legacyBackwardCompatible();
        var settings = new DraftPrSettingsService(jdbc, auth, oauth, fence, transactions, metrics, deploymentEnabled);
        var catalog = new GitHubAppCatalog(101, (path, token, body, timeout) -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(TransactionSynchronizationManager.hasResource(jdbc.getDataSource())).isFalse();
            assertThat(token).isEqualTo(TOKEN);
            assertThat(body).isNull();
            calls.add(path);
            String repositoryJson = """
                    {"id":%d,"full_name":"org/repo","permissions":{"push":%b},"archived":false,"disabled":false,"fork":false}
                    """.formatted(remote, push);
            String reply = switch (path) {
                case INSTALLATIONS -> """
                        {"installations":[{"id":123,"app_id":101,"suspended_at":null,
                                           "permissions":{"contents":"%s","pull_requests":"write"}}]}
                        """.formatted(appContents);
                case REPOSITORIES -> "{\"repositories\":[" + repositoryJson + "]}";
                case REPOSITORY -> { duringProvider.run(); yield repositoryJson; }
                default -> throw new AssertionError(path);
            };
            return new GitHubAppTransport.Reply(json.readTree(reply), false);
        });
        return new DraftPrAdmission(jdbc, auth, boards, new GitCiService(jdbc, transactions), settings,
                oauth, catalog, fence, transactions, clock, metrics);
    }

    private DraftPrAdmission.Request request(String browser, String grant) {
        return new DraftPrAdmission.Request(actor, task, pipeline, browser, grant);
    }

    private void enable() {
        jdbc.update("UPDATE repositories SET draft_enabled=true,opt_in_revision=1");
    }

    private static void denied(DraftPrAdmission gate, DraftPrAdmission.Request request, String code) {
        assertThatThrownBy(() -> gate.admit(request)).isInstanceOfSatisfying(GitCiReadException.class,
                failure -> assertThat(failure.code()).isEqualTo(code));
    }
}
