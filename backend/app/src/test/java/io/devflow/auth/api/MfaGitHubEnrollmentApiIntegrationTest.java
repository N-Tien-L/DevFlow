package io.devflow.auth.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:mfa-github;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
        "devflow.oauth.github.enabled=true",
        "devflow.oauth.github.client-id=test-client",
        "devflow.oauth.github.client-secret=test-secret",
        "devflow.oauth.github.authorize-url=https://github.test/login/oauth/authorize",
        "devflow.verification.frontend-base-url=http://localhost:5173",
        "devflow.auth.mfa.active-key=fixture",
        "devflow.auth.mfa.keys=fixture=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@AutoConfigureMockMvc
@Import({MfaApiSupport.H2Schema.class, MfaApiSupport.ClockConfig.class})
class MfaGitHubEnrollmentApiIntegrationTest extends MfaApiSupport {

    private static final String START = ENROLLMENT + "/github/authorize";
    private static final String CALLBACK = "/api/v1/auth/oauth/github/callback";
    private static final String PROOF = "devflow_mfa_enrollment";
    private static final String BINDING = "devflow_oauth_binding";
    private static final String SPA = "http://localhost:5173";

    @MockitoBean GitHubOAuthClient github;
    @Autowired UserRepository users;
    @Autowired UserIdentityRepository identities;
    @Autowired TransactionTemplate transaction;
    @Autowired MfaTestClock clock;

    @Test
    void authorizationRejectsMissingLegacyInactiveAndNonAccessCredentials() throws Exception {
        UUID owner = linkedOwner(900);
        String access = fixtureAccess(owner, 0, clock.instant());
        JsonNode other = login(user());
        String refresh = other.path("refreshToken").asText();
        String pat = body(mvc.perform(post("/api/v1/auth/tokens")
                        .header(HttpHeaders.AUTHORIZATION, bearer(access))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"MFA tests\"}"))
                .andExpect(status().isCreated())).path("token").asText();
        mvc.perform(post(START)).andExpect(status().isUnauthorized());

        for (String credential : List.of(pat, refresh)) {
            mvc.perform(post(START).header(HttpHeaders.AUTHORIZATION, bearer(credential)))
                    .andExpect(status().isUnauthorized());
            mutate(ENROLLMENT, credential, Map.of("password", PASSWORD)).andExpect(status().isUnauthorized());
            mvc.perform(get(MFA).header(HttpHeaders.AUTHORIZATION, bearer(credential)))
                    .andExpect(status().isUnauthorized());
        }

        String legacy = jwt.generateAccessToken(owner, email(owner), 0);
        mvc.perform(post(START).header(HttpHeaders.AUTHORIZATION, bearer(legacy)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SESSION_REFRESH_REQUIRED"));
        jdbc.update("UPDATE refresh_tokens SET revoked_at = CURRENT_TIMESTAMP WHERE user_id = ?", owner);
        mvc.perform(post(START).header(HttpHeaders.AUTHORIZATION, bearer(access)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("SESSION_INACTIVE"));
    }

    @Test
    void callbackChecksBrowserBindingAndProviderBeforeIssuingProof() throws Exception {
        UUID owner = linkedOwner(901);
        String access = fixtureAccess(owner, 0, clock.instant());
        stub(901, owner);
        Flow flow = start(START, access);
        assertInvalidCallback(callback(flow, new Cookie(BINDING, "incorrect")));
        assertInvalidCallback(callback(flow, flow.binding()));
        stub(902, owner);
        Flow mismatched = start(START, access);
        assertInvalidCallback(callback(mismatched, mismatched.binding()));
        assertThat(proofCount(owner)).isZero();
    }

    @Test
    void enrollmentProofIsOwnerFamilyAndOriginBoundSingleUseAndSeparateFromDeletion() throws Exception {
        UUID owner = linkedOwner(903);
        String access = fixtureAccess(owner, 0, clock.instant());
        String otherFamily = fixtureAccess(owner, 0, clock.instant());
        String foreign = fixtureAccess(user(), 0, clock.instant());
        stub(903, owner);
        Flow flow = start(START, access);
        MockHttpServletResponse completed = callback(flow, flow.binding()).andReturn().getResponse();
        Cookie proof = completed.getCookie(PROOF);
        assertThat(proof).isNotNull();
        assertThat(completed.getHeader(HttpHeaders.LOCATION)).isEqualTo(SPA + "/account?mfa=github");
        assertThat(completed.getHeaders(HttpHeaders.SET_COOKIE)).anySatisfy(cookie -> assertThat(cookie)
                .startsWith(PROOF + "=").contains("SameSite=Strict", "Secure", "HttpOnly", "Path=" + ENROLLMENT));
        assertThat(completed.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");

        rejectProof(otherFamily, proof, SPA);
        rejectProof(foreign, proof, SPA);
        rejectProof(access, proof, "https://foreign.example.test");
        mvc.perform(delete("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, bearer(access))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("reauthToken", proof.getValue()))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("REAUTHENTICATION_FAILED"));

        Flow deletionFlow = start("/api/v1/auth/oauth/github/reauth", access);
        String deletionRedirect = callback(deletionFlow, deletionFlow.binding()).andReturn().getResponse()
                .getHeader(HttpHeaders.LOCATION);
        String deletionProof = deletionRedirect.substring(deletionRedirect.indexOf("#reauth=") + 8);
        rejectProof(access, new Cookie(PROOF, deletionProof), SPA);

        useProof(access, proof, SPA).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.manualKey").isString());
        rejectProof(access, proof, SPA);
        assertInvalidCallback(callback(flow, flow.binding()));
        assertThat(proofCount(owner)).isEqualTo(1);
    }

    @Test
    void expiryAndInterveningVersionOrFamilyChangesInvalidateProof() throws Exception {
        UUID owner = linkedOwner(904);
        String access = fixtureAccess(owner, 0, clock.instant());
        stub(904, owner);
        Flow flow = start(START, access);
        Cookie proof = callback(flow, flow.binding()).andReturn().getResponse().getCookie(PROOF);
        clock.advanceSeconds(301);
        rejectProof(access, proof, SPA);
        Flow beforeRevoke = start(START, access);
        jdbc.update("UPDATE refresh_tokens SET revoked_at = CURRENT_TIMESTAMP WHERE user_id = ?", owner);
        assertInvalidCallback(callback(beforeRevoke, beforeRevoke.binding()));

        String fresh = fixtureAccess(owner, 0, clock.instant());
        Flow beforeVersionChange = start(START, fresh);
        jdbc.update("UPDATE users SET token_version = 1 WHERE id = ?", owner);
        assertInvalidCallback(callback(beforeVersionChange, beforeVersionChange.binding()));
    }

    private UUID linkedOwner(long providerId) {
        UUID owner = user();
        jdbc.update("UPDATE users SET password_hash = NULL WHERE id = ?", owner);
        transaction.executeWithoutResult(status -> identities.save(new UserIdentityEntity(users.getReferenceById(owner),
                IdentityProvider.GITHUB, Long.toString(providerId), "mfa-fixture", clock.instant())));
        return owner;
    }

    private void stub(long providerId, UUID owner) {
        when(github.authenticate(anyString(), anyString(), anyString())).thenReturn(
                new GitHubProfile(providerId, "mfa-fixture", "Fixture", null, List.of(email(owner)), email(owner)));
    }

    private Flow start(String path, String access) throws Exception {
        var result = mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, bearer(access)))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
        String url = body(result).path("authorizationUrl").asText();
        String state = UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst("state");
        return new Flow(state, result.andReturn().getResponse().getCookie(BINDING));
    }

    private ResultActions callback(Flow flow, Cookie binding) throws Exception {
        return mvc.perform(get(CALLBACK).param("code", "fixture-oauth-code").param("state", flow.state()).cookie(binding))
                .andExpect(status().isFound());
    }

    private void assertInvalidCallback(ResultActions result) throws Exception {
        result.andExpect(header().string(HttpHeaders.LOCATION, SPA + "/account?error=OAUTH_STATE_INVALID"));
        assertThat(result.andReturn().getResponse().getCookie(PROOF)).isNull();
    }

    private ResultActions useProof(String access, Cookie proof, String origin) throws Exception {
        assertThat(proof).isNotNull();
        return mvc.perform(post(ENROLLMENT).header(HttpHeaders.AUTHORIZATION, bearer(access))
                .header(HttpHeaders.ORIGIN, origin).cookie(proof).contentType(MediaType.APPLICATION_JSON).content("{}"));
    }

    private void rejectProof(String access, Cookie proof, String origin) throws Exception {
        useProof(access, proof, origin).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("OAUTH_STATE_INVALID"));
    }

    private int proofCount(UUID owner) {
        return jdbc.queryForObject("SELECT count(*) FROM verification_tokens WHERE user_id = ? AND type = ?",
                Integer.class, owner, "OAUTH_MFA_ENROLLMENT");
    }

    private record Flow(String state, Cookie binding) {}
}
