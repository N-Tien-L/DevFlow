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
import io.devflow.split.contract.route.AppendixDRouteMatrix;
import io.devflow.split.contract.route.ServiceOwner;
import io.devflow.split.route.DefaultRestrictedRoutePolicy;
import io.devflow.split.route.RestrictedRouteEnforcementFilter;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.UriComponents;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * T-085 Task 5.1: Ported restricted-profile H2 integration coverage combining
 * {@link MobileOAuthPkceApiIntegrationTest} (with {@code restricted-prebinding-only=true})
 * and {@link ProfileSessionsAndInvitePreviewApiIntegrationTest} (with restricted invite preview denial,
 * PAT rejection on REST, stale sid rejection, and revoke-others).
 */
@SpringBootTest(properties = {
        "devflow.oauth.github.enabled=true",
        "devflow.oauth.github.restricted-prebinding-only=true",
        "devflow.oauth.github.client-id=test-client",
        "devflow.oauth.github.client-secret=test-secret",
        "devflow.oauth.github.authorize-url=https://github.test/login/oauth/authorize",
        "devflow.oauth.mobile.allowed-redirect-uris=devflow://oauth/github/callback",
        "devflow.verification.frontend-base-url=http://localhost:5173",
        "devflow.turnstile.enabled=false"
})
@AutoConfigureMockMvc
class RestrictedAuthAndInvitePreviewApiIntegrationTest {

    private static final String MOBILE_REDIRECT = "devflow://oauth/github/callback";
    private static final String PASSWORD = "StrongP4ssword!";
    private static final AtomicInteger IP_SEQ = new AtomicInteger(1);

    @MockitoBean
    private GitHubOAuthClient gitHub;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserIdentityRepository userIdentityRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private RateLimiterService rateLimiterService;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    private String ip;

    @BeforeEach
    void setUp() {
        reset(gitHub);
        rateLimiterService.clearAll();
        int seq = IP_SEQ.getAndIncrement();
        ip = "198.51.100." + (seq % 200 + 1);
    }

    /** A new controller route must be classified in design.md Appendix D before it can merge. */
    @Test
    void everyControllerRouteIsClassifiedInTheRestrictedMatrix() {
        var served = mappings.getHandlerMethods().entrySet().stream()
                .filter(entry -> entry.getValue().getBeanType().getName().startsWith("io.devflow."))
                .flatMap(entry -> entry.getKey().getMethodsCondition().getMethods().stream()
                        .flatMap(method -> entry.getKey().getPatternValues().stream()
                                .map(path -> routeKey(method.name(), path))))
                .collect(Collectors.toSet());
        var classified = AppendixDRouteMatrix.ENTRIES.stream()
                .map(entry -> routeKey(entry.method(), entry.pathTemplate()))
                .collect(Collectors.toSet());

        assertThat(served).isSubsetOf(classified);
        assertThat(classified).hasSize(AppendixDRouteMatrix.EXPECTED_TOTAL);
    }

    private static String routeKey(String method, String path) {
        return method + " " + path.replaceAll("\\{[^}]+}", "{}");
    }

    @Test
    void restrictedMobilePkceRejectsUnpreboundUserAndAllowsPreboundWithReplayIsolation() throws Exception {
        String verifier = "z".repeat(48);
        String challenge = s256(verifier);
        String clientState = "restricted-mobile-state-1";

        // 1. Unprebound GitHub user must be rejected without provisioning a new account or handoff
        long usersBefore = userRepository.count();
        when(gitHub.authenticate(anyString(), anyString(), anyString())).thenReturn(
                new GitHubProfile(99001, "unprebound-dev", "Unprebound", null,
                        List.of("unprebound@example.test"), "unprebound@example.test"));

        String serverState1 = startMobile(challenge, clientState);
        MvcResult rejectedCallback = withIp(get("/api/v1/auth/oauth/github/callback")
                .param("code", "gh-unprebound")
                .param("state", serverState1))
                .andExpect(status().isFound())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andReturn();
        assertThat(rejectedCallback.getResponse().getHeader(HttpHeaders.LOCATION))
                .isEqualTo(MOBILE_REDIRECT + "?error=GITHUB_ACCOUNT_LINK_REQUIRED&state=" + clientState);
        assertThat(userRepository.count()).isEqualTo(usersBefore);

        // 2. Prebound active GitHub user succeeds without cookies, rejects web-channel replay & duplicate exchange
        UserEntity prebound = new UserEntity("prebound-" + UUID.randomUUID() + "@devflow.io", null, "Prebound User");
        prebound.activate(Instant.now());
        prebound = userRepository.saveAndFlush(prebound);
        userIdentityRepository.saveAndFlush(new UserIdentityEntity(
                prebound, IdentityProvider.GITHUB, "99002", "prebound-dev", Instant.now()));

        when(gitHub.authenticate(anyString(), anyString(), anyString())).thenReturn(
                new GitHubProfile(99002, "prebound-dev", "Prebound User", null,
                        List.of(prebound.getEmail()), prebound.getEmail()));

        String serverState2 = startMobile(challenge, clientState);
        MvcResult okCallback = withIp(get("/api/v1/auth/oauth/github/callback")
                .param("code", "gh-prebound")
                .param("state", serverState2))
                .andExpect(status().isFound())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andReturn();
        UriComponents redirect = UriComponentsBuilder.fromUriString(
                okCallback.getResponse().getHeader(HttpHeaders.LOCATION)).build();
        String handoffCode = redirect.getQueryParams().getFirst("code");
        assertThat(handoffCode).isNotBlank();

        // Cross-channel web exchange must fail closed
        withIp(post("/api/v1/auth/oauth/exchange")
                .cookie(new Cookie("devflow_oauth_handoff", challenge))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("code", handoffCode))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OAUTH_HANDOFF_INVALID"));

        // Legitimate mobile exchange succeeds once
        MvcResult exchanged = withIp(post("/api/v1/auth/oauth/mobile/exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("code", handoffCode, "codeVerifier", verifier))))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andReturn();
        JsonNode tokens = objectMapper.readTree(exchanged.getResponse().getContentAsString());
        assertThat(jwtTokenProvider.getSessionIdFromToken(tokens.path("accessToken").asText())).isNotNull();

        // Replay of consumed mobile handoff fails closed
        withIp(post("/api/v1/auth/oauth/mobile/exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("code", handoffCode, "codeVerifier", verifier))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OAUTH_HANDOFF_INVALID"));
    }

    @Test
    void restrictedInvitePreviewAnswersLikeTheMonolithWithoutLeakingPiiOrConsumingToken(
            @Autowired WebApplicationContext app,
            @Autowired @Qualifier("springSecurityFilterChain") Filter security) throws Exception {
        UserEntity owner = saveActiveUser("r-prev-" + UUID.randomUUID() + "@devflow.io", PASSWORD, "Owner");
        String ownerAccess = login(owner.getEmail(), PASSWORD).path("accessToken").asText();
        MvcResult wsRes = withIp(post("/api/v1/auth/workspaces")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Restricted Preview WS\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID workspaceId = UUID.fromString(objectMapper.readTree(wsRes.getResponse().getContentAsString()).path("id").asText());

        String rawToken = "inv-restricted-" + UUID.randomUUID();
        Instant now = Instant.now();
        jdbc.update("INSERT INTO workspace_invitations(id, workspace_id, email, role, token_hash, status, invited_by, "
                        + "expires_at, created_at, updated_at) VALUES (?, ?, ?, 'MEMBER', ?, 'PENDING', ?, ?, ?, ?)",
                UUID.randomUUID(), workspaceId, "secret-invitee@devflow.io", sha256(rawToken), owner.getId(),
                Timestamp.from(now.plusSeconds(3600)), Timestamp.from(now), Timestamp.from(now));

        var restrictedAuth = MockMvcBuilders.webAppContextSetup(app).addFilters(
                new RestrictedRouteEnforcementFilter(new DefaultRestrictedRoutePolicy(), true, ServiceOwner.AUTH, 8081),
                security).build();
        MvcResult shown = restrictedAuth.perform(get("/api/v1/auth/invitations/preview").param("token", rawToken))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.length()").value(4))
                .andExpect(jsonPath("$.workspaceName").value("Restricted Preview WS"))
                .andExpect(jsonPath("$.role").value("MEMBER"))
                .andExpect(jsonPath("$.inviterName").value("Owner"))
                .andExpect(jsonPath("$.expiresAt").exists())
                .andReturn();
        assertThat(shown.getResponse().getContentAsString())
                .doesNotContain("secret-invitee@devflow.io", owner.getEmail(), workspaceId.toString());
        assertThat(jdbc.queryForObject("SELECT status FROM workspace_invitations WHERE token_hash = ?",
                String.class, sha256(rawToken))).isEqualTo("PENDING");

        // Refused tokens get the monolith's answer, which names no workspace, person or address.
        for (String refusal : List.of("unknown", "expired", "revoked")) {
            String token = refusal.equals("unknown") ? "inv-unknown-" + UUID.randomUUID() : rawToken;
            if (refusal.equals("expired")) {
                jdbc.update("UPDATE workspace_invitations SET expires_at = ? WHERE token_hash = ?",
                        Timestamp.from(now.minusSeconds(60)), sha256(rawToken));
            } else if (refusal.equals("revoked")) {
                jdbc.update("UPDATE workspace_invitations SET status = 'REVOKED', expires_at = ? WHERE token_hash = ?",
                        Timestamp.from(now.plusSeconds(3600)), sha256(rawToken));
            }
            var monolith = withIp(get("/api/v1/auth/invitations/preview").param("token", token)).andReturn().getResponse();
            var restricted = restrictedAuth.perform(get("/api/v1/auth/invitations/preview").param("token", token))
                    .andExpect(status().is(refusal.equals("expired") ? 410 : 400))
                    .andExpect(jsonPath("$.code").value(
                            refusal.equals("expired") ? "INVITATION_EXPIRED" : "INVITATION_INVALID"))
                    .andReturn().getResponse();
            assertThat(restricted.getStatus()).as(refusal).isEqualTo(monolith.getStatus());
            Map<?, ?> expected = objectMapper.readValue(monolith.getContentAsString(), Map.class);
            Map<?, ?> actual = objectMapper.readValue(restricted.getContentAsString(), Map.class);
            expected.remove("timestamp");
            actual.remove("timestamp");
            assertThat(actual).as(refusal).isEqualTo(expected);
            assertThat(restricted.getContentAsString()).as(refusal).doesNotContain("Restricted Preview WS",
                    "secret-invitee@devflow.io", owner.getEmail(), "Owner", workspaceId.toString(), token);
        }

        // Routes that stay closed are still refused before any controller runs.
        restrictedAuth.perform(get("/api/v1/audit-logs").param("workspaceId", workspaceId.toString())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerAccess))
                .andExpect(status().isForbidden())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("ROUTE_CLOSED"));
    }

    @Test
    void patRejectedOnRestAndStaleSidAndRevokeOthersBehaveSafely() throws Exception {
        UserEntity user = saveActiveUser("r-sess-" + UUID.randomUUID() + "@devflow.io", PASSWORD, "Sess User");
        JsonNode web = login(user.getEmail(), PASSWORD);
        JsonNode mobile = login(user.getEmail(), PASSWORD);
        String webAccess = web.path("accessToken").asText();

        // Mint a PAT and verify it is rejected on session-protected REST endpoints
        MvcResult patRes = withIp(post("/api/v1/auth/tokens")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + webAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"mcp-only\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String rawPat = objectMapper.readTree(patRes.getResponse().getContentAsString()).path("token").asText();
        assertThat(rawPat).startsWith("dfp_");

        withIp(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + rawPat))
                .andExpect(status().isUnauthorized());
        withIp(get("/api/v1/auth/me/sessions").header(HttpHeaders.AUTHORIZATION, "Bearer " + rawPat))
                .andExpect(status().isUnauthorized());

        // Legacy sid-less token cannot revoke-others -> 409 SESSION_REFRESH_REQUIRED
        String legacyNoSid = jwtTokenProvider.generateAccessToken(user.getId(), user.getEmail(), 0);
        withIp(delete("/api/v1/auth/me/sessions").header(HttpHeaders.AUTHORIZATION, "Bearer " + legacyNoSid))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SESSION_REFRESH_REQUIRED"));

        // Revoke-others invalidates mobile refresh token while keeping web session alive
        withIp(delete("/api/v1/auth/me/sessions").header(HttpHeaders.AUTHORIZATION, "Bearer " + webAccess))
                .andExpect(status().isNoContent());
        withIp(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", mobile.path("refreshToken").asText()))))
                .andExpect(status().isUnauthorized());
        withIp(get("/api/v1/auth/me/sessions").header(HttpHeaders.AUTHORIZATION, "Bearer " + webAccess))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessions.length()").value(1));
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
        return UriComponentsBuilder.fromUriString(
                        objectMapper.readTree(result.getResponse().getContentAsString()).path("authorizationUrl").asText())
                .build().getQueryParams().getFirst("state");
    }

    private JsonNode login(String email, String password) throws Exception {
        MvcResult result = withIp(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", email, "password", password))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private UserEntity saveActiveUser(String email, String rawPassword, String fullName) {
        UserEntity user = new UserEntity(email, passwordEncoder.encode(rawPassword), fullName);
        user.activate(Instant.now());
        return userRepository.saveAndFlush(user);
    }

    private org.springframework.test.web.servlet.ResultActions withIp(MockHttpServletRequestBuilder request)
            throws Exception {
        return mockMvc.perform(request.with(req -> {
            req.setRemoteAddr(ip);
            return req;
        }));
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
