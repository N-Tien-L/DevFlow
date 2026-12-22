package io.devflow.auth.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.auth.internal.security.RateLimiterService;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@SpringBootTest
@AutoConfigureMockMvc
class BrowserSessionsApiIntegrationTest {

    private static final String SESSIONS = "/api/v1/auth/me/sessions";
    private static final String PASSWORD = "StrongP4ssword!";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider jwt;
    @Autowired private ObjectMapper json;
    @Autowired private PasswordEncoder passwords;
    @Autowired private RateLimiterService rateLimits;

    @BeforeEach
    void resetLimits() {
        rateLimits.clearAll();
    }

    @Test
    void listsOwnerFamiliesByLatestIssuanceThenFamilyAndPagesWithoutDuplicates() throws Exception {
        UUID owner = user();
        UUID older = UUID.fromString("ffffffff-0000-4000-8000-000000000001");
        UUID tieHigh = UUID.fromString("80000000-0000-4000-8000-000000000002");
        UUID tieLow = UUID.fromString("7fffffff-0000-4000-8000-000000000003");
        Instant now = Instant.now();
        seed(owner, older, older, now.minusSeconds(300), now.minusSeconds(40), null, null, now.plusSeconds(300), 0);
        seed(owner, tieHigh, tieHigh, now.minusSeconds(500), now.minusSeconds(500),
                now.minusSeconds(40), null, now.plusSeconds(300), 0);
        seed(owner, UUID.randomUUID(), tieHigh, now.minusSeconds(500), now.minusSeconds(10),
                null, null, now.plusSeconds(300), 0);
        seed(owner, tieLow, tieLow, now.minusSeconds(10), now.minusSeconds(10),
                now.minusSeconds(5), null, now.plusSeconds(300), 0);
        seed(owner, UUID.randomUUID(), UUID.randomUUID(), now.minusSeconds(600), now.minusSeconds(600),
                null, null, now.minusSeconds(1), 0);
        seed(owner, UUID.randomUUID(), UUID.randomUUID(), now, now, null, now, now.plusSeconds(300), 0);
        seed(owner, UUID.randomUUID(), UUID.randomUUID(), now, now, null, null, now.plusSeconds(300), 1);
        seed(owner, UUID.randomUUID(), UUID.randomUUID(), now.minusSeconds(600), now.minusSeconds(600),
                now.minusSeconds(100), null, now.plusSeconds(300), 0);
        seed(user(), UUID.randomUUID(), UUID.randomUUID(), now, now, null, null, now.plusSeconds(300), 0);

        String legacyAccess = jwt.generateAccessToken(owner, email(owner), 0);
        JsonNode first = body(mvc.perform(get(SESSIONS).param("limit", "2")
                        .header(HttpHeaders.AUTHORIZATION, bearer(legacyAccess)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessions.length()").value(2))
                .andExpect(jsonPath("$.sessions[0].sessionId").value(tieHigh.toString()))
                .andExpect(jsonPath("$.sessions[1].sessionId").value(tieLow.toString()))
                .andExpect(jsonPath("$.sessions[0].current").doesNotExist()));
        assertThat(Instant.parse(first.at("/sessions/0/startedAt").asText()))
                .isBefore(Instant.parse(first.at("/sessions/0/lastIssuedAt").asText()));
        String cursor = first.path("nextCursor").asText();
        assertThat(cursor).isNotBlank().doesNotContain(tieLow.toString(), email(owner));
        mvc.perform(get(SESSIONS).param("limit", "2").param("cursor", cursor)
                        .header(HttpHeaders.AUTHORIZATION, bearer(legacyAccess)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessions.length()").value(1))
                .andExpect(jsonPath("$.sessions[0].sessionId").value(older.toString()))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());

        mvc.perform(get(SESSIONS).param("cursor", "invalid!")
                        .header(HttpHeaders.AUTHORIZATION, bearer(legacyAccess)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        mvc.perform(get(SESSIONS).param("limit", "51").header(HttpHeaders.AUTHORIZATION, bearer(legacyAccess)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
    }

    @Test
    void loginAndRefreshExposeOnlyCoarseMetadataAndSelfRevokeCutsOffRefreshAndSettings() throws Exception {
        UUID owner = user();
        String userAgent = "Mozilla/5.0 (Windows NT 10.0) Chrome/123.0.0.0 raw-private-value";
        JsonNode login = login(owner, userAgent);
        String access = login.path("accessToken").asText();
        String refresh = login.path("refreshToken").asText();
        JsonNode rotated = body(refresh(refresh).andExpect(status().isOk()));
        JsonNode page = body(mvc.perform(get(SESSIONS).header(HttpHeaders.AUTHORIZATION, bearer(access)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessions.length()").value(1))
                .andExpect(jsonPath("$.sessions[0].current").value(true)));
        JsonNode item = page.at("/sessions/0");
        String family = item.path("sessionId").asText();
        assertThat(sid(access)).isEqualTo(family);
        assertThat(sid(rotated.path("accessToken").asText())).isEqualTo(family);
        assertThat(item.size()).isEqualTo(5);
        assertThat(item.path("deviceLabel").asText()).contains("Chrome", "Windows");
        assertThat(page.toString()).doesNotContain(userAgent, "123.0", "raw-private-value", email(owner), refresh, access);
        revoke(access, family).andExpect(status().isNoContent());
        revoke(access, family).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INACTIVE"));
        refresh(refresh).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
        refresh(rotated.path("refreshToken").asText()).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, bearer(access)))
                .andExpect(status().isOk());
        mvc.perform(get(SESSIONS).header(HttpHeaders.AUTHORIZATION, bearer(access)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sessions.length()").value(0));
    }

    @Test
    void liveCallerGetsUniformNotFoundAndLegacyCallerMustRefreshBeforeLookingUpATarget() throws Exception {
        UUID owner = user();
        JsonNode live = login(owner, null);
        JsonNode foreign = login(user(), null);
        String liveAccess = live.path("accessToken").asText();
        String foreignId = jwt.getTokenIdFromToken(foreign.path("refreshToken").asText()).toString();
        String target = UUID.randomUUID().toString();
        String legacyAccess = jwt.generateAccessToken(owner, email(owner), 0);
        revoke(legacyAccess, foreignId).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SESSION_REFRESH_REQUIRED"));
        revoke(liveAccess, "1-1-1-1-1").andExpect(status().isBadRequest());
        revoke(liveAccess, target).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SESSION_NOT_FOUND"));
        revoke(liveAccess, foreignId).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SESSION_NOT_FOUND"));

        String foreignCaller = jwt.generateAccessToken(owner, email(owner), 0, UUID.fromString(foreignId));
        revoke(foreignCaller, target).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INACTIVE"));

        JsonNode second = login(owner, null);
        String secondAccess = second.path("accessToken").asText();
        String secondId = jwt.getTokenIdFromToken(second.path("refreshToken").asText()).toString();
        revoke(liveAccess, secondId).andExpect(status().isNoContent());
        revoke(liveAccess, secondId).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SESSION_NOT_FOUND"));
        revoke(secondAccess, foreignId).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INACTIVE"));
        revoke(secondAccess, target).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INACTIVE"));
    }

    @Test
    void eligibleLegacyTokenWithoutDeviceMetadataUpgradesItsAccessJwt() throws Exception {
        UUID owner = user();
        UUID family = UUID.randomUUID();
        UUID jti = UUID.randomUUID();
        Instant now = Instant.now();
        seed(owner, jti, family, now.minusSeconds(300), now.minusSeconds(200),
                null, null, now.plusSeconds(600), null);
        String refresh = jwt.generateRefreshToken(owner, email(owner), 0, jti);
        JsonNode upgraded = body(refresh(refresh).andExpect(status().isOk()));
        assertThat(sid(upgraded.path("accessToken").asText())).isEqualTo(family.toString());
        mvc.perform(get(SESSIONS).header(HttpHeaders.AUTHORIZATION, bearer(upgraded.path("accessToken").asText())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessions[0].current").value(true))
                .andExpect(jsonPath("$.sessions[0].deviceLabel").doesNotExist());
    }

    @Test
    void requiresAnAccessJwtForBothRoutes() throws Exception {
        UUID owner = user();
        JsonNode login = login(owner, null);
        String access = login.path("accessToken").asText();
        String refresh = login.path("refreshToken").asText();
        String family = jwt.getTokenIdFromToken(refresh).toString();
        String pat = body(mvc.perform(post("/api/v1/auth/tokens").header(HttpHeaders.AUTHORIZATION, bearer(access))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Session tests\"}"))
                .andExpect(status().isCreated())).path("token").asText();
        assertThat(pat).startsWith("dfp_");
        mvc.perform(get(SESSIONS)).andExpect(status().isUnauthorized());
        mvc.perform(delete(SESSIONS + "/{id}", family)).andExpect(status().isUnauthorized());
        for (String credential : new String[]{pat, refresh}) {
            mvc.perform(get(SESSIONS).header(HttpHeaders.AUTHORIZATION, bearer(credential)))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.status").value(401));
            revoke(credential, family).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.status").value(401));
        }
    }

    @Test
    void repeatedRevocationRequestsAreRateLimitedAcrossAddresses() throws Exception {
        JsonNode session = login(user(), null);
        String access = session.path("accessToken").asText();
        String missing = UUID.randomUUID().toString();
        for (int attempt = 0; attempt < 20; attempt++) {
            mvc.perform(delete(SESSIONS + "/{id}", missing).with(fromAddress("192.0.2." + (attempt + 1)))
                    .header(HttpHeaders.AUTHORIZATION, bearer(access))).andExpect(status().isNotFound());
        }
        mvc.perform(delete(SESSIONS + "/{id}", missing).with(fromAddress("192.0.2.21"))
                .header(HttpHeaders.AUTHORIZATION, bearer(access))).andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));
    }

    @Test
    void addressQuotasCoverMultipleOwnersAndKeepListAndRevocationSeparate() throws Exception {
        String first = login(user(), null).path("accessToken").asText();
        String second = login(user(), null).path("accessToken").asText();
        String address = "192.0.2.81";
        String missing = UUID.randomUUID().toString();
        for (int attempt = 0; attempt < 20; attempt++) {
            mvc.perform(delete(SESSIONS + "/{id}", missing).with(fromAddress(address)).header(HttpHeaders.AUTHORIZATION, bearer(first))).andExpect(status().isNotFound());
        }
        mvc.perform(delete(SESSIONS + "/{id}", missing).with(fromAddress(address)).header(HttpHeaders.AUTHORIZATION, bearer(second))).andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));

        for (int attempt = 0; attempt < 60; attempt++) {
            mvc.perform(get(SESSIONS).with(fromAddress(address)).header(HttpHeaders.AUTHORIZATION, bearer(first))).andExpect(status().isOk());
        }
        mvc.perform(get(SESSIONS).with(fromAddress(address)).header(HttpHeaders.AUTHORIZATION, bearer(second))).andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
    }

    private static RequestPostProcessor fromAddress(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }

    private UUID user() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, email_verified_at, token_version,
                                  created_at, updated_at)
                VALUES (?, ?, ?, 'Session User', 'ACTIVE', CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, email(id), passwords.encode(PASSWORD));
        return id;
    }

    private void seed(UUID owner, UUID id, UUID family, Instant start, Instant issued, Instant used,
                      Instant revoked, Instant expires, Integer version) {
        jdbc.update("""
                INSERT INTO refresh_tokens
                    (id, family_id, user_id, family_started_at, created_at, used_at, revoked_at, expires_at,
                     session_token_version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, family, owner, Timestamp.from(start), Timestamp.from(issued),
                used == null ? null : Timestamp.from(used), revoked == null ? null : Timestamp.from(revoked),
                Timestamp.from(expires), version);
    }

    private JsonNode login(UUID owner, String userAgent) throws Exception {
        var request = post("/api/v1/auth/login").with(req -> {
                    req.setRemoteAddr("192.0.2." + Math.floorMod(owner.hashCode(), 250));
                    return req;
                }).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", email(owner), "password", PASSWORD)));
        if (userAgent != null) request.header(HttpHeaders.USER_AGENT, userAgent);
        return body(mvc.perform(request).andExpect(status().isOk()));
    }

    private ResultActions refresh(String token) throws Exception {
        return mvc.perform(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("refreshToken", token))));
    }

    private ResultActions revoke(String token, String family) throws Exception {
        return mvc.perform(delete(SESSIONS + "/{id}", family).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private String sid(String jwt) throws Exception {
        return json.readTree(Base64.getUrlDecoder().decode(jwt.split("[.]")[1])).path("sid").asText();
    }

    private static String email(UUID id) {
        return id + "@devflow.io";
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }
}
