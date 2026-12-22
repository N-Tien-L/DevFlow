package io.devflow.auth.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.testsupport.SharedPostgresDatabase;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

abstract class MfaApiSupport extends SharedPostgresDatabase {

    static final String MFA = "/api/v1/auth/me/mfa";
    static final String ENROLLMENT = MFA + "/enrollment";
    static final String PASSWORD = "SyntheticTestPassword1!";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired JwtTokenProvider jwt;
    @Autowired PasswordEncoder passwords;
    @Autowired RateLimiterService rateLimits;

    @BeforeEach
    void clearRateLimits() {
        rateLimits.clearAll();
    }

    UUID user() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, email_verified_at, token_version,
                                  created_at, updated_at)
                VALUES (?, ?, ?, 'MFA Test User', 'ACTIVE', CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, email(id), passwords.encode(PASSWORD));
        return id;
    }

    String fixtureAccess(UUID owner, int version, Instant now) {
        UUID family = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO refresh_tokens
                    (id, family_id, user_id, family_started_at, created_at, expires_at, session_token_version)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, family, family, owner, Timestamp.from(now), Timestamp.from(now),
                Timestamp.from(now.plusSeconds(3600)), version);
        return jwt.generateAccessToken(owner, email(owner), version, family);
    }

    JsonNode login(UUID owner) throws Exception {
        return body(mutate("/api/v1/auth/login", null, Map.of("email", email(owner), "password", PASSWORD))
                .andExpect(status().isOk()));
    }

    ResultActions mutate(String path, String access, Map<String, ?> requestBody) throws Exception {
        var request = post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(requestBody));
        if (access != null) {
            request.header(HttpHeaders.AUTHORIZATION, bearer(access));
        }
        return mvc.perform(request);
    }

    JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    static String email(UUID id) {
        return id + "@devflow.io";
    }

    static String bearer(String token) {
        return "Bearer " + token;
    }

    @TestConfiguration
    static class H2Schema {
        @Bean
        Object mfaTables(JdbcTemplate jdbc) {
            jdbc.execute("""
                    CREATE TABLE auth_mfa_enrollments (
                        user_id UUID PRIMARY KEY, id UUID NOT NULL UNIQUE, family_id UUID NOT NULL,
                        session_token_version INTEGER NOT NULL, encrypted_seed VARBINARY NOT NULL,
                        key_id VARCHAR(128) NOT NULL, expires_at TIMESTAMP WITH TIME ZONE NOT NULL)
                    """);
            jdbc.execute("""
                    CREATE TABLE auth_mfa_recovery_codes (
                        id UUID PRIMARY KEY, user_id UUID NOT NULL, code_hash VARCHAR(64) NOT NULL,
                        issued_at TIMESTAMP WITH TIME ZONE NOT NULL, used_at TIMESTAMP WITH TIME ZONE,
                        UNIQUE(user_id, code_hash))
                    """);
            jdbc.execute("""
                    CREATE TABLE auth_mfa_challenges (
                        id UUID PRIMARY KEY, user_id UUID NOT NULL, session_token_version INTEGER NOT NULL,
                        challenge_hash VARCHAR(64) NOT NULL UNIQUE, purpose VARCHAR(16) NOT NULL,
                        attempt_count SMALLINT NOT NULL DEFAULT 0, expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
                        consumed_at TIMESTAMP WITH TIME ZONE)
                    """);
            jdbc.execute("""
                    CREATE TABLE auth_mfa_verification_attempts (
                        id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, user_id UUID NOT NULL,
                        attempted_at TIMESTAMP WITH TIME ZONE NOT NULL)
                    """);
            return new Object();
        }
    }

    @TestConfiguration
    static class ClockConfig {
        @Bean
        @Primary
        MfaTestClock mfaTestClock() {
            return new MfaTestClock();
        }
    }

    static final class MfaTestClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.now());

        @Override
        public Instant instant() {
            return now.get();
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(instant(), zone);
        }

        void advanceSeconds(long seconds) {
            now.updateAndGet(value -> value.plusSeconds(seconds));
        }
    }
}
