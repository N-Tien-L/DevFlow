package io.devflow.auth.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import io.devflow.auth.internal.antiabuse.TurnstileService;
import io.devflow.auth.internal.exception.BotChallengeFailedException;
import io.devflow.auth.internal.exception.BotProtectionUnavailableException;
import io.devflow.auth.internal.oauth.OAuthFailure;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:mfa-sign-in;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
        "devflow.auth.mfa.active-key=fixture",
        "devflow.auth.mfa.keys=fixture=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "devflow.oauth.github.enabled=true",
        "devflow.oauth.github.client-id=test-client",
        "devflow.oauth.github.client-secret=test-secret",
        "devflow.oauth.github.authorize-url=https://github.test/login/oauth/authorize"
})
@AutoConfigureMockMvc
@Import({MfaApiSupport.H2Schema.class, MfaApiSupport.ClockConfig.class})
@ExtendWith(OutputCaptureExtension.class)
class MfaSignInApiIntegrationTest extends MfaSignInTestSupport {

    @MockitoBean TurnstileService turnstile;

    @Test
    void turnstileRejectionAndOutageIssueNeitherMfaChallengeNorSession() throws Exception {
        UUID owner = user();
        enroll(owner);
        doThrow(new BotChallengeFailedException(), new BotProtectionUnavailableException())
                .when(turnstile).verify(isNull(), anyString());

        primary(owner, PASSWORD).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BOT_CHALLENGE_FAILED"))
                .andExpect(jsonPath("$.challenge").doesNotExist())
                .andExpect(jsonPath("$.accessToken").doesNotExist());
        primary(owner, PASSWORD).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("BOT_PROTECTION_UNAVAILABLE"))
                .andExpect(jsonPath("$.challenge").doesNotExist())
                .andExpect(jsonPath("$.refreshToken").doesNotExist());
        assertThat(activeRows(owner)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_mfa_challenges WHERE user_id = ?",
                Integer.class, owner)).isZero();
    }

    @Test
    void passwordLoginRequiresMfaBeforeAFamilyExists(CapturedOutput output) throws Exception {
        UUID owner = user();
        Enrolled enrolled = enroll(owner);
        var issued = primary(owner, PASSWORD);
        String proof = challengeId(issued);
        assertThat(activeRows(owner)).isZero();
        Instant expiresAt = Instant.parse(body(issued).path("expiresAt").asText());
        assertThat(expiresAt).isBetween(clock.instant().plusSeconds(299), clock.instant().plusSeconds(300));

        String code = MfaTestCodes.at(enrolled.seed(), clock.instant());
        verifyFactor(proof, "RECOVERY_CODE", code).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_MFA_CODE"));
        var verified = verifyFactor(proof, "TOTP", code).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.accessToken").isString()).andExpect(jsonPath("$.refreshToken").isString());
        JsonNode tokens = body(verified);
        verifyFactor(proof, "TOTP", code).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("MFA_CHALLENGE_INVALID"));
        assertThat(activeRows(owner)).isEqualTo(1);
        assertThat(attempts(owner)).isEqualTo(2);
        assertThat(output).contains("MFA sign-in outcome=challenge_issued", "MFA sign-in outcome=invalid_factor",
                "MFA sign-in outcome=verified correlationId="
                        + verified.andReturn().getResponse().getHeader("X-Correlation-ID"))
                .doesNotContain(proof, enrolled.seed(), enrolled.recovery(0), tokens.path("accessToken").asText(),
                        tokens.path("refreshToken").asText(), PASSWORD);
        assertThat(output.getAll().lines().filter(line -> line.contains("MFA sign-in outcome="))
                .map(line -> line.substring(line.indexOf("MFA sign-in outcome="))))
                .noneMatch(message -> message.contains(code));
    }

    @Test
    void bothPrimaryMethodsShareTheRollingAccountBudgetAndEachChallengeHasItsOwnLimit() throws Exception {
        UUID owner = user();
        Enrolled enrolled = enroll(owner);
        linkGitHub(owner);
        String passwordChallenge = challenge(owner);
        String gitHubChallenge = challengeId(exchange(handoff()));
        for (int attempt = 0; attempt < 5; attempt++) {
            verifyFactor(passwordChallenge, "TOTP", "invalid").andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("INVALID_MFA_CODE"));
            verifyFactor(gitHubChallenge, "RECOVERY_CODE", "invalid").andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("INVALID_MFA_CODE"));
        }
        verifyFactor(passwordChallenge, "RECOVERY_CODE", enrolled.recovery(0)).andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
        verifyFactor(challenge(owner), "RECOVERY_CODE", enrolled.recovery(0)).andExpect(status().isTooManyRequests())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "900"))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));
        assertThat(attempts(owner)).isEqualTo(10);
        assertThat(activeRows(owner)).isZero();

        clock.advanceSeconds(899);
        String after = challenge(owner);
        verifyFactor(after, "RECOVERY_CODE", enrolled.recovery(0)).andExpect(status().isTooManyRequests())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "1"));
        clock.advanceSeconds(1);
        verifyFactor(after, "RECOVERY_CODE", enrolled.recovery(0)).andExpect(status().isOk());
        assertThat(attempts(owner)).isEqualTo(11);
    }

    @Test
    void malformedExpiredAndUnboundProofsNeverConsumeFactorsOrCreateSessions() throws Exception {
        UUID owner = user();
        Enrolled enrolled = enroll(owner);
        String proof = challenge(owner);
        mutate(VERIFY, null, Map.of("challenge", proof, "code", enrolled.recovery(0)))
                .andExpect(status().isBadRequest());
        verifyFactor("signed-looking.invalid.proof", "RECOVERY_CODE", enrolled.recovery(0))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("MFA_CHALLENGE_INVALID"));
        clock.advanceSeconds(300);
        verifyFactor(proof, "RECOVERY_CODE", enrolled.recovery(0)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("MFA_CHALLENGE_INVALID"));
        assertThat(attempts(owner)).isZero();
        assertThat(activeRows(owner)).isZero();
        verifyFactor(challenge(owner), "RECOVERY_CODE", enrolled.recovery(0)).andExpect(status().isOk());
    }

    @Test
    void passwordResetInvalidatesTheOldChallengeAndBothMethodsStillRequireMfa() throws Exception {
        UUID owner = user();
        Enrolled enrolled = enroll(owner);
        linkGitHub(owner);
        Handoff preReset = handoff();
        String preResetChallenge = challenge(owner);
        resetPassword(resetProof(owner)).andExpect(status().isOk());
        primary(owner, PASSWORD).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        primary(UUID.randomUUID(), PASSWORD).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        verifyFactor(preResetChallenge, "RECOVERY_CODE", enrolled.recovery(0)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("MFA_CHALLENGE_INVALID"));
        exchange(preReset).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("OAUTH_HANDOFF_INVALID"));
        assertThat(challengeId(primary(owner, NEW_PASSWORD))).hasSize(43);
        Handoff current = handoff();
        exchange(new Handoff(current.code(), null)).andExpect(status().isBadRequest());
        String proof = challengeId(exchange(current).andExpect(header().string(HttpHeaders.SET_COOKIE,
                org.hamcrest.Matchers.containsString("Max-Age=0"))));
        exchange(current).andExpect(status().isBadRequest());
        assertThat(activeRows(owner)).isZero();
        verifyFactor(proof, "RECOVERY_CODE", enrolled.recovery(0)).andExpect(status().isOk());
    }

    @Test
    void githubProviderFailureIssuesNeitherHandoffNorChallenge() throws Exception {
        when(github.authenticate(anyString(), anyString(), anyString())).thenThrow(
                new OAuthFailure(OAuthFailure.PROVIDER_UNAVAILABLE, "provider_unavailable"));
        mvc.perform(githubCallback()).andExpect(status().isFound())
                .andExpect(header().string(HttpHeaders.LOCATION,
                        org.hamcrest.Matchers.containsString("error=OAUTH_PROVIDER_UNAVAILABLE")));
    }
}
