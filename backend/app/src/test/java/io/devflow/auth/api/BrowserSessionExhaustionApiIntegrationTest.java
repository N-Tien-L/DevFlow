package io.devflow.auth.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:browser-session-exhaustion;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
        "spring.datasource.hikari.maximum-pool-size=1",
        "spring.datasource.hikari.connection-timeout=250",
        "spring.jpa.open-in-view=false"
})
@AutoConfigureMockMvc
class BrowserSessionExhaustionApiIntegrationTest {

    private static final String SESSIONS = "/api/v1/auth/me/sessions";

    @Autowired private DataSource dataSource;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider jwt;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private PasswordEncoder passwords;

    private void insertUser(UUID owner, String email) {
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, email_verified_at, token_version,
                                  created_at, updated_at)
                VALUES (?, ?, ?, 'Session User', 'ACTIVE', CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, owner, email, passwords.encode("StrongP4ssword!"));
    }

    @Test
    void passwordLoginCanIssueTokensWithOneAvailableConnection() throws Exception {
        UUID owner = UUID.randomUUID();
        String email = owner + "@devflow.io";
        insertUser(owner, email);

        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", "StrongP4ssword!"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.refreshToken").isNotEmpty());
    }

    @Test
    void databaseBusyRevocationKeepsTheFamilyUsableForRetry() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID family = UUID.randomUUID();
        String email = owner + "@devflow.io";
        Instant issuedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Instant expiresAt = issuedAt.plus(1, ChronoUnit.HOURS);
        insertUser(owner, email);
        jdbc.update("""
                INSERT INTO refresh_tokens(id, family_id, user_id, family_started_at, created_at, expires_at,
                                           session_token_version)
                VALUES (?, ?, ?, ?, ?, ?, 0)
                """, family, family, owner, Timestamp.from(issuedAt), Timestamp.from(issuedAt),
                Timestamp.from(expiresAt));
        String authorization = "Bearer " + jwt.generateAccessToken(owner, email, 0, family);
        String refresh = jwt.generateRefreshToken(owner, email, 0, family, issuedAt, expiresAt);

        // Warm version validation so the exhausted pool is encountered when opening the revocation transaction.
        mvc.perform(get(SESSIONS).header(HttpHeaders.AUTHORIZATION, authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessions[0].sessionId").value(family.toString()))
                .andExpect(jsonPath("$.sessions[0].current").value(true));
        try (var heldConnection = dataSource.getConnection()) {
            revoke(authorization, family)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"))
                    .andExpect(jsonPath("$.code").value("DATABASE_BUSY"))
                    .andExpect(jsonPath("$.retryAfterSeconds").value(2));
        }
        assertThat(jdbc.queryForObject("""
                SELECT used_at IS NULL AND revoked_at IS NULL FROM refresh_tokens WHERE id = ?
                """, Boolean.class, family)).isTrue();
        mvc.perform(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("refreshToken", refresh))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refreshToken").isNotEmpty());
        revoke(authorization, family).andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM refresh_tokens WHERE user_id = ? AND family_id = ? AND revoked_at IS NULL
                """, Integer.class, owner, family)).isZero();
    }

    private ResultActions revoke(String authorization, UUID family) throws Exception {
        return mvc.perform(delete(SESSIONS + "/{sessionId}", family)
                .header(HttpHeaders.AUTHORIZATION, authorization));
    }
}
