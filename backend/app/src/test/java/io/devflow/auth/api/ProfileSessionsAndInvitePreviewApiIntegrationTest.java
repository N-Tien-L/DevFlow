package io.devflow.auth.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.passwordreset.PasswordChangedEmailRequestedEvent;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.auth.internal.security.StompSessionRegistry;
import io.devflow.auth.internal.support.EmailLanguage;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;

/**
 * M-003 integration tests for profile update, password change, idempotent logout, active device sessions,
 * and unauthenticated non-PII workspace invitation preview (H2).
 */
@SpringBootTest(properties = {
        "devflow.auth.allowed-avatar-hosts=avatars.githubusercontent.com",
        "devflow.turnstile.enabled=false"
})
@AutoConfigureMockMvc
@RecordApplicationEvents
class ProfileSessionsAndInvitePreviewApiIntegrationTest {

    private static final String PASSWORD = "StrongP4ssword!";
    private static final String NEW_PASSWORD = "UpdatedP4ssword!";
    private static final AtomicInteger IP_SEQ = new AtomicInteger(1);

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
    private RateLimiterService rateLimiterService;

    @Autowired
    private StompSessionRegistry stompSessionRegistry;

    @Autowired
    private ApplicationEvents applicationEvents;

    private String ip;

    @BeforeEach
    void setUp() {
        rateLimiterService.clearAll();
        int seq = IP_SEQ.getAndIncrement();
        ip = "10.88." + ((seq / 250) % 250) + "." + (seq % 250 + 1);
    }

    @Test
    void patchMeSanitizesNameValidatesAvatarAndRejectsEmptyOrDisallowedPatches() throws Exception {
        UserEntity user = saveActiveUser("profile-" + UUID.randomUUID() + "@devflow.io", PASSWORD, "Old Name");
        JsonNode login = login(user.getEmail(), PASSWORD, "Pixel 9", "ANDROID");
        String access = login.path("accessToken").asText();

        // Unauthenticated fails closed
        mockMvc.perform(patch("/api/v1/auth/me").contentType(MediaType.APPLICATION_JSON).content("{\"fullName\":\"X\"}"))
                .andExpect(status().isUnauthorized());

        // Valid sanitized update with allowlisted HTTPS host
        withIp(patch("/api/v1/auth/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "fullName", "  <b>Lan Nguyen</b>  ",
                        "avatarUrl", "https://avatars.githubusercontent.com/u/42?v=4"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Lan Nguyen"))
                .andExpect(jsonPath("$.avatarUrl").value("https://avatars.githubusercontent.com/u/42?v=4"));

        // Clear avatar with ""
        withIp(patch("/api/v1/auth/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"avatarUrl\":\"\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Lan Nguyen"))
                .andExpect(jsonPath("$.avatarUrl").value(org.hamcrest.Matchers.nullValue()));

        // Reject http, javascript, userinfo, fragment, disallowed host
        for (String badAvatar : new String[]{
                "http://avatars.githubusercontent.com/u/42",
                "javascript:alert(1)",
                "https://user:pass@avatars.githubusercontent.com/u/42",
                "https://avatars.githubusercontent.com/u/42#frag",
                "https://evil.example/avatar.png"}) {
            withIp(patch("/api/v1/auth/me")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + access)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("avatarUrl", badAvatar))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.errors.avatarUrl").exists());
        }

        // Empty patch (both null) and HTML-only name
        withIp(patch("/api/v1/auth/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        withIp(patch("/api/v1/auth/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\":\"<b></b>\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors.fullName").exists());
    }

    @Test
    void changePasswordRotatesSessionRevokesOldTokensPatsHandoffsAndClosesStomp() throws Exception {
        UserEntity user = saveActiveUser("chpw-" + UUID.randomUUID() + "@devflow.io", PASSWORD, "PW User");
        JsonNode login = login(user.getEmail(), PASSWORD, "Laptop", "WEB");
        String oldAccess = login.path("accessToken").asText();
        String oldRefresh = login.path("refreshToken").asText();
        UUID oldSid = jwtTokenProvider.getSessionIdFromToken(oldAccess);

        // Create a PAT, pending OAUTH_HANDOFF, pending OAUTH_MOBILE_HANDOFF, and open STOMP session.
        withIp(post("/api/v1/auth/tokens")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + oldAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"cli\"}"))
                .andExpect(status().isCreated());
        Instant now = Instant.now();
        jdbc.update("INSERT INTO verification_tokens(id, user_id, token_hash, type, expires_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'OAUTH_HANDOFF', ?, ?, ?)",
                UUID.randomUUID(), user.getId(), sha256("web-" + UUID.randomUUID()),
                Timestamp.from(now.plusSeconds(60)), Timestamp.from(now), Timestamp.from(now));
        jdbc.update("INSERT INTO verification_tokens(id, user_id, token_hash, type, expires_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'OAUTH_MOBILE_HANDOFF', ?, ?, ?)",
                UUID.randomUUID(), user.getId(), sha256("mob-" + UUID.randomUUID()),
                Timestamp.from(now.plusSeconds(60)), Timestamp.from(now), Timestamp.from(now));
        WebSocketSession socket = openStompSocket(user.getId());

        // Wrong current password -> 403 INVALID_CURRENT_PASSWORD
        withIp(post("/api/v1/auth/change-password")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + oldAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "currentPassword", "WrongP4ss!", "newPassword", NEW_PASSWORD))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INVALID_CURRENT_PASSWORD"));

        // Vietnamese password > 72 UTF-8 bytes -> 400 VALIDATION_FAILED
        String over72Utf8 = "Ab1" + "á".repeat(36);
        assertThat(over72Utf8.getBytes(StandardCharsets.UTF_8).length).isGreaterThan(72);
        withIp(post("/api/v1/auth/change-password")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + oldAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "currentPassword", PASSWORD, "newPassword", over72Utf8))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors.newPassword").exists());

        // Happy path
        MvcResult changed = withIp(post("/api/v1/auth/change-password")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + oldAccess)
                .header("X-DevFlow-Device-Name", "iPhone 16")
                .header("X-DevFlow-Platform", "IOS")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "currentPassword", PASSWORD, "newPassword", NEW_PASSWORD, "language", "en"))))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andReturn();

        JsonNode newAuth = json(changed);
        String newAccess = newAuth.path("accessToken").asText();
        String newRefresh = newAuth.path("refreshToken").asText();
        UUID newSid = jwtTokenProvider.getSessionIdFromToken(newAccess);
        assertThat(newSid).isNotNull().isNotEqualTo(oldSid);

        verify(socket, timeout(5000))
                .close(argThat(closeStatus -> closeStatus.getCode() == CloseStatus.POLICY_VIOLATION.getCode()));
        assertThat(applicationEvents.stream(PasswordChangedEmailRequestedEvent.class)
                .anyMatch(e -> e.userId().equals(user.getId()) && e.language() == EmailLanguage.EN)).isTrue();

        // Old access, refresh, PAT, and both handoffs are revoked.
        withIp(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + oldAccess))
                .andExpect(status().isUnauthorized());
        withIp(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", oldRefresh))))
                .andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM personal_access_tokens WHERE user_id = ? AND revoked_at IS NULL",
                Long.class, user.getId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM verification_tokens WHERE user_id = ? "
                        + "AND type IN ('OAUTH_HANDOFF','OAUTH_MOBILE_HANDOFF') AND used_at IS NULL",
                Long.class, user.getId())).isZero();

        // New tokens work and only the new session is active.
        withIp(get("/api/v1/auth/me/sessions").header(HttpHeaders.AUTHORIZATION, "Bearer " + newAccess))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessions.length()").value(1))
                .andExpect(jsonPath("$.sessions[0].sessionId").value(newSid.toString()))
                .andExpect(jsonPath("$.sessions[0].current").value(true));
        withIp(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", newRefresh))))
                .andExpect(status().isOk());
    }

    @Test
    void changePasswordOnPasswordlessAccountReturns409PasswordNotSet() throws Exception {
        UserEntity oauthOnly = new UserEntity("oauth-only-" + UUID.randomUUID() + "@devflow.io", null, "GitHub User");
        oauthOnly.activate(Instant.now());
        oauthOnly = userRepository.saveAndFlush(oauthOnly);
        String access = jwtTokenProvider.generateAccessToken(oauthOnly.getId(), oauthOnly.getEmail(), 0);

        withIp(post("/api/v1/auth/change-password")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "currentPassword", "AnyPassword1!", "newPassword", NEW_PASSWORD))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PASSWORD_NOT_SET"));
    }

    @Test
    void logoutIsPublicAndIdempotentAndRevokesFamily() throws Exception {
        UserEntity user = saveActiveUser("logout-" + UUID.randomUUID() + "@devflow.io", PASSWORD, "Logout User");
        JsonNode login = login(user.getEmail(), PASSWORD, "iPad", "IOS");
        String refresh = login.path("refreshToken").asText();
        String access = login.path("accessToken").asText();

        // Valid logout without Authorization header
        withIp(post("/api/v1/auth/logout")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", refresh))))
                .andExpect(status().isNoContent());

        // Second logout with already-revoked token still 204
        withIp(post("/api/v1/auth/logout")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", refresh))))
                .andExpect(status().isNoContent());

        // Unknown / empty body still 204
        withIp(post("/api/v1/auth/logout")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"not-a-jwt\"}"))
                .andExpect(status().isNoContent());
        withIp(post("/api/v1/auth/logout")).andExpect(status().isNoContent());

        // Revoked refresh token cannot refresh anymore, and session list is empty.
        withIp(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", refresh))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
        withIp(get("/api/v1/auth/me/sessions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessions.length()").value(0));
    }

    @Test
    void sessionsListRevokeSingleIdorAndRevokeOthersBehaveCorrectly() throws Exception {
        UserEntity alice = saveActiveUser("alice-sess-" + UUID.randomUUID() + "@devflow.io", PASSWORD, "Alice");
        UserEntity bob = saveActiveUser("bob-sess-" + UUID.randomUUID() + "@devflow.io", PASSWORD, "Bob");

        JsonNode aliceWeb = login(alice.getEmail(), PASSWORD, "Chrome <script>", "WEB");
        JsonNode alicePhone = login(alice.getEmail(), PASSWORD, "Pixel 8", "ANDROID");
        JsonNode aliceTablet = login(alice.getEmail(), PASSWORD, "iPad Air", "IOS");
        JsonNode bobPhone = login(bob.getEmail(), PASSWORD, "Bob Phone", "IOS");

        String webAccess = aliceWeb.path("accessToken").asText();
        UUID webSid = jwtTokenProvider.getSessionIdFromToken(webAccess);
        UUID phoneSid = jwtTokenProvider.getSessionIdFromToken(alicePhone.path("accessToken").asText());
        UUID tabletSid = jwtTokenProvider.getSessionIdFromToken(aliceTablet.path("accessToken").asText());
        UUID bobSid = jwtTokenProvider.getSessionIdFromToken(bobPhone.path("accessToken").asText());

        // The session page only exposes coarse device information.
        MvcResult listed = withIp(get("/api/v1/auth/me/sessions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + webAccess))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.sessions.length()").value(3))
                .andReturn();
        JsonNode items = json(listed).path("sessions");
        assertThat(items).anySatisfy(item -> {
            assertThat(item.path("sessionId").asText()).isEqualTo(webSid.toString());
            assertThat(item.path("current").asBoolean()).isTrue();
            assertThat(item.has("deviceName")).isFalse();
            assertThat(item.has("ipPrefix")).isFalse();
        });

        // Anti-IDOR: Alice cannot revoke Bob's session
        withIp(delete("/api/v1/auth/me/sessions/{id}", bobSid)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + webAccess))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SESSION_NOT_FOUND"));
        withIp(delete("/api/v1/auth/me/sessions/{id}", UUID.randomUUID())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + webAccess))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SESSION_NOT_FOUND"));
        withIp(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", bobPhone.path("refreshToken").asText()))))
                .andExpect(status().isOk());

        // Alice revokes her phone session
        withIp(delete("/api/v1/auth/me/sessions/{id}", phoneSid)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + webAccess))
                .andExpect(status().isNoContent());
        withIp(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", alicePhone.path("refreshToken").asText()))))
                .andExpect(status().isUnauthorized());

        // Legacy access token without sid cannot revoke-others -> 409 SESSION_REFRESH_REQUIRED
        String legacyAccess = jwtTokenProvider.generateAccessToken(alice.getId(), alice.getEmail(), 0);
        withIp(delete("/api/v1/auth/me/sessions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + legacyAccess))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SESSION_REFRESH_REQUIRED"));

        // Alice revokes all other sessions (removes tablet, keeps web)
        withIp(delete("/api/v1/auth/me/sessions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + webAccess))
                .andExpect(status().isNoContent());
        withIp(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", aliceTablet.path("refreshToken").asText()))))
                .andExpect(status().isUnauthorized());
        withIp(get("/api/v1/auth/me/sessions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + webAccess))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessions.length()").value(1))
                .andExpect(jsonPath("$.sessions[0].sessionId").value(webSid.toString()))
                .andExpect(jsonPath("$.sessions[0].current").value(true));
        assertThat(tabletSid).isNotEqualTo(webSid);
    }

    @Test
    void invitationPreviewIsPublicNonPiiAndMatchesAcceptErrorCodes() throws Exception {
        UserEntity owner = saveActiveUser("inv-prev-owner-" + UUID.randomUUID() + "@devflow.io", PASSWORD, "Owner Name");
        String ownerAccess = login(owner.getEmail(), PASSWORD, "Web", "WEB").path("accessToken").asText();
        MvcResult wsRes = withIp(post("/api/v1/auth/workspaces")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Mobile Core\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID workspaceId = UUID.fromString(json(wsRes).path("id").asText());

        String pendingToken = insertInvitation(workspaceId, owner.getId(), "invitee-secret@devflow.io",
                "PENDING", Instant.now().plusSeconds(3600));
        String expiredToken = insertInvitation(workspaceId, owner.getId(), "expired@devflow.io",
                "PENDING", Instant.now().minusSeconds(60));
        String revokedToken = insertInvitation(workspaceId, owner.getId(), "revoked@devflow.io",
                "REVOKED", Instant.now().plusSeconds(3600));
        String acceptedToken = insertInvitation(workspaceId, owner.getId(), "accepted@devflow.io",
                "ACCEPTED", Instant.now().plusSeconds(3600));

        // Valid unauthenticated preview returns strictly non-PII fields and does not consume the token.
        MvcResult preview = withIp(get("/api/v1/auth/invitations/preview").param("token", pendingToken))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(jsonPath("$.workspaceName").value("Mobile Core"))
                .andExpect(jsonPath("$.role").value("MEMBER"))
                .andExpect(jsonPath("$.inviterName").value("Owner Name"))
                .andExpect(jsonPath("$.expiresAt").exists())
                .andReturn();
        String rawJson = preview.getResponse().getContentAsString();
        assertThat(rawJson)
                .doesNotContain("invitee-secret@devflow.io")
                .doesNotContain(owner.getEmail())
                .doesNotContain(workspaceId.toString())
                .doesNotContain(owner.getId().toString())
                .doesNotContain("mobile-core");
        assertThat(jdbc.queryForObject("SELECT status FROM workspace_invitations WHERE token_hash = ?",
                String.class, sha256(pendingToken))).isEqualTo("PENDING");

        // Error parity with /invitations/accept
        withIp(get("/api/v1/auth/invitations/preview").param("token", "unknown-token"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVITATION_INVALID"));
        withIp(get("/api/v1/auth/invitations/preview").param("token", " "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVITATION_INVALID"));
        withIp(get("/api/v1/auth/invitations/preview").param("token", revokedToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVITATION_INVALID"));
        withIp(get("/api/v1/auth/invitations/preview").param("token", acceptedToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVITATION_INVALID"));
        withIp(get("/api/v1/auth/invitations/preview").param("token", expiredToken))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("INVITATION_EXPIRED"));

        // Non-GET stays protected by /api/v1/auth/invitations/**
        withIp(post("/api/v1/auth/invitations/preview").param("token", pendingToken))
                .andExpect(status().isUnauthorized());
    }

    private String insertInvitation(UUID workspaceId, UUID invitedBy, String email, String status, Instant expiresAt) {
        String raw = "inv-" + UUID.randomUUID();
        Instant now = Instant.now();
        jdbc.update("INSERT INTO workspace_invitations(id, workspace_id, email, role, token_hash, status, invited_by, "
                        + "expires_at, created_at, updated_at) VALUES (?, ?, ?, 'MEMBER', ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), workspaceId, email, sha256(raw), status, invitedBy,
                Timestamp.from(expiresAt), Timestamp.from(now), Timestamp.from(now));
        return raw;
    }

    private JsonNode login(String email, String password, String deviceName, String platform) throws Exception {
        MvcResult result = withIp(post("/api/v1/auth/login")
                .header("X-DevFlow-Device-Name", deviceName)
                .header("X-DevFlow-Platform", platform)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", email, "password", password))))
                .andExpect(status().isOk())
                .andReturn();
        return json(result);
    }

    private UserEntity saveActiveUser(String email, String rawPassword, String fullName) {
        UserEntity user = new UserEntity(email, passwordEncoder.encode(rawPassword), fullName);
        user.activate(Instant.now());
        return userRepository.saveAndFlush(user);
    }

    private WebSocketSession openStompSocket(UUID userId) throws Exception {
        WebSocketSession socket = mock(WebSocketSession.class);
        String sessionId = "ws-" + UUID.randomUUID();
        when(socket.getId()).thenReturn(sessionId);
        when(socket.isOpen()).thenReturn(true);
        stompSessionRegistry.decorate(mock(WebSocketHandler.class)).afterConnectionEstablished(socket);
        stompSessionRegistry.bind(userId, sessionId);
        return socket;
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

    private static String sha256(String raw) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
