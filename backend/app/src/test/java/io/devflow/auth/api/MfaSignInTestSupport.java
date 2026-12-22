package io.devflow.auth.api;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import io.devflow.auth.internal.entity.IdentityProvider;
import io.devflow.auth.internal.entity.UserIdentityEntity;
import io.devflow.auth.internal.oauth.GitHubOAuthClient;
import io.devflow.auth.internal.oauth.GitHubProfile;
import io.devflow.auth.internal.repository.UserIdentityRepository;
import io.devflow.auth.internal.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;

abstract class MfaSignInTestSupport extends MfaApiSupport {

    static final String VERIFY = "/api/v1/auth/mfa/challenge/verify";
    static final String NEW_PASSWORD = "NewSyntheticPassword2!";
    static final String GITHUB_CALLBACK = "/api/v1/auth/oauth/github/callback";
    private static final AtomicInteger REQUESTS = new AtomicInteger(1);
    private static final AtomicLong PROVIDERS = new AtomicLong(5600);

    @Autowired MfaTestClock clock;
    @Autowired UserRepository users;
    @Autowired UserIdentityRepository identities;
    @Autowired TransactionTemplate transaction;
    @MockitoBean GitHubOAuthClient github;

    ResultActions primary(UUID owner, String password) throws Exception {
        return mvc.perform(fromUniqueIp(post("/api/v1/auth/login")).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("email", email(owner), "password", password))));
    }

    String challenge(UUID owner) throws Exception {
        return challengeId(primary(owner, PASSWORD));
    }

    String challengeId(ResultActions result) throws Exception {
        return body(result.andExpect(status().isAccepted())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("MFA_REQUIRED"))
                .andExpect(jsonPath("$.accessToken").doesNotExist()).andExpect(jsonPath("$.refreshToken").doesNotExist()))
                .path("challenge").asText();
    }

    ResultActions verifyFactor(String challenge, String factor, String code) throws Exception {
        return mutate(VERIFY, null, Map.of("challenge", challenge, "factor", factor, "code", code));
    }

    Pending pending(UUID owner) throws Exception {
        JsonNode session = login(owner);
        String access = session.path("accessToken").asText();
        JsonNode setup = body(mutate(ENROLLMENT, access, Map.of("password", PASSWORD)).andExpect(status().isOk()));
        return new Pending(access, session.path("refreshToken").asText(), setup.path("enrollmentId").asText(),
                setup.path("manualKey").asText());
    }

    ResultActions activate(Pending setup) throws Exception {
        return mutate(ENROLLMENT + "/confirm", setup.access(), Map.of("enrollmentId", setup.id(),
                "code", MfaTestCodes.at(setup.seed(), clock.instant())));
    }

    Enrolled enroll(UUID owner) throws Exception {
        Pending setup = pending(owner);
        JsonNode confirmed = body(activate(setup).andExpect(status().isOk()));
        clock.advanceSeconds(60);
        return new Enrolled(setup.seed(), confirmed.path("recoveryCodes"));
    }

    void linkGitHub(UUID owner) {
        long providerId = PROVIDERS.incrementAndGet();
        transaction.executeWithoutResult(status -> identities.save(new UserIdentityEntity(users.getReferenceById(owner),
                IdentityProvider.GITHUB, Long.toString(providerId), "mfa-fixture", clock.instant())));
        when(github.authenticate(anyString(), anyString(), anyString())).thenReturn(
                new GitHubProfile(providerId, "mfa-fixture", "Fixture", null, List.of(email(owner)), email(owner)));
    }

    MockHttpServletRequestBuilder githubCallback() throws Exception {
        var authorized = mvc.perform(fromUniqueIp(post("/api/v1/auth/oauth/github/authorize")))
                .andExpect(status().isOk());
        String url = body(authorized).path("authorizationUrl").asText();
        Cookie binding = authorized.andReturn().getResponse().getCookie("devflow_oauth_binding");
        String state = UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst("state");
        return fromUniqueIp(get(GITHUB_CALLBACK).param("code", "fixture-code").param("state", state).cookie(binding));
    }

    Handoff handoff() throws Exception {
        var response = mvc.perform(githubCallback()).andExpect(status().isFound()).andReturn().getResponse();
        String redirect = response.getHeader(HttpHeaders.LOCATION);
        String code = UriComponentsBuilder.fromUriString(redirect).build().getFragment().substring("code=".length());
        return new Handoff(code, response.getCookie("devflow_oauth_handoff"));
    }

    ResultActions exchange(Handoff handoff) throws Exception {
        var request = fromUniqueIp(post("/api/v1/auth/oauth/exchange")).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("code", handoff.code())));
        if (handoff.binding() != null) {
            request.cookie(handoff.binding());
        }
        return mvc.perform(request);
    }

    String resetProof(UUID owner) throws Exception {
        String proof = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO verification_tokens (id, user_id, token_hash, type, expires_at, created_at, updated_at)
                VALUES (?, ?, ?, 'PASSWORD_RESET', ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), owner, MfaTestCodes.hash(proof), Timestamp.from(clock.instant().plusSeconds(60)));
        return proof;
    }

    ResultActions resetPassword(String proof) throws Exception {
        return mutate("/api/v1/auth/reset-password", null, Map.of("token", proof, "newPassword", NEW_PASSWORD));
    }

    ResultActions refresh(String refresh) throws Exception {
        return mutate("/api/v1/auth/refresh", null, Map.of("refreshToken", refresh));
    }

    int activeRows(UUID owner) {
        return jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ? AND revoked_at IS NULL",
                Integer.class, owner);
    }

    int attempts(UUID owner) {
        return jdbc.queryForObject("SELECT count(*) FROM auth_mfa_verification_attempts WHERE user_id = ?",
                Integer.class, owner);
    }

    private MockHttpServletRequestBuilder fromUniqueIp(MockHttpServletRequestBuilder request) {
        int value = REQUESTS.incrementAndGet();
        return request.with(req -> {
            req.setRemoteAddr("198.18." + value / 256 % 256 + "." + value % 256);
            return req;
        });
    }

    record Pending(String access, String refresh, String id, String seed) {}
    record Enrolled(String seed, JsonNode recoveryCodes) {
        String recovery(int index) {
            return recoveryCodes.get(index).asText();
        }
    }
    record Handoff(String code, Cookie binding) {}
}
