package io.devflow.auth.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import io.devflow.auth.internal.security.SessionRevocationService;
import io.devflow.auth.internal.security.StompSessionCloser;
import java.sql.Timestamp;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.util.UriComponentsBuilder;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:mfa-enrollment;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
        "management.endpoint.health.probes.enabled=true",
        "devflow.auth.mfa.active-key=fixture",
        "devflow.auth.mfa.keys=fixture=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@AutoConfigureMockMvc
@Import({MfaApiSupport.H2Schema.class, MfaApiSupport.ClockConfig.class})
class MfaEnrollmentApiIntegrationTest extends MfaApiSupport {

    @Autowired MfaTestClock clock;
    @MockitoSpyBean PasswordEncoder encoder;
    @MockitoSpyBean SessionRevocationService revocations;
    @MockitoSpyBean StompSessionCloser sockets;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void activationDeliversCommittedCodesAfterEitherCleanupFails(boolean evictionFails) throws Exception {
        UUID owner = user();
        String access = login(owner).path("accessToken").asText();
        JsonNode setup = setup(access);
        if (evictionFails) {
            doThrow(new IllegalStateException("private eviction detail")).when(revocations).evict(owner);
        } else {
            doThrow(new IllegalStateException("private socket detail")).when(sockets).closeSessions(owner, "MFA activation");
        }

        assertCodes(body(confirm(access, setup, MfaTestCodes.at(setup.path("manualKey").asText(), clock.instant()))
                .andExpect(status().isOk())));
        verify(revocations).evict(owner);
        verify(sockets).closeSessions(owner, "MFA activation");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_mfa_factors WHERE user_id = ?",
                Integer.class, owner)).isEqualTo(1);
    }

    @Test
    void readyKeyringKeepsAuthAndApplicationReadinessUp() throws Exception {
        mvc.perform(get("/api/v1/auth/health")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
    }

    @Test
    void passwordCheckRunsOutsideTheTransactionAndRejectsChangedHash() throws Exception {
        UUID owner = user();
        String access = login(owner).path("accessToken").asText();
        String replacement = encoder.encode("ReplacementSyntheticPassword2!");
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            boolean matched = (boolean) call.callRealMethod();
            jdbc.update("UPDATE users SET password_hash = ? WHERE id = ?", replacement, owner);
            return matched;
        }).when(encoder).matches(eq(PASSWORD), anyString());

        mutate(ENROLLMENT, access, Map.of("password", PASSWORD)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_mfa_enrollments WHERE user_id = ?",
                Integer.class, owner)).isZero();
    }

    @Test
    void badPasswordAndMissingGithubProofCreateNoPendingSetup() throws Exception {
        UUID owner = user();
        String access = login(owner).path("accessToken").asText();
        mutate(ENROLLMENT, access, Map.of("password", "incorrect"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        mutate(ENROLLMENT, access, Map.of())
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("OAUTH_STATE_INVALID"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_mfa_enrollments WHERE user_id = ?",
                Integer.class, owner)).isZero();
    }

    @Test
    void passwordProofUsesTheSameUtf8ByteLimitAsPasswordLogin() throws Exception {
        String access = login(user()).path("accessToken").asText();
        mutate(ENROLLMENT, access, Map.of("password", "é".repeat(37)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.password").exists());
    }

    @Test
    void restartRequiresNewSeedAndRejectsReplacedForeignAndExpiredSetup() throws Exception {
        UUID owner = user();
        String access = login(owner).path("accessToken").asText();
        String secondFamily = login(owner).path("accessToken").asText();
        JsonNode first = setup(access);
        JsonNode second = setup(access);
        assertThat(first.path("manualKey").asText()).matches("[A-Z2-7]{32}")
                .isNotEqualTo(second.path("manualKey").asText());
        String code = MfaTestCodes.at(second.path("manualKey").asText(), clock.instant());
        confirm(access, first, code).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MFA_ENROLLMENT_INVALID"));
        confirm(secondFamily, second, code).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MFA_ENROLLMENT_INVALID"));
        clock.advanceSeconds(601);
        confirm(access, second, code).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MFA_ENROLLMENT_INVALID"));
    }

    @Test
    void confirmationAndReplacementDisplayTenCodesOnceAndConsumeTheAcceptedTimeStep() throws Exception {
        UUID owner = user();
        JsonNode firstSession = login(owner);
        JsonNode otherSession = login(owner);
        String access = firstSession.path("accessToken").asText();
        JsonNode setup = setup(access);
        String seed = setup.path("manualKey").asText();
        var uri = UriComponentsBuilder.fromUriString(setup.path("provisioningUri").asText()).build();
        assertThat(uri.getScheme()).isEqualTo("otpauth");
        assertThat(uri.getHost()).isEqualTo("totp");
        assertThat(uri.getQueryParams().getFirst("period")).isEqualTo("30");
        assertThat(uri.getQueryParams().getFirst("digits")).isEqualTo("6");
        assertThat(MfaTestCodes.decode(uri.getQueryParams().getFirst("secret")))
                .hasSize(20).isEqualTo(MfaTestCodes.decode(seed));
        String code = MfaTestCodes.at(seed, clock.instant());
        String wrongCode = code.equals("000000") ? "000001" : "000000";
        confirm(access, setup, wrongCode).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_MFA_CODE"));
        JsonNode initial = body(confirm(access, setup, code).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store")));
        assertCodes(initial);
        confirm(access, setup, code).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.recoveryCodes").doesNotExist());
        for (JsonNode session : new JsonNode[] {firstSession, otherSession}) {
            mutate("/api/v1/auth/refresh", null, Map.of("refreshToken", session.path("refreshToken").asText()))
                    .andExpect(status().isUnauthorized());
        }

        String currentAccess = fixtureAccess(owner, 1, clock.instant());
        mvc.perform(get(MFA).header(HttpHeaders.AUTHORIZATION, bearer(currentAccess)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.unusedRecoveryCodes").value(10)).andExpect(jsonPath("$.manualKey").doesNotExist())
                .andExpect(jsonPath("$.recoveryCodes").doesNotExist());
        mutate(ENROLLMENT, currentAccess, Map.of("password", PASSWORD)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MFA_ALREADY_ENABLED"));
        mutate(MFA + "/recovery-codes/replace", currentAccess, Map.of("code", code))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_MFA_CODE"));
        mutate(MFA + "/recovery-codes/replace", currentAccess,
                Map.of("code", initial.at("/recoveryCodes/0").asText()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.recoveryCodes").doesNotExist());
        clock.advanceSeconds(30);
        String next = MfaTestCodes.at(seed, clock.instant());
        JsonNode replacement = body(mutate(MFA + "/recovery-codes/replace", currentAccess, Map.of("code", next))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store")));
        assertCodes(replacement);
        assertThat(replacement).isNotEqualTo(initial);
        mutate(MFA + "/recovery-codes/replace", currentAccess, Map.of("code", next))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_MFA_CODE"));
        var stored = jdbc.queryForList("SELECT code_hash FROM auth_mfa_recovery_codes WHERE user_id = ?",
                String.class, owner);
        assertThat(stored).hasSize(10).allMatch(hash -> hash.matches("[a-f0-9]{64}"));
        assertThat(stored).doesNotContain(MfaTestCodes.hash(initial.at("/recoveryCodes/0").asText()));
        assertThat(stored).contains(MfaTestCodes.hash(replacement.at("/recoveryCodes/0").asText()));
        assertThat(jdbc.queryForObject("SELECT encrypted_seed FROM auth_mfa_factors WHERE user_id = ?",
                byte[].class, owner)).hasSize(49).isNotEqualTo(MfaTestCodes.decode(seed));
    }

    @Test
    void exhaustingRecoveryCodesAndResettingThePasswordDoesNotDisableTheExistingFactor() throws Exception {
        UUID owner = user();
        String access = login(owner).path("accessToken").asText();
        JsonNode setup = setup(access);
        String code = MfaTestCodes.at(setup.path("manualKey").asText(), clock.instant());
        confirm(access, setup, code).andExpect(status().isOk());
        jdbc.update("UPDATE auth_mfa_recovery_codes SET used_at = issued_at WHERE user_id = ?", owner);
        String reset = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO verification_tokens (id, user_id, token_hash, type, expires_at, created_at, updated_at)
                VALUES (?, ?, ?, 'PASSWORD_RESET', ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), owner, MfaTestCodes.hash(reset), Timestamp.from(clock.instant().plusSeconds(60)));
        String newPassword = "NewSyntheticPassword1!";
        mutate("/api/v1/auth/reset-password", null, Map.of("token", reset, "newPassword", newPassword))
                .andExpect(status().isOk());
        String current = fixtureAccess(owner, 2, clock.instant());
        mvc.perform(get(MFA).header(HttpHeaders.AUTHORIZATION, bearer(current)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.unusedRecoveryCodes").value(0));
        mutate(ENROLLMENT, current, Map.of("password", newPassword)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MFA_ALREADY_ENABLED"));
        mutate(MFA + "/recovery-codes/replace", current, Map.of("code", code)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_MFA_CODE"));
    }

    @Test
    void repeatedPasswordProofFailuresReachTheEnrollmentRateLimit() throws Exception {
        UUID owner = user();
        String access = login(owner).path("accessToken").asText();
        for (int attempt = 0; attempt < 10; attempt++) {
            mutate(ENROLLMENT, access, Map.of("password", "incorrect"))
                    .andExpect(status().isUnauthorized());
        }
        mutate(ENROLLMENT, access, Map.of("password", PASSWORD)).andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));
    }

    private JsonNode setup(String access) throws Exception {
        return body(mutate(ENROLLMENT, access, Map.of("password", PASSWORD)).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store")));
    }

    private ResultActions confirm(String access, JsonNode setup, String code)
            throws Exception {
        return mutate(ENROLLMENT + "/confirm", access, Map.of("enrollmentId", setup.path("enrollmentId").asText(),
                "code", code));
    }

    private void assertCodes(JsonNode response) {
        assertThat(StreamSupport.stream(response.path("recoveryCodes").spliterator(), false)
                .map(JsonNode::asText).toList()).hasSize(10).doesNotHaveDuplicates();
    }
}
