package io.devflow.auth.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.auth.internal.mfa.MfaRecoveryCodes;
import io.devflow.auth.internal.repository.UserRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {
        "spring.flyway.enabled=true",
        "spring.datasource.hikari.data-source-properties.logServerErrorDetail=false",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "spring.ai.model.image=none",
        "spring.ai.model.moderation=none",
        "spring.ai.model.audio.speech=none",
        "spring.ai.model.audio.transcription=none",
        "devflow.registration.mx-check-enabled=false",
        "devflow.turnstile.enabled=false",
        "devflow.auth.mfa.active-key=fixture",
        "devflow.auth.mfa.keys=fixture=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@AutoConfigureMockMvc
@Import(MfaApiSupport.ClockConfig.class)
@ExtendWith(OutputCaptureExtension.class)
class MfaPostgresIntegrationTest extends MfaApiSupport {

    private static final Database POSTGRES = newDevflowDatabase();
    private static final String REPLACE = MFA + "/recovery-codes/replace";

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    @Autowired MfaTestClock clock;
    @Autowired MfaRecoveryCodes recoveryCodes;
    @Autowired TransactionTemplate transaction;
    @Autowired UserRepository users;
    @Autowired MeterRegistry meters;

    @Test
    void concurrentConfirmationReturnsOneBatchAndInvalidatesAllEarlierFamilies() throws Exception {
        UUID owner = user();
        JsonNode session = login(owner);
        JsonNode other = login(owner);
        String access = session.path("accessToken").asText();
        JsonNode setup = setup(access);
        String code = currentCode(setup);
        var responses = race(() -> confirm(access, setup, code).andReturn().getResponse());

        assertThat(responses.stream().map(MockHttpServletResponse::getStatus)).containsExactlyInAnyOrder(200, 401);
        for (var response : responses) {
            assertThat(json.readTree(response.getContentAsString()).path("recoveryCodes").size())
                    .isEqualTo(response.getStatus() == 200 ? 10 : 0);
        }
        assertThat(count("auth_mfa_factors", owner)).isEqualTo(1);
        assertThat(count("auth_mfa_enrollments", owner)).isZero();
        assertThat(count("auth_mfa_recovery_codes", owner)).isEqualTo(10);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ? AND revoked_at IS NULL",
                Integer.class, owner)).isZero();
        mutate("/api/v1/auth/refresh", null, Map.of("refreshToken", other.path("refreshToken").asText()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void replacementAndSpendingEachHaveOneWinner() throws Exception {
        UUID owner = user();
        String access = login(owner).path("accessToken").asText();
        JsonNode setup = setup(access);
        JsonNode first = body(confirm(access, setup, currentCode(setup)).andExpect(status().isOk()));
        String caller = fixtureAccess(owner, 1, clock.instant());
        clock.advanceSeconds(60);
        String newCode = currentCode(setup);
        var attempts = race(() -> mutate(REPLACE, caller, Map.of("code", newCode)).andReturn().getResponse());
        assertThat(attempts.stream().map(MockHttpServletResponse::getStatus)).containsExactlyInAnyOrder(200, 401);
        for (var attempt : attempts) {
            assertThat(json.readTree(attempt.getContentAsString()).path("recoveryCodes").size())
                    .isEqualTo(attempt.getStatus() == 200 ? 10 : 0);
        }
        String oldRecovery = first.at("/recoveryCodes/0").asText();
        assertThat(spend(owner, oldRecovery)).isFalse();
        var replacement = attempts.stream().filter(response -> response.getStatus() == 200).findFirst().orElseThrow();
        String code = json.readTree(replacement.getContentAsString()).at("/recoveryCodes/0").asText();
        assertThat(spend(user(), code)).isFalse();
        assertThat(race(() -> spend(owner, code))).containsExactlyInAnyOrder(true, false);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_mfa_recovery_codes WHERE user_id = ? AND used_at IS NULL",
                Integer.class, owner)).isEqualTo(9);
    }

    @Test
    void recoverySpendRollsBackIfTheActiveSeedFailsPurposeAuthentication() throws Exception {
        UUID owner = user();
        String access = login(owner).path("accessToken").asText();
        JsonNode setup = setup(access);
        byte[] pendingCiphertext = jdbc.queryForObject("SELECT encrypted_seed FROM auth_mfa_enrollments WHERE user_id = ?",
                byte[].class, owner);
        String recovery = body(confirm(access, setup, currentCode(setup)).andExpect(status().isOk()))
                .at("/recoveryCodes/0").asText();
        jdbc.update("UPDATE auth_mfa_factors SET encrypted_seed = ? WHERE user_id = ?", pendingCiphertext, owner);

        assertThatThrownBy(() -> spend(owner, recovery))
                .isInstanceOfSatisfying(AuthProblemException.class,
                        failure -> assertThat(failure.getCode()).isEqualTo("MFA_UNAVAILABLE"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_mfa_recovery_codes WHERE user_id = ? AND used_at IS NULL",
                Integer.class, owner)).isEqualTo(10);
    }

    @Test
    void integrityFailureAtEnrollmentCommitReturnsGeneric500WithoutSuccessAudit(CapturedOutput output)
            throws Exception {
        UUID owner = user();
        String access = login(owner).path("accessToken").asText();
        Counter started = settingsCounter("enrollment_started");
        double startsBefore = started.count();
        jdbc.execute("""
                CREATE FUNCTION test_reject_mfa_enrollment() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'synthetic private integrity detail' USING ERRCODE = '23514';
                END;
                $$
                """);
        try {
            jdbc.execute("""
                    CREATE CONSTRAINT TRIGGER test_reject_mfa_enrollment
                    AFTER INSERT ON auth_mfa_enrollments DEFERRABLE INITIALLY DEFERRED
                    FOR EACH ROW EXECUTE FUNCTION test_reject_mfa_enrollment()
                    """);
            mutate(ENROLLMENT, access, Map.of("password", PASSWORD))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                    .andExpect(header().doesNotExist(HttpHeaders.RETRY_AFTER))
                    .andExpect(jsonPath("$.manualKey").doesNotExist());
            assertThat(count("auth_mfa_enrollments", owner)).isZero();
            assertThat(started.count()).isEqualTo(startsBefore);
            assertThat(output).doesNotContain("MFA settings changed operation=enrollment_started",
                    "synthetic private integrity detail", PASSWORD, access);
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS test_reject_mfa_enrollment ON auth_mfa_enrollments");
            jdbc.execute("DROP FUNCTION test_reject_mfa_enrollment()");
        }
    }

    @Test
    void failedCommitPreservesPendingEnrollmentAndReplacementCodes(CapturedOutput output) throws Exception {
        UUID owner = user();
        String access = login(owner).path("accessToken").asText();
        Counter starts = settingsCounter("enrollment_started");
        Counter activations = settingsCounter("activated");
        Counter replacements = settingsCounter("codes_replaced");
        double startsBefore = starts.count();
        double activationsBefore = activations.count();
        double replacementsBefore = replacements.count();
        var started = mutate(ENROLLMENT, access, Map.of("password", PASSWORD)).andExpect(status().isOk())
                .andReturn().getResponse();
        JsonNode setup = json.readTree(started.getContentAsString());
        assertThat(starts.count() - startsBefore).isEqualTo(1);
        assertThat(output).contains("MFA settings changed operation=enrollment_started actorId=" + owner
                + " correlationId=" + started.getHeader("X-Correlation-ID"));
        String code = currentCode(setup);
        jdbc.execute("""
                CREATE FUNCTION test_reject_mfa_codes() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'synthetic private persistence detail' USING ERRCODE = '40001';
                END;
                $$
                """);
        try {
            enableWriteFailure();
            assertBusy(confirm(access, setup, code));
            assertThat(activations.count()).isEqualTo(activationsBefore);
            assertThat(output).doesNotContain("MFA settings changed operation=activated");
            assertThat(count("auth_mfa_enrollments", owner)).isEqualTo(1);
            assertThat(count("auth_mfa_factors", owner)).isZero();
            assertThat(count("auth_mfa_recovery_codes", owner)).isZero();
            assertThat(jdbc.queryForObject("SELECT token_version FROM users WHERE id = ?", Integer.class, owner))
                    .isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ? AND revoked_at IS NULL",
                    Integer.class, owner)).isEqualTo(1);

            disableWriteFailure();
            var confirmed = confirm(access, setup, code).andExpect(status().isOk()).andReturn().getResponse();
            assertThat(activations.count() - activationsBefore).isEqualTo(1);
            assertThat(output).contains("MFA settings changed operation=activated actorId=" + owner
                    + " correlationId=" + confirmed.getHeader("X-Correlation-ID"));
            JsonNode first = json.readTree(confirmed.getContentAsString());
            String replacementCaller = fixtureAccess(owner, 1, clock.instant());
            clock.advanceSeconds(60);
            String replacementCode = currentCode(setup);
            enableWriteFailure();
            assertBusy(mutate(REPLACE, replacementCaller, Map.of("code", replacementCode)));
            assertThat(replacements.count()).isEqualTo(replacementsBefore);
            assertThat(output).doesNotContain("MFA settings changed operation=codes_replaced");
            assertThat(count("auth_mfa_recovery_codes", owner)).isEqualTo(10);
            assertThat(spend(owner, first.at("/recoveryCodes/0").asText())).isTrue();
            disableWriteFailure();
            var replaced = mutate(REPLACE, replacementCaller, Map.of("code", replacementCode))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.recoveryCodes.length()").value(10))
                    .andReturn().getResponse();
            assertThat(replacements.count() - replacementsBefore).isEqualTo(1);
            assertThat(output).contains("MFA settings changed operation=codes_replaced actorId=" + owner
                    + " correlationId=" + replaced.getHeader("X-Correlation-ID"));
            assertThat(output).doesNotContain("synthetic private persistence detail", setup.path("manualKey").asText(),
                    first.at("/recoveryCodes/0").asText(), access, replacementCaller);
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS test_reject_mfa_codes ON auth_mfa_recovery_codes");
            jdbc.execute("DROP FUNCTION test_reject_mfa_codes()");
        }
    }

    @Test
    void signedCallerFromRevokedFamilyCannotConfirmOrReplace() throws Exception {
        UUID owner = user();
        String access = login(owner).path("accessToken").asText();
        JsonNode setup = setup(access);
        jdbc.update("UPDATE refresh_tokens SET revoked_at = CURRENT_TIMESTAMP WHERE user_id = ?", owner);

        confirm(access, setup, currentCode(setup)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INACTIVE"));
        mutate(REPLACE, access, Map.of("code", "000000")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INACTIVE"));
        assertThat(count("auth_mfa_enrollments", owner)).isEqualTo(1);
        assertThat(count("auth_mfa_factors", owner)).isZero();
    }

    private Counter settingsCounter(String operation) {
        return meters.counter("devflow.auth.mfa.settings", "operation", operation);
    }

    private JsonNode setup(String access) throws Exception {
        return body(mutate(ENROLLMENT, access, Map.of("password", PASSWORD)).andExpect(status().isOk()));
    }

    private ResultActions confirm(String access, JsonNode setup, String code) throws Exception {
        return mutate(ENROLLMENT + "/confirm", access,
                Map.of("enrollmentId", setup.path("enrollmentId").asText(), "code", code));
    }

    private String currentCode(JsonNode setup) throws Exception {
        return MfaTestCodes.at(setup.path("manualKey").asText(), clock.instant());
    }

    private int count(String table, UUID owner) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE user_id = ?", Integer.class, owner);
    }

    private boolean spend(UUID owner, String code) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            users.findByIdForUpdate(owner).orElseThrow();
            return recoveryCodes.spend(owner, code, clock.instant());
        }));
    }

    private void enableWriteFailure() {
        jdbc.execute("""
                CREATE CONSTRAINT TRIGGER test_reject_mfa_codes
                AFTER INSERT ON auth_mfa_recovery_codes DEFERRABLE INITIALLY DEFERRED
                FOR EACH ROW EXECUTE FUNCTION test_reject_mfa_codes()
                """);
    }

    private void disableWriteFailure() {
        jdbc.execute("DROP TRIGGER test_reject_mfa_codes ON auth_mfa_recovery_codes");
    }

    private void assertBusy(ResultActions result) throws Exception {
        result.andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("DATABASE_BUSY"))
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER)).andExpect(jsonPath("$.recoveryCodes").doesNotExist());
    }

    private <T> List<T> race(Callable<T> action) throws Exception {
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<T> synchronizedAction = () -> {
                ready.countDown();
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                return action.call();
            };
            var first = executor.submit(synchronizedAction);
            var second = executor.submit(synchronizedAction);
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            return List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
        }
    }
}
