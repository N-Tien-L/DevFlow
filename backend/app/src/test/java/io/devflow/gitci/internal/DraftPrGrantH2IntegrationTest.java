package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import io.devflow.common.security.AuthenticatedActor;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.util.UriComponentsBuilder;

class DraftPrGrantH2IntegrationTest {
    private static final String ORIGIN = "https://devflow.example.org";
    private static final String ROOT = "/api/v1/gitci/github-app/";
    private static final String RETURN = "/github-app/return";
    private static final String BROWSER = "__Host-df-app-browser";
    private static final String HANDOFF = "__Host-df-app-handoff";
    private static final String GRANT = "__Host-df-app-grant";
    private static final String KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
    private static final String SECRET = "synthetic-client-secret";
    private static final String CODE = "single-use-code";
    private static final String TOKEN = "ghu_test_draft_provider_value";
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");

    private final UUID actor = UUID.randomUUID();
    private final UUID family = UUID.randomUUID();
    private final UUID workspace = UUID.randomUUID();
    private final UUID board = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();
    private final UUID repository = UUID.randomUUID();
    private final UUID pipeline = UUID.randomUUID();
    private final UsernamePasswordAuthenticationToken user = new UsernamePasswordAuthenticationToken(
            (AuthenticatedActor) () -> actor, null, List.of());
    private final AuthApi auth = mock(AuthApi.class);
    private final BoardApi boards = mock(BoardApi.class);
    private final Clock clock = mock(Clock.class);
    private final GitHubAppOAuthClient provider = mock(GitHubAppOAuthClient.class);
    private final ObjectMapper json = new ObjectMapper();

    private JdbcTemplate jdbc;
    private GitHubAppOAuthConfig config;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var data = new DriverManagerDataSource("jdbc:h2:mem:" + workspace + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        jdbc = new JdbcTemplate(data);
        var transactions = new DataSourceTransactionManager(data);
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
                    repository_id UUID, intent VARCHAR, state_hash VARCHAR UNIQUE, browser_hash VARCHAR,
                    continuation_hash VARCHAR UNIQUE, consumed_at TIMESTAMP WITH TIME ZONE,
                    verifier_envelope BYTEA, token_envelope BYTEA,
                    created_at TIMESTAMP WITH TIME ZONE, expires_at TIMESTAMP WITH TIME ZONE)
                """);
        jdbc.update("""
                INSERT INTO repositories (id,workspace_id,board_id,name,provider,connection_mode,app_access,
                    installation_id,remote_repo_id,binding_revision,draft_enabled,opt_in_revision,updated_at)
                VALUES (?,?,?,'org/repo','GITHUB','APP','ACTIVE',123,'456',1,TRUE,1,now())
                """, repository, workspace, board);
        jdbc.update("INSERT INTO ci_pipelines VALUES (?,?,'789',2,?,'FAILED','completed','failure',now(),null,now())",
                pipeline, repository, "a".repeat(40));
        jdbc.update("INSERT INTO ci_failed_task_links VALUES (?,?)", pipeline, task);

        when(auth.currentActiveBrowserFamily(actor)).thenReturn(Optional.of(family));
        when(auth.isWorkspaceMember(actor, workspace)).thenReturn(true);
        when(auth.findWorkspacesForUser(actor)).thenReturn(List.of(
                new WorkspaceSummary(workspace, "Workspace", "workspace", "MEMBER", NOW)));
        when(boards.findTaskContext(task)).thenReturn(Optional.of(new TaskContext(workspace, board, null, true)));
        when(clock.instant()).thenReturn(NOW);

        config = new GitHubAppOAuthConfig(true, ORIGIN, "devflow-test", "Iv1.test", SECRET, KEY);
        var fence = WorkspaceWriteFence.legacyBackwardCompatible();
        var settings = new DraftPrSettingsService(jdbc, auth, config, fence, transactions,
                new SimpleMeterRegistry(), true);
        var gitCi = new GitCiService(jdbc, transactions);
        var eligibility = new DraftPrGrantEligibility(auth, boards, gitCi, settings, fence);
        var service = new GitHubAppOAuthService(config, provider, jdbc, auth, fence, transactions, clock, eligibility);
        mvc = MockMvcBuilders.standaloneSetup(new GitHubAppOAuthController(service, config,
                        new SimpleMeterRegistry(), mock(GitHubAppConnections.class)),
                new DraftPrSettingsController(settings, config))
                .setControllerAdvice(new GitCiReadControllerAdvice(new SimpleMeterRegistry()))
                .build();
    }

    @Test
    void memberCompletesDraftGrantWithExactScopeAndOneUseFlow() throws Exception {
        String settings = "/api/v1/gitci/workspaces/{workspace}/repositories/{repository}/draft-pr-settings";
        mvc.perform(get(settings, workspace, repository).principal(user))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("DRAFT_PR_ACCESS_DENIED"));
        mvc.perform(patch(settings, workspace, repository).principal(user)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("DRAFT_PR_ACCESS_DENIED"));

        var verifier = new AtomicReference<String>();
        when(provider.exchange(eq(CODE), anyString())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            verifier.set(invocation.getArgument(1));
            return TOKEN;
        });

        var started = start();
        Cookie browser = started.getCookie(BROWSER);
        String state = param(started, "state");
        assertThat(browser.getValue()).hasSize(43);
        assertThat(param(started, "code_challenge_method")).isEqualTo("S256");
        assertThat(started.getHeader("Cache-Control")).contains("no-store");

        var accepted = callback(started, state);
        Cookie handoff = accepted.getCookie(HANDOFF);
        assertThat(handoff.getValue()).hasSize(43);
        assertThat(accepted.getHeader("Set-Cookie")).doesNotContain(CODE, state);

        var finished = mvc.perform(post(ROOT + "continue").principal(user).cookie(browser, handoff))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.workspaceId").value(workspace.toString()))
                .andReturn().getResponse();
        Cookie grant = finished.getCookie(GRANT);
        assertThat(grant.getValue()).hasSize(43);
        assertThat(finished.getContentAsString()).doesNotContain(TOKEN, CODE, SECRET, verifier.get());
        assertThat(param(started, "code_challenge")).isEqualTo(Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.get().getBytes(StandardCharsets.US_ASCII))));

        var row = jdbc.queryForMap("""
                SELECT id,created_at,expires_at,continuation_hash,verifier_envelope,token_envelope
                FROM github_app_flows
                """);
        UUID flow = (UUID) row.get("id");
        Instant created = ((OffsetDateTime) row.get("created_at")).toInstant();
        Instant expires = ((OffsetDateTime) row.get("expires_at")).toInstant();
        byte[] sealed = (byte[]) row.get("token_envelope");
        assertThat(row.get("verifier_envelope")).isNull();
        assertThat(row.get("continuation_hash")).isEqualTo(GitHubAppOAuthConfig.hash(grant.getValue()));
        assertThat(Duration.between(created, expires).getSeconds()).isBetween(1L, 900L);
        assertThat(new String(sealed, StandardCharsets.ISO_8859_1)).doesNotContain(TOKEN);
        String browserHash = GitHubAppOAuthConfig.hash(browser.getValue());
        String context = DraftPrAdmission.grantContext(flow, workspace, actor, task, repository, browserHash);
        assertThat(config.open(context, sealed)).isEqualTo(family + ":" + TOKEN);

        mvc.perform(post(ROOT + "continue").principal(user).cookie(browser, handoff))
                .andExpect(status().isBadRequest());
        mvc.perform(get(ROOT + "callback").cookie(browser).param("state", state).param("code", CODE))
                .andExpect(status().isSeeOther())
                .andExpect(header().string("Location", RETURN + "?error=INVALID"));
        verify(provider, times(1)).exchange(eq(CODE), anyString());
    }

    @Test
    void wrongActorSessionOrBrowserCannotExchangeTheCode() throws Exception {
        var started = start();
        Cookie browser = started.getCookie(BROWSER);
        Cookie handoff = callback(started, param(started, "state")).getCookie(HANDOFF);

        UUID otherActor = UUID.randomUUID();
        var otherUser = new UsernamePasswordAuthenticationToken(
                (AuthenticatedActor) () -> otherActor, null, List.of());
        mvc.perform(post(ROOT + "continue").principal(otherUser).cookie(browser, handoff))
                .andExpect(status().isForbidden());

        when(auth.currentActiveBrowserFamily(actor)).thenReturn(Optional.empty());
        mvc.perform(post(ROOT + "continue").principal(user).cookie(browser, handoff))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("DRAFT_PR_ACCESS_DENIED"));
        when(auth.currentActiveBrowserFamily(actor)).thenReturn(Optional.of(family));

        mvc.perform(post(ROOT + "continue").principal(user)
                        .cookie(browser, handoff).cookie(new Cookie(BROWSER, "x".repeat(43))))
                .andExpect(status().isBadRequest());
        verify(provider, never()).exchange(anyString(), anyString());

        when(provider.exchange(eq(CODE), anyString())).thenReturn(TOKEN);
        mvc.perform(post(ROOT + "continue").principal(user).cookie(browser, handoff))
                .andExpect(status().isOk());
        verify(provider, times(1)).exchange(eq(CODE), anyString());
    }

    @Test
    void revocationBeforeExchangeStopsProviderAndAfterExchangeNeverStoresToken() throws Exception {
        var first = start();
        Cookie firstBrowser = first.getCookie(BROWSER);
        Cookie firstHandoff = callback(first, param(first, "state")).getCookie(HANDOFF);
        jdbc.update("UPDATE repositories SET app_access='SUSPENDED'");
        mvc.perform(post(ROOT + "continue").principal(user).cookie(firstBrowser, firstHandoff))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DRAFT_PR_DISABLED"));
        verifyNoInteractions(provider);

        jdbc.update("UPDATE repositories SET app_access='ACTIVE'");
        var second = start();
        Cookie browser = second.getCookie(BROWSER);
        Cookie handoff = callback(second, param(second, "state")).getCookie(HANDOFF);
        when(provider.exchange(eq(CODE), anyString())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            jdbc.update("UPDATE repositories SET draft_enabled=FALSE");
            return TOKEN;
        });
        mvc.perform(post(ROOT + "continue").principal(user).cookie(browser, handoff))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DRAFT_PR_DISABLED"));
        assertThat(jdbc.queryForObject("SELECT token_envelope FROM github_app_flows WHERE continuation_hash IS NULL AND task_id IS NOT NULL ORDER BY created_at DESC LIMIT 1",
                byte[].class)).isNull();
        mvc.perform(post(ROOT + "continue").principal(user).cookie(browser, handoff))
                .andExpect(status().isBadRequest());
        verify(provider, times(1)).exchange(eq(CODE), anyString());
    }

    @Test
    void expiredFlowIsRejectedBeforeProviderExchange() throws Exception {
        var started = start();
        Cookie browser = started.getCookie(BROWSER);
        Cookie handoff = callback(started, param(started, "state")).getCookie(HANDOFF);
        when(clock.instant()).thenReturn(NOW.plusSeconds(900));
        mvc.perform(post(ROOT + "continue").principal(user).cookie(browser, handoff))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("GITHUB_APP_RESTART_REQUIRED"));
        verifyNoInteractions(provider);
    }

    @Test
    void startValidatesMetadataPipelineAndCurrentMembership() throws Exception {
        mvc.perform(post("/api/v1/gitci/tasks/" + task + "/draft-pr-grant").principal(user)
                        .header("Origin", "https://other.example")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("pipelineId", pipeline.toString()))))
                .andExpect(status().isForbidden());

        mvc.perform(post("/api/v1/gitci/tasks/" + task + "/draft-pr-grant").principal(user)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());

        jdbc.update("UPDATE ci_pipelines SET status='SUCCESS'");
        mvc.perform(post("/api/v1/gitci/tasks/" + task + "/draft-pr-grant").principal(user)
                        .header("Origin", ORIGIN).header("Sec-Fetch-Site", "same-origin")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("pipelineId", pipeline.toString()))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DRAFT_PR_INELIGIBLE"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_app_flows", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_app_flows WHERE intent='DRAFT'", Integer.class)).isZero();
    }

    private MockHttpServletResponse start() throws Exception {
        return mvc.perform(post("/api/v1/gitci/tasks/" + task + "/draft-pr-grant").principal(user)
                        .header("Origin", ORIGIN).header("Sec-Fetch-Site", "same-origin")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("pipelineId", pipeline.toString()))))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse();
    }

    private MockHttpServletResponse callback(MockHttpServletResponse started, String state) throws Exception {
        return mvc.perform(get(ROOT + "callback").cookie(started.getCookie(BROWSER))
                        .param("state", state).param("code", CODE))
                .andExpect(status().isSeeOther())
                .andExpect(header().string("Location", RETURN))
                .andReturn().getResponse();
    }

    private String param(MockHttpServletResponse response, String key) throws Exception {
        String url = json.readTree(response.getContentAsString()).get("url").asText();
        return UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst(key);
    }
}
