package io.devflow.auth.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.oauth.GitHubOAuthClient;
import io.devflow.auth.internal.oauth.GitHubProfile;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.auth.internal.security.RateLimiterService;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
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
import org.springframework.web.util.UriComponents;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * M-003 integration tests for cookie-less native mobile GitHub OAuth PKCE S256 flows (H2).
 */
@SpringBootTest(properties = {
        "devflow.oauth.github.enabled=true",
        "devflow.oauth.github.client-id=test-client",
        "devflow.oauth.github.client-secret=test-secret",
        "devflow.oauth.github.authorize-url=https://github.test/login/oauth/authorize",
        "devflow.oauth.mobile.allowed-redirect-uris=devflow://oauth/github/callback",
        "devflow.verification.frontend-base-url=http://localhost:5173"
})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class MobileOAuthPkceApiIntegrationTest {

    private static final String SPA = "http://localhost:5173";
    private static final String MOBILE_REDIRECT = "devflow://oauth/github/callback";
    private static final AtomicInteger IP_SEQ = new AtomicInteger(1);

    static final class MovableClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.now().truncatedTo(ChronoUnit.SECONDS));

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
        MovableClock mobileMovableClock() {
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
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MovableClock clock;

    @Autowired
    private RateLimiterService rateLimiterService;

    @Autowired
    private MeterRegistry meterRegistry;

    private String ip;

    @BeforeEach
    void setUp() {
        reset(gitHub);
        rateLimiterService.clearAll();
        int seq = IP_SEQ.getAndIncrement();
        ip = "198.51." + ((seq / 250) % 250) + "." + (seq % 250 + 1);
    }

    @Test
    void mobilePkceHappyPathIssuesTokensWithoutCookiesAndRecordsSession(CapturedOutput output) throws Exception {
        String verifier = "v".repeat(48);
        String challenge = s256(verifier);
        String clientState = "client-state-1234567890";
        String email = "mobile.pkce@example.test";
        stubGitHub(new GitHubProfile(9101, "mobile-dev", "Mobile Dev", "https://avatars.githubusercontent.com/u/9101",
                List.of(email), email));

        double authStarted = counter("mobile_authorize", "started");
        double loginCreated = counter("mobile_login", "created");
        double exchanged = counter("mobile_exchange", "exchanged");

        MvcResult authorize = withIp(post("/api/v1/auth/oauth/mobile/authorize")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "codeChallenge", challenge,
                        "codeChallengeMethod", "S256",
                        "redirectUri", MOBILE_REDIRECT,
                        "state", clientState))))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andReturn();

        UriComponents authUrl = UriComponentsBuilder.fromUriString(json(authorize).path("authorizationUrl").asText())
                .build();
        String serverState = authUrl.getQueryParams().getFirst("state");
        assertThat(decode(authUrl.getQueryParams().getFirst("redirect_uri")))
                .isEqualTo(SPA + "/api/v1/auth/oauth/github/callback");
        assertThat(jdbc.queryForObject("SELECT client_type FROM oauth_flows WHERE state_hash = ?",
                String.class, sha256(serverState))).isEqualTo("MOBILE");
        assertThat(jdbc.queryForObject("SELECT binding_hash FROM oauth_flows WHERE state_hash = ?",
                String.class, sha256(serverState))).isEqualTo(sha256(challenge));

        MvcResult callback = withIp(get("/api/v1/auth/oauth/github/callback")
                .param("code", "gh-secret-code-9101")
                .param("state", serverState))
                .andExpect(status().isFound())
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andReturn();

        String location = callback.getResponse().getHeader(HttpHeaders.LOCATION);
        assertThat(location).startsWith(MOBILE_REDIRECT + "?").doesNotContain("eyJ").doesNotContain(email);
        UriComponents redirect = UriComponentsBuilder.fromUriString(location).build();
        String handoffCode = redirect.getQueryParams().getFirst("code");
        assertThat(handoffCode).isNotBlank();
        assertThat(redirect.getQueryParams().getFirst("state")).isEqualTo(clientState);

        ArgumentCaptor<String> serverVerifier = ArgumentCaptor.forClass(String.class);
        verify(gitHub).authenticate(eq("gh-secret-code-9101"), serverVerifier.capture(),
                eq(SPA + "/api/v1/auth/oauth/github/callback"));
        assertThat(s256(serverVerifier.getValue())).isEqualTo(authUrl.getQueryParams().getFirst("code_challenge"));

        MvcResult exchange = withIp(post("/api/v1/auth/oauth/mobile/exchange")
                .header("X-DevFlow-Device-Name", "  <b>iPhone 16 Pro</b>  ")
                .header("X-DevFlow-Platform", "IOS")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "code", handoffCode,
                        "codeVerifier", verifier))))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andReturn();

        JsonNode body = json(exchange);
        String accessToken = body.path("accessToken").asText();
        String refreshToken = body.path("refreshToken").asText();
        UUID sid = jwtTokenProvider.getSessionIdFromToken(accessToken);
        UUID jti = jwtTokenProvider.getTokenIdFromToken(refreshToken);
        assertThat(sid).isNotNull().isEqualTo(jti);
        assertThat(body.path("user").path("email").asText()).isEqualTo(email);

        assertThat(jdbc.queryForObject("SELECT session_token_version FROM refresh_tokens WHERE family_id = ?",
                Integer.class, sid)).isEqualTo(jwtTokenProvider.getTokenVersionFromToken(accessToken));

        assertThat(counter("mobile_authorize", "started")).isEqualTo(authStarted + 1);
        assertThat(counter("mobile_login", "created")).isEqualTo(loginCreated + 1);
        assertThat(counter("mobile_exchange", "exchanged")).isEqualTo(exchanged + 1);

        assertThat(output.getAll())
                .doesNotContain("gh-secret-code-9101")
                .doesNotContain(handoffCode)
                .doesNotContain(verifier)
                .doesNotContain(clientState)
                .doesNotContain(serverState)
                .doesNotContain(accessToken)
                .doesNotContain(refreshToken)
                .doesNotContain(email);
    }

    @Test
    void rejectsPlainPkceInvalidRedirectMalformedChallengeAndMalformedStateWithoutPersistingFlow() throws Exception {
        long before = jdbc.queryForObject("SELECT COUNT(*) FROM oauth_flows", Long.class);
        String validChallenge = s256("a".repeat(43));
        String validState = "client-state-abcdefghij";

        assertPkceRejected(validChallenge, "plain", MOBILE_REDIRECT, validState);
        assertPkceRejected(validChallenge, "S256", "https://evil.example/cb", validState);
        assertPkceRejected(validChallenge, "S256", MOBILE_REDIRECT + "/extra", validState);
        assertPkceRejected("not-a-valid-challenge!", "S256", MOBILE_REDIRECT, validState);
        assertPkceRejected(validChallenge, "S256", MOBILE_REDIRECT, "short");

        long after = jdbc.queryForObject("SELECT COUNT(*) FROM oauth_flows", Long.class);
        assertThat(after).isEqualTo(before);
    }

    @Test
    void wrongVerifierInvalidCharsetReplayAndExpiryFailSafely() throws Exception {
        String verifier = "w".repeat(50);
        String wrongVerifier = "x".repeat(50);
        String challenge = s256(verifier);
        String clientState = "client-state-replay-1234";
        stubGitHub(profile(9102, "replay-mobile@example.test"));

        String serverState = startMobile(challenge, clientState);
        String handoffCode = completeMobileCallback(serverState, clientState);

        // Invalid-charset verifier (length 43, invalid '!') -> OAUTH_PKCE_INVALID
        withIp(post("/api/v1/auth/oauth/mobile/exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("code", handoffCode, "codeVerifier", "!".repeat(43)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OAUTH_PKCE_INVALID"));

        // Valid-format wrong verifier -> OAUTH_HANDOFF_INVALID
        withIp(post("/api/v1/auth/oauth/mobile/exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("code", handoffCode, "codeVerifier", wrongVerifier))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OAUTH_HANDOFF_INVALID"));

        // Right verifier succeeds once
        withIp(post("/api/v1/auth/oauth/mobile/exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("code", handoffCode, "codeVerifier", verifier))))
                .andExpect(status().isOk());

        // Replay fails with OAUTH_HANDOFF_INVALID
        withIp(post("/api/v1/auth/oauth/mobile/exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("code", handoffCode, "codeVerifier", verifier))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OAUTH_HANDOFF_INVALID"));

        // Expired mobile handoff fails after 61 seconds
        String expiredState = startMobile(challenge, clientState);
        String expiredCode = completeMobileCallback(expiredState, clientState);
        clock.advance(Duration.ofSeconds(61));
        withIp(post("/api/v1/auth/oauth/mobile/exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("code", expiredCode, "codeVerifier", verifier))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OAUTH_HANDOFF_INVALID"));
    }

    @Test
    void handoffCodesAreStrictlyIsolatedBetweenWebAndMobileChannels() throws Exception {
        String verifier = "m".repeat(52);
        String challenge = s256(verifier);
        String clientState = "client-state-isolation-1";
        stubGitHub(profile(9103, "isolation@example.test"));

        String serverState = startMobile(challenge, clientState);
        String mobileCode = completeMobileCallback(serverState, clientState);

        // Attacker submits mobile handoff code to web /oauth/exchange with forged cookie matching public challenge.
        withIp(post("/api/v1/auth/oauth/exchange")
                .cookie(new Cookie("devflow_oauth_handoff", challenge))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("code", mobileCode))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OAUTH_HANDOFF_INVALID"));

        // Legitimate mobile exchange still succeeds.
        withIp(post("/api/v1/auth/oauth/mobile/exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("code", mobileCode, "codeVerifier", verifier))))
                .andExpect(status().isOk());

        // Conversely, an OAUTH_HANDOFF row with the exact same hash scheme is rejected by /oauth/mobile/exchange.
        UserEntity user = userRepository.findByEmail("isolation@example.test").orElseThrow();
        String webCode = "w".repeat(43);
        jdbc.update("INSERT INTO verification_tokens(id, user_id, token_hash, type, expires_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'OAUTH_HANDOFF', ?, ?, ?)",
                UUID.randomUUID(), user.getId(), sha256(webCode + "." + challenge),
                Timestamp.from(clock.instant().plusSeconds(60)),
                Timestamp.from(clock.instant()), Timestamp.from(clock.instant()));

        withIp(post("/api/v1/auth/oauth/mobile/exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("code", webCode, "codeVerifier", verifier))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OAUTH_HANDOFF_INVALID"));
    }

    @Test
    void mobileCallbackPreservesLinkRequiredCancelledAndStateInvalidRedirectsWithoutCookies() throws Exception {
        String challenge = s256("k".repeat(43));
        String clientState = "client-state-errors-1234";

        // Existing password account collision -> GITHUB_ACCOUNT_LINK_REQUIRED
        UserEntity existing = new UserEntity("collide-mobile@example.test",
                passwordEncoder.encode("StrongP4ss!"), "Existing");
        existing.activate(clock.instant());
        userRepository.saveAndFlush(existing);
        stubGitHub(profile(9104, "collide-mobile@example.test"));

        String collisionState = startMobile(challenge, clientState);
        MvcResult collision = withIp(get("/api/v1/auth/oauth/github/callback")
                .param("code", "gh-code")
                .param("state", collisionState))
                .andExpect(status().isFound())
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andReturn();
        assertThat(collision.getResponse().getHeader(HttpHeaders.LOCATION))
                .isEqualTo(MOBILE_REDIRECT + "?error=GITHUB_ACCOUNT_LINK_REQUIRED&state=" + clientState);

        // Replaying the consumed mobile server state redirects to mobile deep link with OAUTH_STATE_INVALID + state.
        MvcResult replay = withIp(get("/api/v1/auth/oauth/github/callback")
                .param("code", "gh-code")
                .param("state", collisionState))
                .andExpect(status().isFound())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andReturn();
        assertThat(replay.getResponse().getHeader(HttpHeaders.LOCATION))
                .isEqualTo(MOBILE_REDIRECT + "?error=OAUTH_STATE_INVALID&state=" + clientState);

        // GitHub access_denied -> OAUTH_CANCELLED
        String cancelState = startMobile(challenge, clientState);
        MvcResult cancelled = withIp(get("/api/v1/auth/oauth/github/callback")
                .param("error", "access_denied")
                .param("state", cancelState))
                .andExpect(status().isFound())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andReturn();
        assertThat(cancelled.getResponse().getHeader(HttpHeaders.LOCATION))
                .isEqualTo(MOBILE_REDIRECT + "?error=OAUTH_CANCELLED&state=" + clientState);

        // Unknown server state falls back to SPA without state query param.
        MvcResult unknown = withIp(get("/api/v1/auth/oauth/github/callback")
                .param("code", "gh-code")
                .param("state", "U".repeat(43)))
                .andExpect(status().isFound())
                .andReturn();
        assertThat(unknown.getResponse().getHeader(HttpHeaders.LOCATION))
                .isEqualTo(SPA + "/login?error=OAUTH_STATE_INVALID");
        verify(gitHub, never()).authenticate(eq("gh-code"), anyString(), eq("unknown"));
    }

    @Test
    void mobileAuthorizeAndExchangeAreRateLimitedPerIp() throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "codeChallenge", s256("r".repeat(43)),
                "codeChallengeMethod", "S256",
                "redirectUri", MOBILE_REDIRECT,
                "state", "client-state-ratelimit-1"));
        for (int i = 0; i < 10; i++) {
            withIp(post("/api/v1/auth/oauth/mobile/authorize").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isOk());
        }
        withIp(post("/api/v1/auth/oauth/mobile/authorize").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));

        String exchangeBody = objectMapper.writeValueAsString(Map.of(
                "code", "nope", "codeVerifier", "r".repeat(43)));
        for (int i = 0; i < 10; i++) {
            withIp(post("/api/v1/auth/oauth/mobile/exchange").contentType(MediaType.APPLICATION_JSON)
                    .content(exchangeBody))
                    .andExpect(status().isBadRequest());
        }
        withIp(post("/api/v1/auth/oauth/mobile/exchange").contentType(MediaType.APPLICATION_JSON)
                .content(exchangeBody))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
    }

    private void assertPkceRejected(String challenge, String method, String redirectUri, String state) throws Exception {
        withIp(post("/api/v1/auth/oauth/mobile/authorize")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "codeChallenge", challenge,
                        "codeChallengeMethod", method,
                        "redirectUri", redirectUri,
                        "state", state))))
                .andExpect(status().isBadRequest())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andExpect(jsonPath("$.code").value("OAUTH_PKCE_INVALID"));
    }

    private String startMobile(String challenge, String clientState) throws Exception {
        MvcResult result = withIp(post("/api/v1/auth/oauth/mobile/authorize")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "codeChallenge", challenge,
                        "codeChallengeMethod", "S256",
                        "redirectUri", MOBILE_REDIRECT,
                        "state", clientState))))
                .andExpect(status().isOk())
                .andReturn();
        return UriComponentsBuilder.fromUriString(json(result).path("authorizationUrl").asText())
                .build().getQueryParams().getFirst("state");
    }

    private String completeMobileCallback(String serverState, String clientState) throws Exception {
        MvcResult result = withIp(get("/api/v1/auth/oauth/github/callback")
                .param("code", "good-code")
                .param("state", serverState))
                .andExpect(status().isFound())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andReturn();
        UriComponents redirect = UriComponentsBuilder.fromUriString(result.getResponse().getHeader(HttpHeaders.LOCATION))
                .build();
        assertThat(redirect.getQueryParams().getFirst("state")).isEqualTo(clientState);
        return redirect.getQueryParams().getFirst("code");
    }

    private void stubGitHub(GitHubProfile profile) {
        when(gitHub.authenticate(anyString(), anyString(), anyString())).thenReturn(profile);
    }

    private static GitHubProfile profile(long id, String email) {
        return new GitHubProfile(id, "login-" + id, "User " + id, null, List.of(email), email);
    }

    private double counter(String intent, String outcome) {
        var counter = meterRegistry.find("devflow.auth.oauth").tag("intent", intent).tag("outcome", outcome).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private org.springframework.test.web.servlet.ResultActions withIp(MockHttpServletRequestBuilder request)
            throws Exception {
        return mockMvc.perform(request.with(req -> {
            req.setRemoteAddr(ip);
            return req;
        }));
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private static String decode(String value) {
        return java.net.URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static String s256(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest
                    .getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha256(String raw) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
