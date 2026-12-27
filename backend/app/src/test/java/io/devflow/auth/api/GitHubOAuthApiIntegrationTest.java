package io.devflow.auth.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.entity.IdentityProvider;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.entity.UserIdentityEntity;
import io.devflow.auth.internal.oauth.GitHubOAuthClient;
import io.devflow.auth.internal.oauth.GitHubProfile;
import io.devflow.auth.internal.oauth.OAuthGrantService;
import io.devflow.auth.internal.oauth.OAuthProviderUnavailableException;
import io.devflow.auth.internal.repository.UserIdentityRepository;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.auth.internal.security.StompSessionRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.util.UriComponents;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * T-049: GitHub sign-in, linking, unlinking, re-authentication, invitation matching and deletion through the REST
 * API (H2). GitHub itself is stubbed at {@link GitHubOAuthClient}, whose HTTP behaviour has its own tests.
 */
@SpringBootTest(properties = {
        "devflow.oauth.github.enabled=true",
        "devflow.oauth.github.client-id=test-client",
        "devflow.oauth.github.client-secret=test-secret",
        "devflow.oauth.github.authorize-url=https://github.test/login/oauth/authorize",
        "devflow.verification.frontend-base-url=http://localhost:5173"
})
@AutoConfigureMockMvc
@org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
class GitHubOAuthApiIntegrationTest {

    private static final String SPA = "http://localhost:5173";
    private static final String PASSWORD = "Passw0rd!GitHub";
    private static final AtomicInteger IP = new AtomicInteger(1);

    /** Movable clock shared by every Auth service in this context. */
    static final class MovableClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-01T10:00:00Z"));

        void advance(Duration duration) {
            now.updateAndGet(instant -> instant.plus(duration));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }

    @TestConfiguration
    static class ClockConfig {
        @Bean
        @Primary
        MovableClock movableClock() {
            return new MovableClock();
        }
    }

    @MockitoBean
    private GitHubOAuthClient gitHub;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserIdentityRepository identityRepository;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private MovableClock clock;

    @Autowired
    private OAuthGrantService grantService;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private StompSessionRegistry stompSessionRegistry;

    private String ip;
    /** Handoff-binding cookie set by the last LOGIN callback, as the browser would keep it. */
    private String handoffCookie;
    private final Map<UUID, UUID> sessions = new java.util.HashMap<>();

    @BeforeEach
    void setUp() {
        reset(gitHub);
        // A fresh client IP per test keeps the per-IP rate limits out of the way.
        ip = "198.51.100." + (IP.getAndIncrement() % 250 + 1);
    }

    // --- Discovery and the disabled flag ---------------------------------------------------------------

    @Test
    void providersReportGitHubEnabled() throws Exception {
        mockMvc.perform(get("/api/v1/auth/providers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.github.enabled").value(true));
    }

    // --- Starting a flow -------------------------------------------------------------------------------

    @Test
    void authorizeReturnsAPkceUrlWithStateScopesAndSetsTheBindingCookie() throws Exception {
        MvcResult result = withIp(post("/api/v1/auth/oauth/github/authorize"))
                .andExpect(status().isOk())
                .andReturn();

        String setCookie = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(setCookie).startsWith("devflow_oauth_binding=").contains("HttpOnly").contains("Secure")
                .contains("SameSite=Lax").contains("Path=/api/v1/auth/oauth/github");
        UriComponents url = UriComponentsBuilder.fromUriString(json(result).path("authorizationUrl").asText()).build();
        assertThat(url.getHost()).isEqualTo("github.test");
        org.springframework.util.MultiValueMap<String, String> query = url.getQueryParams();
        assertThat(query.get("client_id")).containsExactly("test-client");
        assertThat(decode(query.getFirst("scope"))).isEqualTo("read:user user:email");
        assertThat(query.getFirst("state")).matches("[A-Za-z0-9_-]{43}");
        assertThat(query.getFirst("code_challenge")).matches("[A-Za-z0-9_-]{43}");
        assertThat(query.get("code_challenge_method")).containsExactly("S256");
        assertThat(decode(query.getFirst("redirect_uri")))
                .isEqualTo(SPA + "/api/v1/auth/oauth/github/callback");
        assertThat(query).doesNotContainKey("prompt");
    }

    // --- Callback validation ---------------------------------------------------------------------------

    @Test
    void callbackRejectsUnknownStateWithoutCallingGitHub() throws Exception {
        String location = callback("good-code", "A".repeat(43), "binding");

        assertThat(location).isEqualTo(SPA + "/login?error=OAUTH_STATE_INVALID");
        verify(gitHub, never()).authenticate(anyString(), anyString(), anyString());
    }

    @Test
    void callbackRejectsAMalformedState() throws Exception {
        assertThat(callback("good-code", "short", "binding")).isEqualTo(SPA + "/login?error=OAUTH_STATE_INVALID");
        verify(gitHub, never()).authenticate(anyString(), anyString(), anyString());
    }

    @Test
    void callbackRejectsAMissingOrWrongBindingCookie() throws Exception {
        Started missing = startLogin();
        assertThat(callback("good-code", missing.state, null)).isEqualTo(SPA + "/login?error=OAUTH_STATE_INVALID");
        // The refused attempt spent the state (committed despite the failure): the right cookie cannot revive it.
        assertThat(callback("good-code", missing.state, missing.binding))
                .isEqualTo(SPA + "/login?error=OAUTH_STATE_INVALID");

        Started wrong = startLogin();
        assertThat(callback("good-code", wrong.state, "someone-else"))
                .isEqualTo(SPA + "/login?error=OAUTH_STATE_INVALID");
        verify(gitHub, never()).authenticate(anyString(), anyString(), anyString());
    }

    @Test
    void callbackStateIsSingleUse() throws Exception {
        stubGitHub(profile(1001, "replay@example.test"));
        Started flow = startLogin();
        assertThat(callback("good-code", flow.state, flow.binding)).startsWith(SPA + "/oauth/github/callback#code=");

        assertThat(callback("good-code", flow.state, flow.binding)).isEqualTo(SPA + "/login?error=OAUTH_STATE_INVALID");
    }

    @Test
    void callbackRejectsAnExpiredState() throws Exception {
        Started flow = startLogin();
        clock.advance(Duration.ofMinutes(11));

        assertThat(callback("good-code", flow.state, flow.binding)).isEqualTo(SPA + "/login?error=OAUTH_STATE_INVALID");
        verify(gitHub, never()).authenticate(anyString(), anyString(), anyString());
    }

    @Test
    void callbackRejectsAMalformedCode() throws Exception {
        Started flow = startLogin();

        assertThat(callback("bad code!", flow.state, flow.binding))
                .isEqualTo(SPA + "/login?error=OAUTH_STATE_INVALID");
        verify(gitHub, never()).authenticate(anyString(), anyString(), anyString());
    }

    @Test
    void deniedOnGitHubIsCancelledAndConsumesTheState() throws Exception {
        Started flow = startLogin();

        MvcResult denied = mockMvc.perform(get("/api/v1/auth/oauth/github/callback")
                        .param("error", "access_denied").param("state", flow.state)
                        .cookie(new Cookie("devflow_oauth_binding", flow.binding))
                        .with(remoteAddr()))
                .andExpect(status().isFound()).andReturn();
        assertThat(denied.getResponse().getHeader(HttpHeaders.LOCATION)).isEqualTo(SPA + "/login?error=OAUTH_CANCELLED");
        assertThat(callback("good-code", flow.state, flow.binding)).isEqualTo(SPA + "/login?error=OAUTH_STATE_INVALID");
    }

    @Test
    void gitHubOutageFailsClosed() throws Exception {
        when(gitHub.authenticate(anyString(), anyString(), anyString()))
                .thenThrow(new OAuthProviderUnavailableException());
        Started flow = startLogin();

        assertThat(callback("good-code", flow.state, flow.binding))
                .isEqualTo(SPA + "/login?error=OAUTH_PROVIDER_UNAVAILABLE");
        assertThat(userRepository.findByEmail("nobody@example.test")).isEmpty();
    }

    @Test
    void callbackPassesTheStoredPkceVerifierAndClearsTheCookie() throws Exception {
        stubGitHub(profile(1002, "pkce@example.test"));
        Started flow = startLogin();

        MvcResult result = mockMvc.perform(get("/api/v1/auth/oauth/github/callback")
                        .param("code", "good-code").param("state", flow.state)
                        .cookie(new Cookie("devflow_oauth_binding", flow.binding))
                        .with(remoteAddr()))
                .andExpect(status().isFound())
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andReturn();

        org.mockito.ArgumentCaptor<String> verifier = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(gitHub).authenticate(eq("good-code"), verifier.capture(), eq(SPA + "/api/v1/auth/oauth/github/callback"));
        String challenge = UriComponentsBuilder.fromUriString(flow.url).build().getQueryParams()
                .getFirst("code_challenge");
        assertThat(challenge).isEqualTo(s256(verifier.getValue()));
        assertThat(result.getResponse().getHeader(HttpHeaders.SET_COOKIE)).contains("Max-Age=0");
    }

    // --- Handoff exchange ------------------------------------------------------------------------------

    @Test
    void githubExchangeIssuesSessionMetadataAtCurrentAccountVersion() throws Exception {
        UserEntity user = linkedPasswordUser("github-sid@example.test", 10031);
        jdbc.update("UPDATE users SET token_version = 3 WHERE id = ?", user.getId());
        stubGitHub(profile(10031, user.getEmail()));
        String code = fragmentValue(completeLogin(), "code");
        JsonNode signedIn = json(withIp(post("/api/v1/auth/oauth/exchange")
                        .cookie(new Cookie("devflow_oauth_handoff", handoffCookie))
                        .header(HttpHeaders.USER_AGENT, "Mozilla/5.0 (Android 14) Firefox/123.0")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("code", code))))
                .andExpect(status().isOk()).andReturn());
        String access = signedIn.path("accessToken").asText();
        UUID family = jdbc.queryForObject("""
                SELECT family_id FROM refresh_tokens WHERE user_id = ? AND session_token_version = 3
                """, UUID.class, user.getId());
        assertThat(family).isNotNull();
        withIp(get("/api/v1/auth/me/sessions").header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessions.length()").value(1))
                .andExpect(jsonPath("$.sessions[0].sessionId").value(family.toString()))
                .andExpect(jsonPath("$.sessions[0].current").value(true))
                .andExpect(jsonPath("$.sessions[0].deviceLabel").value("Firefox on Android"));
    }

    @Test
    void handoffFragmentHasNoJwtAndExchangesOnce() throws Exception {
        stubGitHub(profile(1003, "handoff@example.test"));
        String location = completeLogin();

        assertThat(location).doesNotContain("eyJ").doesNotContain("?");
        String code = fragmentValue(location, "code");
        JsonNode tokens = exchange(code, 200);
        assertThat(tokens.path("accessToken").asText()).startsWith("eyJ");
        assertThat(tokens.path("refreshToken").asText()).isNotBlank();
        assertThat(tokens.path("tokenType").asText()).isEqualTo("Bearer");
        assertThat(tokens.path("user").path("email").asText()).isEqualTo("handoff@example.test");

        JsonNode reused = exchange(code, 400);
        assertThat(reused.path("code").asText()).isEqualTo("OAUTH_HANDOFF_INVALID");
    }

    @Test
    void handoffSetsAStrictCookieAndCannotBeExchangedInAnotherBrowser() throws Exception {
        stubGitHub(profile(1005, "swap@example.test"));
        Started flow = startLogin();
        MvcResult result = mockMvc.perform(get("/api/v1/auth/oauth/github/callback")
                        .param("code", "good-code").param("state", flow.state)
                        .cookie(new Cookie("devflow_oauth_binding", flow.binding))
                        .with(remoteAddr()))
                .andExpect(status().isFound()).andReturn();
        List<String> cookies = result.getResponse().getHeaders(HttpHeaders.SET_COOKIE);
        assertThat(cookies).anySatisfy(cookie -> assertThat(cookie).startsWith("devflow_oauth_handoff=")
                .contains("HttpOnly").contains("Secure").contains("SameSite=Strict")
                .contains("Path=/api/v1/auth/oauth/exchange"));
        String code = fragmentValue(result.getResponse().getHeader(HttpHeaders.LOCATION), "code");
        String binding = result.getResponse().getCookie("devflow_oauth_handoff").getValue();

        // Login CSRF / session swap: the link opened in a browser without (or with another) handoff cookie.
        assertThat(exchange(code, null, 400).path("code").asText()).isEqualTo("OAUTH_HANDOFF_INVALID");
        assertThat(exchange(code, "someone-elses-binding", 400).path("code").asText())
                .isEqualTo("OAUTH_HANDOFF_INVALID");
        MvcResult exchanged = withIp(post("/api/v1/auth/oauth/exchange").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\"}").cookie(new Cookie("devflow_oauth_handoff", binding)))
                .andExpect(status().isOk()).andReturn();
        assertThat(exchanged.getResponse().getHeader(HttpHeaders.SET_COOKIE))
                .startsWith("devflow_oauth_handoff=;").contains("Max-Age=0");
    }

    @Test
    void anUnencodableEmailDomainIsRejectedWithARedirect() throws Exception {
        stubGitHub(profile(1006, "a@" + "x".repeat(64) + ".test"));
        Started flow = startLogin();

        assertThat(callback("good-code", flow.state, flow.binding))
                .isEqualTo(SPA + "/login?error=EMAIL_DOMAIN_REJECTED");
    }

    @Test
    void handoffExpiresAfterSixtySeconds() throws Exception {
        stubGitHub(profile(1004, "late@example.test"));
        String code = fragmentValue(completeLogin(), "code");
        clock.advance(Duration.ofSeconds(61));

        assertThat(exchange(code, 400).path("code").asText()).isEqualTo("OAUTH_HANDOFF_INVALID");
    }

    @Test
    void exchangeIsRateLimitedPerIp() throws Exception {
        for (int i = 0; i < 10; i++) {
            withIp(post("/api/v1/auth/oauth/exchange").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"code\":\"nope-" + i + "\"}"));
        }
        withIp(post("/api/v1/auth/oauth/exchange").contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"nope\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
    }

    @Test
    void startIsRateLimitedPerIp() throws Exception {
        for (int i = 0; i < 10; i++) {
            withIp(post("/api/v1/auth/oauth/github/authorize")).andExpect(status().isOk());
        }
        withIp(post("/api/v1/auth/oauth/github/authorize"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
    }

    // --- Account resolution (D4) -----------------------------------------------------------------------

    @Test
    void firstSignInCreatesAnActivePasswordlessLinkedAccount() throws Exception {
        stubGitHub(new GitHubProfile(2001, "new-dev", "New Dev", "https://avatars.example/u/2001",
                List.of("new.dev@example.test", "work@corp.test"), "new.dev@example.test"));
        exchange(fragmentValue(completeLogin(), "code"), 200);

        UserEntity user = userRepository.findByEmail("new.dev@example.test").orElseThrow();
        assertThat(user.isActive()).isTrue();
        assertThat(user.getPasswordHash()).isNull();
        assertThat(user.getEmailVerifiedAt()).isNotNull();
        assertThat(user.getFullName()).isEqualTo("New Dev");
        assertThat(user.getAvatarUrl()).isEqualTo("https://avatars.example/u/2001");
        UserIdentityEntity identity = transactionTemplate.execute(status -> {
            UserIdentityEntity found = identityRepository
                    .findByProviderAndProviderUserId(IdentityProvider.GITHUB, "2001").orElseThrow();
            found.getEmails();
            return found;
        });
        assertThat(identity.getUser().getId()).isEqualTo(user.getId());
        assertThat(identity.getProviderLogin()).isEqualTo("new-dev");
        assertThat(emailsOf(user.getId())).containsExactlyInAnyOrder("new.dev@example.test", "work@corp.test");
        assertThat(counter("login", "created")).isPositive();
    }

    @Test
    void htmlOnlyNameFallsBackToTheLogin() throws Exception {
        stubGitHub(new GitHubProfile(2002, "plain-login", "<b></b>", null, List.of("html@example.test"),
                "html@example.test"));
        completeLogin();

        assertThat(userRepository.findByEmail("html@example.test").orElseThrow().getFullName())
                .isEqualTo("plain-login");
    }

    @Test
    void linkedUserSignsInAfterChangingTheirGitHubEmail() throws Exception {
        stubGitHub(profile(2003, "first@example.test"));
        completeLogin();
        UUID userId = userRepository.findByEmail("first@example.test").orElseThrow().getId();

        stubGitHub(new GitHubProfile(2003, "renamed", "Renamed", null, List.of("second@example.test"),
                "second@example.test"));
        JsonNode tokens = exchange(fragmentValue(completeLogin(), "code"), 200);

        assertThat(tokens.path("user").path("id").asText()).isEqualTo(userId.toString());
        assertThat(userRepository.findById(userId).orElseThrow().getEmail()).isEqualTo("first@example.test");
        assertThat(emailsOf(userId)).containsExactly("second@example.test");
        assertThat(userRepository.findByEmail("second@example.test")).isEmpty();
    }

    @Test
    void linkedUserWithNoVerifiedEmailLeftStillSignsInAndTheSetIsEmptied() throws Exception {
        stubGitHub(profile(2004, "had-email@example.test"));
        completeLogin();
        UUID userId = userRepository.findByEmail("had-email@example.test").orElseThrow().getId();

        stubGitHub(new GitHubProfile(2004, "no-email", null, null, List.of(), null));
        JsonNode tokens = exchange(fragmentValue(completeLogin(), "code"), 200);

        assertThat(tokens.path("user").path("id").asText()).isEqualTo(userId.toString());
        assertThat(emailsOf(userId)).isEmpty();
    }

    @Test
    void noVerifiedEmailCreatesNothing() throws Exception {
        stubGitHub(new GitHubProfile(2005, "unverified", null, null, List.of(), null));

        assertThat(completeLogin()).isEqualTo(SPA + "/login?error=GITHUB_EMAIL_UNVERIFIED");
        assertThat(identityRepository.findByProviderAndProviderUserId(IdentityProvider.GITHUB, "2005")).isEmpty();
    }

    @Test
    void disposableDomainIsRejected() throws Exception {
        stubGitHub(profile(2006, "someone@mailinator.com"));

        assertThat(completeLogin()).isEqualTo(SPA + "/login?error=EMAIL_DOMAIN_REJECTED");
        assertThat(userRepository.findByEmail("someone@mailinator.com")).isEmpty();
    }

    @Test
    void collisionWithAnActiveAccountRequiresLinkingAndLinksNothing() throws Exception {
        UserEntity existing = passwordUser("taken@example.test");
        stubGitHub(new GitHubProfile(2007, "collider", null, null, List.of("other@example.test",
                "taken@example.test"), "other@example.test"));

        assertThat(completeLogin()).isEqualTo(SPA + "/login?error=GITHUB_ACCOUNT_LINK_REQUIRED");
        assertThat(identityRepository.findByUserIdAndProvider(existing.getId(), IdentityProvider.GITHUB)).isEmpty();
        assertThat(userRepository.findByEmail("other@example.test")).isEmpty();
    }

    @Test
    void collisionWithAPendingAccountReplacesIt() throws Exception {
        UserEntity pending = userRepository.saveAndFlush(
                new UserEntity("pending@example.test", passwordEncoder.encode(PASSWORD), "Pending"));
        jdbc.update("INSERT INTO verification_tokens(id, user_id, token_hash, type, expires_at, created_at, updated_at) "
                + "VALUES (?, ?, ?, 'EMAIL_VERIFICATION', ?, ?, ?)", UUID.randomUUID(), pending.getId(),
                "p".repeat(64), java.sql.Timestamp.from(clock.instant().plusSeconds(3600)),
                java.sql.Timestamp.from(clock.instant()), java.sql.Timestamp.from(clock.instant()));
        stubGitHub(profile(2008, "pending@example.test"));

        exchange(fragmentValue(completeLogin(), "code"), 200);

        UserEntity replaced = userRepository.findByEmail("pending@example.test").orElseThrow();
        assertThat(replaced.getId()).isNotEqualTo(pending.getId());
        assertThat(replaced.isActive()).isTrue();
        assertThat(replaced.getPasswordHash()).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM verification_tokens WHERE user_id = ?", Long.class,
                pending.getId())).isZero();
    }

    @Test
    void concurrentFirstSignInsCreateASingleUser() throws Exception {
        // Through the real callback: a lost unique-constraint race is retried by GitHubOAuthCallbackService.
        stubGitHub(profile(2009, "race@example.test"));
        double created = counter("login", "created");
        double signedIn = counter("login", "signed_in");
        Started a = startLogin();
        Started b = startLogin();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        Callable<String> first = () -> {
            start.await();
            return callback("good-code", a.state, a.binding);
        };
        Callable<String> second = () -> {
            start.await();
            return callback("good-code", b.state, b.binding);
        };
        Future<String> one = pool.submit(first);
        Future<String> two = pool.submit(second);
        start.countDown();

        assertThat(List.of(one.get(), two.get()))
                .allSatisfy(location -> assertThat(location).startsWith(SPA + "/oauth/github/callback#code="));
        pool.shutdown();
        assertThat(counter("login", "created")).isEqualTo(created + 1);
        assertThat(counter("login", "signed_in")).isEqualTo(signedIn + 1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email = 'race@example.test'", Long.class))
                .isEqualTo(1L);
    }

    // --- Password-less accounts (D6) -------------------------------------------------------------------

    @Test
    void passwordLoginOnAGitHubOnlyAccountIsTheGenericError() throws Exception {
        stubGitHub(profile(3001, "gh-only@example.test"));
        completeLogin();

        withIp(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"gh-only@example.test\",\"password\":\"Anything123\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void resetPasswordLetsAGitHubOnlyUserAddAPasswordAndKeepTheLink() throws Exception {
        stubGitHub(profile(3002, "adds-password@example.test"));
        completeLogin();
        UserEntity user = userRepository.findByEmail("adds-password@example.test").orElseThrow();
        String raw = "reset-token-" + UUID.randomUUID();
        jdbc.update("INSERT INTO verification_tokens(id, user_id, token_hash, type, expires_at, created_at, updated_at) "
                + "VALUES (?, ?, ?, 'PASSWORD_RESET', ?, ?, ?)", UUID.randomUUID(), user.getId(), sha256(raw),
                java.sql.Timestamp.from(clock.instant().plusSeconds(600)),
                java.sql.Timestamp.from(clock.instant()), java.sql.Timestamp.from(clock.instant()));

        Started pendingLogin = startLogin();
        String pendingCode = fragmentValue(callback("good-code", pendingLogin.state, pendingLogin.binding), "code");

        withIp(post("/api/v1/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + raw + "\",\"newPassword\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk());
        // A handoff issued before the reset cannot mint sessions after it.
        assertThat(exchange(pendingCode, 400).path("code").asText()).isEqualTo("OAUTH_HANDOFF_INVALID");

        withIp(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"adds-password@example.test\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk());
        assertThat(identityRepository.findByUserIdAndProvider(user.getId(), IdentityProvider.GITHUB)).isPresent();
    }

    // --- Linking, unlinking, sign-in methods (5.1) -----------------------------------------------------

    @Test
    void linkFromAPasswordAccount() throws Exception {
        UserEntity user = passwordUser("linker@example.test");
        stubGitHub(new GitHubProfile(4001, "linker", null, null, List.of("linker-work@example.test"),
                "linker-work@example.test"));

        Started flow = start("/api/v1/auth/oauth/github/link", user);
        assertThat(flow.url).contains("prompt=select_account");
        assertThat(callback("good-code", flow.state, flow.binding)).isEqualTo(SPA + "/account?linked=github");

        assertThat(identityRepository.findByUserIdAndProvider(user.getId(), IdentityProvider.GITHUB))
                .get().extracting(UserIdentityEntity::getProviderUserId).isEqualTo("4001");
        withIp(authed(get("/api/v1/auth/me/sign-in-methods"), user))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasPassword").value(true))
                .andExpect(jsonPath("$.github.login").value("linker"))
                .andExpect(jsonPath("$.github.linkedAt").exists())
                .andExpect(jsonPath("$.github.emails").doesNotExist());
    }

    @Test
    void aLinkStartedBeforeItsSessionEndedDoesNotComplete() throws Exception {
        List<String> revocations = List.of(
                "UPDATE users SET token_version = token_version + 1 WHERE id = ?",
                "UPDATE refresh_tokens SET revoked_at = created_at WHERE user_id = ?");
        for (int i = 0; i < revocations.size(); i++) {
            UserEntity user = passwordUser("ended-" + i + "@example.test");
            stubGitHub(profile(4100 + i, "ended-work-" + i + "@example.test"));
            Started flow = start("/api/v1/auth/oauth/github/link", user);
            jdbc.update(revocations.get(i), user.getId());

            assertThat(callback("good-code", flow.state, flow.binding))
                    .isEqualTo(SPA + "/account?error=OAUTH_STATE_INVALID");
            assertThat(identityRepository.findByUserIdAndProvider(user.getId(), IdentityProvider.GITHUB)).isEmpty();
        }
    }

    @Test
    void aConfirmationStartedBeforeItsSessionEndedIssuesNoGrant() throws Exception {
        UserEntity user = linkedGitHubOnlyUser("ended-reauth@example.test", 4110);
        stubGitHub(profile(4110, "ended-reauth@example.test"));
        Started flow = start("/api/v1/auth/oauth/github/reauth", user);
        jdbc.update("UPDATE refresh_tokens SET revoked_at = created_at WHERE user_id = ?", user.getId());

        assertThat(callback("good-code", flow.state, flow.binding))
                .isEqualTo(SPA + "/account?error=OAUTH_STATE_INVALID");
    }

    @Test
    void linkingNeedsATokenThatNamesItsSession() throws Exception {
        UserEntity user = passwordUser("no-session@example.test");
        String old = jwtTokenProvider.generateAccessToken(user.getId(), user.getEmail(), user.getTokenVersion());
        withIp(post("/api/v1/auth/oauth/github/link").header(HttpHeaders.AUTHORIZATION, "Bearer " + old))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SESSION_REFRESH_REQUIRED"));
    }

    @Test
    void linkBackfillsAvatarWhenMissingAndPreservesExistingAvatar() throws Exception {
        UserEntity withoutAvatar = passwordUser("no-avatar@example.test");
        stubGitHub(new GitHubProfile(4008, "no-avatar", null, "https://avatars.example/u/4008",
                List.of("no-avatar@example.test"), "no-avatar@example.test"));
        Started flow1 = start("/api/v1/auth/oauth/github/link", withoutAvatar);
        assertThat(callback("good-code", flow1.state, flow1.binding)).isEqualTo(SPA + "/account?linked=github");
        assertThat(userRepository.findById(withoutAvatar.getId()).orElseThrow().getAvatarUrl())
                .isEqualTo("https://avatars.example/u/4008");

        UserEntity withAvatar = passwordUser("has-avatar@example.test");
        withAvatar.setAvatarUrl("https://cdn.example/custom.png");
        userRepository.saveAndFlush(withAvatar);
        stubGitHub(new GitHubProfile(4009, "has-avatar", null, "https://avatars.example/u/4009",
                List.of("has-avatar@example.test"), "has-avatar@example.test"));
        Started flow2 = start("/api/v1/auth/oauth/github/link", withAvatar);
        assertThat(callback("good-code", flow2.state, flow2.binding)).isEqualTo(SPA + "/account?linked=github");
        assertThat(userRepository.findById(withAvatar.getId()).orElseThrow().getAvatarUrl())
                .isEqualTo("https://cdn.example/custom.png");
    }

    @Test
    void linkingAGitHubAccountOfAnotherUserIsRefused() throws Exception {
        stubGitHub(profile(4002, "owner-of-4002@example.test"));
        completeLogin();
        UserEntity other = passwordUser("wants-4002@example.test");

        Started flow = start("/api/v1/auth/oauth/github/link", other);
        assertThat(callback("good-code", flow.state, flow.binding))
                .isEqualTo(SPA + "/account?error=GITHUB_IDENTITY_IN_USE");
        assertThat(identityRepository.findByUserIdAndProvider(other.getId(), IdentityProvider.GITHUB)).isEmpty();
    }

    @Test
    void startingALinkWhenAlreadyLinkedIsAConflict() throws Exception {
        UserEntity user = linkedPasswordUser("already@example.test", 4003);

        withIp(authed(post("/api/v1/auth/oauth/github/link"), user))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("GITHUB_ALREADY_LINKED"));
    }

    @Test
    void unlinkWithAPasswordRevokesOldTokens() throws Exception {
        UserEntity user = linkedPasswordUser("unlinker@example.test", 4004);
        String access = accessToken(user);
        String refresh = jwtTokenProvider.generateRefreshToken(user.getId(), user.getEmail(), user.getTokenVersion());
        WebSocketSession socket = openStompSocket(user.getId());

        withIp(delete("/api/v1/auth/identities/github").header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
                .andExpect(status().isNoContent());

        // Closed asynchronously (StompSessionCloser), after the transaction released its connection.
        verify(socket, timeout(5000))
                .close(argThat(closeStatus -> closeStatus.getCode() == CloseStatus.POLICY_VIOLATION.getCode()));

        assertThat(identityRepository.findByUserIdAndProvider(user.getId(), IdentityProvider.GITHUB)).isEmpty();
        withIp(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
                .andExpect(status().isUnauthorized());
        withIp(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + refresh + "\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void unlinkVoidsAHandoffIssuedJustBefore() throws Exception {
        UserEntity user = linkedPasswordUser("unlink-handoff@example.test", 4007);
        stubGitHub(profile(4007, "unlink-handoff@example.test"));
        Started flow = startLogin();
        String code = fragmentValue(callback("good-code", flow.state, flow.binding), "code");

        withIp(authed(delete("/api/v1/auth/identities/github"), user)).andExpect(status().isNoContent());

        assertThat(exchange(code, 400).path("code").asText()).isEqualTo("OAUTH_HANDOFF_INVALID");
    }

    @Test
    void unlinkRevokesPersonalAccessTokens() throws Exception {
        UserEntity user = linkedPasswordUser("unlink-pat@example.test", 4006);
        MvcResult created = withIp(authed(post("/api/v1/auth/tokens").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"cli\"}"), user)).andExpect(status().isCreated()).andReturn();
        assertThat(json(created).path("token").asText()).startsWith("dfp_");

        withIp(authed(delete("/api/v1/auth/identities/github"), user)).andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM personal_access_tokens WHERE user_id = ? "
                + "AND revoked_at IS NULL", Long.class, user.getId())).isZero();
    }

    @Test
    void unlinkingTheLastSignInMethodIsRefused() throws Exception {
        stubGitHub(profile(4005, "only-github@example.test"));
        completeLogin();
        UserEntity user = userRepository.findByEmail("only-github@example.test").orElseThrow();

        withIp(authed(delete("/api/v1/auth/identities/github"), user))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LAST_SIGN_IN_METHOD"));
        assertThat(identityRepository.findByUserIdAndProvider(user.getId(), IdentityProvider.GITHUB)).isPresent();
        withIp(authed(get("/api/v1/auth/me/sign-in-methods"), user))
                .andExpect(jsonPath("$.hasPassword").value(false))
                .andExpect(jsonPath("$.github.login").value("login-4005"));
    }

    @Test
    void unlinkWithNothingLinkedIsNotFound() throws Exception {
        UserEntity user = passwordUser("nothing-linked@example.test");

        withIp(authed(delete("/api/v1/auth/identities/github"), user))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GITHUB_NOT_LINKED"));
        withIp(authed(get("/api/v1/auth/me/sign-in-methods"), user))
                .andExpect(jsonPath("$.hasPassword").value(true))
                .andExpect(jsonPath("$.github").doesNotExist());
    }

    // --- Invitations (6.1) -----------------------------------------------------------------------------

    @Test
    void invitationIsAcceptedForAVerifiedGitHubEmailOnly() throws Exception {
        UserEntity owner = passwordUser("inv-owner@example.test");
        UserEntity invitee = linkedPasswordUser("personal@example.test", 5001);
        UUID workspace = createWorkspace(owner);

        String good = invite(owner, workspace, "work-5001@corp.test");
        withIp(authed(post("/api/v1/auth/invitations/accept").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + good + "\"}"), invitee))
                .andExpect(status().isOk());

        String unrelated = invite(owner, workspace, "unrelated@corp.test");
        UserEntity stranger = linkedPasswordUser("stranger@example.test", 5002);
        withIp(authed(post("/api/v1/auth/invitations/accept").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + unrelated + "\"}"), stranger))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INVITATION_EMAIL_MISMATCH"));
    }

    // --- Re-authentication and deletion (6.3) ----------------------------------------------------------

    @Test
    void gitHubOnlyUserDeletesTheirAccountAfterReauthAndCanSignUpAgain() throws Exception {
        stubGitHub(profile(6001, "deleter@example.test"));
        completeLogin();
        UserEntity user = userRepository.findByEmail("deleter@example.test").orElseThrow();

        String grant = reauth(user);
        withIp(authed(delete("/api/v1/auth/me").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reauthToken\":\"" + grant + "\"}"), user))
                .andExpect(status().isNoContent());

        assertThat(userRepository.findById(user.getId())).isEmpty();
        assertThat(identityRepository.findByProviderAndProviderUserId(IdentityProvider.GITHUB, "6001")).isEmpty();

        stubGitHub(profile(6001, "deleter@example.test"));
        exchange(fragmentValue(completeLogin(), "code"), 200);
        UserEntity again = userRepository.findByEmail("deleter@example.test").orElseThrow();
        assertThat(again.getId()).isNotEqualTo(user.getId());
    }

    @Test
    void reauthWithADifferentGitHubAccountIsRefused() throws Exception {
        UserEntity user = linkedGitHubOnlyUser("reauth-mismatch@example.test", 6002);
        Started flow = start("/api/v1/auth/oauth/github/reauth", user);
        stubGitHub(profile(6999, "someone-else@example.test"));

        assertThat(callback("good-code", flow.state, flow.binding))
                .isEqualTo(SPA + "/account?error=REAUTHENTICATION_FAILED");
    }

    @Test
    void accountsWithAPasswordCannotUseGitHubReauth() throws Exception {
        UserEntity user = linkedPasswordUser("has-password@example.test", 6008);

        withIp(authed(post("/api/v1/auth/oauth/github/reauth"), user))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PASSWORD_REAUTH_REQUIRED"));

        // A grant obtained while the account had no password is refused once a password is set.
        jdbc.update("UPDATE users SET password_hash = NULL WHERE id = ?", user.getId());
        String grant = reauth(user);
        jdbc.update("UPDATE users SET password_hash = ? WHERE id = ?", passwordEncoder.encode(PASSWORD), user.getId());
        deleteWithToken(user, grant).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("REAUTHENTICATION_FAILED"));
        assertThat(userRepository.findById(user.getId())).isPresent();
    }

    @Test
    void reauthWithoutALinkIsNotFound() throws Exception {
        UserEntity user = passwordUser("reauth-unlinked@example.test");

        withIp(authed(post("/api/v1/auth/oauth/github/reauth"), user))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GITHUB_NOT_LINKED"));
    }

    @Test
    void expiredReusedOrForeignGrantsAreRefusedAndDeleteNothing() throws Exception {
        UserEntity user = linkedGitHubOnlyUser("grant-owner@example.test", 6003);
        UserEntity other = linkedGitHubOnlyUser("grant-thief@example.test", 6004);

        String foreign = reauth(user);
        deleteWithToken(other, foreign).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("REAUTHENTICATION_FAILED"));

        String expired = reauth(user);
        clock.advance(Duration.ofMinutes(6));
        deleteWithToken(user, expired).andExpect(status().isForbidden());

        assertThat(userRepository.findById(user.getId())).isPresent();
        assertThat(userRepository.findById(other.getId())).isPresent();
    }

    @Test
    void aGrantIsSingleUse() throws Exception {
        UserEntity owner = linkedGitHubOnlyUser("blocked-owner@example.test", 6005);
        UserEntity member = passwordUser("blocked-member@example.test");
        UUID workspace = createWorkspace(owner);
        jdbc.update("INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'MEMBER', ?, ?)", UUID.randomUUID(), workspace, member.getId(),
                java.sql.Timestamp.from(clock.instant()), java.sql.Timestamp.from(clock.instant()));

        // Refused deletion (still owns a shared workspace): the identity stays and the grant is not spent.
        String grant = reauth(owner);
        deleteWithToken(owner, grant).andExpect(status().isConflict());
        assertThat(identityRepository.findByUserIdAndProvider(owner.getId(), IdentityProvider.GITHUB)).isPresent();
        assertThat(spendGrant(grant, owner.getId())).isTrue();

        // A spent grant is refused on replay, and the account stays.
        UserEntity solo = linkedGitHubOnlyUser("single-use@example.test", 6006);
        String once = reauth(solo);
        assertThat(spendGrant(once, solo.getId())).isTrue();
        assertThat(spendGrant(once, solo.getId())).isFalse();
        deleteWithToken(solo, once).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("REAUTHENTICATION_FAILED"));
        assertThat(userRepository.findById(solo.getId())).isPresent();
    }

    @Test
    void deletionNeedsExactlyOneCredential() throws Exception {
        UserEntity user = linkedPasswordUser("both-or-neither@example.test", 6007);

        withIp(authed(delete("/api/v1/auth/me").contentType(MediaType.APPLICATION_JSON).content("{}"), user))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        withIp(authed(delete("/api/v1/auth/me").contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"" + PASSWORD + "\",\"reauthToken\":\"abc\"}"), user))
                .andExpect(status().isBadRequest());
        withIp(authed(delete("/api/v1/auth/me").contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"" + PASSWORD + "\"}"), user))
                .andExpect(status().isNoContent());
    }

    // --- Observability (4.4) ---------------------------------------------------------------------------

    @Test
    void countsOutcomesAndNeverLogsCodesStatesTokensOrRawEmails(
            org.springframework.boot.test.system.CapturedOutput output) throws Exception {
        double created = counter("login", "created");
        double signedIn = counter("login", "signed_in");
        double linkRequired = counter("login", "link_required");
        double stateInvalid = counter("login", "state_invalid");

        stubGitHub(profile(7001, "observed.person@example.test"));
        Started first = startLogin();
        String location = callback("secret-code-7001", first.state, first.binding);
        org.mockito.ArgumentCaptor<String> verifier = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(gitHub).authenticate(eq("secret-code-7001"), verifier.capture(), anyString());
        String handoff = fragmentValue(location, "code");
        String handoffBinding = handoffCookie;
        JsonNode tokens = exchange(handoff, 200);
        String access = tokens.path("accessToken").asText();
        String refresh = tokens.path("refreshToken").asText();
        completeLogin();
        passwordUser("observed.taken@example.test");
        stubGitHub(profile(7002, "observed.taken@example.test"));
        completeLogin();
        callback("x", "B".repeat(43), "nope");
        String grant = reauth(linkedGitHubOnlyUser("observed.reauth@example.test", 7003));

        assertThat(counter("login", "created")).isEqualTo(created + 1);
        assertThat(counter("login", "signed_in")).isEqualTo(signedIn + 1);
        assertThat(counter("login", "link_required")).isEqualTo(linkRequired + 1);
        assertThat(counter("login", "state_invalid")).isEqualTo(stateInvalid + 1);
        assertThat(output.getAll())
                .doesNotContain("secret-code-7001")
                .doesNotContain(first.state)
                .doesNotContain(first.binding)
                .doesNotContain(handoff)
                .doesNotContain(access)
                .doesNotContain(refresh)
                .doesNotContain(handoffBinding)
                .doesNotContain(verifier.getValue())
                .doesNotContain(grant)
                .doesNotContain("observed.person@example.test")
                .doesNotContain("observed.taken@example.test")
                .doesNotContain("observed.reauth@example.test")
                .doesNotContain("login-7001")
                .doesNotContain("login-7002")
                .doesNotContain("login-7003");
    }

    // --- Authorization (3.3) ---------------------------------------------------------------------------

    @Test
    void authenticatedEndpointsAnswer401WithoutAToken() throws Exception {
        mockMvc.perform(get("/api/v1/auth/me/sign-in-methods").with(remoteAddr())).andExpect(status().isUnauthorized());
        mockMvc.perform(delete("/api/v1/auth/identities/github").with(remoteAddr()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/oauth/github/link").with(remoteAddr())).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/oauth/github/reauth").with(remoteAddr()))
                .andExpect(status().isUnauthorized());
    }

    // --- Helpers ---------------------------------------------------------------------------------------

    /** Registers an open WebSocket as if the user had sent an authenticated STOMP CONNECT on this instance. */
    private WebSocketSession openStompSocket(UUID userId) throws Exception {
        WebSocketSession socket = mock(WebSocketSession.class);
        String sessionId = "ws-" + UUID.randomUUID();
        when(socket.getId()).thenReturn(sessionId);
        when(socket.isOpen()).thenReturn(true);
        stompSessionRegistry.decorate(mock(WebSocketHandler.class)).afterConnectionEstablished(socket);
        stompSessionRegistry.bind(userId, sessionId);
        return socket;
    }

    private record Started(String url, String state, String binding) {
    }

    private Started startLogin() throws Exception {
        return started(withIp(post("/api/v1/auth/oauth/github/authorize")).andExpect(status().isOk()).andReturn());
    }

    private Started start(String path, UserEntity user) throws Exception {
        return started(withIp(authed(post(path), user)).andExpect(status().isOk()).andReturn());
    }

    private Started started(MvcResult result) throws Exception {
        String url = json(result).path("authorizationUrl").asText();
        String state = UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst("state");
        String cookie = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
        String binding = cookie.substring(cookie.indexOf('=') + 1, cookie.indexOf(';'));
        return new Started(url, state, binding);
    }

    private String completeLogin() throws Exception {
        Started flow = startLogin();
        return callback("good-code", flow.state, flow.binding);
    }

    private String reauth(UserEntity user) throws Exception {
        String linkedId = identityRepository.findByUserIdAndProvider(user.getId(), IdentityProvider.GITHUB)
                .orElseThrow().getProviderUserId();
        stubGitHub(profile(Long.parseLong(linkedId), "reauth-" + linkedId + "@example.test"));
        Started flow = start("/api/v1/auth/oauth/github/reauth", user);
        String location = callback("good-code", flow.state, flow.binding);
        assertThat(location).startsWith(SPA + "/account#reauth=");
        return fragmentValue(location, "reauth");
    }

    private String callback(String code, String state, String binding) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/v1/auth/oauth/github/callback")
                .param("code", code).param("state", state);
        if (binding != null) {
            request.cookie(new Cookie("devflow_oauth_binding", binding));
        }
        MvcResult result = mockMvc.perform(request.with(remoteAddr()))
                .andExpect(status().isFound())
                .andReturn();
        jakarta.servlet.http.Cookie handoff = result.getResponse().getCookie("devflow_oauth_handoff");
        if (handoff != null && !handoff.getValue().isEmpty()) {
            handoffCookie = handoff.getValue();
        }
        return result.getResponse().getHeader(HttpHeaders.LOCATION);
    }

    private JsonNode exchange(String code, int expectedStatus) throws Exception {
        return exchange(code, handoffCookie, expectedStatus);
    }

    private JsonNode exchange(String code, String binding, int expectedStatus) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/v1/auth/oauth/exchange")
                .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}");
        if (binding != null) {
            request.cookie(new Cookie("devflow_oauth_handoff", binding));
        }
        MvcResult result = withIp(request)
                .andExpect(status().is(expectedStatus)).andReturn();
        return json(result);
    }

    private org.springframework.test.web.servlet.ResultActions deleteWithToken(UserEntity user, String token)
            throws Exception {
        return withIp(authed(delete("/api/v1/auth/me").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reauthToken\":\"" + token + "\"}"), user));
    }

    private void stubGitHub(GitHubProfile profile) {
        when(gitHub.authenticate(anyString(), anyString(), anyString())).thenReturn(profile);
    }

    private static GitHubProfile profile(long id, String email) {
        return new GitHubProfile(id, "login-" + id, "User " + id, null, List.of(email), email);
    }

    private UserEntity passwordUser(String email) {
        UserEntity user = new UserEntity(email, passwordEncoder.encode(PASSWORD), "User " + email);
        user.activate(clock.instant());
        return userRepository.saveAndFlush(user);
    }

    private UserEntity linkedGitHubOnlyUser(String email, long githubId) {
        UserEntity user = linkedPasswordUser(email, githubId);
        jdbc.update("UPDATE users SET password_hash = NULL WHERE id = ?", user.getId());
        return userRepository.findById(user.getId()).orElseThrow();
    }

    private UserEntity linkedPasswordUser(String email, long githubId) {
        UserEntity user = passwordUser(email);
        transactionTemplate.executeWithoutResult(status -> {
            UserIdentityEntity identity = new UserIdentityEntity(userRepository.getReferenceById(user.getId()),
                    IdentityProvider.GITHUB, Long.toString(githubId), "login-" + githubId, clock.instant());
            identity.refresh("login-" + githubId, List.of("work-" + githubId + "@corp.test"), clock.instant());
            identityRepository.saveAndFlush(identity);
        });
        return user;
    }

    private UUID createWorkspace(UserEntity owner) throws Exception {
        MvcResult result = withIp(authed(post("/api/v1/auth/workspaces").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"WS " + UUID.randomUUID().toString().substring(0, 8) + "\"}"), owner))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(json(result).path("id").asText());
    }

    private String invite(UserEntity owner, UUID workspace, String email) {
        String raw = "invite-" + UUID.randomUUID();
        jdbc.update("INSERT INTO workspace_invitations(id, workspace_id, email, role, token_hash, status, invited_by, "
                        + "expires_at, created_at, updated_at) VALUES (?, ?, ?, 'MEMBER', ?, 'PENDING', ?, ?, ?, ?)",
                UUID.randomUUID(), workspace, email, sha256(raw), owner.getId(),
                java.sql.Timestamp.from(clock.instant().plusSeconds(3600)),
                java.sql.Timestamp.from(clock.instant()), java.sql.Timestamp.from(clock.instant()));
        return raw;
    }

    private MockHttpServletRequestBuilder authed(MockHttpServletRequestBuilder request, UserEntity user) {
        return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken(user));
    }

    private String accessToken(UserEntity user) {
        UserEntity fresh = userRepository.findById(user.getId()).orElseThrow();
        return jwtTokenProvider.generateAccessToken(fresh.getId(), fresh.getEmail(), fresh.getTokenVersion(),
                sessions.computeIfAbsent(fresh.getId(), id -> newSession(fresh)));
    }

    /** A signed-in browser: linking and confirming with GitHub are bound to it. */
    private UUID newSession(UserEntity user) {
        UUID family = UUID.randomUUID();
        java.sql.Timestamp now = java.sql.Timestamp.from(clock.instant());
        jdbc.update("""
                INSERT INTO refresh_tokens(id, family_id, user_id, family_started_at, created_at, expires_at,
                                           session_token_version)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, family, family, user.getId(), now, now,
                java.sql.Timestamp.from(clock.instant().plus(Duration.ofDays(1))), user.getTokenVersion());
        return family;
    }

    private org.springframework.test.web.servlet.ResultActions withIp(MockHttpServletRequestBuilder request)
            throws Exception {
        return mockMvc.perform(request.with(remoteAddr()));
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor remoteAddr() {
        return request -> {
            request.setRemoteAddr(ip);
            return request;
        };
    }

    private List<String> emailsOf(UUID userId) {
        return jdbc.queryForList("SELECT e.email FROM user_identity_emails e JOIN user_identities i "
                + "ON i.id = e.identity_id WHERE i.user_id = ?", String.class, userId);
    }

    private double counter(String intent, String outcome) {
        var counter = meterRegistry.find("devflow.auth.oauth").tag("intent", intent).tag("outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    private JsonNode json(MvcResult result) throws Exception {
        String body = result.getResponse().getContentAsString();
        return body.isEmpty() ? objectMapper.createObjectNode() : objectMapper.readTree(body);
    }

    private static String fragmentValue(String location, String name) {
        String fragment = URI.create(location).getRawFragment();
        assertThat(fragment).startsWith(name + "=");
        return fragment.substring(name.length() + 1);
    }

    private static String decode(String value) {
        return java.net.URLDecoder.decode(value, java.nio.charset.StandardCharsets.UTF_8);
    }

    private boolean spendGrant(String grant, UUID userId) {
        return Boolean.TRUE.equals(transactionTemplate.execute(tx -> grantService.consumeReauth(grant, userId)));
    }

    private static String s256(String verifier) {
        try {
            return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(java.security.MessageDigest
                    .getInstance("SHA-256").digest(verifier.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha256(String raw) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
