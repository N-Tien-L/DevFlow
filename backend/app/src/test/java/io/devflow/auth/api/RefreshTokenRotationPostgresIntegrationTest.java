package io.devflow.auth.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.testsupport.SharedPostgresDatabase;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * PostgreSQL 17 integration tests for auth-hardening refresh-token rotation, grace window,
 * reuse detection, concurrency, cleanup, cascade deletion, and auth error codes.
 */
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
        "devflow.turnstile.enabled=false"
})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class RefreshTokenRotationPostgresIntegrationTest extends SharedPostgresDatabase {

    private static final String PASSWORD = "StrongP4ssword!";
    private static final AtomicInteger IP_SUFFIX = new AtomicInteger(1);

    private static final Database POSTGRES = newDevflowDatabase();

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private RateLimiterService rateLimiterService;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private io.devflow.auth.internal.security.RefreshTokenCleanupJob cleanup;

    @BeforeEach
    void resetRateLimits() {
        rateLimiterService.clearAll();
    }

    private UUID createActiveUser(String prefix) {
        UUID id = UUID.randomUUID();
        String email = prefix + "-" + id.toString().substring(0, 8) + "@devflow.io";
        jdbc.update("INSERT INTO users (id, email, password_hash, full_name, status, email_verified_at, "
                        + "token_version, created_at, updated_at) VALUES (?, ?, ?, ?, 'ACTIVE', now(), 0, now(), now())",
                id, email, passwordEncoder.encode(PASSWORD), "Test User");
        return id;
    }

    private String emailOf(UUID userId) {
        return jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, userId);
    }

    private JsonNode login(String email) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .with(req -> {
                            req.setRemoteAddr("10.50.0." + (IP_SUFFIX.getAndIncrement() % 250 + 1));
                            return req;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("email", email, "password", PASSWORD))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private MvcResult refresh(String refreshToken) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/refresh")
                        .with(req -> {
                            req.setRemoteAddr("10.51.0." + (IP_SUFFIX.getAndIncrement() % 250 + 1));
                            return req;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", refreshToken))))
                .andReturn();
    }

    @Test
    void loginCreatesFamilyRootAndRotationTracksSameFamily(CapturedOutput output) throws Exception {
        UUID userId = createActiveUser("rotate");
        String email = emailOf(userId);
        JsonNode loginBody = login(email);
        String rt1 = loginBody.get("refreshToken").asText();
        UUID jti1 = jwtTokenProvider.getTokenIdFromToken(rt1);
        assertThat(jti1).isNotNull();

        UUID family1 = jdbc.queryForObject("SELECT family_id FROM refresh_tokens WHERE id = ?", UUID.class, jti1);
        assertThat(family1).isEqualTo(jti1);
        assertThat(jdbc.queryForObject("SELECT expires_at FROM refresh_tokens WHERE id = ?", Timestamp.class, jti1)
                .toInstant()).isEqualTo(Instant.ofEpochSecond(objectMapper.readTree(
                        java.util.Base64.getUrlDecoder().decode(rt1.split("\\.")[1])).get("exp").asLong()));

        // Normal rotation marks rt1 used and issues rt2 in the same family.
        MvcResult r2 = refresh(rt1);
        assertThat(r2.getResponse().getStatus()).isEqualTo(200);
        String rt2 = objectMapper.readTree(r2.getResponse().getContentAsString()).get("refreshToken").asText();
        UUID jti2 = jwtTokenProvider.getTokenIdFromToken(rt2);
        assertThat(jti2).isNotEqualTo(jti1);
        UUID family2 = jdbc.queryForObject("SELECT family_id FROM refresh_tokens WHERE id = ?", UUID.class, jti2);
        assertThat(family2).isEqualTo(family1);

        // Retry rt1 within 30s grace window succeeds and leaves family unrevoked.
        MvcResult grace = refresh(rt1);
        assertThat(grace.getResponse().getStatus()).isEqualTo(200);
        String rtGrace = objectMapper.readTree(grace.getResponse().getContentAsString()).get("refreshToken").asText();
        assertThat(jdbc.queryForObject("SELECT revoked_at FROM refresh_tokens WHERE id = ?", Timestamp.class, jti1))
                .isNull();

        // Advance rt1.used_at beyond the 30s grace window and replay it -> 401 INVALID_TOKEN & entire family revoked.
        jdbc.update("UPDATE refresh_tokens SET used_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minus(31, ChronoUnit.SECONDS)), jti1);
        MvcResult reuse = refresh(rt1);
        assertThat(reuse.getResponse().getStatus()).isEqualTo(401);
        JsonNode reuseBody = objectMapper.readTree(reuse.getResponse().getContentAsString());
        assertThat(reuseBody.get("code").asText()).isEqualTo("INVALID_TOKEN");
        assertThat(reuseBody.get("detail").asText()).isEqualTo("Invalid or expired refresh token");
        assertThat(output).doesNotContain(rt1);

        // Both rt2 and rtGrace in the same family are now rejected.
        assertThat(refresh(rt2).getResponse().getStatus()).isEqualTo(401);
        assertThat(refresh(rtGrace).getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void rejectsLegacyTokenWithoutJtiAndAnotherUsersJti() throws Exception {
        UUID alice = createActiveUser("alice");
        UUID bob = createActiveUser("bob");
        String aliceEmail = emailOf(alice);
        String bobEmail = emailOf(bob);

        String legacy = jwtTokenProvider.generateToken(alice, aliceEmail, 60_000L, "refresh", 0);
        MvcResult legacyRes = refresh(legacy);
        assertThat(legacyRes.getResponse().getStatus()).isEqualTo(401);
        assertThat(objectMapper.readTree(legacyRes.getResponse().getContentAsString()).get("code").asText())
                .isEqualTo("INVALID_TOKEN");

        JsonNode aliceLogin = login(aliceEmail);
        UUID aliceJti = jwtTokenProvider.getTokenIdFromToken(aliceLogin.get("refreshToken").asText());
        String spoofedBob = jwtTokenProvider.generateRefreshToken(bob, bobEmail, 0, aliceJti);
        MvcResult spoofRes = refresh(spoofedBob);
        assertThat(spoofRes.getResponse().getStatus()).isEqualTo(401);
        // Alice's family must NOT be revoked by Bob presenting Alice's jti.
        assertThat(jdbc.queryForObject("SELECT revoked_at FROM refresh_tokens WHERE id = ?", Timestamp.class, aliceJti))
                .isNull();
    }

    @Test
    void concurrentRefreshProducesOneRotationAndOneGraceWithoutRevocation() throws Exception {
        UUID userId = createActiveUser("concurrent");
        String rt = login(emailOf(userId)).get("refreshToken").asText();
        UUID jti = jwtTokenProvider.getTokenIdFromToken(rt);

        double beforeRotated = count("rotated");
        double beforeGrace = count("grace");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            Callable<Integer> call = () -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return refresh(rt).getResponse().getStatus();
            };
            Future<Integer> f1 = pool.submit(call);
            Future<Integer> f2 = pool.submit(call);
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(List.of(f1.get(10, TimeUnit.SECONDS), f2.get(10, TimeUnit.SECONDS)))
                    .containsExactly(200, 200);
        } finally {
            pool.shutdownNow();
        }

        assertThat(jdbc.queryForObject("SELECT revoked_at FROM refresh_tokens WHERE id = ?", Timestamp.class, jti))
                .isNull();
        assertThat(count("rotated") - beforeRotated).isEqualTo(1.0);
        assertThat(count("grace") - beforeGrace).isEqualTo(1.0);
    }

    @Test
    void accountDeletionCascadesRefreshTokensAndCleanupKeepsUnexpiredUsedRows() throws Exception {
        UUID userId = createActiveUser("cascade");
        String email = emailOf(userId);
        JsonNode loginBody = login(email);
        String access = loginBody.get("accessToken").asText();
        String rt = loginBody.get("refreshToken").asText();
        UUID jti = jwtTokenProvider.getTokenIdFromToken(rt);

        // Unexpired used token stays when cleanup runs; expired token is removed.
        UUID expiredJti = UUID.randomUUID();
        jdbc.update("INSERT INTO refresh_tokens (id, family_id, user_id, expires_at, created_at) "
                        + "VALUES (?, ?, ?, ?, now())",
                expiredJti, expiredJti, userId, Timestamp.from(Instant.now().minusSeconds(60)));
        jdbc.update("UPDATE refresh_tokens SET used_at = now() WHERE id = ?", jti);

        cleanup.purge();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE id = ?", Integer.class, expiredJti))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE id = ?", Integer.class, jti))
                .isEqualTo(1);

        // Deleting the account cascades all remaining refresh tokens.
        mockMvc.perform(delete("/api/v1/auth/me")
                        .with(req -> {
                            req.setRemoteAddr("10.52.0." + (IP_SUFFIX.getAndIncrement() % 250 + 1));
                            return req;
                        })
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + access)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("password", PASSWORD))))
                .andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ?", Integer.class, userId))
                .isZero();
        assertThat(refresh(rt).getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void authErrorCodesAreStableAcrossUnknownCredentialsAndNotFoundResources() throws Exception {
        UUID userId = createActiveUser("codes");
        String email = emailOf(userId);
        String access = login(email).get("accessToken").asText();

        MvcResult unknownEmail = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("email", "nobody@devflow.io", "password", PASSWORD))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andReturn();
        MvcResult wrongPass = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("email", email, "password", "WrongP4ssword!"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andReturn();
        assertThat(objectMapper.readTree(unknownEmail.getResponse().getContentAsString()).get("detail").asText())
                .isEqualTo(objectMapper.readTree(wrongPass.getResponse().getContentAsString()).get("detail").asText());

        mockMvc.perform(get("/api/v1/auth/workspaces/{id}/members", UUID.randomUUID())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("WORKSPACE_NOT_FOUND"));
        mockMvc.perform(get("/api/v1/auth/workspaces/{id}/members", "not-a-uuid")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        mockMvc.perform(delete("/api/v1/auth/tokens/{id}", UUID.randomUUID())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCESS_TOKEN_NOT_FOUND"));
    }

    @Test
    void replayRacingDescendantRotationLeavesNoSurvivor() throws Exception {
        UUID user = createActiveUser("replay");
        String root = login(emailOf(user)).get("refreshToken").asText();
        String child = objectMapper.readTree(refresh(root).getResponse().getContentAsString())
                .get("refreshToken").asText();
        jdbc.update("UPDATE refresh_tokens SET used_at = now() - interval '31 seconds' WHERE id = ?",
                jwtTokenProvider.getTokenIdFromToken(root));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var start = new java.util.concurrent.CyclicBarrier(2);
            var rotation = pool.submit(() -> { start.await(5, TimeUnit.SECONDS); return refresh(child); });
            var replay = pool.submit(() -> { start.await(5, TimeUnit.SECONDS); return refresh(root); });
            assertThat(replay.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(401);
            assertThat(rotation.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isIn(200, 401);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ? AND revoked_at IS NULL",
                Integer.class, user)).isZero();
    }

    @Test
    void familyBudgetLimitsIssuanceButNeverPreventsReuseDetection() throws Exception {
        UUID owner = createActiveUser("budget");
        String root = login(emailOf(owner)).get("refreshToken").asText();
        String other = login(emailOf(owner)).get("refreshToken").asText();
        for (int i = 0; i < 12; i++) assertThat(refresh(root).getResponse().getStatus()).isEqualTo(200);
        assertThat(refresh(root).getResponse().getStatus()).isEqualTo(429);
        jdbc.update("UPDATE refresh_tokens SET used_at = now() - interval '31 seconds' WHERE id = ?",
                jwtTokenProvider.getTokenIdFromToken(root));
        assertThat(refresh(root).getResponse().getStatus()).isEqualTo(401);
        assertThat(refresh(other).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void concurrentRegistrationAndReissueKeepOneOpenLink(CapturedOutput output) throws Exception {
        String email = UUID.randomUUID() + "@devflow.io";
        String body = objectMapper.writeValueAsString(Map.of("email", email, "password", PASSWORD));
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 2; round++) {
                var start = new java.util.concurrent.CyclicBarrier(2);
                Callable<Integer> register = () -> {
                    start.await(5, TimeUnit.SECONDS);
                    return mockMvc.perform(post("/api/v1/auth/register")
                            .with(req -> {
                                req.setRemoteAddr("10.52.1." + IP_SUFFIX.incrementAndGet());
                                return req;
                            }).contentType(MediaType.APPLICATION_JSON).content(body))
                            .andReturn().getResponse().getStatus();
                };
                var first = pool.submit(register);
                var second = pool.submit(register);
                assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(201);
                assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(201);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE email = ?", Integer.class, email))
                        .isEqualTo(1);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM verification_tokens v JOIN users u ON u.id=v.user_id "
                        + "WHERE u.email=? AND v.used_at IS NULL", Integer.class, email)).isEqualTo(1);
            }
        }
        assertThat(output).doesNotContain(email);
    }

    private double count(String outcome) {
        var counter = meterRegistry.find("devflow.auth.refresh").tag("outcome", outcome).counter();
        return counter == null ? 0.0 : counter.count();
    }
}
