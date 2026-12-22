package io.devflow.auth.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:mfa-settings;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
        "management.endpoint.health.probes.enabled=true",
        "devflow.auth.mfa.active-key=",
        "devflow.auth.mfa.keys="
})
@AutoConfigureMockMvc
@Import(MfaApiSupport.H2Schema.class)
class MfaSettingsApiIntegrationTest extends MfaApiSupport {

    @Test
    void settingsRequireTheOwnersAccessJwtAndExposeOnlyStatusAndCount() throws Exception {
        UUID owner = user();
        mvc.perform(get(MFA)).andExpect(status().isUnauthorized());
        ResultActions settings = mvc.perform(get(MFA).header(HttpHeaders.AUTHORIZATION,
                bearer(jwt.generateAccessToken(owner, email(owner), 0))));
        settings.andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.unusedRecoveryCodes").value(0));
        assertThat(body(settings).size()).isEqualTo(2);
    }

    @Test
    void missingKeyringMakesAuthAndApplicationReadinessUnavailable() throws Exception {
        mvc.perform(get("/api/v1/auth/health")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.module").value("auth")).andExpect(jsonPath("$.status").value("DOWN"));
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("OUT_OF_SERVICE"));
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
    }

    @Test
    void enrollmentFailsClosedWhenTheKeyringIsUnconfigured() throws Exception {
        String access = login(user()).path("accessToken").asText();
        mutate(ENROLLMENT, access, Map.of("password", PASSWORD))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("MFA_UNAVAILABLE"));
    }

    @Test
    void missingKeyringDoesNotIssueAFamilyOrChallengeForAnEnrolledOwner() throws Exception {
        UUID owner = user();
        jdbc.update("""
                INSERT INTO auth_mfa_factors
                    (user_id, encrypted_seed, key_id, activated_at, last_accepted_step)
                VALUES (?, ?, ?, CURRENT_TIMESTAMP, 0)
                """, owner, new byte[49], "fixture");
        mutate("/api/v1/auth/login", null, Map.of("email", email(owner), "password", PASSWORD))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("MFA_UNAVAILABLE"))
                .andExpect(jsonPath("$.challenge").doesNotExist())
                .andExpect(jsonPath("$.accessToken").doesNotExist())
                .andExpect(jsonPath("$.refreshToken").doesNotExist());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ?",
                Integer.class, owner)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_mfa_challenges WHERE user_id = ?",
                Integer.class, owner)).isZero();
    }

    @Test
    void inactiveAndLegacyCallerChecksPrecedeEnrollmentChecks() throws Exception {
        UUID owner = user();
        String foreignAccess = login(user()).path("accessToken").asText();
        UUID foreignFamily = UUID.fromString(json.readTree(Base64.getUrlDecoder().decode(foreignAccess.split("[.]")[1]))
                .path("sid").asText());
        mutate(ENROLLMENT, jwt.generateAccessToken(owner, email(owner), 0, foreignFamily), Map.of("password", PASSWORD))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INACTIVE"));
        mutate(ENROLLMENT, jwt.generateAccessToken(owner, email(owner), 0), Map.of("password", PASSWORD))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SESSION_REFRESH_REQUIRED"));
    }
}
