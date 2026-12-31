package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.common.security.AuthenticatedActor;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.util.UriComponentsBuilder;

class GitHubAppOAuthH2IntegrationTest {
    private static final String ROOT = "/api/v1/gitci/github-app/";
    private static final String RETURN = "/github-app/return";
    private static final String BROWSER = "__Host-df-app-browser";
    private static final String HANDOFF = "__Host-df-app-handoff";
    private static final String KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
    private static final String SECRET = "synthetic-client-secret";
    private static final String CODE = "single-use-code";
    private static final String TOKEN = "ghu_test_provider_value";
    private final UUID actor = UUID.randomUUID();
    private final UUID workspace = UUID.randomUUID();
    private final UUID family = UUID.randomUUID();
    private final String start = "/api/v1/gitci/workspaces/" + workspace + "/github-app/start";
    private final UsernamePasswordAuthenticationToken user = new UsernamePasswordAuthenticationToken(
            (AuthenticatedActor) () -> actor, null, List.of());
    private final GitHubAppOAuthClient provider = mock(GitHubAppOAuthClient.class);
    private final AuthApi auth = mock(AuthApi.class);
    private final Clock clock = mock(Clock.class);
    private final Instant now = Instant.parse("2026-12-20T00:00:00Z");
    private final ObjectMapper mapper = new ObjectMapper();
    private JdbcTemplate jdbc;
    private MockMvc mvc;
    private GitHubAppOAuthConfig config;
    private GitHubAppOAuthService service;

    @BeforeEach
    void setup() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + workspace + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        jdbc = new JdbcTemplate(db);
        jdbc.execute("""
                CREATE TABLE github_app_flows(id UUID PRIMARY KEY,workspace_id UUID,actor_id UUID,intent VARCHAR,
                  task_id UUID,repository_id UUID,
                  state_hash VARCHAR UNIQUE,browser_hash VARCHAR,continuation_hash VARCHAR UNIQUE,consumed_at TIMESTAMP WITH TIME ZONE,
                  verifier_envelope BYTEA,token_envelope BYTEA,created_at TIMESTAMP WITH TIME ZONE,expires_at TIMESTAMP WITH TIME ZONE)
                """);
        when(auth.currentActiveBrowserFamily(actor)).thenReturn(Optional.of(family));
        when(auth.lockWorkspaceMembership(actor, workspace)).thenReturn(true);
        when(auth.findWorkspacesForUser(actor)).thenReturn(List.of(new WorkspaceSummary(workspace,"Test","test","ADMIN",now)));
        when(clock.instant()).thenReturn(now);
        config = new GitHubAppOAuthConfig(true,"https://devflow.example.org","devflow-test","Iv1.test",SECRET,KEY);
        service = new GitHubAppOAuthService(config, provider, jdbc, auth, WorkspaceWriteFence.legacyBackwardCompatible(),
                new DataSourceTransactionManager(db), clock);
        mvc = MockMvcBuilders.standaloneSetup(new GitHubAppOAuthController(service, config, new SimpleMeterRegistry(),
                mock(GitHubAppConnections.class))).build();
    }

    private MockHttpServletResponse begin(boolean existing) throws Exception {
        return mvc.perform(post(start).principal(user).param("existing", Boolean.toString(existing)))
                .andExpect(status().isOk()).andReturn().getResponse();
    }

    private String param(MockHttpServletResponse response, String key) throws Exception {
        String url = mapper.readTree(response.getContentAsString()).get("url").asText();
        return UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst(key);
    }

    private Cookie callback(String state, Cookie browser) throws Exception {
        var result = mvc.perform(get(ROOT + "callback").cookie(browser).param("state", state)
                        .param("code", CODE).param("returnUrl", "https://untrusted.example"))
                .andExpect(status().isSeeOther()).andExpect(header().string("Location", RETURN))
                .andExpect(header().string("Cache-Control", "no-store")).andReturn().getResponse();
        assertThat(result.getContentAsString()).isEmpty();
        assertThat(result.getHeader("Set-Cookie")).doesNotContain(CODE, state);
        return result.getCookie(HANDOFF);
    }

    @Test
    void setupHintCannotSelectAnInstallationAndEachHopUsesFreshStateAndPkce() throws Exception {
        var first = begin(false);
        Cookie browser = first.getCookie(BROWSER);
        String firstState = param(first, "state");
        Cookie setup = mvc.perform(get(ROOT + "setup").cookie(browser).param("state", firstState)
                        .param("installation_id", "998877").param("setup_action", "install"))
                .andExpect(header().string("Location", RETURN)).andReturn().getResponse().getCookie(HANDOFF);
        var second = mvc.perform(post(ROOT + "continue").principal(user).cookie(browser, setup))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(second.getContentAsString()).contains("https://github.com/login/oauth/authorize?",
                "code_challenge_method=S256").doesNotContain("998877", SECRET, firstState);
        String state = param(second, "state");
        assertThat(state).isNotEqualTo(firstState);
        Cookie handoff = callback(state, browser);
        verifyNoInteractions(provider);
        var verifier = new AtomicReference<String>();
        when(provider.exchange(eq(CODE), anyString())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            verifier.set(call.getArgument(1));
            return TOKEN;
        });
        var result = mvc.perform(post(ROOT + "continue").principal(user).cookie(browser, handoff))
                .andExpect(status().isOk()).andExpect(jsonPath("$.workspaceId").value(workspace.toString()))
                .andReturn().getResponse();
        assertThat(param(second, "code_challenge")).isEqualTo(Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.get().getBytes(StandardCharsets.US_ASCII))));
        assertThat(result.getContentAsString()).doesNotContain(TOKEN, CODE, SECRET, verifier.get());
        assertThat(result.getCookie("__Host-df-app-grant").getValue()).hasSize(43);
        byte[] sealed = jdbc.queryForObject("SELECT token_envelope FROM github_app_flows", byte[].class);
        assertThat(new String(sealed, StandardCharsets.ISO_8859_1)).doesNotContain(TOKEN);
        assertThat(jdbc.queryForObject("SELECT verifier_envelope FROM github_app_flows", byte[].class)).isNull();
        mvc.perform(post(ROOT + "continue").principal(user).cookie(browser, handoff)).andExpect(status().isBadRequest());
    }

    @Test
    void wrongBrowserDuplicateParametersWrongPurposeAndExpiredStateFailClosed() throws Exception {
        var first = begin(true);
        String state = param(first, "state");
        Cookie browser = first.getCookie(BROWSER);
        mvc.perform(get(ROOT + "callback").cookie(new Cookie(BROWSER, "x".repeat(43)))
                        .param("state", state).param("code", CODE))
                .andExpect(header().string("Location", RETURN + "?error=INVALID"));
        mvc.perform(get(ROOT + "callback").cookie(browser).param("state", state, state).param("code", CODE))
                .andExpect(header().string("Location", RETURN + "?error=INVALID"));
        mvc.perform(get(ROOT + "setup").cookie(browser).param("state", state))
                .andExpect(header().string("Location", RETURN + "?error=INVALID"));
        when(clock.instant()).thenReturn(now.plusSeconds(600));
        mvc.perform(get(ROOT + "callback").cookie(browser).param("state", state).param("code", CODE))
                .andExpect(header().string("Location", RETURN + "?error=INVALID"));
        verifyNoInteractions(provider);
    }

    @Test
    void cancelledAndPendingHaveFixedMessagesAndDestroyState() throws Exception {
        var pending = begin(false);
        mvc.perform(get(ROOT + "setup").cookie(pending.getCookie(BROWSER)).param("state", param(pending, "state"))
                        .param("setup_action", "request"))
                .andExpect(header().string("Location", RETURN + "?error=PENDING"));
        var denied = begin(true);
        mvc.perform(get(ROOT + "callback").cookie(denied.getCookie(BROWSER)).param("state", param(denied, "state"))
                        .param("error", "access_denied").param("error_description", SECRET))
                .andExpect(header().string("Location", RETURN + "?error=CANCELLED"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_app_flows", Integer.class)).isZero();
    }

    @Test
    void existingInstallationChecksSessionAgainAfterProviderReturns() throws Exception {
        var first = begin(true);
        Cookie browser = first.getCookie(BROWSER);
        Cookie handoff = callback(param(first, "state"), browser);
        when(provider.exchange(eq(CODE), anyString())).thenAnswer(call -> {
            when(auth.currentActiveBrowserFamily(actor)).thenReturn(Optional.empty());
            return TOKEN;
        });
        mvc.perform(post(ROOT + "continue").principal(user).cookie(browser, handoff))
                .andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("SELECT token_envelope FROM github_app_flows", byte[].class)).isNull();
    }

    @Test
    void providerQuotaIsSafeAndCannotReplayCode() throws Exception {
        var first = begin(true);
        Cookie browser = first.getCookie(BROWSER);
        Cookie handoff = callback(param(first, "state"), browser);
        when(provider.exchange(eq(CODE), anyString())).thenThrow(
                new GitHubAppOAuthService.Failure(429, "GITHUB_APP_RATE_LIMITED", 23));
        mvc.perform(post(ROOT + "continue").principal(user).cookie(browser, handoff))
                .andExpect(status().isTooManyRequests()).andExpect(header().string("Retry-After", "23"))
                .andExpect(jsonPath("$.code").value("GITHUB_APP_RATE_LIMITED"));
        mvc.perform(post(ROOT + "continue").principal(user).cookie(browser, handoff)).andExpect(status().isBadRequest());
    }

    @Test
    void expiryWhileWaitingForProviderCannotExtendTheGrant() throws Exception {
        var first = begin(true);
        Cookie browser = first.getCookie(BROWSER);
        Cookie handoff = callback(param(first, "state"), browser);
        when(provider.exchange(eq(CODE), anyString())).thenAnswer(call -> {
            when(clock.instant()).thenReturn(now.plusSeconds(601));
            return TOKEN;
        });
        mvc.perform(post(ROOT + "continue").principal(user).cookie(browser, handoff))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("GITHUB_APP_RESTART_REQUIRED"));
        assertThat(jdbc.queryForObject("SELECT token_envelope FROM github_app_flows", byte[].class)).isNull();
    }

    @Test
    void callbackRateLimitIgnoresForwardedHeadersAndRejectsMultipleOriginValues() throws Exception {
        for (int i = 0; i < 30; i++) {
            mvc.perform(get(ROOT + "callback").header("X-Forwarded-For", "192.0.2." + i))
                    .andExpect(header().string("Location", RETURN + "?error=INVALID"));
        }
        mvc.perform(get(ROOT + "callback").header("X-Forwarded-For", "192.0.2.31"))
                .andExpect(header().string("Location", RETURN + "?error=RATE_LIMITED"))
                .andExpect(header().exists("Retry-After"));
        mvc.perform(post(start).principal(user).header("Origin","https://devflow.example.org","https://other.example"))
                .andExpect(status().isForbidden());
        mvc.perform(post(start).principal(user).header("Sec-Fetch-Site", "cross-site"))
                .andExpect(status().isForbidden());
    }

    @Test
    void enabledRequiresHttpsAndCredentialsAndNeverEchoesThem() {
        for (String origin : List.of("", "http://example.org", "https://example.org/path", "https://user@example.org")) {
            assertThatThrownBy(() -> new GitHubAppOAuthConfig(true,origin,"app","client",SECRET,KEY))
                    .isInstanceOf(IllegalStateException.class).hasMessage("Invalid GitHub App OAuth configuration");
        }
        for (String key : List.of("", "abc", "not-a-key!")) {
            assertThatThrownBy(() -> new GitHubAppOAuthConfig(true,"https://example.org","app","client",SECRET,key))
                    .isInstanceOf(IllegalStateException.class).hasMessageNotContaining(SECRET);
        }
        assertThatThrownBy(() -> new GitHubAppOAuthConfig(true,"https://example.org","","","",KEY))
                .isInstanceOf(IllegalStateException.class);
        assertThat(new GitHubAppOAuthConfig(false,"","","","","").enabled).isFalse();
    }
    @Test
    void existingInstallationSelectionOnlyListsLiveAdminChoicesAndRechecksMetadata() throws Exception {
        String installs = """
                {"installations":[{"id":99,"account":{"login":"unrelated"},"app_id":98,"suspended_at":null},
                {"id":77,"account":{"login":"org"},"app_id":101,"suspended_at":null},
                {"id":88,"account":{"login":"blocked"},"app_id":101,"suspended_at":"yesterday"}]}
                """;
        String first = """
                {"repositories":[{"id":1,"full_name":"org/ignored","permissions":{"admin":false}},
                {"id":2,"full_name":"org/no-permissions"}]}
                """;
        String second = """
                {"repositories":[{"id":3,"full_name":"org/repo","permissions":{"admin":true}}]}
                """;
        var allowed = new java.util.concurrent.atomic.AtomicBoolean(true);
        var catalog = new GitHubAppCatalog(101,(path,token,body,timeout) -> {
            assertThat(token).isEqualTo(TOKEN);
            assertThat(body).isNull();
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            String page = switch (path) {
                case "/user/installations?per_page=100&page=1" -> installs;
                case "/user/installations/77/repositories?per_page=100&page=1" -> first;
                case "/user/installations/77/repositories?per_page=100&page=2" -> second;
                case "/repos/org/repo" -> """
                        {"id":3,"full_name":"org/repo","permissions":{"admin":%s}}
                        """.formatted(allowed.get());
                default -> throw new AssertionError(path);
            };
            return new GitHubAppTransport.Reply(mapper.readTree(page),page.equals(first));
        });
        var connections = new GitHubAppConnections(service,catalog,mock(GitHubReadBindings.class),
                mock(io.devflow.board.api.BoardApi.class),mock(RepositorySecretCipher.class),
                mock(RepositoryOnboardingProperties.class),mock(GitHubWebhookProperties.class),
                jdbc,new DataSourceTransactionManager(jdbc.getDataSource()),
                new SimpleMeterRegistry(),new GitHubAppOAuthConfig(false,"","","","",""),101,"");
        mvc = MockMvcBuilders.standaloneSetup(new GitHubAppOAuthController(service,config,new SimpleMeterRegistry(),
                connections)).build();
        var entry = begin(true);
        Cookie browser = entry.getCookie(BROWSER);
        Cookie handoff = callback(param(entry,"state"),browser);
        when(provider.exchange(eq(CODE),anyString())).thenReturn(TOKEN);
        Cookie grant = mvc.perform(post(ROOT + "continue").principal(user).cookie(browser,handoff))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie("__Host-df-app-grant");
        String base = start.replace("/start","/");
        mvc.perform(get(base+"installations").principal(user).cookie(browser,grant))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(77));
        mvc.perform(get(base+"repositories").principal(user).cookie(browser,grant).param("installationId","88"))
                .andExpect(status().isForbidden());
        mvc.perform(get(base+"repositories").principal(user).cookie(browser,grant).param("installationId","77"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("org/repo"));
        assertThat(catalog.verify(TOKEN,77,3).id()).isEqualTo(3);
        allowed.set(false);
        assertThatThrownBy(() -> catalog.verify(TOKEN,77,3)).hasMessage("GITHUB_APP_ACCESS_DENIED");
    }

    @Test
    void catalogStopsAtPageBudgetAndDoesNotTreatProviderOutageAsRemoval() {
        var count = new java.util.concurrent.atomic.AtomicInteger();
        var catalog = new GitHubAppCatalog(101,(path,token,body,timeout) -> {
            count.incrementAndGet();
            return new GitHubAppTransport.Reply(mapper.readTree("{\"installations\":[]}"),true);
        });
        assertThatThrownBy(() -> catalog.installations(TOKEN)).hasMessage("GITHUB_APP_SELECTION_LIMIT");
        assertThat(count).hasValue(5);
        var offline = new GitHubAppCatalog(101,(path,token,body,timeout) -> {
            throw new java.io.IOException("private");
        });
        assertThatThrownBy(() -> offline.installations(TOKEN)).hasMessage("GITHUB_APP_UNAVAILABLE").hasNoCause();
        var throttled = new GitHubAppCatalog(101,(path,token,body,timeout) -> {
            throw new GitHubAppTransport.ProviderFailure(GitHubAppTransport.Failure.QUOTA);
        });
        assertThatThrownBy(() -> throttled.installations(TOKEN)).hasMessage("GITHUB_APP_RATE_LIMITED");
    }
}
