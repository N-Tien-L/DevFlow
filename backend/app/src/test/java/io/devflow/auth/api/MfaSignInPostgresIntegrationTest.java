package io.devflow.auth.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import io.devflow.auth.api.MfaVerifyRequest;
import io.devflow.auth.internal.exception.RateLimitExceededException;
import io.devflow.auth.internal.mfa.MfaChallenges;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.SQLTransientConnectionException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(properties = {
        "spring.flyway.enabled=true",
        "management.endpoint.health.probes.enabled=true",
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
        "devflow.auth.mfa.keys=fixture=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "devflow.oauth.github.enabled=true",
        "devflow.oauth.github.client-id=test-client",
        "devflow.oauth.github.client-secret=test-secret",
        "devflow.oauth.github.authorize-url=https://github.test/login/oauth/authorize"
})
@AutoConfigureMockMvc
@Import(MfaApiSupport.ClockConfig.class)
@ExtendWith(OutputCaptureExtension.class)
class MfaSignInPostgresIntegrationTest extends MfaSignInTestSupport {

    private static final Database POSTGRES = newDevflowDatabase();

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    @Autowired MeterRegistry meters;
    @Autowired ApplicationContext context;
    @MockitoSpyBean(name = "transactionManager") PlatformTransactionManager manager;

    @ParameterizedTest
    @CsvSource({"TOTP,true", "TOTP,false", "RECOVERY_CODE,false"})
    void concurrentRequestsCannotReplayAChallengeOrFactor(String factor, boolean sameChallenge) throws Exception {
        UUID owner = user();
        Enrolled enrolled = enroll(owner);
        String first = challenge(owner);
        String second = sameChallenge ? first : challenge(owner);
        String code = factor.equals("TOTP") ? MfaTestCodes.at(enrolled.seed(), clock.instant()) : enrolled.recovery(0);

        List<MvcResult> results = inLockOrder(owner,
                () -> verifyFactor(first, factor, code).andReturn(),
                () -> verifyFactor(second, factor, code).andReturn());
        assertThat(results.get(0).getResponse().getStatus()).isEqualTo(200);
        assertThat(results.get(1).getResponse().getStatus()).isEqualTo(401);
        assertThat(response(results.get(1)).path("code").asText())
                .isEqualTo(sameChallenge ? "MFA_CHALLENGE_INVALID" : "INVALID_MFA_CODE");
        assertThat(activeRows(owner)).isEqualTo(1);
        assertThat(attempts(owner)).isEqualTo(sameChallenge ? 1 : 2);
    }

    @Test
    void concurrentVerificationClaimsTheFifthChallengeSlotOnlyOnce() throws Exception {
        UUID owner = user();
        enroll(owner);
        String proof = challenge(owner);
        for (int i = 0; i < 4; i++) {
            verifyFactor(proof, "TOTP", "invalid").andExpect(status().isUnauthorized());
        }
        List<MvcResult> results = inLockOrder(owner,
                () -> verifyFactor(proof, "TOTP", "invalid").andReturn(),
                () -> verifyFactor(proof, "RECOVERY_CODE", "invalid").andReturn());
        assertThat(results.get(0).getResponse().getStatus()).isEqualTo(401);
        assertThat(results.get(1).getResponse().getStatus()).isEqualTo(429);
        assertThat(results.get(1).getResponse().getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("300");
        assertThat(attempts(owner)).isEqualTo(5);
        assertThat(activeRows(owner)).isZero();
    }

    @Test
    void passwordAndGithubRequestsOnIndependentConnectionsShareTheLastAccountSlot() throws Exception {
        UUID owner = user();
        Enrolled enrolled = enroll(owner);
        linkGitHub(owner);
        String password = challenge(owner);
        String github = challengeId(exchange(handoff()));
        for (int i = 0; i < 4; i++) {
            verifyFactor(password, "TOTP", "invalid").andExpect(status().isUnauthorized());
            verifyFactor(github, "TOTP", "invalid").andExpect(status().isUnauthorized());
        }
        verifyFactor(challenge(owner), "TOTP", "invalid").andExpect(status().isUnauthorized());
        String totp = MfaTestCodes.at(enrolled.seed(), clock.instant());
        var otherInstance = context.getAutowireCapableBeanFactory().createBean(MfaChallenges.class);
        assertThat(otherInstance).isNotSameAs(context.getBean(MfaChallenges.class));
        var otherRequest = new MfaVerifyRequest(password, MfaVerifyRequest.Factor.RECOVERY_CODE, enrolled.recovery(0));
        List<Integer> statuses = inLockOrder(owner,
                () -> verifyFactor(github, "TOTP", totp).andReturn().getResponse().getStatus(),
                () -> {
                    try {
                        transaction.executeWithoutResult(ignored -> {
                            var locked = users.findByIdForUpdate(owner).orElseThrow();
                            otherInstance.verify(owner, locked.getTokenVersion(), otherRequest, clock.instant());
                        });
                        return 200;
                    } catch (RateLimitExceededException limited) {
                        assertThat(limited.getRetryAfterSeconds()).isEqualTo(900);
                        return 429;
                    }
                });
        assertThat(statuses).containsExactly(200, 429);
        assertThat(attempts(owner)).isEqualTo(10);
        assertThat(activeRows(owner)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM auth_mfa_recovery_codes WHERE user_id = ? AND used_at IS NOT NULL
                """, Integer.class, owner)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"TOTP", "RECOVERY_CODE"})
    void failedSessionCommitRollsBackTheFactorChallengeAndReservation(String factor, CapturedOutput output) throws Exception {
        UUID owner = user();
        Enrolled enrolled = enroll(owner);
        String proof = challenge(owner);
        String value = factor.equals("TOTP") ? MfaTestCodes.at(enrolled.seed(), clock.instant()) : enrolled.recovery(0);
        jdbc.execute("""
                CREATE FUNCTION test_reject_mfa_sign_in() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'private fixture failure during issuance' USING ERRCODE = '40001';
                END;
                $$
                """);
        jdbc.execute("""
                CREATE CONSTRAINT TRIGGER test_reject_mfa_sign_in
                AFTER INSERT ON refresh_tokens DEFERRABLE INITIALLY DEFERRED
                FOR EACH ROW EXECUTE FUNCTION test_reject_mfa_sign_in()
                """);
        double failedBefore = metric("persistence_failed");
        double verifiedBefore = metric("verified");
        try {
            verifyFactor(proof, factor, value).andExpect(status().isServiceUnavailable())
                    .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                    .andExpect(jsonPath("$.code").value("DATABASE_BUSY"))
                    .andExpect(jsonPath("$.refreshToken").doesNotExist());
            assertThat(attempts(owner)).isZero();
            assertThat(activeRows(owner)).isZero();
            assertThat(metric("persistence_failed") - failedBefore).isEqualTo(1);
            assertThat(metric("verified")).isEqualTo(verifiedBefore);
        } finally {
            jdbc.execute("DROP TRIGGER test_reject_mfa_sign_in ON refresh_tokens");
            jdbc.execute("DROP FUNCTION test_reject_mfa_sign_in()");
        }
        verifyFactor(proof, factor, value).andExpect(status().isOk());
        assertThat(metric("verified") - verifiedBefore).isEqualTo(1);
        assertThat(activeRows(owner)).isEqualTo(1);
        assertThat(attempts(owner)).isEqualTo(1);
        assertThat(output).doesNotContain("private fixture failure during issuance", proof, enrolled.seed(),
                enrolled.recovery(0));
    }


    @ParameterizedTest
    @ValueSource(strings = {"08007", "08006"})
    void lostCommitAcknowledgmentHasNoRetryHintAndRequiresNewPrimaryProof(String sqlState) throws Exception {
        UUID owner = user();
        Enrolled enrolled = enroll(owner);
        String proof = challenge(owner);
        Thread request = Thread.currentThread();
        var armed = new AtomicBoolean(true);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            if (Thread.currentThread() == request && armed.get() && activeRows(owner) == 1) {
                armed.set(false);
                throw new TransactionSystemException("synthetic lost commit acknowledgment",
                        new SQLTransientConnectionException("private connection detail", sqlState));
            }
            return null;
        }).when(manager).commit(any());

        verifyFactor(proof, "RECOVERY_CODE", enrolled.recovery(0)).andExpect(status().isInternalServerError())
                .andExpect(header().doesNotExist(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.retryAfterSeconds").doesNotExist())
                .andExpect(jsonPath("$.refreshToken").doesNotExist());
        assertThat(armed).isFalse();
        assertThat(activeRows(owner)).isEqualTo(1);
        verifyFactor(proof, "RECOVERY_CODE", enrolled.recovery(0)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("MFA_CHALLENGE_INVALID"));
        verifyFactor(challenge(owner), "RECOVERY_CODE", enrolled.recovery(1)).andExpect(status().isOk());
    }

    @Test
    void slowerReplicaSpendsRecoveryCodeWithoutMovingItsUseBeforeIssuance() throws Exception {
        UUID owner = user();
        Enrolled enrolled = enroll(owner);
        Instant issuedAt = jdbc.queryForObject("""
                SELECT min(issued_at) FROM auth_mfa_recovery_codes WHERE user_id = ?
                """, Timestamp.class, owner).toInstant();
        clock.advanceSeconds(-90);
        try {
            verifyFactor(challenge(owner), "RECOVERY_CODE", enrolled.recovery(0)).andExpect(status().isOk());
            assertThat(jdbc.queryForObject("""
                    SELECT used_at FROM auth_mfa_recovery_codes WHERE user_id = ? AND used_at IS NOT NULL
                    """, Timestamp.class, owner).toInstant()).isEqualTo(issuedAt);
            verifyFactor(challenge(owner), "RECOVERY_CODE", enrolled.recovery(0)).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("INVALID_MFA_CODE"));
        } finally {
            clock.advanceSeconds(90);
        }
    }

    @Test
    void slowerReplicaRotatesWithoutMovingCreationBeforeFamilyStartOrExtendingExpiry() throws Exception {
        UUID owner = user();
        JsonNode primary = login(owner);
        Instant startedAt = jdbc.queryForObject("SELECT family_started_at FROM refresh_tokens WHERE user_id = ?",
                Timestamp.class, owner).toInstant();
        Instant originalExpiry = jdbc.queryForObject("SELECT expires_at FROM refresh_tokens WHERE user_id = ?",
                Timestamp.class, owner).toInstant();
        clock.advanceSeconds(-10);
        try {
            String rotated = body(refresh(primary.path("refreshToken").asText()).andExpect(status().isOk()))
                    .path("refreshToken").asText();
            UUID successor = jwt.getTokenIdFromToken(rotated);
            assertThat(jdbc.queryForObject("SELECT created_at FROM refresh_tokens WHERE id = ?",
                    Timestamp.class, successor).toInstant()).isEqualTo(startedAt);
            assertThat(jdbc.queryForObject("SELECT expires_at FROM refresh_tokens WHERE id = ?",
                    Timestamp.class, successor).toInstant()).isEqualTo(originalExpiry.minusSeconds(10));
        } finally {
            clock.advanceSeconds(10);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void missingStoredKeyAffectsReadinessOnlyWhileReferenced(boolean active) throws Exception {
        UUID owner = user();
        if (active) {
            enroll(owner);
        } else {
            pending(owner);
        }
        String table = active ? "auth_mfa_factors" : "auth_mfa_enrollments";
        jdbc.update("UPDATE " + table + " SET key_id = ? WHERE user_id = ?", "retired-fixture", owner);
        try {
            AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
            mvc.perform(get("/api/v1/auth/health")).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.status").value("DOWN"));
            mvc.perform(get("/actuator/health/readiness")).andExpect(status().isServiceUnavailable());
            mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
            if (!active) {
                jdbc.update("UPDATE auth_mfa_enrollments SET expires_at = ? WHERE user_id = ?",
                        Timestamp.from(clock.instant().minusSeconds(1)), owner);
                AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
                mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
            }
        } finally {
            jdbc.update("UPDATE " + table + " SET key_id = ? WHERE user_id = ?", "fixture", owner);
            AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void resetAndUnlinkReportSuccessOnlyOnceTheirCommitSucceeds(boolean reset, CapturedOutput output) throws Exception {
        UUID owner = user();
        linkGitHub(owner);
        String access = login(owner).path("accessToken").asText();
        String proof = reset ? resetProof(owner) : null;
        Callable<MvcResult> mutation = () -> reset
                ? resetPassword(proof).andReturn()
                : mvc.perform(delete("/api/v1/auth/identities/github")
                        .header(HttpHeaders.AUTHORIZATION, bearer(access))).andReturn();
        var success = reset ? meters.counter("devflow.auth.password_reset", "result", "success")
                : meters.counter("devflow.auth.oauth", "intent", "unlink", "outcome", "unlinked");
        String logMessage = "User " + owner + (reset ? " reset their password" : " unlinked their GitHub account");
        double before = success.count();
        jdbc.execute("""
                CREATE FUNCTION test_reject_account_lifecycle() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'synthetic deferred failure' USING ERRCODE = '23514';
                END;
                $$
                """);
        jdbc.execute("""
                CREATE CONSTRAINT TRIGGER test_reject_account_lifecycle
                AFTER UPDATE ON users DEFERRABLE INITIALLY DEFERRED
                FOR EACH ROW EXECUTE FUNCTION test_reject_account_lifecycle()
                """);
        try {
            assertThat(mutation.call().getResponse().getStatus()).isEqualTo(500);
            assertThat(activeRows(owner)).isEqualTo(1);
            assertThat(success.count()).isEqualTo(before);
            assertThat(output).doesNotContain(logMessage);
        } finally {
            jdbc.execute("DROP TRIGGER test_reject_account_lifecycle ON users");
            jdbc.execute("DROP FUNCTION test_reject_account_lifecycle()");
        }
        assertThat(mutation.call().getResponse().getStatus()).isEqualTo(reset ? 200 : 204);
        assertThat(success.count()).isEqualTo(before + 1);
        assertThat(output).contains(logMessage);
    }

    private enum Issuance { PASSWORD, GITHUB, REFRESH, GRACE }

    static Stream<Arguments> activationOrders() {
        return Stream.of(Issuance.values()).flatMap(issuance ->
                Stream.of(Arguments.of(issuance, true), Arguments.of(issuance, false)));
    }

    @ParameterizedTest
    @MethodSource("activationOrders")
    void activationSerializesAgainstEveryBrowserIssuancePath(Issuance issuance, boolean activationFirst)
            throws Exception {
        UUID owner = user();
        Pending setup = pending(owner);
        if (issuance == Issuance.GRACE) {
            refresh(setup.refresh()).andExpect(status().isOk());
        }
        Handoff handoff;
        if (issuance == Issuance.GITHUB) {
            linkGitHub(owner);
            handoff = handoff();
        } else {
            handoff = null;
        }
        Callable<MvcResult> confirmation = () -> activate(setup).andReturn();
        Callable<MvcResult> issue = () -> switch (issuance) {
            case PASSWORD -> primary(owner, PASSWORD).andReturn();
            case GITHUB -> exchange(handoff).andReturn();
            case REFRESH, GRACE -> refresh(setup.refresh()).andReturn();
        };

        List<MvcResult> results = activationFirst ? inLockOrder(owner, confirmation, issue)
                : inLockOrder(owner, issue, confirmation);
        MvcResult activation = results.get(activationFirst ? 0 : 1);
        MvcResult signIn = results.get(activationFirst ? 1 : 0);
        assertThat(activation.getResponse().getStatus()).isEqualTo(200);
        assertThat(response(activation).path("recoveryCodes").size()).isEqualTo(10);
        if (activationFirst) {
            assertThat(signIn.getResponse().getStatus()).isEqualTo(issuance == Issuance.GITHUB ? 202 : 401);
            assertThat(response(signIn).has("refreshToken")).isFalse();
        } else {
            assertThat(signIn.getResponse().getStatus()).isEqualTo(200);
            refresh(response(signIn).path("refreshToken").asText()).andExpect(status().isUnauthorized());
        }
        refresh(setup.refresh()).andExpect(status().isUnauthorized());
        assertThat(activeRows(owner)).isZero();
    }

    @ParameterizedTest
    @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void resetOrUnlinkInvalidatesAnyPreexistingGithubProof(boolean reset, boolean lifecycleFirst) throws Exception {
        UUID owner = user();
        Enrolled enrolled = enroll(owner);
        linkGitHub(owner);
        Handoff handoff = handoff();
        String access = fixtureAccess(owner, 1, clock.instant());
        String proof = reset ? resetProof(owner) : null;
        Callable<MvcResult> lifecycle = () -> reset
                ? resetPassword(proof).andReturn()
                : mvc.perform(delete("/api/v1/auth/identities/github")
                        .header(HttpHeaders.AUTHORIZATION, bearer(access))).andReturn();
        Callable<MvcResult> exchange = () -> exchange(handoff).andReturn();

        List<MvcResult> results = lifecycleFirst ? inLockOrder(owner, lifecycle, exchange)
                : inLockOrder(owner, exchange, lifecycle);
        MvcResult lifecycleResult = results.get(lifecycleFirst ? 0 : 1);
        MvcResult handoffResult = results.get(lifecycleFirst ? 1 : 0);
        assertThat(lifecycleResult.getResponse().getStatus()).isEqualTo(reset ? 200 : 204);
        if (lifecycleFirst) {
            assertThat(handoffResult.getResponse().getStatus()).isEqualTo(400);
            assertThat(response(handoffResult).path("code").asText()).isEqualTo("OAUTH_HANDOFF_INVALID");
        } else {
            assertThat(handoffResult.getResponse().getStatus()).isEqualTo(202);
            verifyFactor(response(handoffResult).path("challenge").asText(), "RECOVERY_CODE", enrolled.recovery(0))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("MFA_CHALLENGE_INVALID"));
        }
        assertThat(attempts(owner)).isZero();
        assertThat(activeRows(owner)).isZero();
    }

    private <T> List<T> inLockOrder(UUID owner, Callable<T> first, Callable<T> second)
            throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            List<Future<T>> pending = transaction.execute(ignored -> {
                jdbc.queryForObject("SELECT id FROM users WHERE id = ? FOR UPDATE", UUID.class, owner);
                int blocker = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                Future<T> one = pool.submit(first);
                await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid)))
                        """, Boolean.class, blocker));
                Future<T> two = pool.submit(second);
                await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject("""
                        SELECT count(*) FROM pg_stat_activity
                        WHERE datname = current_database() AND wait_event_type = 'Lock' AND query ILIKE '%for%update%'
                        """, Integer.class) == 2);
                return List.of(one, two);
            });
            return List.of(pending.get(0).get(15, TimeUnit.SECONDS), pending.get(1).get(15, TimeUnit.SECONDS));
        }
    }

    private JsonNode response(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    private double metric(String outcome) {
        return meters.counter("devflow.auth.mfa.sign_in", "outcome", outcome).count();
    }
}
