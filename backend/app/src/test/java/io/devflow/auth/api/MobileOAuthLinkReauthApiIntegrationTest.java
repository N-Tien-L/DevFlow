package io.devflow.auth.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.reset;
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
import io.devflow.auth.internal.repository.UserIdentityRepository;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.auth.internal.security.RateLimiterService;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * M-022 integration tests for mobile GitHub LINK and REAUTH: nothing changes until the app that started the flow
 * confirms it with its own access token and PKCE verifier (H2).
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
class MobileOAuthLinkReauthApiIntegrationTest {

    private static final String MOBILE_REDIRECT = "devflow://oauth/github/callback";
    private static final String VERIFIER = "v".repeat(48);
    private static final String CLIENT_STATE = "client-state-1234567890";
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
    private UserIdentityRepository identityRepository;

    @Autowired
    private TransactionTemplate transactionTemplate;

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

    private final Map<UUID, UUID> sessions = new HashMap<>();
    private String ip;

    @BeforeEach
    void setUp() {
        reset(gitHub);
        rateLimiterService.clearAll();
        int seq = IP_SEQ.getAndIncrement();
        ip = "203.0." + ((seq / 250) % 250) + "." + (seq % 250 + 1);
    }

    @Test
    void linkIsAppliedOnlyWhenTheAppCompletesIt(CapturedOutput output) throws Exception {
        UserEntity user = passwordUser("mobile.link@example.test");
        stubGitHub(profile(8101));
        double authorized = counter("mobile_link", "authorized");
        double linked = counter("mobile_link", "linked");

        String code = parkedCode("LINK", user);

        assertThat(isLinked(user)).as("the callback alone must not link").isFalse();
        assertThat(counter("mobile_link", "authorized")).isEqualTo(authorized + 1);

        complete(user, code, VERIFIER)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andExpect(jsonPath("$.intent").value("LINK"))
                .andExpect(jsonPath("$.reauthToken").isEmpty());

        assertThat(isLinked(user)).isTrue();
        assertThat(counter("mobile_link", "linked")).isEqualTo(linked + 1);
        assertThat(completionRows(user)).isZero();
        assertThat(output.getAll())
                .doesNotContain(code)
                .doesNotContain(VERIFIER)
                .doesNotContain("mobile.link@example.test");
    }

    @Test
    void reauthGrantConfirmsAccountDeletion() throws Exception {
        UserEntity user = gitHubOnlyUser("mobile.reauth@example.test", 8102);
        stubGitHub(profile(8102));

        MvcResult result = complete(user, parkedCode("REAUTH", user), VERIFIER)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.intent").value("REAUTH"))
                .andExpect(jsonPath("$.expiresInSeconds").isNumber())
                .andReturn();
        String grant = json(result).path("reauthToken").asText();
        assertThat(grant).isNotBlank();

        withIp(authed(delete("/api/v1/auth/me").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("reauthToken", grant))), user))
                .andExpect(status().is2xxSuccessful());
    }

    @Test
    void linkAndReauthNeedAnAccessTokenAndLoginStaysTheDefault() throws Exception {
        long before = flows();
        for (String intent : List.of("LINK", "REAUTH")) {
            withIp(authorize(intent)).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
        }
        assertThat(flows()).isEqualTo(before);
        withIp(authorize("MFA_ENROLLMENT")).andExpect(status().isBadRequest());
        withIp(authorize(null)).andExpect(status().isOk());

        withIp(post("/api/v1/auth/oauth/mobile/complete").contentType(MediaType.APPLICATION_JSON)
                .content(completeBody("code", VERIFIER)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void codeWorksOnlyForItsOwnerWithTheRightVerifierOnce() throws Exception {
        UserEntity owner = passwordUser("mobile.owner@example.test");
        UserEntity attacker = passwordUser("mobile.attacker@example.test");
        stubGitHub(profile(8103));
        String code = parkedCode("LINK", owner);

        assertHandoffInvalid(complete(attacker, code, VERIFIER));
        assertHandoffInvalid(complete(owner, code, "z".repeat(48)));
        complete(owner, code, "!".repeat(43)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OAUTH_PKCE_INVALID"));
        // A confirmation code is not a sign-in code.
        assertHandoffInvalid(withIp(post("/api/v1/auth/oauth/mobile/exchange")
                .contentType(MediaType.APPLICATION_JSON).content(completeBody(code, VERIFIER))));
        assertThat(isLinked(owner)).isFalse();
        assertThat(isLinked(attacker)).isFalse();

        complete(owner, code, VERIFIER).andExpect(status().isOk());
        assertHandoffInvalid(complete(owner, code, VERIFIER));
    }

    @Test
    void expiredCodeIsRefused() throws Exception {
        UserEntity user = passwordUser("mobile.expired@example.test");
        stubGitHub(profile(8104));
        String code = parkedCode("LINK", user);
        clock.advance(Duration.ofSeconds(61));

        assertHandoffInvalid(complete(user, code, VERIFIER));
        assertThat(isLinked(user)).isFalse();
    }

    @Test
    void identityLinkedToAnotherAccountIsRefusedAndSpendsTheCode() throws Exception {
        gitHubOnlyUser("mobile.taken@example.test", 8105);
        UserEntity user = passwordUser("mobile.second@example.test");
        stubGitHub(profile(8105));
        String code = parkedCode("LINK", user);

        complete(user, code, VERIFIER).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("GITHUB_IDENTITY_IN_USE"));
        assertHandoffInvalid(complete(user, code, VERIFIER));
        assertThat(isLinked(user)).isFalse();
    }

    @Test
    void reauthWithADifferentGitHubAccountIsRefused() throws Exception {
        UserEntity user = gitHubOnlyUser("mobile.mismatch@example.test", 8106);
        stubGitHub(profile(8999));

        complete(user, parkedCode("REAUTH", user), VERIFIER).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("REAUTHENTICATION_FAILED"));
    }

    @Test
    void preconditionsMatchTheWebFlows() throws Exception {
        UserEntity password = passwordUser("mobile.password@example.test");
        withIp(authed(authorize("REAUTH"), password)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GITHUB_NOT_LINKED"));

        UserEntity linked = linkedUser("mobile.linked@example.test", 8107);
        withIp(authed(authorize("LINK"), linked)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("GITHUB_ALREADY_LINKED"));
        withIp(authed(authorize("REAUTH"), linked)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PASSWORD_REAUTH_REQUIRED"));
    }

    @Test
    void onlyTheLiveSessionThatStartedTheFlowCanConfirmIt() throws Exception {
        UserEntity user = passwordUser("mobile.session@example.test");
        stubGitHub(profile(8108));
        withIp(authorize("LINK").header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtTokenProvider.generateAccessToken(
                user.getId(), user.getEmail(), user.getTokenVersion())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SESSION_REFRESH_REQUIRED"));

        String code = parkedCode("LINK", user);
        UUID starter = sessions.remove(user.getId());
        assertHandoffInvalid(complete(user, code, VERIFIER));
        sessions.put(user.getId(), starter);
        jdbc.update("UPDATE refresh_tokens SET revoked_at = ? WHERE family_id = ?",
                Timestamp.from(clock.instant()), starter);
        complete(user, code, VERIFIER).andExpect(status().isUnauthorized());
        assertThat(isLinked(user)).isFalse();
    }

    @Test
    void completionIsRateLimited() throws Exception {
        UserEntity user = passwordUser("mobile.limit@example.test");
        for (int i = 0; i < 10; i++) {
            assertHandoffInvalid(complete(user, "nope", VERIFIER));
        }
        complete(user, "nope", VERIFIER).andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
    }

    private MockHttpServletRequestBuilder authorize(String intent) throws Exception {
        Map<String, String> body = new HashMap<>(Map.of(
                "codeChallenge", s256(VERIFIER),
                "codeChallengeMethod", "S256",
                "redirectUri", MOBILE_REDIRECT,
                "state", CLIENT_STATE));
        if (intent != null) {
            body.put("intent", intent);
        }
        return post("/api/v1/auth/oauth/mobile/authorize").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body));
    }

    /** Runs authorize and callback; the callback itself carries no access token, as in a real system browser. */
    private String parkedCode(String intent, UserEntity user) throws Exception {
        MvcResult started = withIp(authed(authorize(intent), user)).andExpect(status().isOk()).andReturn();
        String state = UriComponentsBuilder.fromUriString(json(started).path("authorizationUrl").asText())
                .build().getQueryParams().getFirst("state");
        MvcResult callback = withIp(get("/api/v1/auth/oauth/github/callback")
                .param("code", "good-code").param("state", state))
                .andExpect(status().isFound())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andReturn();
        String location = callback.getResponse().getHeader(HttpHeaders.LOCATION);
        assertThat(location).startsWith(MOBILE_REDIRECT + "?");
        var params = UriComponentsBuilder.fromUriString(location).build().getQueryParams();
        assertThat(params.getFirst("state")).isEqualTo(CLIENT_STATE);
        assertThat(params.getFirst("error")).isNull();
        return params.getFirst("code");
    }

    private ResultActions complete(UserEntity user, String code, String verifier) throws Exception {
        return withIp(authed(post("/api/v1/auth/oauth/mobile/complete").contentType(MediaType.APPLICATION_JSON)
                .content(completeBody(code, verifier)), user));
    }

    private String completeBody(String code, String verifier) throws Exception {
        return objectMapper.writeValueAsString(Map.of("code", code, "codeVerifier", verifier));
    }

    private static void assertHandoffInvalid(ResultActions actions) throws Exception {
        actions.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("OAUTH_HANDOFF_INVALID"));
    }

    private UserEntity passwordUser(String email) {
        UserEntity user = new UserEntity(email, passwordEncoder.encode("StrongP4ss!"), "User");
        user.activate(clock.instant());
        return userRepository.saveAndFlush(user);
    }

    private UserEntity linkedUser(String email, long gitHubId) {
        UserEntity user = passwordUser(email);
        transactionTemplate.executeWithoutResult(tx -> identityRepository.saveAndFlush(new UserIdentityEntity(
                userRepository.getReferenceById(user.getId()), IdentityProvider.GITHUB, Long.toString(gitHubId),
                "login-" + gitHubId, clock.instant())));
        return user;
    }

    private UserEntity gitHubOnlyUser(String email, long gitHubId) {
        UserEntity user = linkedUser(email, gitHubId);
        jdbc.update("UPDATE users SET password_hash = NULL WHERE id = ?", user.getId());
        return userRepository.findById(user.getId()).orElseThrow();
    }

    private boolean isLinked(UserEntity user) {
        return identityRepository.findByUserIdAndProvider(user.getId(), IdentityProvider.GITHUB).isPresent();
    }

    private long flows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM oauth_flows", Long.class);
    }

    private long completionRows(UserEntity user) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM oauth_mobile_completions WHERE user_id = ?", Long.class,
                user.getId());
    }

    private void stubGitHub(GitHubProfile profile) {
        when(gitHub.authenticate(anyString(), anyString(), anyString())).thenReturn(profile);
    }

    private static GitHubProfile profile(long id) {
        String email = "gh-" + id + "@example.test";
        return new GitHubProfile(id, "login-" + id, "User " + id, null, List.of(email), email);
    }

    private double counter(String intent, String outcome) {
        var counter = meterRegistry.find("devflow.auth.oauth").tag("intent", intent).tag("outcome", outcome).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private MockHttpServletRequestBuilder authed(MockHttpServletRequestBuilder request, UserEntity user) {
        UserEntity fresh = userRepository.findById(user.getId()).orElseThrow();
        return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtTokenProvider.generateAccessToken(
                fresh.getId(), fresh.getEmail(), fresh.getTokenVersion(),
                sessions.computeIfAbsent(fresh.getId(), id -> newSession(fresh))));
    }

    private UUID newSession(UserEntity user) {
        UUID family = UUID.randomUUID();
        Timestamp now = Timestamp.from(clock.instant());
        jdbc.update("""
                INSERT INTO refresh_tokens(id, family_id, user_id, family_started_at, created_at, expires_at,
                                           session_token_version)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, family, family, user.getId(), now, now,
                Timestamp.from(clock.instant().plus(Duration.ofDays(1))), user.getTokenVersion());
        return family;
    }

    private ResultActions withIp(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(req -> {
            req.setRemoteAddr(ip);
            return req;
        }));
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private static String s256(String verifier) throws Exception {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
                .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
    }
}
