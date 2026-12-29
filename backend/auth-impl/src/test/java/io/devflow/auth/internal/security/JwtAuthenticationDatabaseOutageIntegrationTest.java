package io.devflow.auth.internal.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.auth.internal.TestAuthApplication;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.http.MediaType;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * T-050 (design D5): when the session-revocation lookup cannot reach the database, a valid JWT gets 503
 * {@code AUTHENTICATION_UNAVAILABLE} instead of being treated as anonymous (401), which would log the SPA out.
 * Tokens that are invalid on their own still get 401, whatever the database state.
 */
@SpringBootTest(classes = {TestAuthApplication.class, JwtAuthenticationDatabaseOutageIntegrationTest.Endpoint.class})
@AutoConfigureMockMvc
@DisplayName("JWT authentication while the database is unavailable")
class JwtAuthenticationDatabaseOutageIntegrationTest {

    private static final String SECRET = "404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970";
    private static final AtomicInteger INVOCATIONS = new AtomicInteger();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenProvider tokenProvider;

    @MockitoBean
    private SessionRevocationService sessionRevocationService;

    private final UUID userId = UUID.randomUUID();
    private final String email = "outage.user@devflow.io";

    @TestConfiguration
    static class Endpoint {
        @RestController
        static class ProtectedController {
            @GetMapping("/api/v1/outage-test")
            Map<String, String> call() {
                INVOCATIONS.incrementAndGet();
                return Map.of("status", "ok");
            }
        }
    }

    @BeforeEach
    void databaseUnavailable() {
        INVOCATIONS.set(0);
        when(sessionRevocationService.isRevoked(any(), anyInt()))
                .thenThrow(new CannotGetJdbcConnectionException("HikariPool-1 - Connection is not available"));
    }

    @Test
    void validTokenWhoseRevocationLookupFailsGets503WithoutReachingTheEndpoint() throws Exception {
        String token = tokenProvider.generateAccessToken(userId, email);

        mockMvc.perform(get("/api/v1/outage-test").header("Authorization", "Bearer " + token))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("Retry-After", "30"))
                .andExpect(jsonPath("$.status", is(503)))
                .andExpect(jsonPath("$.code", is("AUTHENTICATION_UNAVAILABLE")))
                .andExpect(jsonPath("$.retryAfterSeconds", is(30)))
                .andExpect(jsonPath("$.instance", is("/api/v1/outage-test")))
                .andExpect(content().string(not(containsString("Hikari"))))
                .andExpect(content().string(not(containsString("Exception"))))
                .andExpect(content().string(not(containsString("Connection"))));

        assertThat(INVOCATIONS).hasValue(0);
    }

    @Test
    void healthyLookupReachesTheEndpoint() throws Exception {
        // Positive control: proves the endpoint is registered, so the zero-invocation assertions mean something.
        doReturn(false).when(sessionRevocationService).isRevoked(any(), anyInt());
        String token = tokenProvider.generateAccessToken(userId, email);

        mockMvc.perform(get("/api/v1/outage-test").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        assertThat(INVOCATIONS).hasValue(1);
    }

    @Test
    void malformedTokenStillGets401() throws Exception {
        mockMvc.perform(get("/api/v1/outage-test").header("Authorization", "Bearer not.a.jwt"))
                .andExpect(status().isUnauthorized());
        assertThat(INVOCATIONS).hasValue(0);
    }

    @Test
    void expiredTokenStillGets401() throws Exception {
        String expired = provider(SECRET, -60_000L).generateAccessToken(userId, email);

        mockMvc.perform(get("/api/v1/outage-test").header("Authorization", "Bearer " + expired))
                .andExpect(status().isUnauthorized());
        assertThat(INVOCATIONS).hasValue(0);
    }

    @Test
    void badlySignedTokenStillGets401() throws Exception {
        String forged = provider("5A7134743777217A25432A462D4A614E645267556B58703273357638792F423F", 3_600_000L)
                .generateAccessToken(userId, email);

        mockMvc.perform(get("/api/v1/outage-test").header("Authorization", "Bearer " + forged))
                .andExpect(status().isUnauthorized());
        assertThat(INVOCATIONS).hasValue(0);
    }

    @Test
    void revokedTokenVersionStillGets401() throws Exception {
        doReturn(true).when(sessionRevocationService).isRevoked(any(), anyInt());
        String token = tokenProvider.generateAccessToken(userId, email);

        mockMvc.perform(get("/api/v1/outage-test").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
        assertThat(INVOCATIONS).hasValue(0);
    }

    private static JwtTokenProvider provider(String secret, long accessExpirationMs) {
        JwtProperties properties = new JwtProperties();
        properties.setSecret(secret);
        properties.setAccessTokenExpirationMs(accessExpirationMs);
        properties.setRefreshTokenExpirationMs(604_800_000L);
        properties.setIssuer("devflow");
        return new JwtTokenProvider(properties);
    }
}
